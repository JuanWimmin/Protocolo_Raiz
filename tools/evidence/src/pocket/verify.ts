// `verify-pocket`: comprueba sin red que los archivos de `evidence/s3/d1/` y `deployments.pocket.json`
// cuentan la vuelta entera de un bolsillo: lo abre el pagador, una cuenta que no es ni el pagador ni el
// comercio cobra un sobre y, pasado el plazo, pide el reembolso. Cada llamada se compara con la tabla de
// calls.ts: quién la firma, sus argumentos, lo que devuelve, sus eventos y los saldos que mueve. Lo que
// vale para cualquier transacción sale de ../verify.ts.
import { existsSync, statSync } from "node:fs";
import { join } from "node:path";
import { Asset, Networks, xdr } from "@stellar/stellar-sdk";
import { balanceChanges, balanceHolder, baseAccount, callHash, decoded, delta, entryRefOfKey, footprintOf, i128Of, invocationOf, type BalanceChange, type EntryRef } from "../chain.ts";
import { TESTNET_DEFAULTS } from "../constants.ts";
import { plainSigned } from "../format.ts";
import { sha256, toHex } from "../ids.ts";
import type { FaucetReport, TxRow } from "../report.ts";
import { isContract, parseManifest, type Manifest, type Problem } from "../schema.ts";
import {
  Ctx,
  REPORT_FILE,
  checkAllowedChanges,
  checkChaining,
  checkD21,
  checkDeploy,
  checkDiagnostics,
  checkFaucet,
  checkFeeBounds,
  checkMetaShape,
  checkOutsideOperations,
  checkSequence,
  checkSequenceOrder,
  checkSigners,
  checkSource,
  checkTransactionList,
  checkTxEvents,
  checkUpload,
  contractIdOf,
  display,
  finishReport,
  loadEvidence,
  ofEntry,
  raizContracts,
  single,
  type LoadedTx,
  type VerifyResult,
} from "../verify.ts";
import { MAX_KEYS, MAX_WINDOW, POCKET_FUNCTIONS, POCKET_TX_NAMES, amounts, pocketCalls, signatureHolds, type PocketCall, type PocketTxName } from "./calls.ts";
import { renderPocketReport, type BalanceRow, type PocketStep } from "./report.ts";
import {
  NO_ATTESTATION,
  READ_AFTER,
  deploymentOf,
  parsePocketDeployment,
  parsePocketManifest,
  pocketSalt,
  readAs,
  type PocketDeployment,
  type PocketManifest,
} from "./schema.ts";

export const MANIFEST_FILE = "manifest.json";
export const NO_POCKET_YET = "todavía no hay despliegue de pocket que verificar";

export interface PocketVerifyOptions {
  readonly evidenceDir: string;
  readonly deploymentPath: string;
  readonly v2ManifestPath: string;
  /** No escribe nada; falla si `REPORT.md` no es el que se generaría. */
  readonly check: boolean;
  readonly displayRoot?: string;
}

type PocketCtx = Ctx<PocketManifest>;
type Roles = ReadonlyMap<string, string>;

const same = (a: xdr.ScVal, b: xdr.ScVal): boolean => a.toXdr("base64") === b.toXdr("base64");
const shown = (value: xdr.ScVal | null | undefined): string => (value == null ? "nada" : JSON.stringify(decoded(value)));

function rolesOf(m: PocketManifest): Map<string, string> {
  return new Map([
    [m.deployer, "el desplegador"],
    [m.admin, "el admin"],
    [m.payer, "el pagador"],
    [m.collector, "quien cobra el sobre"],
    [m.merchant.address, "el comercio"],
    [m.asset.contract, "el contrato del activo"],
    [m.contract.id, "el contrato pocket"],
    [m.pool, "el Pool"],
    [m.rewards, "el contrato rewards"],
  ]);
}

function checkPocketManifest(ctx: PocketCtx): void {
  const m = ctx.m;
  if (m.network !== TESTNET_DEFAULTS.network || m.networkPassphrase !== Networks.TESTNET) {
    ctx.manifest(`la red es ${m.network} ("${m.networkPassphrase}") y pocket solo se despliega en testnet`);
  }
  const names = new Map<string, string>();
  const accounts = { deployer: m.deployer, admin: m.admin, payer: m.payer, collector: m.collector, "merchant.address": m.merchant.address };
  for (const [name, address] of Object.entries(accounts)) {
    const other = names.get(address);
    if (other !== undefined) ctx.manifest(`${name} y ${other} son la misma cuenta (${address}) y tienen que ser distintas`);
    names.set(address, name);
  }
  const asset = new Asset(m.asset.code, m.asset.issuer).contractId(m.networkPassphrase);
  if (asset !== m.asset.contract) ctx.manifest(`asset.contract es ${m.asset.contract} y el de ${m.asset.code}:${m.asset.issuer} es ${asset}`);
  const salt = toHex(pocketSalt(m.release));
  if (m.contract.salt !== salt) ctx.manifest(`contract.salt es ${m.contract.salt} y el de la release ${m.release} es ${salt}`);
  const attestation = toHex(sha256(NO_ATTESTATION));
  if (m.pocket.attestationHash !== attestation) ctx.manifest(`pocket.attestationHash es ${m.pocket.attestationHash} y el SHA-256 de "${NO_ATTESTATION}" es ${attestation}`);
  if (!signatureHolds(m)) ctx.manifest(`envelope.signature no es de la llave ${m.envelope.keyIndex} del bolsillo sobre ese sobre`);
  if (amounts(m).contribution === 0n) ctx.manifest("el sobre no da aporte y esta evidencia tiene que enseñar uno");
  checkTransactionList(ctx, POCKET_TX_NAMES);
}

/** Lo que el contrato no habría aceptado. El plazo para pagar se cuenta desde el ledger de la apertura. */
function checkLimits(ctx: PocketCtx): void {
  const { pocket, envelope } = ctx.m;
  const keys = pocket.publicKeys.length;
  if (keys < 1 || keys > MAX_KEYS) ctx.manifest(`el bolsillo tiene ${keys} llaves y caben de 1 a ${MAX_KEYS}`);
  const amount = BigInt(envelope.amount);
  if (amount < 1n || amount > BigInt(pocket.cap)) ctx.manifest(`el sobre es de ${amount} y puede ser de 1 a ${pocket.cap}`);
  const opened = ctx.txs.get("open-pocket")?.ev.ledger;
  const windows = [
    ["pagar", opened === undefined ? 1 : pocket.validUntil - opened],
    ["cobrar", pocket.redeemUntil - pocket.validUntil],
  ] as const;
  for (const [what, ledgers] of windows) if (ledgers < 1 || ledgers > MAX_WINDOW) ctx.manifest(`el plazo para ${what} es de ${ledgers} ledgers y puede ser de 1 a ${MAX_WINDOW}`);
}

/** `deployments.pocket.json` dice lo del manifiesto. */
function checkDeployment(ctx: PocketCtx, d: PocketDeployment, file: string): void {
  const expected = deploymentOf(ctx.m);
  for (const key of Object.keys(expected) as Array<keyof PocketDeployment>) {
    const [got, want] = [JSON.stringify(d[key]), JSON.stringify(expected[key])];
    if (got !== want) ctx.fail(file, `${key} es ${got} y el manifiesto de la evidencia dice ${want}`);
  }
}

/** Lo que salió del `manifest.json` de v2. */
function checkV2(ctx: PocketCtx, v2: Manifest): void {
  const m = ctx.m;
  const said: ReadonlyArray<readonly [string, string, string]> = [
    ["admin", m.admin, v2.admin],
    ["asset.contract", m.asset.contract, v2.asset.contract],
    ["pool", m.pool, v2.contracts.pool.id],
    ["rewards", m.rewards, v2.contracts.rewards.id],
    ["merchant.territory", m.merchant.territory, v2.seed.territory.id],
  ];
  for (const [name, got, want] of said) if (got !== want) ctx.manifest(`${name} es ${got} y el manifiesto de v2 (${v2.release}) dice ${want}`);
  if (!v2.seed.merchants.some((x) => x.address === m.merchant.address)) ctx.manifest(`merchant.address (${m.merchant.address}) no es un comercio del manifiesto de v2 (${v2.release})`);
}

/** Los saldos leídos aparte: uno tras cada transacción de `READ_AFTER`, antes de la siguiente. */
function checkReadings(ctx: PocketCtx): void {
  const { readings, transactions } = ctx.m;
  const got = readings.map((r) => r.after);
  if (got.join(",") !== READ_AFTER.join(",")) {
    ctx.manifest(`readings tiene las lecturas de [${got.join(", ")}] y tienen que ser las de [${READ_AFTER.join(", ")}]`);
    return;
  }
  for (const reading of readings) {
    const at = transactions.findIndex((t) => t.name === reading.after);
    const [before, next] = [transactions[at], transactions[at + 1]].map((t) => (t === undefined ? undefined : ctx.txs.get(t.name)));
    if (before === undefined || next === undefined) continue;
    if (reading.ledger < before.ev.ledger || reading.ledger > next.ev.ledger) {
      ctx.manifest(`la lectura de después de ${reading.after} es del ledger ${reading.ledger} y tiene que estar entre el ${before.ev.ledger} y el ${next.ev.ledger}`);
    }
  }
}

/** El cobro entra dentro del plazo, y el reembolso, después. */
function checkDeadline(ctx: PocketCtx): void {
  const { redeemUntil } = ctx.m.pocket;
  const [redeem, refund] = (["redeem-envelope", "refund-pocket"] as const).map((name) => ctx.txs.get(name));
  if (redeem !== undefined && redeem.ev.ledger > redeemUntil) ctx.fail(redeem.file, `el cobro está en el ledger ${redeem.ev.ledger} y el plazo termina en el ${redeemUntil}`);
  if (refund !== undefined && refund.ev.ledger <= redeemUntil) ctx.fail(refund.file, `el reembolso está en el ledger ${refund.ev.ledger} y el plazo termina en el ${redeemUntil}: solo se puede después`);
}

/** Los metadatos y el resultado de una transacción los da el RPC por separado: tienen que decir lo mismo. */
function checkResult(ctx: PocketCtx, t: LoadedTx): void {
  const { changes, returnValue, events, txEvents } = t.parts;
  // La red marca con su ledger cada entrada que escribe una transacción.
  const written = changes.flatMap((c) => (c.type === "ledgerEntryCreated" ? [c.created] : c.type === "ledgerEntryUpdated" ? [c.updated] : []));
  const other = written.find((entry) => entry.lastModifiedLedgerSeq !== t.ev.ledger);
  if (other !== undefined) ctx.fail(t.file, `el archivo dice que es del ledger ${t.ev.ledger} y los metadatos, que del ${other.lastModifiedLedgerSeq}`);
  const hash = callHash(t.d.result);
  if (hash !== null && returnValue !== null) {
    const preimage = new xdr.InvokeHostFunctionSuccessPreImage({ returnValue, events: [...events] });
    if (hash !== toHex(sha256(preimage.toXdr()))) ctx.fail(t.file, "el resultado no lleva el hash de lo que devolvió la llamada y de sus eventos");
  }
  // Un evento cobra la comisión por delante y otro devuelve, en negativo, lo que sobra.
  const fees = txEvents.reduce((sum, { event }) => sum + (i128Of(event.body.v0.data) ?? 0n), 0n);
  const charged = BigInt(t.d.result.feeCharged.toString());
  if (txEvents.length > 0 && fees !== charged) ctx.fail(t.file, `los eventos de comisión suman ${fees} stroops y el resultado cobró ${charged}`);
}

/** Subir el Wasm, desplegarlo y dar fondos al pagador: cada paso escribe solo lo suyo y no llama a RAÍZ. */
function checkSetup(ctx: PocketCtx, roles: Roles): FaucetReport | undefined {
  const m = ctx.m;
  const contract = {
    ...m.contract,
    constructorArgs: [
      { name: "admin", value: m.admin },
      { name: "pool", value: m.pool },
    ],
  };
  const writesOnly = (t: LoadedTx, own: (r: EntryRef) => boolean, rule: string): void => {
    checkOutsideOperations(ctx, t, roles);
    checkAllowedChanges(ctx, t, roles, (r) => r.type === "ttl" || own(r), rule);
    if (t.parts.events.length > 0) ctx.fail(t.file, `la operación emite ${t.parts.events.length} eventos y no tiene que emitir ninguno`);
  };
  const [upload, deployed, funded] = [ctx.txs.get("upload-pocket"), ctx.txs.get("deploy-pocket"), ctx.txs.get("faucet-payer")];
  if (upload !== undefined) {
    ctx.guard(upload.file, () => checkUpload(ctx, upload, m.deployer, contract));
    ctx.guard(upload.file, () => writesOnly(upload, (r) => r.id === `contractCode|${contract.wasmSha256}`, "subir un Wasm solo guarda su código y entradas TTL"));
  }
  if (deployed !== undefined) {
    ctx.guard(deployed.file, () => checkDeploy(ctx, deployed, m.deployer, contract));
    ctx.guard(deployed.file, () => writesOnly(deployed, (r) => r.contract === contract.id, "desplegar solo escribe los datos del contrato nuevo y entradas TTL"));
  }
  if (funded === undefined) return undefined;
  return ctx.guard(funded.file, () => {
    const faucet = checkFaucet(ctx, m.payer, roles);
    const giver = baseAccount(funded.d.tx.source);
    const own = (r: EntryRef): boolean => (r.type === "account" || r.type === "trustline") && (r.account === m.payer || r.account === giver);
    checkAllowedChanges(ctx, funded, roles, own, "el faucet solo cambia las cuentas y las líneas de confianza del pagador y las suyas");
    for (const e of funded.parts.events) {
      const name = ctx.ours.get(contractIdOf(e) ?? "");
      if (name !== undefined) ctx.fail(funded.file, `el faucet emite un evento del contrato ${name}`);
    }
    return faucet;
  });
}

/** Lo que gana (o pierde) cada uno con las transferencias de una llamada. */
function flowsOf(call: PocketCall): Map<string, bigint> {
  const flows = new Map<string, bigint>();
  for (const { from, to, amount } of call.transfers) {
    flows.set(from, (flows.get(from) ?? 0n) - amount);
    flows.set(to, (flows.get(to) ?? 0n) + amount);
  }
  return flows;
}

function checkInvocation(ctx: PocketCtx, t: LoadedTx, call: PocketCall): void {
  const op = single(ctx, t);
  const inv = op?.type === "invokeHostFunction" ? invocationOf(op.func) : null;
  if (op?.type !== "invokeHostFunction" || inv === null || inv.contract !== ctx.m.contract.id || inv.fn !== call.fn) {
    ctx.fail(t.file, `no es una llamada a ${call.fn} de pocket (${ctx.m.contract.id})`);
    return;
  }
  if (inv.args.length !== call.args.length) ctx.fail(t.file, `${call.fn} recibe ${inv.args.length} argumentos y tienen que ser ${call.args.length}`);
  call.args.forEach((want, i) => {
    const got = inv.args[i];
    if (got === undefined || !same(got, want)) ctx.fail(t.file, `el argumento ${POCKET_FUNCTIONS[call.fn]![i]!.name} de ${call.fn} es ${shown(got)} y tiene que ser ${shown(want)}`);
  });
  // Abrir lo autoriza el pagador, que es quien firma la transacción. Cobrar, reembolsar y leer no los
  // autoriza nadie: la transacción no lleva ningún permiso de otra cuenta.
  const auth = op.auth ?? [];
  const wanted = call.fn === "open" ? 1 : 0;
  if (auth.length !== wanted || auth.some((a) => a.credentials.type !== "sorobanCredentialsSourceAccount")) {
    const kinds = auth.map((a) => a.credentials.type).join(", ");
    ctx.fail(t.file, `la llamada lleva ${auth.length} autorizaciones (${kinds}) y ${wanted === 1 ? "tiene que llevar una, la de la cuenta que firma la transacción" : `${call.fn} no pide ninguna`}`);
  }
}

/** El Wasm que corrió. Lo dice la huella, que va firmada: la red no ejecuta un código que no esté en ella. */
function checkCode(ctx: PocketCtx, t: LoadedTx, call: PocketCall, roles: Roles, wasms: ReadonlyMap<string, string>): void {
  const footprint = new Set(footprintOf(t.d.tx).map((key) => entryRefOfKey(key).id));
  for (const contract of new Set([ctx.m.contract.id, ...call.writes])) {
    const wasm = wasms.get(contract);
    if (wasm !== undefined && !footprint.has(`contractCode|${wasm}`)) ctx.fail(t.file, `la huella firmada no trae el código ${ofEntry(roles.get(contract)!)} (${wasm})`);
  }
}

function checkEvents(ctx: PocketCtx, t: LoadedTx, call: PocketCall): void {
  const got = t.parts.events;
  if (got.length !== call.events.length) ctx.fail(t.file, `la operación emite ${got.length} eventos y tienen que ser ${call.events.length}`);
  call.events.forEach((want, i) => {
    const e = got[i];
    if (e === undefined) return;
    const { topics, data } = e.body.v0;
    const matches =
      e.type.name === "contract" &&
      contractIdOf(e) === want.contract &&
      topics.length === want.topics.length &&
      want.topics.every((topic, k) => same(topics[k]!, topic)) &&
      same(data, want.data);
    if (matches) return;
    const text = (contract: string | null, values: readonly xdr.ScVal[]) => `${contract ?? "sin contrato"} ${values.map(shown).join(" ")}`;
    ctx.fail(t.file, `el evento ${i} de la operación (de tipo ${e.type.name}) es ${text(contractIdOf(e), [...topics, data])} y tiene que ser ${text(want.contract, [...want.topics, want.data])}`);
  });
}

/** Los saldos cambian en lo que dicen las transferencias, y nada más cambia. */
function checkBalances(ctx: PocketCtx, t: LoadedTx, call: PocketCall, roles: Roles): BalanceChange[] {
  const { asset } = ctx.m;
  const flows = flowsOf(call);
  const changes = balanceChanges(t.parts.operationChanges, asset);
  for (const [holder, expected] of flows) {
    const whose = ofEntry(roles.get(holder)!);
    const change = changes.find((c) => c.holder === holder);
    if (change === undefined) ctx.fail(t.file, `el saldo ${whose} no aparece en los metadatos`);
    else if (delta(change) !== expected) ctx.fail(t.file, `el saldo ${whose} cambia en ${plainSigned(delta(change))} y tiene que cambiar en ${plainSigned(expected)}`);
    else if (change.kind === "trustline" && change.before === null) ctx.fail(t.file, `los metadatos no dicen el saldo ${whose} antes de la llamada`);
  }
  const line = `${asset.code}:${asset.issuer}`;
  const allowed = (r: EntryRef): boolean => {
    if (r.type === "ttl") return true;
    if (r.type === "trustline") return r.asset === line && r.account !== null && flows.has(r.account);
    if (r.type !== "contractData" || r.contract === null || r.key === null) return false;
    if (call.writes.includes(r.contract)) return true;
    const holder = r.contract === asset.contract ? balanceHolder(r.key, r.durability ?? "") : null;
    return holder !== null && isContract(holder) && flows.has(holder);
  };
  const who = [...flows.keys()].map((holder) => roles.get(holder)!).join(", ");
  const rule = flows.size === 0 ? `${call.fn} solo lee: no puede cambiar nada más que entradas TTL` : `${call.fn} solo puede cambiar los saldos de ${who}, los datos de los contratos de RAÍZ que usa y entradas TTL`;
  checkAllowedChanges(ctx, t, roles, allowed, rule);
  checkOutsideOperations(ctx, t, roles);
  return changes;
}

function checkCall(ctx: PocketCtx, t: LoadedTx, call: PocketCall, roles: Roles, wasms: ReadonlyMap<string, string>): BalanceChange[] {
  const role = roles.get(call.source)!;
  checkSource(ctx, t, call.source, role);
  checkSigners(ctx, t, { account: call.source, role: ofEntry(role) });
  checkInvocation(ctx, t, call);
  checkCode(ctx, t, call, roles, wasms);
  const returned = t.parts.returnValue;
  if (returned === null || !same(returned, call.returns)) ctx.fail(t.file, `${call.fn} devolvió ${shown(returned)} y tiene que devolver ${shown(call.returns)}`);
  checkEvents(ctx, t, call);
  return checkBalances(ctx, t, call, roles);
}

/** Los cuatro saldos antes y después de una llamada: los que mueve, de sus metadatos; los demás, de donde se sabe. */
function balanceRows(m: PocketManifest, call: PocketCall, moved: ReadonlyMap<PocketTxName, readonly BalanceChange[]>): BalanceRow[] {
  const changeOf = (name: PocketTxName, holder: string) => moved.get(name)?.find((c) => c.holder === holder);
  const reading = m.readings.find((r) => r.after === call.name);
  const row = (who: string, address: string): BalanceRow => {
    const change = changeOf(call.name, address);
    if (change !== undefined) return { who, address, before: change.before ?? 0n, after: change.after ?? 0n, from: "los metadatos de la transacción" };
    if (address === m.payer) {
      const left = changeOf("open-pocket", address)?.after ?? 0n;
      return { who, address, before: left, after: left, from: "no cambia: es el que dejó la apertura y del que parte el reembolso" };
    }
    const read = BigInt(address === m.pool ? reading!.pool : reading!.merchant);
    return { who, address, before: read, after: read, from: `no cambia: leído en el ledger ${reading!.ledger} (no verificado)` };
  };
  return [row("Pagador", m.payer), row("Comercio", m.merchant.address), row("Fondo (Pool)", m.pool), row("Contrato `pocket`", m.contract.id)];
}

const rowOf = (t: LoadedTx): TxRow => ({ file: t.record.file, name: t.record.name, hash: t.ev.hash, ledger: t.ev.ledger, createdAt: t.ev.createdAt });

export function verifyPocket(options: PocketVerifyOptions): VerifyResult {
  const root = options.displayRoot ?? process.cwd();
  const evidenceDir = display(root, options.evidenceDir);
  const deploymentFile = display(root, options.deploymentPath);
  const [hasDir, hasDeployment] = [existsSync(options.evidenceDir), existsSync(options.deploymentPath)];
  if (!hasDir && !hasDeployment) return { status: "none", message: NO_POCKET_YET };
  if (!hasDir) return { status: "failed", problems: [{ file: evidenceDir, message: `no existe y sí existe ${deploymentFile}` }] };
  if (!statSync(options.evidenceDir).isDirectory()) return { status: "failed", problems: [{ file: evidenceDir, message: "no es un directorio" }] };

  const manifestFile = `${evidenceDir}/${MANIFEST_FILE}`;
  const manifest = readAs(join(options.evidenceDir, MANIFEST_FILE), manifestFile, parsePocketManifest);
  const deployment = readAs(options.deploymentPath, deploymentFile, parsePocketDeployment);
  const v2File = readAs(options.v2ManifestPath, display(root, options.v2ManifestPath), parseManifest);
  const problems: Problem[] = [...manifest.problems, ...deployment.problems, ...v2File.problems];
  if (manifest.value === undefined || deployment.value === undefined || v2File.value === undefined) return { status: "failed", problems };

  const m = manifest.value;
  // Con v2 solo se compara mientras su manifiesto siga siendo el de la release contra la que se desplegó.
  const v2 = v2File.value.release === m.poolRelease ? v2File.value : undefined;
  const ours = new Map<string, string>([
    ...(v2 === undefined ? [] : raizContracts(v2)),
    [m.contract.id, "pocket"],
    [m.pool, "pool"],
    [m.rewards, "rewards"],
  ]);
  const wasms = new Map([[m.contract.id, m.contract.wasmSha256]]);
  if (v2 !== undefined) for (const name of ["pool", "rewards"] as const) wasms.set(m[name], v2.contracts[name].wasmSha256);
  const ctx = new Ctx(m, manifestFile, evidenceDir, ours);
  ctx.problems.push(...problems);
  const roles = rolesOf(m);
  ctx.guard(manifestFile, () => checkPocketManifest(ctx));
  ctx.guard(deploymentFile, () => checkDeployment(ctx, deployment.value!, deploymentFile));
  if (v2 !== undefined) ctx.guard(manifestFile, () => checkV2(ctx, v2));
  ctx.guard(evidenceDir, () => loadEvidence(ctx, options.evidenceDir, [REPORT_FILE, MANIFEST_FILE]));
  ctx.guard(manifestFile, () => checkLimits(ctx));
  for (const t of ctx.txs.values()) {
    ctx.guard(t.file, () => checkMetaShape(ctx, t, roles));
    ctx.guard(t.file, () => checkResult(ctx, t));
    ctx.guard(t.file, () => checkSequence(ctx, t));
    ctx.guard(t.file, () => checkFeeBounds(ctx, t));
    ctx.guard(t.file, () => checkTxEvents(ctx, t));
    ctx.guard(t.file, () => checkDiagnostics(ctx, t));
    ctx.guard(t.file, () => checkD21(ctx, t, m.payer));
  }
  ctx.guard(evidenceDir, () => checkSequenceOrder(ctx));
  ctx.guard(manifestFile, () => checkReadings(ctx));
  ctx.guard(evidenceDir, () => checkDeadline(ctx));
  const faucet = checkSetup(ctx, roles);

  const calls = ctx.guard(manifestFile, () => pocketCalls(m)) ?? [];
  const moved = new Map<PocketTxName, readonly BalanceChange[]>();
  for (const call of calls) {
    const t = ctx.txs.get(call.name);
    if (t !== undefined) moved.set(call.name, ctx.guard(t.file, () => checkCall(ctx, t, call, roles, wasms)) ?? []);
  }
  // Al comercio y al Pool les puede pagar cualquiera entre dos transacciones; al pagador y a `pocket`, no.
  ctx.guard(evidenceDir, () => checkChaining(ctx, roles, new Set([m.payer, m.contract.id]), true));
  if (ctx.problems.length > 0 || faucet === undefined) return { status: "failed", problems: ctx.problems };

  // Las llamadas van de dos en dos: la que mueve dinero y el `status` de después.
  const steps: PocketStep[] = [];
  for (let i = 0; i < calls.length; i += 2) {
    const [call, status] = [calls[i]!, calls[i + 1]!];
    const [tx, statusTx] = [ctx.txs.get(call.name)!, ctx.txs.get(status.name)!];
    steps.push({ call, tx: rowOf(tx), feeCharged: BigInt(tx.d.result.feeCharged.toString()), balances: balanceRows(m, call, moved), status: status.returns, statusTx: rowOf(statusTx) });
  }
  const report = renderPocketReport({ manifest: m, steps, faucet, transactions: m.transactions.map((t) => rowOf(ctx.txs.get(t.name)!)) });
  const result = finishReport(options.evidenceDir, evidenceDir, report, options.check, "verify-pocket");
  if (result.status !== "ok" || v2 !== undefined) return result;
  return { ...result, note: `el manifiesto de v2 es de la ${v2File.value.release} y pocket se desplegó contra la ${m.poolRelease}: no se compara con él` };
}

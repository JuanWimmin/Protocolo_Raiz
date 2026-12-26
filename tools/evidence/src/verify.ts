// `verify`: comprueba sin red ni secretos que `manifest.json`, `deployments.json` y la evidencia de
// `evidence/e2/` cuentan lo mismo y que cada transacción dice lo que el manifiesto afirma, y escribe
// `evidence/e2/REPORT.md`. Determinista: dos ejecuciones sobre los mismos archivos dan el mismo
// informe. Cada fallo lleva el archivo y el motivo; un valor que no se puede leer es un problema
// del archivo, no una excepción.
import { existsSync, readdirSync, readFileSync, statSync, writeFileSync } from "node:fs";
import { join, relative, sep } from "node:path";
import { Address, Asset, Networks, StrKey, type Transaction, xdr } from "@stellar/stellar-sdk";
import {
  MAX_CLASSIC_BALANCE,
  accountMention,
  accountShape,
  addressOf,
  applied,
  assetLabel,
  balanceChanges,
  balanceHolder,
  balanceKeyHolder,
  baseAccount,
  boolOf,
  bytesOf,
  decodeTx,
  delta,
  entryAmount,
  entryChanges,
  holdingChanges,
  holdingId,
  holdingRefOf,
  i128Of,
  invocationOf,
  metaParts,
  resultCode,
  shapeProblems,
  signaturesOf,
  signedBy,
  stringOf,
  symbolMap,
  symbolOf,
  type AssetRef,
  type BalanceChange,
  type DecodedTx,
  type EntryChange,
  type EntryRef,
  type HoldingChange,
  type MetaParts,
} from "./chain.ts";
import { CONTRACT_NAMES, TESTNET_DEFAULTS, TTL_MEASUREMENT_STEPS, TX_NAMES, expectedContribution, type ContractName } from "./constants.ts";
import { CHARGED_DESCRIPTION, TTL_AFTER_DESCRIPTION, TTL_EXTENSION_DESCRIPTION, chargedText, ttlAfterDeployText, ttlSimulationText } from "./fees.ts";
import { plainSigned } from "./format.ts";
import { consentHash, contractSalt, deriveContractId, sha256, territoryId, toHex } from "./ids.ts";
import { NOT_CANONICAL, readJson, toCanonicalJson } from "./jsonfile.ts";
import { constructorArgs } from "./links.ts";
import { renderReport, type ChargedRow, type FaucetReport, type PaymentEvent, type PaymentReport, type ReportData, type TxRow } from "./report.ts";
import {
  parseDeployments,
  parseEvidenceFile,
  parseManifest,
  type ConstructorArg,
  type Deployments,
  type EvidenceFile,
  type Manifest,
  type Problem,
  type TransactionRecord,
} from "./schema.ts";

export interface VerifyOptions {
  readonly manifestPath: string;
  readonly deploymentsPath: string;
  readonly evidenceDir: string;
  /** No escribe nada; falla si `REPORT.md` no es el que se generaría. */
  readonly check: boolean;
  /** Raíz desde la que se muestran las rutas en los mensajes (por defecto, el directorio actual). */
  readonly displayRoot?: string;
}

export type VerifyResult =
  | { readonly status: "none"; readonly message: string }
  | { readonly status: "ok"; readonly reportPath: string; readonly wrote: boolean; readonly report: string; readonly note?: string }
  | { readonly status: "failed"; readonly problems: readonly Problem[] };

export const NOTHING_TO_VERIFY = "todavía no hay despliegue de v2 que verificar";
export const REPORT_FILE = "REPORT.md";

export interface LoadedTx {
  readonly record: TransactionRecord;
  readonly file: string;
  readonly ev: EvidenceFile;
  readonly d: DecodedTx;
  readonly parts: MetaParts;
}

/** Lo que miran de un manifiesto las comprobaciones que comparten `verify` y `verify-pocket`. */
export interface BaseManifest {
  readonly networkPassphrase: string;
  readonly asset: AssetRef;
  readonly transactions: readonly TransactionRecord[];
}

export class Ctx<M extends BaseManifest = Manifest> {
  readonly problems: Problem[] = [];
  readonly m: M;
  readonly manifestFile: string;
  readonly evidenceDir: string;
  /** Los contratos de RAÍZ de este despliegue, por su ID. */
  readonly ours: ReadonlyMap<string, string>;
  readonly txs = new Map<string, LoadedTx>();

  constructor(m: M, manifestFile: string, evidenceDir: string, ours: ReadonlyMap<string, string>) {
    this.m = m;
    this.manifestFile = manifestFile;
    this.evidenceDir = evidenceDir;
    this.ours = ours;
  }

  fail(file: string, message: string): void {
    this.problems.push({ file, message });
  }

  manifest(message: string): void {
    this.fail(this.manifestFile, message);
  }

  /** Corre una comprobación; si algo no se puede leer y lanza, queda como problema de `file`. */
  guard<T>(file: string, body: () => T): T | undefined {
    try {
      return body();
    } catch (error) {
      this.fail(file, `no se pudo comprobar: ${(error as Error).message}`);
      return undefined;
    }
  }
}

export function display(root: string, path: string): string {
  const rel = relative(root, path);
  return (rel === "" ? "." : rel.startsWith("..") ? path : rel).split(sep).join("/");
}

// ── Coherencia interna del manifiesto ────────────────────────────────────────

function merchantLabel(m: Manifest, address: string): string | undefined {
  return m.seed.merchants.find((x) => x.address === address)?.label;
}

// ── Nombres para los mensajes ────────────────────────────────────────────────

/** El papel de cada cuenta y contrato del manifiesto: "el pagador", "el comercio A", "el Pool"… */
function rolesOf(m: Manifest): Map<string, string> {
  const roles = new Map<string, string>([
    [m.deployer, "el desplegador"],
    [m.admin, "el admin"],
    [m.operator, "el operador"],
    [m.payer.address, "el pagador"],
    [m.asset.contract, "el contrato del activo"],
  ]);
  for (const x of m.seed.merchants) roles.set(x.address, `el comercio ${x.label}`);
  for (const name of CONTRACT_NAMES) roles.set(m.contracts[name].id, name === "pool" ? "el Pool" : `el contrato ${name}`);
  return roles;
}

function who(roles: ReadonlyMap<string, string>, address: string | null): string {
  if (address === null) return "?";
  const role = roles.get(address);
  return role === undefined ? address : `${address} (${role})`;
}

/** Un valor corto para un mensaje: `Balance(G…)`, `instancia`, `Territory(ab12…)`. */
function scLabel(v: xdr.ScVal): string {
  switch (v.type) {
    case "scvLedgerKeyContractInstance":
      return "instancia";
    case "scvSymbol":
      return v.sym.toString();
    case "scvString":
      return JSON.stringify(v.str.toString());
    case "scvAddress":
      return addressOf(v) ?? v.type;
    case "scvBytes":
      return toHex(v.bytes.value);
    case "scvU32":
      return String(v.u32);
    case "scvI32":
      return String(v.i32);
    case "scvVec": {
      const items = v.vec ?? [];
      const first = items[0];
      if (first !== undefined && first.type === "scvSymbol") return `${first.sym.toString()}(${items.slice(1).map(scLabel).join(", ")})`;
      return `[${items.map(scLabel).join(", ")}]`;
    }
    default:
      return v.type;
  }
}

/** Cómo se nombra en un mensaje una entrada del ledger que cambia. */
function describeEntry(e: EntryChange, roles: ReadonlyMap<string, string>): string {
  return describeRef(e.ref, roles, e.entries[e.entries.length - 1]?.data);
}

/** «de» delante del nombre de una entrada: «de la cuenta G…», «del pool de liquidez …». */
export function ofEntry(name: string): string {
  return name.startsWith("el ") ? `del ${name.slice(3)}` : `de ${name}`;
}

/** Cómo se nombra en un mensaje una entrada del ledger; `last`, su último valor leído, si se tiene. */
function describeRef(r: EntryRef, roles: ReadonlyMap<string, string>, last?: xdr.LedgerEntryData): string {
  const suffix = r.id.slice(r.id.indexOf("|") + 1);
  switch (r.type) {
    case "account":
      return `la cuenta ${who(roles, r.account)}`;
    case "trustline":
      return `la línea de confianza ${r.asset ?? "?"} de ${who(roles, r.account)}`;
    case "offer":
      return `una oferta de ${who(roles, r.account)}`;
    case "data":
      return `un dato de la cuenta ${who(roles, r.account)}`;
    case "claimableBalance":
      return last !== undefined && last.type === "claimableBalance"
        ? `un claimable balance de ${last.claimableBalance.amount} ${assetLabel(last.claimableBalance.asset)}`
        : "un claimable balance";
    case "liquidityPool":
      return `el pool de liquidez ${suffix}`;
    case "contractData":
      return `una entrada ${r.durability ?? "?"} del contrato ${who(roles, r.contract)} con clave ${r.key === null ? "?" : scLabel(r.key)}`;
    case "contractCode":
      return `el código ${suffix}`;
    case "configSetting":
      return "un ajuste de configuración de la red";
    case "ttl":
      return "una entrada TTL";
    default:
      return `una entrada ${r.type}`;
  }
}

/** Nombres de las transacciones en el orden en que `deploy` las envía. */
export function expectedTxNames(m: Manifest): string[] {
  const names: string[] = [
    ...CONTRACT_NAMES.map((n) => TX_NAMES.upload(n)),
    ...CONTRACT_NAMES.map((n) => TX_NAMES.deploy(n)),
    TX_NAMES.territory,
  ];
  for (const merchant of m.seed.merchants) names.push(TX_NAMES.trustline(merchant.label), TX_NAMES.merchant(merchant.label));
  names.push(TX_NAMES.faucet);
  for (const p of m.payments) names.push(TX_NAMES.payment(merchantLabel(m, p.merchant) ?? "?", p.contribute));
  return names;
}

/** La lista de transacciones: los nombres `expected`, en su orden, y archivos NN-<nombre>.json. */
export function checkTransactionList(ctx: Ctx<BaseManifest>, expected: readonly string[]): void {
  const names = ctx.m.transactions.map((t) => t.name);
  if (names.join(",") !== expected.join(",")) {
    ctx.manifest(`transactions no tiene las transacciones del despliegue en su orden: tiene [${names.join(", ")}] y deberían ser [${expected.join(", ")}]`);
  }
  const hashes = new Set<string>();
  ctx.m.transactions.forEach((t, i) => {
    const file = `${String(i + 1).padStart(2, "0")}-${t.name}.json`;
    if (t.file !== file) ctx.manifest(`transactions[${i}].file es ${t.file} y tiene que ser ${file}`);
    if (hashes.has(t.hash)) ctx.manifest(`transactions[${i}].hash repite el hash de otra transacción`);
    hashes.add(t.hash);
  });
}

function checkManifest(ctx: Ctx): void {
  const m = ctx.m;
  // Solo testnet: el nombre y la passphrase (la passphrase es la que de verdad elige la red).
  if (m.network !== TESTNET_DEFAULTS.network) ctx.manifest(`network es ${m.network} y esta herramienta solo verifica despliegues en testnet`);
  if (m.networkPassphrase !== Networks.TESTNET) ctx.manifest(`networkPassphrase es "${m.networkPassphrase}" y la de testnet es "${Networks.TESTNET}"`);
  if (m.asset.networkPassphrase !== m.networkPassphrase) {
    ctx.manifest("asset.networkPassphrase no es la passphrase de la red del manifiesto");
  }
  const derivedAsset = new Asset(m.asset.code, m.asset.issuer).contractId(m.networkPassphrase);
  if (derivedAsset !== m.asset.contract) {
    ctx.manifest(`asset.contract es ${m.asset.contract}, pero ${m.asset.code}:${m.asset.issuer} con esa passphrase da ${derivedAsset}`);
  }
  const p = m.asset.provenance;
  const url = `${p.repository}/blob/${p.commit}/${p.file}`;
  if (p.url !== url) ctx.manifest(`asset.provenance.url tiene que ser ${url}`);
  const roles = [
    ["deployer", m.deployer],
    ["admin", m.admin],
    ["operator", m.operator],
    ["payer.address", m.payer.address],
    ...m.seed.merchants.map((x, i) => [`seed.merchants[${i}].address`, x.address] as const),
  ] as const;
  for (let i = 0; i < roles.length; i++) {
    for (let j = i + 1; j < roles.length; j++) {
      if (roles[i]![1] === roles[j]![1]) ctx.manifest(`${roles[i]![0]} y ${roles[j]![0]} son la misma cuenta (${roles[i]![1]})`);
    }
  }

  const ids = {} as Record<ContractName, string>;
  for (const name of CONTRACT_NAMES) ids[name] = m.contracts[name].id;
  const expectedArgs = constructorArgs(ids, { admin: m.admin, operator: m.operator, asset: m.asset.contract, blendPool: m.blendPool });
  const seen = new Set<string>();
  for (const name of CONTRACT_NAMES) {
    const c = m.contracts[name];
    const salt = toHex(contractSalt(name, m.release));
    if (c.salt !== salt) ctx.manifest(`contracts.${name}.salt es ${c.salt} y SHA-256("raiz/v2/${name}/${m.release}") es ${salt}`);
    const id = deriveContractId(m.deployer, Buffer.from(c.salt, "hex"), m.networkPassphrase);
    if (c.id !== id) ctx.manifest(`contracts.${name}.id es ${c.id}, pero el desplegador, el salt y la passphrase dan ${id}`);
    if (seen.has(c.id)) ctx.manifest(`contracts.${name}.id repite el ID de otro contrato`);
    seen.add(c.id);
    const expected = expectedArgs[name];
    const actual = c.constructorArgs;
    const render = (args: readonly { name: string; value: string }[]) => args.map((a) => `${a.name}=${a.value}`).join(", ");
    if (actual.length !== expected.length || actual.some((a, i) => a.name !== expected[i]!.name || a.value !== expected[i]!.value)) {
      ctx.manifest(`contracts.${name}.constructorArgs no enlaza los contratos como pide la sección 4: tiene (${render(actual)}) y debería tener (${render(expected)})`);
    }
  }

  const territory = m.seed.territory;
  const tid = toHex(territoryId(territory.slug));
  if (territory.id !== tid) ctx.manifest(`seed.territory.id tiene que ser SHA-256("raiz/territory/${territory.slug}") = ${tid}`);
  if (territory.slug === "la-candelaria") ctx.manifest("seed.territory.slug no puede ser la-candelaria (es el territorio del fixture del E3)");
  const labels = m.seed.merchants.map((x) => x.label);
  if (labels.length !== 2 || labels[0] !== "A" || labels[1] !== "B") ctx.manifest(`seed.merchants tiene que traer los comercios A y B, en ese orden (trae ${labels.join(", ") || "ninguno"})`);
  const consent = toHex(consentHash());
  m.seed.merchants.forEach((x, i) => {
    if (x.consent !== consent) ctx.manifest(`seed.merchants[${i}].consent no es el hash del texto de consentimiento de la evidencia (${consent})`);
  });

  if (m.payments.length !== 2) ctx.manifest(`payments tiene ${m.payments.length} pagos y la evidencia pide dos`);
  const on = m.payments.filter((x) => x.contribute).length;
  const off = m.payments.filter((x) => !x.contribute).length;
  if (on !== 1 || off !== 1) {
    ctx.manifest(`tiene que haber exactamente un pago con el aporte encendido y uno apagado; hay ${on} encendido(s) y ${off} apagado(s)`);
  }
  m.payments.forEach((x, i) => {
    if (merchantLabel(m, x.merchant) === undefined) ctx.manifest(`payments[${i}].merchant no es ninguno de los comercios de la siembra`);
    const price = BigInt(x.price);
    if (price <= 0n) ctx.manifest(`payments[${i}].price tiene que ser positivo`);
    const c = expectedContribution(price, x.contribute);
    if (x.contribution !== c.toString()) {
      ctx.manifest(`payments[${i}].contribution es ${x.contribution} y floor(${x.price} × 200 / 10 000)${x.contribute ? "" : " con el aporte apagado"} da ${c}`);
    }
  });

  checkTransactionList(ctx, expectedTxNames(m));
  const byName = new Map(m.transactions.map((t) => [t.name, t.hash]));
  const refs: Array<[string, string, string]> = [];
  for (const name of CONTRACT_NAMES) {
    refs.push([`contracts.${name}.uploadTx`, m.contracts[name].uploadTx, TX_NAMES.upload(name)]);
    refs.push([`contracts.${name}.deployTx`, m.contracts[name].deployTx, TX_NAMES.deploy(name)]);
  }
  refs.push(["seed.territory.tx", territory.tx, TX_NAMES.territory]);
  m.seed.merchants.forEach((x, i) => {
    refs.push([`seed.merchants[${i}].trustlineTx`, x.trustlineTx, TX_NAMES.trustline(x.label)]);
    refs.push([`seed.merchants[${i}].registerTx`, x.registerTx, TX_NAMES.merchant(x.label)]);
  });
  refs.push(["payer.faucetTx", m.payer.faucetTx, TX_NAMES.faucet]);
  m.payments.forEach((x, i) => refs.push([`payments[${i}].tx`, x.tx, TX_NAMES.payment(merchantLabel(m, x.merchant) ?? "?", x.contribute)]));
  for (const [path, hash, name] of refs) {
    const listed = byName.get(name);
    if (listed !== hash) ctx.manifest(`${path} es ${hash} y la transacción ${name} de transactions es ${listed ?? "(no está)"}`);
  }
}

function checkAgreement(ctx: Ctx, d: Deployments, deploymentsFile: string): void {
  const m = ctx.m;
  const pairs: Array<[string, string, string]> = [
    ["network", d.network, m.network],
    ["networkPassphrase", d.networkPassphrase, m.networkPassphrase],
    ["release", d.release, m.release],
    ["admin", d.admin, m.admin],
    ["operator", d.operator, m.operator],
    ["asset.contract", d.asset.contract, m.asset.contract],
    ["asset.code", d.asset.code, m.asset.code],
    ["asset.issuer", d.asset.issuer, m.asset.issuer],
    ["blendPool", d.blendPool, m.blendPool],
  ];
  for (const name of CONTRACT_NAMES) {
    pairs.push([`contracts.${name}.id`, d.contracts[name].id, m.contracts[name].id]);
    pairs.push([`contracts.${name}.wasmHash`, d.contracts[name].wasmHash, m.contracts[name].wasmSha256]);
  }
  for (const [path, inDeployments, inManifest] of pairs) {
    if (inDeployments !== inManifest) ctx.fail(deploymentsFile, `${path} es ${inDeployments} y el manifiesto dice ${inManifest}`);
  }
}

// ── Comisiones y TTL (fees) ──────────────────────────────────────────────────

/**
 * Las comisiones cobradas se comprueban contra la evidencia: cada transacción por nombre y hash,
 * con su feeCharged (del resultado) y su rentFeeCharged (de los metadatos). Las simulaciones de TTL
 * y los vencimientos leídos no están en ninguna transacción: no se pueden comprobar sin red, pero
 * tienen que ser coherentes con el manifiesto y con los ledgers de la evidencia. Las frases salen
 * de los números (fees.ts).
 */
function checkFees(ctx: Ctx): void {
  const m = ctx.m;
  const f = m.fees;
  if (f.ttlExtension.description !== TTL_EXTENSION_DESCRIPTION) ctx.manifest("fees.ttlExtension.description no es la descripción que escribe deploy");
  if (f.charged.description !== CHARGED_DESCRIPTION) ctx.manifest("fees.charged.description no es la descripción que escribe deploy");
  if (f.ttlAfterDeploy.description !== TTL_AFTER_DESCRIPTION) ctx.manifest("fees.ttlAfterDeploy.description no es la descripción que escribe deploy");
  const ledgerOf = (name: string): number | undefined => ctx.txs.get(name)?.ev.ledger;

  // Cobradas: las subidas y los despliegues, en su orden.
  const chargedNames = [...CONTRACT_NAMES.map((n) => TX_NAMES.upload(n)), ...CONTRACT_NAMES.map((n) => TX_NAMES.deploy(n))];
  const listed = f.charged.transactions.map((t) => t.name);
  if (listed.join(",") !== chargedNames.join(",")) {
    ctx.manifest(`fees.charged.transactions tiene que traer las subidas y los despliegues en su orden: trae [${listed.join(", ")}] y deberían ser [${chargedNames.join(", ")}]`);
  }
  f.charged.transactions.forEach((t, i) => {
    const p = `fees.charged.transactions[${i}]`;
    const record = m.transactions.find((r) => r.name === t.name);
    if (record === undefined) {
      ctx.manifest(`${p}.name es ${t.name}, que no es ninguna transacción del manifiesto`);
      return;
    }
    if (t.hash !== record.hash) ctx.manifest(`${p}.hash es ${t.hash} y la transacción ${t.name} es ${record.hash}`);
    const loaded = ctx.txs.get(t.name);
    if (loaded !== undefined) {
      const fee = loaded.d.result.feeCharged.toString();
      if (t.feeCharged !== fee) ctx.manifest(`${p}.feeCharged es ${t.feeCharged} y el resultado de ${t.name} cobró ${fee}`);
      const rent = loaded.parts.rentFeeCharged === null ? null : loaded.parts.rentFeeCharged.toString();
      if (t.rentFeeCharged !== rent) ctx.manifest(`${p}.rentFeeCharged es ${t.rentFeeCharged ?? "null"} y los metadatos de ${t.name} dicen ${rent ?? "nada (no lo separan)"}`);
    }
    if (t.text !== chargedText(t.name, t.feeCharged, t.rentFeeCharged)) ctx.manifest(`${p}.text no es la frase que sale de sus números`);
  });

  // Simulaciones de TTL del código, entre la subida y el primer despliegue (medido por deploy).
  const sims = f.ttlExtension.simulations;
  const order = CONTRACT_NAMES.flatMap((name) => TTL_MEASUREMENT_STEPS.map((s) => `${name}/${s.label}`));
  if (sims.map((s) => `${s.contract}/${s.step}`).join(",") !== order.join(",")) {
    ctx.manifest(`fees.ttlExtension.simulations tiene que traer, por contrato y en su orden, los pasos ${TTL_MEASUREMENT_STEPS.map((s) => s.label).join(" y ")}`);
  }
  const firstDeploy = ledgerOf(TX_NAMES.deploy(CONTRACT_NAMES[0]));
  sims.forEach((s, i) => {
    const p = `fees.ttlExtension.simulations[${i}]`;
    const step = TTL_MEASUREMENT_STEPS.find((x) => x.label === s.step);
    if (step !== undefined && s.ledgersAboveCurrent !== step.ledgers) ctx.manifest(`${p}.ledgersAboveCurrent es ${s.ledgersAboveCurrent} y el paso ${s.step} son ${step.ledgers} ledgers`);
    const wasm = m.contracts[s.contract].wasmSha256;
    if (s.wasmSha256 !== wasm) ctx.manifest(`${p}.wasmSha256 es ${s.wasmSha256} y el Wasm de ${s.contract} en el manifiesto es ${wasm}`);
    const upload = ledgerOf(TX_NAMES.upload(s.contract));
    if (upload !== undefined && s.latestLedger < upload) ctx.manifest(`${p} se leyó en el ledger ${s.latestLedger}, antes de la subida de ${s.contract} (ledger ${upload})`);
    if (firstDeploy !== undefined && s.latestLedger >= firstDeploy) {
      ctx.manifest(`${p} se leyó en el ledger ${s.latestLedger} y la medida va antes del primer despliegue (${TX_NAMES.deploy(CONTRACT_NAMES[0])}, ledger ${firstDeploy})`);
    }
    if (s.liveUntilLedgerSeq <= s.latestLedger) ctx.manifest(`${p}.liveUntilLedgerSeq (${s.liveUntilLedgerSeq}) tiene que ser mayor que el ledger leído (${s.latestLedger})`);
    const extendTo = s.liveUntilLedgerSeq - s.latestLedger + s.ledgersAboveCurrent;
    if (s.extendTo !== extendTo) ctx.manifest(`${p}.extendTo es ${s.extendTo} y liveUntilLedgerSeq − latestLedger + ledgersAboveCurrent da ${extendTo}`);
    if ((s.minResourceFee === null) === (s.error === null)) ctx.manifest(`${p} tiene que traer minResourceFee o error, uno de los dos`);
    if (s.text !== ttlSimulationText(s)) ctx.manifest(`${p}.text no es la frase que sale de sus números`);
  });

  // Vencimientos de instancia y código justo después del despliegue (medido por deploy).
  const after = f.ttlAfterDeploy;
  if (after.contracts.map((c) => c.contract).join(",") !== CONTRACT_NAMES.join(",")) {
    ctx.manifest(`fees.ttlAfterDeploy.contracts tiene que traer los cinco contratos en su orden (${CONTRACT_NAMES.join(", ")})`);
  }
  const lastDeployName = TX_NAMES.deploy(CONTRACT_NAMES[CONTRACT_NAMES.length - 1]!);
  const lastDeploy = ledgerOf(lastDeployName);
  const territory = ledgerOf(TX_NAMES.territory);
  if (lastDeploy !== undefined && after.readAtLedger < lastDeploy) {
    ctx.manifest(`fees.ttlAfterDeploy.readAtLedger (${after.readAtLedger}) es anterior al último despliegue (${lastDeployName}, ledger ${lastDeploy})`);
  }
  if (territory !== undefined && after.readAtLedger >= territory) {
    ctx.manifest(`fees.ttlAfterDeploy.readAtLedger (${after.readAtLedger}) tiene que ser anterior a ${TX_NAMES.territory} (ledger ${territory})`);
  }
  after.contracts.forEach((c, i) => {
    const p = `fees.ttlAfterDeploy.contracts[${i}]`;
    const record = m.contracts[c.contract];
    if (c.id !== record.id) ctx.manifest(`${p}.id es ${c.id} y el manifiesto dice ${record.id}`);
    if (c.wasmSha256 !== record.wasmSha256) ctx.manifest(`${p}.wasmSha256 es ${c.wasmSha256} y el manifiesto dice ${record.wasmSha256}`);
    if (c.instanceLiveUntilLedgerSeq <= after.readAtLedger) {
      ctx.manifest(`${p}.instanceLiveUntilLedgerSeq (${c.instanceLiveUntilLedgerSeq}) tiene que ser mayor que el ledger leído (${after.readAtLedger})`);
    }
    if (c.codeLiveUntilLedgerSeq <= after.readAtLedger) {
      ctx.manifest(`${p}.codeLiveUntilLedgerSeq (${c.codeLiveUntilLedgerSeq}) tiene que ser mayor que el ledger leído (${after.readAtLedger})`);
    }
    // Todas las simulaciones de ese contrato leyeron el vencimiento del código antes del despliegue.
    for (const measured of sims.filter((s) => s.contract === c.contract)) {
      if (c.codeLiveUntilLedgerSeq < measured.liveUntilLedgerSeq) {
        ctx.manifest(
          `${p}.codeLiveUntilLedgerSeq (${c.codeLiveUntilLedgerSeq}) es menor que el que leyó la simulación ${measured.step} de ${measured.contract} (${measured.liveUntilLedgerSeq}): un TTL no baja`,
        );
      }
    }
    if (c.text !== ttlAfterDeployText(c, after.readAtLedger)) ctx.manifest(`${p}.text no es la frase que sale de sus números`);
  });
}

// ── Archivos de evidencia ────────────────────────────────────────────────────

/** Lee los archivos de las transacciones. `others`: lo demás que puede haber en la carpeta. */
export function loadEvidence(ctx: Ctx<BaseManifest>, dirPath: string, others: readonly string[] = [REPORT_FILE]): void {
  const listed = new Set(ctx.m.transactions.map((t) => t.file));
  for (const entry of readdirSync(dirPath).sort()) {
    if (others.includes(entry)) continue;
    if (!listed.has(entry)) ctx.fail(`${ctx.evidenceDir}/${entry}`, "el manifiesto no nombra este archivo");
  }
  let previous: { ledger: number; createdAt: number } | null = null;
  for (const record of ctx.m.transactions) {
    const file = `${ctx.evidenceDir}/${record.file}`;
    const path = join(dirPath, record.file);
    if (!existsSync(path)) {
      ctx.fail(file, `falta el archivo de la transacción ${record.name}`);
      continue;
    }
    const read = readJson(path);
    if (!read.ok) {
      ctx.fail(file, read.message);
      continue;
    }
    const parsed = parseEvidenceFile(file, read.value);
    ctx.problems.push(...parsed.problems);
    const ev = parsed.value;
    if (ev === undefined) continue;
    if (read.text !== toCanonicalJson(ev)) ctx.fail(file, NOT_CANONICAL);
    if (ev.name !== record.name) ctx.fail(file, `name es ${ev.name} y el manifiesto dice ${record.name}`);
    if (ev.hash !== record.hash) ctx.fail(file, `hash es ${ev.hash} y el manifiesto dice ${record.hash}`);
    // Ledgers y cierres en el orden del despliegue; dos transacciones del mismo ledger, el mismo cierre.
    if (previous !== null) {
      if (ev.ledger < previous.ledger) ctx.fail(file, `está en el ledger ${ev.ledger}, antes que la transacción anterior (${previous.ledger})`);
      else if (ev.createdAt < previous.createdAt) ctx.fail(file, `createdAt es ${ev.createdAt}, antes que el de la transacción anterior (${previous.createdAt})`);
      else if (ev.ledger === previous.ledger && ev.createdAt !== previous.createdAt) {
        ctx.fail(file, `está en el mismo ledger que la transacción anterior (${ev.ledger}) y su createdAt es otro (${ev.createdAt} y ${previous.createdAt})`);
      }
    }
    if (previous === null || ev.ledger >= previous.ledger) previous = { ledger: ev.ledger, createdAt: ev.createdAt };
    let d: DecodedTx;
    try {
      d = decodeTx(ev.envelopeXdr, ev.resultXdr, ev.resultMetaXdr, ctx.m.networkPassphrase);
    } catch (error) {
      ctx.fail(file, (error as Error).message);
      continue;
    }
    if (d.hash !== ev.hash) ctx.fail(file, `el hash recalculado del sobre con la passphrase es ${d.hash} y el archivo dice ${ev.hash}`);
    if (!applied(d.result)) ctx.fail(file, `la transacción no se aplicó: ${resultCode(d.result)}`);
    let parts: MetaParts;
    try {
      parts = metaParts(d.meta);
    } catch (error) {
      ctx.fail(file, `los metadatos no se pueden leer: ${(error as Error).message}`);
      continue;
    }
    ctx.txs.set(record.name, { record, file, ev, d, parts });
  }
}

export function single(ctx: Ctx<BaseManifest>, t: LoadedTx) {
  const ops = t.d.tx.operations;
  if (ops.length !== 1) {
    ctx.fail(t.file, `la transacción tiene ${ops.length} operaciones y tiene que tener una`);
    return undefined;
  }
  return ops[0]!;
}

export function checkSource(ctx: Ctx<BaseManifest>, t: LoadedTx, expected: string, role: string): void {
  if (t.d.tx.source !== expected) ctx.fail(t.file, `la cuenta origen es ${t.d.tx.source} y tiene que ser ${role} (${expected})`);
  for (const op of t.d.tx.operations) {
    if (op.source !== undefined && op.source !== expected) ctx.fail(t.file, `una operación tiene como origen ${op.source} y tiene que ser ${role} (${expected})`);
  }
}

/** Las cuentas del sobre: la de origen y las de origen de cada operación, como cuentas base (G…). */
function envelopeAccounts(tx: Transaction): string[] {
  return [...new Set([baseAccount(tx.source), ...tx.operations.map((op) => baseAccount(op.source ?? tx.source))])];
}

/**
 * Firmas. Todo sobre lleva alguna. Las cuentas de un solo uso (desplegador, comercios, pagador)
 * solo tienen su clave: su sobre lleva una firma y es suya. En los demás, toda firma con la pista
 * de la clave de una cuenta del sobre tiene que valer; la del operador puede ser de otro firmante
 * (multifirma) y eso no se puede comprobar sin red.
 */
export function checkSigners(ctx: Ctx<BaseManifest>, t: LoadedTx, only?: { readonly account: string; readonly role: string }): void {
  const tx = t.d.tx;
  if (tx.signatures.length === 0) {
    ctx.fail(t.file, "el sobre no lleva ninguna firma");
    return;
  }
  if (only !== undefined) {
    if (tx.signatures.length !== 1) ctx.fail(t.file, `el sobre lleva ${tx.signatures.length} firmas y tiene que llevar solo la ${only.role}`);
    if (!signedBy(tx, only.account)) ctx.fail(t.file, `el sobre no lleva una firma válida ${only.role} sobre el hash de esta transacción`);
    return;
  }
  for (const account of envelopeAccounts(tx)) {
    for (const s of signaturesOf(tx, account)) {
      if (!s.valid) ctx.fail(t.file, `la firma ${s.index} del sobre lleva la pista de la clave de ${account} y no es válida para esta transacción`);
    }
  }
}

/** "0", "0 y 2", "0, 2 y 4". */
function listed(items: readonly number[]): string {
  return items.length <= 1 ? items.map(String).join("") : `${items.slice(0, -1).join(", ")} y ${items[items.length - 1]}`;
}

/** Las listas de cambios de los metadatos, en el orden en que la red las aplica, con cómo se nombran. */
function changeLists(t: LoadedTx): Array<{ readonly where: string; readonly name: string; readonly changes: readonly xdr.LedgerEntryChange[] }> {
  const ops = t.parts.operationChangeLists;
  const op = (k: number): string => (ops.length === 1 ? "la operación" : `la operación ${k}`);
  return [
    { where: "antes de las operaciones", name: "la lista de antes de las operaciones", changes: t.parts.txChangesBefore },
    ...ops.map((changes, k) => ({ where: `en ${op(k)}`, name: op(k), changes })),
    { where: "después de las operaciones", name: "la lista de después de las operaciones", changes: t.parts.txChangesAfter },
  ];
}

/**
 * Los metadatos tienen la forma que da stellar-core (v30.0.0). Si la transacción se aplicó, una
 * lista de cambios por operación del sobre (`TransactionFrame.cpp`: un `OperationMeta` por
 * operación). En cada lista (antes de las operaciones, la de cada operación y después), cada entrada
 * una sola vez: un `created`; un `state` seguido justo detrás de su `updated` o su `removed`; o un
 * `restored` (Protocolo 23; solo datos persistentes o código de un contrato y sus TTL) solo o
 * seguido de su `updated` o su `removed`. Y el `state` o el `restored` de una entrada es el valor en
 * que la dejó la última lista anterior que la tocó (ver `shapeProblems`): contra ese valor se mide lo
 * que cambia. Lo que no la cumple falla, con la lista y la posición, en todas las transacciones.
 */
export function checkMetaShape(ctx: Ctx<BaseManifest>, t: LoadedTx, roles: ReadonlyMap<string, string>): void {
  const ops = t.d.tx.operations.length;
  const metas = t.parts.operationChangeLists.length;
  if (applied(t.d.result) && metas !== ops) {
    ctx.fail(
      t.file,
      `los metadatos traen ${metas} ${metas === 1 ? "lista" : "listas"} de cambios de operación (OperationMeta) y el sobre tiene ${ops} ${ops === 1 ? "operación" : "operaciones"}: la red da una por operación`,
    );
  }
  const lists = changeLists(t);
  const of = (ref: EntryRef): string => ofEntry(describeRef(ref, roles));
  for (const p of shapeProblems(lists.map((l) => l.changes))) {
    const where = lists[p.list]!.where;
    switch (p.kind) {
      case "unpaired": {
        const ahead = p.previous === null ? "es el primero de la lista" : `delante va un ${p.previous.kind} ${of(p.previous.ref)}`;
        const unknown = p.change === "updated" ? "no se sabe de qué valor parte" : "no se sabe qué valor tenía la entrada que se borra";
        ctx.fail(t.file, `${where}, el cambio ${p.index} es un ${p.change} ${of(p.ref)} sin el state ni el restored de esa misma entrada justo delante (${ahead}): ${unknown}`);
        break;
      }
      case "loneState": {
        const behind = p.next === null ? "es el último de la lista" : `detrás va un ${p.next.kind} ${of(p.next.ref)}`;
        ctx.fail(t.file, `${where}, el cambio ${p.index} es un state ${of(p.ref)} sin el updated ni el removed de esa misma entrada justo detrás (${behind}): la red no da un state solo`);
        break;
      }
      case "repeated":
        ctx.fail(t.file, `${where}, ${describeRef(p.ref, roles)} aparece ${p.indexes.length} veces (en los cambios ${listed(p.indexes)}): la red da cada entrada una sola vez en cada lista`);
        break;
      case "notRestorable":
        ctx.fail(t.file, `${where}, el cambio ${p.index} es un restored ${of(p.ref)}: solo vuelven del archivo los datos persistentes y el código de un contrato y sus entradas TTL (CAP-66)`);
        break;
      case "startsElsewhere": {
        const by = `${lists[p.left.list]!.name} (cambio ${p.left.index})`;
        const head = `${where}, el cambio ${p.index} es un ${p.change} ${of(p.ref)}`;
        const now = entryAmount(p.value);
        const then = p.left.value === null ? null : entryAmount(p.left.value);
        if (p.left.value === null) ctx.fail(t.file, `${head} y ${by} borró esa entrada: cada lista parte del valor en que la dejó la anterior`);
        else if (now !== null && then !== null && now !== then) ctx.fail(t.file, `${head} con saldo ${now} y ${by} dejó esa entrada en ${then}: cada lista parte del valor en que la dejó la anterior`);
        else ctx.fail(t.file, `${head} que no es el valor en que dejó esa entrada ${by}: cada lista parte del valor en que la dejó la anterior`);
        break;
      }
      case "createdOverExisting":
        ctx.fail(t.file, `${where}, el cambio ${p.index} es un created ${of(p.ref)} y ${lists[p.left.list]!.name} (cambio ${p.left.index}) ya había dejado esa entrada existiendo: la red no crea una entrada que existe`);
        break;
    }
  }
}

/** La secuencia del sobre es la que los metadatos dejan en la cuenta origen antes de las operaciones. */
export function checkSequence(ctx: Ctx<BaseManifest>, t: LoadedTx): void {
  const source = baseAccount(t.d.tx.source);
  const seq = BigInt(t.d.tx.sequence);
  let left: bigint | null = null;
  for (const change of t.parts.txChangesBefore) {
    const entry =
      change.type === "ledgerEntryState"
        ? change.state
        : change.type === "ledgerEntryUpdated"
          ? change.updated
          : change.type === "ledgerEntryCreated"
            ? change.created
            : change.type === "ledgerEntryRestored"
              ? change.restored
              : null;
    if (entry === null || entry.data.type !== "account") continue;
    if (StrKey.encodeEd25519PublicKey(entry.data.account.accountId.ed25519.value) === source) left = BigInt(entry.data.account.seqNum.toString());
  }
  if (left === null) ctx.fail(t.file, `los metadatos no traen la cuenta origen (${source}) antes de las operaciones: la secuencia del sobre no queda atada a ellos`);
  else if (left !== seq) ctx.fail(t.file, `los metadatos dejan la secuencia de ${source} en ${left} y el sobre lleva ${seq}`);
}

/** Cada cuenta origen usa secuencias crecientes, en el orden del despliegue. */
export function checkSequenceOrder(ctx: Ctx<BaseManifest>): void {
  const last = new Map<string, { seq: bigint; file: string }>();
  for (const record of ctx.m.transactions) {
    const t = ctx.txs.get(record.name);
    if (t === undefined) continue;
    const source = baseAccount(t.d.tx.source);
    const seq = BigInt(t.d.tx.sequence);
    const previous = last.get(source);
    if (previous !== undefined && seq <= previous.seq) {
      ctx.fail(t.file, `la secuencia ${seq} de ${source} no es mayor que la de ${previous.file} (${previous.seq})`);
      continue;
    }
    last.set(source, { seq, file: record.file });
  }
}

/**
 * Lo cobrado tiene que ser posible: sin fee bump, 0 < feeCharged ≤ la comisión máxima del sobre, y
 * el alquiler (rentFeeCharged), si los metadatos lo separan, es parte de lo cobrado.
 */
export function checkFeeBounds(ctx: Ctx<BaseManifest>, t: LoadedTx): void {
  const fee = BigInt(t.d.result.feeCharged.toString());
  const max = BigInt(t.d.tx.fee);
  if (fee <= 0n || fee > max) {
    ctx.fail(t.file, `el resultado cobró ${fee} stroops (feeCharged) y tiene que ser mayor que 0 y no mayor que la comisión máxima del sobre (${max}): no hay fee bump`);
  }
  const rent = t.parts.rentFeeCharged;
  if (rent !== null && (rent < 0n || rent > fee)) {
    ctx.fail(t.file, `los metadatos dicen que el alquiler (rentFeeCharged) fue ${rent} y tiene que estar entre 0 y lo cobrado (feeCharged, ${fee})`);
  }
}

/** Un contrato desplegado, como lo cuenta el manifiesto. */
export interface DeployedContract {
  readonly id: string;
  readonly salt: string;
  readonly wasmSha256: string;
  readonly wasmSize: number;
  readonly constructorArgs: readonly ConstructorArg[];
}

export function checkUpload(ctx: Ctx<BaseManifest>, t: LoadedTx, uploader: string, c: DeployedContract): void {
  checkSource(ctx, t, uploader, "el desplegador");
  checkSigners(ctx, t, { account: uploader, role: "del desplegador" });
  const op = single(ctx, t);
  if (op === undefined) return;
  if (op.type !== "invokeHostFunction" || op.func.type !== "hostFunctionTypeUploadContractWasm") {
    ctx.fail(t.file, "no es una subida de Wasm (invokeHostFunction uploadContractWasm)");
    return;
  }
  const wasm = op.func.wasm;
  const hash = toHex(sha256(wasm));
  if (hash !== c.wasmSha256) ctx.fail(t.file, `el Wasm del sobre tiene SHA-256 ${hash} y el manifiesto dice ${c.wasmSha256}`);
  if (wasm.length !== c.wasmSize) ctx.fail(t.file, `el Wasm del sobre mide ${wasm.length} bytes y el manifiesto dice ${c.wasmSize}`);
  // La subida devuelve los bytes del hash del Wasm; sin ellos no queda atada a lo que se guardó.
  const returned = t.parts.returnValue;
  const ret = returned === null ? null : bytesOf(returned);
  if (ret === null) {
    ctx.fail(t.file, `la subida no devolvió ${returned === null ? "nada" : `unos bytes (devolvió ${returned.type})`} y tiene que devolver los bytes del hash del Wasm (${c.wasmSha256})`);
  } else if (toHex(ret) !== hash) {
    ctx.fail(t.file, `la subida devolvió el hash ${toHex(ret)} y el Wasm del sobre es ${hash}`);
  }
}

export function checkDeploy(ctx: Ctx<BaseManifest>, t: LoadedTx, expectedDeployer: string, c: DeployedContract): void {
  checkSource(ctx, t, expectedDeployer, "el desplegador");
  checkSigners(ctx, t, { account: expectedDeployer, role: "del desplegador" });
  const op = single(ctx, t);
  if (op === undefined) return;
  if (op.type !== "invokeHostFunction" || op.func.type !== "hostFunctionTypeCreateContractV2") {
    ctx.fail(t.file, "no es un despliegue con constructor (invokeHostFunction createContractV2)");
    return;
  }
  const args = op.func.createContractV2;
  const pre = args.contractIdPreimage;
  if (pre.type !== "contractIdPreimageFromAddress") {
    ctx.fail(t.file, "el ID del contrato no se deriva de una dirección y un salt");
    return;
  }
  const deployer = Address.fromScAddress(pre.fromAddress.address).toString();
  const salt = toHex(pre.fromAddress.salt.value);
  if (deployer !== expectedDeployer) ctx.fail(t.file, `el sobre despliega desde ${deployer} y el desplegador del manifiesto es ${expectedDeployer}`);
  if (salt !== c.salt) ctx.fail(t.file, `el salt del sobre es ${salt} y el manifiesto dice ${c.salt}`);
  const id = deriveContractId(deployer, pre.fromAddress.salt.value, ctx.m.networkPassphrase);
  if (id !== c.id) ctx.fail(t.file, `el sobre crea el contrato ${id} y el manifiesto dice ${c.id}`);
  const exe = args.executable;
  if (exe.type !== "contractExecutableWasm") {
    ctx.fail(t.file, "el ejecutable del contrato no es un Wasm");
  } else if (toHex(exe.wasmHash.value) !== c.wasmSha256) {
    ctx.fail(t.file, `el sobre despliega el Wasm ${toHex(exe.wasmHash.value)} y el manifiesto dice ${c.wasmSha256}`);
  }
  const ctor = args.constructorArgs;
  if (ctor.length !== c.constructorArgs.length) {
    ctx.fail(t.file, `el constructor recibe ${ctor.length} argumentos y el manifiesto dice ${c.constructorArgs.length}`);
  } else {
    ctor.forEach((val, i) => {
      const expected = c.constructorArgs[i]!;
      const got = addressOf(val);
      if (got !== expected.value) ctx.fail(t.file, `el argumento ${expected.name} del constructor es ${got ?? val.type} y el manifiesto dice ${expected.value}`);
    });
  }
  // El despliegue devuelve la dirección del contrato que creó.
  const returned = t.parts.returnValue;
  const ret = returned === null ? null : addressOf(returned);
  if (ret === null) {
    ctx.fail(t.file, `el despliegue no devolvió ${returned === null ? "nada" : `una dirección (devolvió ${returned.type})`} y tiene que devolver la dirección del contrato (${c.id})`);
  } else if (ret !== c.id) {
    ctx.fail(t.file, `el despliegue devolvió ${ret} y el manifiesto dice ${c.id}`);
  }
}

function checkPoolCall(ctx: Ctx, t: LoadedTx, fn: string, expectedArgs: ReadonlyArray<[string, (v: xdr.ScVal) => boolean, string]>): void {
  checkSource(ctx, t, ctx.m.operator, "el operador");
  checkSigners(ctx, t);
  const op = single(ctx, t);
  if (op === undefined) return;
  const inv = op.type === "invokeHostFunction" ? invocationOf(op.func) : null;
  if (inv === null || inv.contract !== ctx.m.contracts.pool.id || inv.fn !== fn) {
    ctx.fail(t.file, `no es una llamada a ${fn} del Pool ${ctx.m.contracts.pool.id}`);
    return;
  }
  if (inv.args.length !== expectedArgs.length) {
    ctx.fail(t.file, `${fn} recibe ${inv.args.length} argumentos y la sección 4 pide ${expectedArgs.length}`);
    return;
  }
  inv.args.forEach((val, i) => {
    const [name, ok, wanted] = expectedArgs[i]!;
    if (!ok(val)) ctx.fail(t.file, `el argumento ${name} de ${fn} no es ${wanted}`);
  });
}

const isBytes = (hex: string) => (v: xdr.ScVal) => {
  const b = bytesOf(v);
  return b !== null && toHex(b) === hex;
};
const isString = (s: string) => (v: xdr.ScVal) => stringOf(v) === s;
const isSymbol = (s: string) => (v: xdr.ScVal) => symbolOf(v) === s;
const isAddress = (a: string) => (v: xdr.ScVal) => addressOf(v) === a;
const isI32 = (n: number) => (v: xdr.ScVal) => v.type === "scvI32" && v.i32 === n;

function checkSeed(ctx: Ctx): void {
  const m = ctx.m;
  const territory = ctx.txs.get(TX_NAMES.territory);
  if (territory !== undefined) {
    ctx.guard(territory.file, () =>
      checkPoolCall(ctx, territory, "register_territory", [
        ["id", isBytes(m.seed.territory.id), m.seed.territory.id],
        ["name", isString(m.seed.territory.name), `"${m.seed.territory.name}"`],
      ]),
    );
  }
  for (const merchant of m.seed.merchants) {
    const tl = ctx.txs.get(TX_NAMES.trustline(merchant.label));
    if (tl !== undefined) {
      ctx.guard(tl.file, () => {
        checkSource(ctx, tl, merchant.address, `el comercio ${merchant.label}`);
        checkSigners(ctx, tl, { account: merchant.address, role: `del comercio ${merchant.label}` });
        const op = single(ctx, tl);
        if (op !== undefined) {
          const line = op.type === "changeTrust" ? op.line : null;
          if (line === null || !(line instanceof Asset) || line.getCode() !== m.asset.code || line.getIssuer() !== m.asset.issuer) {
            ctx.fail(tl.file, `no es una línea de confianza a ${m.asset.code}:${m.asset.issuer}`);
          }
        }
      });
    }
    const reg = ctx.txs.get(TX_NAMES.merchant(merchant.label));
    if (reg !== undefined) {
      ctx.guard(reg.file, () =>
        checkPoolCall(ctx, reg, "register_merchant", [
          ["merchant", isAddress(merchant.address), merchant.address],
          ["territory_id", isBytes(m.seed.territory.id), m.seed.territory.id],
          ["name", isString(merchant.name), `"${merchant.name}"`],
          ["category", isSymbol(merchant.category), merchant.category],
          ["lat_e3", isI32(merchant.latE3), String(merchant.latE3)],
          ["lng_e3", isI32(merchant.lngE3), String(merchant.lngE3)],
          ["consent", isBytes(merchant.consent), merchant.consent],
        ]),
      );
    }
  }
}

// ── Saldos ───────────────────────────────────────────────────────────────────

/** Cómo se nombra un saldo en un mensaje, con el papel de su titular si lo tiene. */
function describeHolding(h: HoldingChange, roles: ReadonlyMap<string, string>): string {
  const role = roles.get(h.holder);
  const who = role === undefined ? h.holder : `${h.holder} (${role})`;
  if (h.kind === "xlm") return `el saldo de XLM de ${who}`;
  if (h.kind === "trustline") return `la línea de confianza ${h.asset} de ${who}`;
  return `el saldo de ${who} en el contrato ${h.asset}`;
}

/**
 * Cada saldo que se lee tiene que ser posible: de 0 a 9 223 372 036 854 775 807 (int64; un activo
 * clásico, también en su contrato de activo). Una entrada Balance sin amount es un problema.
 */
export function checkHoldingValues(ctx: Ctx<BaseManifest>, t: LoadedTx, holdings: readonly HoldingChange[], roles: ReadonlyMap<string, string>): void {
  for (const h of holdings) {
    if (h.unreadable) ctx.fail(t.file, `una entrada Balance del contrato ${h.asset} (titular ${h.holder}) no tiene un campo amount i128: su saldo no se puede leer`);
    const impossible = h.values.find((v) => v < 0n || v > MAX_CLASSIC_BALANCE);
    if (impossible !== undefined) {
      ctx.fail(t.file, `${describeHolding(h, roles)} vale ${impossible} en los metadatos, fuera de lo posible (0 a 9 223 372 036 854 775 807)`);
    }
  }
}

/** Suma por saldo de varias listas leídas por separado (antes y después de las operaciones). */
function outsideDeltas(lists: ReadonlyArray<readonly HoldingChange[]>): Array<{ holding: HoldingChange; delta: bigint }> {
  const out = new Map<string, { holding: HoldingChange; delta: bigint }>();
  for (const list of lists) {
    for (const h of list) {
      const id = `${h.kind}|${h.holder}|${h.asset}`;
      const current = out.get(id);
      if (current === undefined) out.set(id, { holding: h, delta: delta(h) });
      else current.delta += delta(h);
    }
  }
  return [...out.values()];
}

/**
 * La cuenta origen solo cambia en su XLM y su secuencia: ni se crea ni se borra, y el resto de la
 * cuenta (subentradas, umbrales, firmantes, flags, dominio, patrocinios…) sigue igual.
 */
function checkSourceAccount(ctx: Ctx<BaseManifest>, t: LoadedTx, e: EntryChange, where: string): void {
  const source = e.ref.account ?? "?";
  if (e.kinds.some((k) => k === "created" || k === "removed" || k === "restored")) {
    ctx.fail(t.file, `${where} la cuenta origen (${source}) aparece como ${e.kinds.join(", ")}; solo puede cambiar en su XLM y su secuencia`);
    return;
  }
  const shapes = new Set(e.entries.map((entry) => accountShape(entry)));
  if (shapes.size > 1) ctx.fail(t.file, `${where} la cuenta origen (${source}) cambia en algo más que su XLM y su secuencia`);
}

/**
 * Fuera de las operaciones (antes y después) solo cambia la cuenta origen, en su XLM (la comisión:
 * hacia abajo al cobrarla, hacia arriba si se devuelve una parte; en cada una de las dos listas y
 * en total, como mucho la máxima del sobre) y su secuencia. Cualquier otra entrada falla. Cada lista
 * trae cada entrada una vez y parte de donde la dejó la anterior (`checkMetaShape`): lo que cambia
 * en una lista va de su `state` a su `updated`.
 */
export function checkOutsideOperations(ctx: Ctx<BaseManifest>, t: LoadedTx, roles: ReadonlyMap<string, string>): void {
  const before = holdingChanges(t.parts.txChangesBefore);
  const after = holdingChanges(t.parts.txChangesAfter);
  checkHoldingValues(ctx, t, [...before, ...after], roles);
  const source = baseAccount(t.d.tx.source);
  const maxFee = BigInt(t.d.tx.fee);
  const beyond = (d: bigint): boolean => d < -maxFee || d > maxFee;
  const outside: ReadonlyArray<readonly [string, readonly HoldingChange[]]> = [
    ["antes de las operaciones", before],
    ["después de las operaciones", after],
  ];
  for (const [where, list] of outside) {
    for (const h of list) {
      if (h.kind !== "xlm" || h.holder !== source || !beyond(delta(h))) continue;
      ctx.fail(t.file, `${where}, el XLM de la cuenta origen (${source}) cambia en ${plainSigned(delta(h))} y la comisión máxima del sobre es ${maxFee}`);
    }
  }
  const deltas = outsideDeltas([before, after]);
  for (const { holding, delta: d } of deltas) {
    if (d === 0n || holding.kind !== "xlm" || holding.holder !== source) continue;
    if (beyond(d)) ctx.fail(t.file, `fuera de la operación el XLM de la cuenta origen (${source}) cambia en ${plainSigned(d)} y la comisión máxima del sobre es ${maxFee}`);
  }
  const reported = new Set<string>();
  for (const list of [t.parts.txChangesBefore, t.parts.txChangesAfter]) {
    for (const e of entryChanges(list)) {
      if (e.ref.type === "account" && e.ref.account === source) {
        checkSourceAccount(ctx, t, e, "fuera de la operación");
        continue;
      }
      // Una entrada que aparece sin cambiar no cuenta: un `updated` igual al `state` que lleva delante.
      if (!changed(e) || reported.has(e.ref.id)) continue;
      reported.add(e.ref.id);
      const ref = holdingRefOf(e.ref);
      const moved = ref === null ? undefined : deltas.find((x) => holdingId(x.holding) === holdingId(ref) && x.delta !== 0n);
      if (moved !== undefined) {
        ctx.fail(t.file, `fuera de la operación cambia ${describeHolding(moved.holding, roles)} en ${plainSigned(moved.delta)}; ahí solo puede cambiar el XLM de la cuenta origen, por la comisión, y su secuencia`);
      } else {
        ctx.fail(t.file, `fuera de la operación cambia ${describeEntry(e, roles)}; ahí solo puede cambiar la cuenta origen, en su XLM (por la comisión) y su secuencia`);
      }
    }
  }
}

/** Entradas que guardan saldo sin ser una cuenta, una línea de confianza ni un `Balance`. */
const OTHER_HOLDING_TYPES = new Set(["claimableBalance", "liquidityPool", "offer"]);

/**
 * Fuera de los pagos y del faucet ningún saldo cambia en la operación: ni el XLM de una cuenta, ni
 * una línea de confianza, ni un `Balance` de un contrato, ni un claimable balance, un pool de
 * liquidez o una oferta. La excepción es la línea de confianza del comercio en su transacción, que
 * nace a 0. Fuera de la operación, lo de siempre (`checkOutsideOperations`).
 */
function checkOtherBalances(ctx: Ctx<BaseManifest>, t: LoadedTx, roles: ReadonlyMap<string, string>, trustline?: { readonly account: string; readonly label: string }): void {
  const assetLine = `${ctx.m.asset.code}:${ctx.m.asset.issuer}`;
  const holdings = holdingChanges(t.parts.operationChanges);
  checkHoldingValues(ctx, t, holdings, roles);
  const isNewLine = (h: HoldingChange) => trustline !== undefined && h.kind === "trustline" && h.holder === trustline.account && h.asset === assetLine;
  for (const h of holdings) {
    if (isNewLine(h)) {
      if (h.before !== null) ctx.fail(t.file, `la línea de confianza ${assetLine} del comercio ${trustline!.label} ya existía (${h.before}) y tiene que nacer en esta transacción, a 0`);
      else if (h.after !== 0n) ctx.fail(t.file, `la línea de confianza ${assetLine} del comercio ${trustline!.label} nace con ${h.after ?? "nada"} y tiene que nacer a 0`);
      continue;
    }
    const d = delta(h);
    if (d === 0n) continue;
    ctx.fail(t.file, `la operación cambia ${describeHolding(h, roles)} en ${plainSigned(d)}; fuera de los pagos y del faucet ningún saldo cambia (solo nace, a 0, la línea de confianza de cada comercio)`);
  }
  if (trustline !== undefined && !holdings.some(isNewLine)) ctx.fail(t.file, `la línea de confianza ${assetLine} del comercio ${trustline.label} no nace en esta transacción`);
  for (const e of entryChanges(...t.parts.operationChangeLists)) {
    if (OTHER_HOLDING_TYPES.has(e.ref.type) && changed(e)) ctx.fail(t.file, `la operación cambia ${describeEntry(e, roles)}; fuera de los pagos y del faucet ningún saldo cambia`);
  }
  checkOutsideOperations(ctx, t, roles);
}

/** Cómo se nombra un saldo del activo al encadenarlo: "el saldo de USDC:G… de G… (el pagador)". */
function describeAssetHolding(h: HoldingChange, roles: ReadonlyMap<string, string>): string {
  return h.kind === "contract" ? `el saldo de ${who(roles, h.holder)} en el contrato del activo` : `el saldo de ${h.asset} de ${who(roles, h.holder)}`;
}

const shown = (value: bigint | null): string => (value === null ? "nada (la entrada no existía)" : value.toString());

/**
 * Los saldos del activo encadenan: en cada transacción, el antes de un saldo (línea de confianza
 * del activo o `Balance` en su contrato) es el después de la última transacción anterior de la
 * evidencia que lo tocó. Si ninguna lo tocó y su titular es nuevo (está en `fresh`), la entrada no
 * existía todavía. Con `onlyFresh`, los saldos de los demás no se miran: los pudo mover otro.
 */
export function checkChaining(ctx: Ctx<BaseManifest>, roles: ReadonlyMap<string, string>, fresh: ReadonlySet<string>, onlyFresh = false): void {
  const m = ctx.m;
  const line = `${m.asset.code}:${m.asset.issuer}`;
  const last = new Map<string, { after: bigint | null; file: string }>();
  for (const record of m.transactions) {
    const t = ctx.txs.get(record.name);
    if (t === undefined) continue;
    for (const h of holdingChanges(t.parts.operationChanges)) {
      const ofAsset = (h.kind === "trustline" && h.asset === line) || (h.kind === "contract" && h.asset === m.asset.contract);
      if (!ofAsset || (onlyFresh && !fresh.has(h.holder))) continue;
      const id = holdingId(h);
      const previous = last.get(id);
      if (previous !== undefined) {
        if (h.before !== previous.after) {
          ctx.fail(t.file, `${describeAssetHolding(h, roles)} empieza en ${shown(h.before)} y la última transacción anterior que lo tocó (${previous.file}) lo dejó en ${shown(previous.after)}`);
        }
      } else if (fresh.has(h.holder) && h.before !== null) {
        ctx.fail(t.file, `${describeAssetHolding(h, roles)} empieza en ${h.before} y ninguna transacción anterior de la evidencia lo tocó: su titular es nuevo y la entrada no tendría que existir todavía`);
      }
      last.set(id, { after: h.after, file: record.file });
    }
  }
}

// ── Eventos de cualquier transacción ─────────────────────────────────────────

export const contractIdOf = (e: xdr.ContractEvent): string | null => (e.contractId === null ? null : StrKey.encodeContract(Buffer.from(e.contractId.value)));

/** Los cinco contratos de RAÍZ por su ID. */
export function raizContracts(m: Manifest): Map<string, ContractName> {
  return new Map(CONTRACT_NAMES.map((name) => [m.contracts[name].id, name] as const));
}

/** Un contrato en un mensaje: su nombre si es de RAÍZ; si no, su ID. */
function contractLabel(ours: ReadonlyMap<string, string>, id: string | null): string {
  if (id === null) return "sin contrato";
  return ours.get(id) ?? id;
}

/** El primer tema de un evento en un mensaje: el símbolo, o el tipo del valor. */
function topicLabel(e: xdr.ContractEvent): string {
  const first = e.body.v0.topics[0];
  return first === undefined ? "sin temas" : (symbolOf(first) ?? first.type);
}

/**
 * D-21: ningún evento de un contrato de RAÍZ lleva al pagador, esté donde esté: en las
 * operaciones, en los eventos de la transacción o en los diagnósticos, y en ninguna transacción de
 * la evidencia. Solo quedan fuera los diagnósticos de tipo diagnostic (la traza de llamadas del
 * nodo: fn_call, fn_return…): los auténticos llevan los argumentos de pay_merchant, y el pagador va
 * en ellos. Los eventos del contrato del activo (las transferencias del SAC) sí lo llevan, y no son
 * de RAÍZ.
 */
export function checkD21(ctx: Ctx<BaseManifest>, t: LoadedTx, payer: string): void {
  // [dónde, eventos, si se saltan los de tipo diagnostic]: solo en la lista de diagnósticos.
  const places: Array<[string, readonly xdr.ContractEvent[], boolean]> = [
    [t.d.tx.operations.length === 1 ? "en la operación" : "en las operaciones", t.parts.events, false],
    ["en los eventos de la transacción", t.parts.txEvents.map((e) => e.event), false],
    ["en los diagnósticos", t.parts.diagnosticEvents.map((d) => d.event), true],
  ];
  for (const [where, events, skipTrace] of places) {
    for (const e of events) {
      if (skipTrace && e.type.name === "diagnostic") continue;
      const id = contractIdOf(e);
      const name = id === null ? undefined : ctx.ours.get(id);
      if (name === undefined) continue;
      const body = e.body.v0;
      const how = [...body.topics, body.data].map((v) => accountMention(v, payer)).find((x) => x !== null);
      if (how !== undefined && how !== null) ctx.fail(t.file, `la dirección del pagador aparece en un evento del contrato ${name} (${how}), ${where}`);
    }
  }
}

/**
 * Fuera de las operaciones, en los eventos de la transacción, solo hay eventos de comisión del
 * contrato del XLM (CAP-67): de tipo contract, con temas [fee, la cuenta origen] y datos i128. Sus
 * importes no se comparan con feeCharged.
 */
export function checkTxEvents(ctx: Ctx<BaseManifest>, t: LoadedTx): void {
  const native = Asset.native().contractId(ctx.m.networkPassphrase);
  const source = baseAccount(t.d.tx.source);
  t.parts.txEvents.forEach((te, i) => {
    const e = te.event;
    const id = contractIdOf(e);
    const topics = e.body.v0.topics;
    const isFee =
      e.type.name === "contract" &&
      id === native &&
      topics.length === 2 &&
      symbolOf(topics[0]!) === "fee" &&
      addressOf(topics[1]!) === source &&
      i128Of(e.body.v0.data) !== null;
    if (!isFee) {
      ctx.fail(
        t.file,
        `el evento ${i} de la transacción (de tipo ${e.type.name}, del contrato ${contractLabel(ctx.ours, id)}, ${topicLabel(e)}) no es de comisión del contrato del XLM (${native}): fuera de las operaciones solo puede haber eventos de tipo contract con temas [fee, ${source}] y datos i128`,
      );
    }
  });
}

/**
 * Un diagnóstico que no es de tipo diagnostic es la copia de un evento. Si es de una llamada que
 * terminó bien, tiene que ser, byte a byte, un evento de la operación o de la transacción. Los de
 * tipo diagnostic (la traza del nodo) y los de llamadas internas que fallaron no se comparan con
 * nada; D-21 los mira igual si son de un contrato de RAÍZ y no son de tipo diagnostic.
 */
export function checkDiagnostics(ctx: Ctx<BaseManifest>, t: LoadedTx): void {
  const known = new Set([...t.parts.events, ...t.parts.txEvents.map((e) => e.event)].map((e) => toHex(e.toXdr())));
  t.parts.diagnosticEvents.forEach((d, i) => {
    const e = d.event;
    if (e.type.name === "diagnostic" || !d.inSuccessfulContractCall) return;
    if (!known.has(toHex(e.toXdr()))) {
      ctx.fail(
        t.file,
        `el diagnóstico ${i} es un evento de tipo ${e.type.name} del contrato ${contractLabel(ctx.ours, contractIdOf(e))} (${topicLabel(e)}) que no está entre los de la operación ni los de la transacción`,
      );
    }
  });
}

// ── Faucet ───────────────────────────────────────────────────────────────────

export function checkFaucet(ctx: Ctx<BaseManifest>, payer: string, roles: ReadonlyMap<string, string>): FaucetReport | undefined {
  const t = ctx.txs.get(TX_NAMES.faucet);
  if (t === undefined) return undefined;
  const tx = t.d.tx;
  const before = ctx.problems.length;
  // El pagador solo pone sus líneas de confianza: ni paga la comisión ni gasta su secuencia, y
  // ninguna operación suya mueve nada. Una dirección M… del pagador es el pagador.
  if (baseAccount(tx.source) === payer) ctx.fail(t.file, `el origen de la transacción es el pagador (${tx.source}): pagaría la comisión y gastaría su secuencia`);
  tx.operations.forEach((op, i) => {
    const source = op.source ?? tx.source;
    if (baseAccount(source) === payer && op.type !== "changeTrust") ctx.fail(t.file, `la operación ${i} tiene como origen al pagador (${source}) y es ${op.type}, no changeTrust`);
  });
  // Firmas: la de su origen, que es la cuenta del faucet, y la del pagador. Ninguna más.
  const source = baseAccount(tx.source);
  checkSigners(ctx, t);
  if (!signedBy(tx, source)) ctx.fail(t.file, `el sobre no lleva una firma válida de su origen (${source})`);
  if (!signedBy(tx, payer)) ctx.fail(t.file, "el sobre no lleva una firma válida del pagador");
  if (tx.signatures.length !== 2) ctx.fail(t.file, `el sobre lleva ${tx.signatures.length} firma(s) y tiene que llevar dos, la del faucet y la del pagador`);
  // Saldos: en ninguna operación baja uno del pagador, y termina con saldo del activo en su línea de
  // confianza. Cada operación trae su lista, con cada entrada una vez y partiendo de donde la dejó
  // la anterior (`checkMetaShape`): lo que baja en una lista, baja en esa operación. Si ninguna lista
  // baja nada, tampoco puede bajar el total; se mira igual por si las listas no encadenan.
  const holdings = holdingChanges(t.parts.operationChanges);
  checkHoldingValues(ctx, t, holdings, roles);
  const lists = t.parts.operationChangeLists;
  let dropped = false;
  lists.forEach((list, k) => {
    for (const h of holdingChanges(list)) {
      if (h.holder !== payer || delta(h) >= 0n) continue;
      dropped = true;
      ctx.fail(t.file, `la transacción del faucet baja ${describeHolding(h, roles)} en ${plainSigned(delta(h))}${lists.length === 1 ? "" : `, en la operación ${k}`}`);
    }
  });
  if (!dropped) {
    for (const h of holdings) {
      if (h.holder === payer && delta(h) < 0n) ctx.fail(t.file, `la transacción del faucet baja ${describeHolding(h, roles)} en ${plainSigned(delta(h))}`);
    }
  }
  checkOutsideOperations(ctx, t, roles);
  // El contrato de un activo clásico guarda el saldo de una cuenta G… en su línea de confianza y
  // solo usa entradas Balance para los contratos: una entrada Balance del pagador (su G… o una M…
  // suya) en el contrato del activo no sale de una transacción real, aunque solo se lea.
  for (const e of entryChanges(t.parts.changes)) {
    const r = e.ref;
    if (r.type !== "contractData" || r.contract !== ctx.m.asset.contract || r.key === null) continue;
    const holder = balanceKeyHolder(r.key);
    if (holder === null || baseAccount(holder) !== payer) continue;
    ctx.fail(
      t.file,
      `la transacción del faucet toca una entrada ${r.durability ?? "?"} del contrato del activo con clave Balance del pagador (${holder}; ${e.kinds.join(", ")}): el contrato de un activo clásico guarda el saldo de una cuenta en su línea de confianza`,
    );
  }
  const mine = balanceChanges(t.parts.operationChanges, ctx.m.asset).find((c) => c.holder === payer && c.kind === "trustline");
  if (mine === undefined || mine.after === null || mine.after <= 0n) {
    ctx.fail(t.file, `el pagador no termina con saldo de ${ctx.m.asset.code} en su línea de confianza`);
    return undefined;
  }
  if (ctx.problems.length > before) return undefined;
  const { code, issuer } = ctx.m.asset;
  const others = holdings.filter((h) => h.holder === payer && h.kind === "trustline" && h.asset !== `${code}:${issuer}`).map((h) => h.asset.split(":")[0]!);
  return { file: t.record.file, hash: t.ev.hash, source, payerAfter: mine.after, others };
}

// ── Pagos ────────────────────────────────────────────────────────────────────

const PAYMENT_V2_KEYS = ["asset", "contribute", "contribution", "price"] as const;

export type PaymentV2Read = { readonly ok: true; readonly value: PaymentEvent } | { readonly ok: false; readonly problems: readonly string[] };

/**
 * Lee un evento `payment_v2` del Pool con la forma de la sección 4 (y de contracts/vectors): de
 * contrato; temas [payment_v2, territory (BytesN<32>), merchant (dirección)]; datos, el mapa
 * {asset, contribute, contribution, price} con las claves en ese orden (el de Soroban).
 */
export function readPaymentV2(event: xdr.ContractEvent): PaymentV2Read {
  const problems: string[] = [];
  if (event.type.name !== "contract") problems.push(`el evento payment_v2 es de tipo ${event.type.name} y tiene que ser de contrato`);
  const body = event.body.v0;
  const topics = body.topics;
  if (topics.length !== 3) problems.push(`el evento payment_v2 tiene ${topics.length} temas y la sección 4 pide 3 (payment_v2, territory, merchant)`);
  if (topics[0] === undefined || symbolOf(topics[0]) !== "payment_v2") problems.push("el primer tema del evento no es el símbolo payment_v2");
  const territory = topics[1] === undefined ? null : bytesOf(topics[1]);
  if (territory === null || territory.length !== 32) problems.push("el tema territory del evento no es un BytesN<32>");
  const merchant = topics[2] === undefined ? null : addressOf(topics[2]);
  if (merchant === null) problems.push("el tema merchant del evento no es una dirección");
  const fields = symbolMap(body.data);
  const keys = fields === null ? null : fields.map(([k]) => k);
  if (fields === null || keys === null || keys.join(",") !== PAYMENT_V2_KEYS.join(",")) {
    problems.push(`los datos del evento tienen que ser el mapa {${PAYMENT_V2_KEYS.join(", ")}}, con las claves en ese orden, y son ${keys === null ? body.data.type : `{${keys.join(", ")}}`}`);
    return { ok: false, problems };
  }
  const get = (k: string): xdr.ScVal => fields.find(([key]) => key === k)![1];
  const asset = addressOf(get("asset"));
  const contribute = boolOf(get("contribute"));
  const contribution = i128Of(get("contribution"));
  const price = i128Of(get("price"));
  if (asset === null) problems.push("el campo asset del evento no es una dirección");
  if (contribute === null) problems.push("el campo contribute del evento no es un bool");
  if (contribution === null) problems.push("el campo contribution del evento no es un i128");
  if (price === null) problems.push("el campo price del evento no es un i128");
  if (problems.length > 0 || territory === null || merchant === null || asset === null || contribute === null || contribution === null || price === null) {
    return { ok: false, problems };
  }
  return { ok: true, value: { territory: toHex(territory), merchant, asset, price, contribution, contribute } };
}

/** Una transferencia del contrato del activo, como las del SAC: temas [transfer, from, to, "<código>:<emisor>"] y datos i128. */
function readTransfer(e: xdr.ContractEvent, assetName: string): { from: string; to: string; amount: bigint } | null {
  const topics = e.body.v0.topics;
  if (topics.length !== 4 || symbolOf(topics[0]!) !== "transfer" || stringOf(topics[3]!) !== assetName) return null;
  const from = addressOf(topics[1]!);
  const to = addressOf(topics[2]!);
  const amount = i128Of(e.body.v0.data);
  if (from === null || to === null || amount === null) return null;
  return { from, to, amount };
}

/** La operación solo cambia las entradas que `allowed` admite. `rule` es lo que dice el mensaje. */
export function checkAllowedChanges(ctx: Ctx<BaseManifest>, t: LoadedTx, roles: ReadonlyMap<string, string>, allowed: (r: EntryRef) => boolean, rule: string): void {
  const holdings = holdingChanges(t.parts.operationChanges);
  checkHoldingValues(ctx, t, holdings, roles);
  for (const e of entryChanges(...t.parts.operationChangeLists)) {
    if (!changed(e) || allowed(e.ref)) continue;
    const ref = holdingRefOf(e.ref);
    const h = ref === null ? undefined : holdings.find((x) => holdingId(x) === holdingId(ref));
    const what = h !== undefined && delta(h) !== 0n ? `${describeHolding(h, roles)} en ${plainSigned(delta(h))}` : describeEntry(e, roles);
    ctx.fail(t.file, `la operación cambia ${what}; ${rule}`);
  }
}

/** Lo que dice el mensaje cuando algo cambia fuera de la lista cerrada de un pago. */
function paymentAllowed(m: Manifest): string {
  return `en un pago solo pueden cambiar las líneas de confianza de ${m.asset.code} del pagador y del comercio, el Balance persistente del Pool en el contrato del activo, los datos y la instancia de los contratos de RAÍZ y entradas TTL`;
}

/**
 * Si una entrada que aparece en los cambios cambia de verdad: nace, se borra o se restaura, o un
 * `updated` la deja distinta del valor del que parte (el `state` o el `restored` que lleva justo
 * delante). Un `updated` sin ese valor delante cuenta como cambio, y dos lecturas distintas de la
 * misma entrada también (las dos cosas, y un `state` solo, fallan además en `checkMetaShape`). Un
 * `updated` igual a su `state` no es un cambio: el host de Soroban devuelve un cambio por cada
 * entrada de lectura y escritura de la huella, también si no cambió (`ledger_changes` en
 * `soroban-env-host`, `e2e_invoke.rs`).
 */
function changed(e: EntryChange): boolean {
  if (e.kinds.some((k) => k === "created" || k === "removed" || k === "restored")) return true;
  const value = (entry: xdr.LedgerEntry): string => toHex(entry.data.toXdr());
  if (e.updates.some((u) => u.previous === null || value(u.previous) !== value(u.value))) return true;
  return new Set(e.entries.map(value)).size > 1;
}

function checkPayment(ctx: Ctx, index: number): PaymentReport | undefined {
  const m = ctx.m;
  const p = m.payments[index]!;
  const label = merchantLabel(m, p.merchant);
  const t = ctx.txs.get(TX_NAMES.payment(label ?? "?", p.contribute));
  if (t === undefined || label === undefined) return undefined;
  const merchant = m.seed.merchants.find((x) => x.label === label)!;
  const payer = m.payer.address;
  const pool = m.contracts.pool.id;
  const price = BigInt(p.price);
  const c = expectedContribution(price, p.contribute);
  const before = ctx.problems.length;

  checkSource(ctx, t, payer, "el pagador");
  checkSigners(ctx, t, { account: payer, role: "del pagador" });
  const op = single(ctx, t);
  const inv = op?.type === "invokeHostFunction" ? invocationOf(op.func) : null;
  if (inv === null || inv.contract !== pool || inv.fn !== "pay_merchant") {
    ctx.fail(t.file, `no es una llamada a pay_merchant del Pool ${pool}`);
  } else if (inv.args.length !== 4) {
    ctx.fail(t.file, `pay_merchant recibe ${inv.args.length} argumentos y la sección 4 pide (payer, merchant, price, contribute)`);
  } else {
    const [a0, a1, a2, a3] = inv.args as [xdr.ScVal, xdr.ScVal, xdr.ScVal, xdr.ScVal];
    if (addressOf(a0) !== payer) ctx.fail(t.file, `payer es ${addressOf(a0) ?? a0.type} y el manifiesto dice ${payer}`);
    if (addressOf(a1) !== p.merchant) ctx.fail(t.file, `merchant es ${addressOf(a1) ?? a1.type} y el manifiesto dice ${p.merchant}`);
    if (i128Of(a2) !== price) ctx.fail(t.file, `price es ${i128Of(a2) ?? a2.type} y el manifiesto dice ${p.price}`);
    if (boolOf(a3) !== p.contribute) ctx.fail(t.file, `contribute es ${boolOf(a3) ?? a3.type} y el manifiesto dice ${p.contribute}`);
  }

  const ret = t.parts.returnValue === null ? null : i128Of(t.parts.returnValue);
  if (ret !== c) ctx.fail(t.file, `pay_merchant devolvió ${ret ?? "nada"} y el aporte de la sección 7.1 es ${c}`);

  // Eventos de la operación, lista cerrada: solo eventos de tipo contract, el payment_v2 del Pool y
  // las transferencias del contrato del activo entre el pagador, el comercio y el Pool. Lo que las
  // transferencias dan a cada uno se compara después con lo que cambia su saldo. D-21 (el pagador en
  // los eventos de RAÍZ) y los eventos de fuera de la operación se miran en todas las transacciones.
  const ours = raizContracts(m);
  const assetName = `${m.asset.code}:${m.asset.issuer}`;
  const flows = new Map<string, bigint>([
    [payer, 0n],
    [p.merchant, 0n],
    [pool, 0n],
  ]);
  t.parts.events.forEach((e, i) => {
    if (e.type.name !== "contract") {
      ctx.fail(t.file, `el evento ${i} de la operación es de tipo ${e.type.name} y en una operación solo hay eventos de contrato`);
      return;
    }
    const id = contractIdOf(e);
    if (id === null) {
      ctx.fail(t.file, `el evento ${i} de la operación no dice de qué contrato es`);
      return;
    }
    const topic = topicLabel(e);
    const name = ours.get(id);
    if (name !== undefined) {
      if (name !== "pool" || topic !== "payment_v2") {
        ctx.fail(t.file, `el evento ${i} de la operación (${topic}) es del contrato ${name}; en un pago la operación solo emite el payment_v2 del Pool y las transferencias del contrato del activo`);
      }
      return;
    }
    if (id !== m.asset.contract) {
      ctx.fail(t.file, `el evento ${i} de la operación es del contrato ${id}, que no es de RAÍZ ni el contrato del activo`);
      return;
    }
    const transfer = readTransfer(e, assetName);
    if (transfer === null) {
      ctx.fail(t.file, `el evento ${i} de la operación (${topic}) es del contrato del activo y no es una transferencia (temas [transfer, from, to, "${assetName}"] y datos i128)`);
      return;
    }
    const { from, to, amount } = transfer;
    if (amount < 0n) ctx.fail(t.file, `una transferencia del contrato del activo (evento ${i} de la operación) es de ${amount}: una transferencia no es negativa`);
    if (!flows.has(from) || !flows.has(to)) {
      ctx.fail(t.file, `una transferencia del contrato del activo (evento ${i} de la operación) va de ${from} a ${to}; en un pago solo hay transferencias entre el pagador, el comercio y el Pool`);
    }
    if (flows.has(from)) flows.set(from, flows.get(from)! - amount);
    if (flows.has(to)) flows.set(to, flows.get(to)! + amount);
  });

  // Evento payment_v2 (sección 4): temas [payment_v2, territory, merchant]; datos {asset, contribute, contribution, price}.
  const payments = t.parts.events.filter((e) => {
    const first = e.body.v0.topics[0];
    return contractIdOf(e) === pool && first !== undefined && symbolOf(first) === "payment_v2";
  });
  let event: PaymentEvent | undefined;
  if (payments.length !== 1) {
    ctx.fail(t.file, `el Pool emitió ${payments.length} eventos payment_v2 y tiene que emitir uno`);
  } else {
    const read = readPaymentV2(payments[0]!);
    if (!read.ok) {
      for (const problem of read.problems) ctx.fail(t.file, problem);
    } else {
      const v = read.value;
      if (v.territory !== m.seed.territory.id) ctx.fail(t.file, `el tema territory del evento no es el territorio ${m.seed.territory.id}`);
      if (v.merchant !== p.merchant) ctx.fail(t.file, `el tema merchant del evento es ${v.merchant} y tiene que ser ${p.merchant}`);
      if (v.asset !== m.asset.contract) ctx.fail(t.file, `asset del evento es ${v.asset} y tiene que ser ${m.asset.contract}`);
      if (v.price !== price) ctx.fail(t.file, `price del evento es ${v.price} y tiene que ser ${price}`);
      if (v.contribution !== c) ctx.fail(t.file, `contribution del evento es ${v.contribution} y tiene que ser ${c}`);
      if (v.contribute !== p.contribute) ctx.fail(t.file, `contribute del evento es ${v.contribute} y tiene que ser ${p.contribute}`);
      event = v;
    }
  }

  // Cambios de la operación, lista cerrada: las líneas de confianza del activo del pagador y del
  // comercio, el Balance persistente del Pool en el contrato del activo, los datos y la instancia de
  // los contratos de RAÍZ y entradas TTL. Una entrada que aparece sin cambiar no cuenta (un
  // `updated` igual al `state` que lleva delante). Todo lo demás falla: XLM, otro
  // activo, otra cuenta, claimable balances, pools de liquidez, ofertas, datos de otros contratos y
  // entradas del contrato del activo que no son ese Balance.
  const roles = rolesOf(m);
  const allowed = (r: EntryRef): boolean => {
    if (r.type === "ttl") return true;
    if (r.type === "trustline") return r.asset === assetName && (r.account === payer || r.account === p.merchant);
    if (r.type === "contractData" && r.contract !== null) {
      if (ours.has(r.contract)) return true;
      return r.contract === m.asset.contract && r.key !== null && r.durability === "persistent" && balanceHolder(r.key, r.durability) === pool;
    }
    return false;
  };
  checkAllowedChanges(ctx, t, roles, allowed, paymentAllowed(m));
  checkOutsideOperations(ctx, t, roles);

  const changes = balanceChanges(t.parts.operationChanges, m.asset);
  const find = (holder: string) => changes.find((x) => x.holder === holder);
  const payerChange = find(payer);
  const merchantChange = find(p.merchant);
  const poolChange = find(pool);
  // `who` va con su preposición: "del pagador". Una cuenta clásica tiene que tener ya su línea de
  // confianza; la entrada Balance del Pool puede nacer con su primer aporte (antes = 0).
  const expectDelta = (who: string, change: BalanceChange | undefined, kind: BalanceChange["kind"], expected: bigint) => {
    if (change === undefined) {
      ctx.fail(t.file, `el saldo ${who} no aparece en los metadatos`);
      return;
    }
    if (change.kind !== kind) ctx.fail(t.file, `el saldo ${who} tendría que ser ${kind === "trustline" ? "una línea de confianza" : "una entrada Balance del contrato del activo"}`);
    if (change.before === null && kind === "trustline") ctx.fail(t.file, `los metadatos no dicen el saldo ${who} antes del pago`);
    if (change.after === null) ctx.fail(t.file, `la entrada de saldo ${who} desaparece en el pago`);
    const got = delta(change);
    if (got !== expected) ctx.fail(t.file, `el saldo ${who} cambia en ${got} y tiene que cambiar en ${expected}`);
  };
  expectDelta("del pagador", payerChange, "trustline", -(price + c));
  expectDelta("del comercio", merchantChange, "trustline", price);
  if (c > 0n) {
    expectDelta("del Pool", poolChange, "contract", c);
  } else if (poolChange !== undefined) {
    ctx.fail(t.file, "con el aporte en 0 la entrada de saldo del Pool no puede aparecer en los metadatos");
  }

  // Lo que las transferencias del contrato del activo dan a cada uno es lo que cambia su saldo.
  const parties: ReadonlyArray<[string, string, BalanceChange | undefined]> = [
    [payer, "al pagador", payerChange],
    [p.merchant, "al comercio", merchantChange],
    [pool, "al Pool", poolChange],
  ];
  for (const [holder, to, change] of parties) {
    const f = flows.get(holder)!;
    const d = change === undefined ? 0n : delta(change);
    if (f !== d) ctx.fail(t.file, `las transferencias del contrato del activo dan ${plainSigned(f)} ${to} y su saldo de ${m.asset.code} cambia en ${plainSigned(d)}`);
  }

  if (ctx.problems.length > before || event === undefined || payerChange === undefined || merchantChange === undefined) return undefined;
  return {
    index,
    label,
    merchantName: merchant.name,
    merchant: p.merchant,
    contribute: p.contribute,
    file: t.record.file,
    hash: t.ev.hash,
    ledger: t.ev.ledger,
    createdAt: t.ev.createdAt,
    feeCharged: BigInt(t.d.result.feeCharged.toString()),
    maxFee: BigInt(t.d.tx.fee),
    price,
    contribution: c,
    event,
    balances: { payer: payerChange, merchant: merchantChange, pool: poolChange ?? null },
  };
}

// ── Entrada ──────────────────────────────────────────────────────────────────

export function verify(options: VerifyOptions): VerifyResult {
  const root = options.displayRoot ?? process.cwd();
  const manifestFile = display(root, options.manifestPath);
  const deploymentsFile = display(root, options.deploymentsPath);
  const evidenceDir = display(root, options.evidenceDir);
  const hasManifest = existsSync(options.manifestPath);
  const hasDir = existsSync(options.evidenceDir);
  if (!hasManifest && !hasDir) return { status: "none", message: NOTHING_TO_VERIFY };

  const problems: Problem[] = [];
  if (!hasManifest) problems.push({ file: manifestFile, message: `no existe y sí existe ${evidenceDir}` });
  if (!hasDir) problems.push({ file: evidenceDir, message: `no existe y sí existe ${manifestFile}` });
  else if (!statSync(options.evidenceDir).isDirectory()) problems.push({ file: evidenceDir, message: "no es un directorio" });
  if (!existsSync(options.deploymentsPath)) problems.push({ file: deploymentsFile, message: "no existe" });
  if (problems.length > 0) return { status: "failed", problems };

  const manifestRead = readJson(options.manifestPath);
  const deploymentsRead = readJson(options.deploymentsPath);
  if (!manifestRead.ok) problems.push({ file: manifestFile, message: manifestRead.message });
  if (!deploymentsRead.ok) problems.push({ file: deploymentsFile, message: deploymentsRead.message });
  if (!manifestRead.ok || !deploymentsRead.ok) return { status: "failed", problems };
  const manifest = parseManifest(manifestFile, manifestRead.value);
  const deployments = parseDeployments(deploymentsFile, deploymentsRead.value);
  problems.push(...manifest.problems, ...deployments.problems);
  if (manifest.value === undefined || deployments.value === undefined) return { status: "failed", problems };
  // La forma canónica es la del valor que reconstruye el esquema: con sus claves en su orden.
  if (manifestRead.text !== toCanonicalJson(manifest.value)) problems.push({ file: manifestFile, message: NOT_CANONICAL });
  if (deploymentsRead.text !== toCanonicalJson(deployments.value)) problems.push({ file: deploymentsFile, message: NOT_CANONICAL });

  const ctx = new Ctx(manifest.value, manifestFile, evidenceDir, raizContracts(manifest.value));
  ctx.problems.push(...problems);
  ctx.guard(manifestFile, () => checkManifest(ctx));
  ctx.guard(deploymentsFile, () => checkAgreement(ctx, deployments.value!, deploymentsFile));
  ctx.guard(evidenceDir, () => loadEvidence(ctx, options.evidenceDir));
  // En todas las transacciones: la forma de los metadatos (la que da stellar-core), secuencia, cotas
  // de la comisión, eventos de fuera de la operación, diagnósticos y D-21.
  const roles = rolesOf(ctx.m);
  for (const t of ctx.txs.values()) {
    ctx.guard(t.file, () => checkMetaShape(ctx, t, roles));
    ctx.guard(t.file, () => checkSequence(ctx, t));
    ctx.guard(t.file, () => checkFeeBounds(ctx, t));
    ctx.guard(t.file, () => checkTxEvents(ctx, t));
    ctx.guard(t.file, () => checkDiagnostics(ctx, t));
    ctx.guard(t.file, () => checkD21(ctx, t, ctx.m.payer.address));
  }
  ctx.guard(evidenceDir, () => checkSequenceOrder(ctx));
  for (const name of CONTRACT_NAMES) {
    const upload = ctx.txs.get(TX_NAMES.upload(name));
    if (upload !== undefined) ctx.guard(upload.file, () => checkUpload(ctx, upload, ctx.m.deployer, ctx.m.contracts[name]));
    const deployed = ctx.txs.get(TX_NAMES.deploy(name));
    if (deployed !== undefined) ctx.guard(deployed.file, () => checkDeploy(ctx, deployed, ctx.m.deployer, ctx.m.contracts[name]));
  }
  ctx.guard(manifestFile, () => checkFees(ctx));
  checkSeed(ctx);
  // Saldos fuera de los pagos y del faucet: en la operación no cambia ninguno, salvo la línea de
  // confianza de cada comercio, que nace a 0.
  const special = new Set<string>([TX_NAMES.faucet, ...ctx.m.payments.map((p) => TX_NAMES.payment(merchantLabel(ctx.m, p.merchant) ?? "?", p.contribute))]);
  for (const record of ctx.m.transactions) {
    const t = ctx.txs.get(record.name);
    if (t === undefined || special.has(record.name)) continue;
    const merchant = ctx.m.seed.merchants.find((x) => TX_NAMES.trustline(x.label) === record.name);
    const trustline = merchant === undefined ? undefined : { account: merchant.address, label: merchant.label };
    ctx.guard(t.file, () => checkOtherBalances(ctx, t, roles, trustline));
  }
  const faucetTx = ctx.txs.get(TX_NAMES.faucet);
  const faucet = ctx.guard(faucetTx?.file ?? evidenceDir, () => checkFaucet(ctx, ctx.m.payer.address, roles));
  const payments: PaymentReport[] = [];
  ctx.m.payments.forEach((p, i) => {
    const file = ctx.txs.get(TX_NAMES.payment(merchantLabel(ctx.m, p.merchant) ?? "?", p.contribute))?.file ?? manifestFile;
    const report = ctx.guard(file, () => checkPayment(ctx, i));
    if (report !== undefined) payments.push(report);
  });
  // Los saldos del activo encadenan de una transacción a la siguiente que los toca.
  const { deployer, payer, seed, contracts } = ctx.m;
  // Las cuentas de un solo uso y los cinco contratos.
  const fresh = new Set([deployer, payer.address, ...seed.merchants.map((x) => x.address), ...CONTRACT_NAMES.map((n) => contracts[n].id)]);
  ctx.guard(evidenceDir, () => checkChaining(ctx, roles, fresh));
  if (ctx.problems.length > 0) return { status: "failed", problems: ctx.problems };
  if (faucet === undefined) {
    // No pasa: sin problemas, checkFaucet siempre devuelve lo que el informe necesita.
    return { status: "failed", problems: [{ file: `${evidenceDir}/${REPORT_FILE}`, message: "no se pudo generar: falta lo que el informe dice del faucet" }] };
  }

  const rows: TxRow[] = ctx.m.transactions.map((record) => {
    const t = ctx.txs.get(record.name)!;
    return { file: record.file, name: record.name, hash: record.hash, ledger: t.ev.ledger, createdAt: t.ev.createdAt };
  });
  // Las comisiones del informe salen de la evidencia (resultado y metadatos), no del manifiesto.
  const charged: ChargedRow[] = ctx.m.fees.charged.transactions.map((c) => {
    const t = ctx.txs.get(c.name)!;
    return { name: c.name, hash: t.ev.hash, feeCharged: t.d.result.feeCharged.toString(), rentFeeCharged: t.parts.rentFeeCharged === null ? null : t.parts.rentFeeCharged.toString() };
  });
  const data: ReportData = { manifest: ctx.m, transactions: rows, payments, charged, faucet };
  let report: string;
  try {
    report = renderReport(data);
  } catch (error) {
    return { status: "failed", problems: [{ file: `${evidenceDir}/${REPORT_FILE}`, message: `no se pudo generar: ${(error as Error).message}` }] };
  }
  return finishReport(options.evidenceDir, evidenceDir, report, options.check, "verify");
}

/** Escribe el informe en `dir` o, con `check`, exige que el que hay sea ese. `command`: el que lo genera. */
export function finishReport(dir: string, shownDir: string, report: string, check: boolean, command: string): VerifyResult {
  const reportPath = join(dir, REPORT_FILE);
  if (check) {
    const current = existsSync(reportPath) ? readFileSync(reportPath, "utf8") : null;
    if (current !== report) {
      const again = `ejecuta npm run ${command} y versiona el resultado`;
      return {
        status: "failed",
        problems: [{ file: `${shownDir}/${REPORT_FILE}`, message: current === null ? `no existe; ${again}` : `no es el que genera ${command} con estos archivos; ${again}` }],
      };
    }
    return { status: "ok", reportPath, wrote: false, report };
  }
  writeFileSync(reportPath, report, "utf8");
  return { status: "ok", reportPath, wrote: true, report };
}

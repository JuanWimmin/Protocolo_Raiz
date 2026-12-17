/**
 * `ttl plan`: el plan de extensión, sin firmar, que `ttl submit` firma tal cual.
 *
 * En la carpeta de salida, todo o nada (una temporal junto a la de destino que se renombra al
 * final):
 *
 *   plan.json        el plan en JSON canónico, con `planHash` = SHA-256 del plan sin ese campo
 *   instructions.md  cómo se firma y se envía, y qué quedó fuera
 *   tx-001.xdr       una transacción ExtendFootprintTTL sin firmar por archivo (XDR base64)
 *   …
 *
 * Qué se extiende: lo que debe vivir, está vivo y tiene un TTL por debajo del objetivo. Lo
 * archivado que debe vivir no se extiende ni se restaura: se reporta con su clase y su tamaño, y
 * el plan sale completo para el resto.
 *
 * Troceo: en orden, una transacción se cierra cuando la siguiente entrada la haría pasar de un
 * tope de la red: entradas de la huella (`txMaxFootprintEntries`), entradas y bytes leídos
 * (`txMaxDiskReadEntries`, `txMaxDiskReadBytes`; se cuentan todas las entradas aunque la red
 * no cobre lectura de disco a las vivas) o tamaño de la transacción firmada (`txMaxSizeBytes`:
 * el XDR del sobre, que crece con cada clave, más 72 bytes de una firma). Después se simula
 * cada transacción; si su comisión no cabe en un u32, se parte en dos mitades y se simulan otra
 * vez.
 *
 * Comisión: la de recursos sale de simular la extensión hasta el objetivo más los 720 ledgers
 * de validez del plan: si la transacción entra más tarde dentro de su validez, el alquiler que
 * se cobra no pasa del simulado. La de inclusión es la de `--inclusion-fee`: 100 stroops por
 * defecto, más para entrar con la red congestionada sin tocar después un XDR firmado.
 *
 * Determinista: con el mismo estado de la red y los mismos archivos, los mismos bytes. No hay
 * marca de tiempo: el plan se fecha con el ledger en que se leyó.
 */
import { mkdir, mkdtemp, readdir, rename, rm, rmdir, stat, writeFile } from "node:fs/promises";
import { basename, dirname, join, resolve } from "node:path";
import {
  Account,
  Operation,
  SorobanDataBuilder,
  StrKey,
  TimeoutInfinite,
  type Transaction,
  TransactionBuilder,
  xdr,
} from "@stellar/stellar-sdk";
import { canonicalJson, compactJson, sha256Hex } from "./canonical.ts";
import { describeError, TtlError } from "./errors.ts";
import { accountKey } from "./keys.ts";
import { daysToLedgers, type NetworkLimits } from "./limits.ts";
import { call, readEntries, type TtlNetwork } from "./network.ts";
import { entryLabel, survey, type EntryState, type EntryStatus } from "./survey.ts";

export const PLAN_SCHEMA = "raiz-ttl-plan/1";
/** Ledgers durante los que vale cada transacción del plan (unos 60 minutos a 5 s por ledger). */
export const VALIDITY_LEDGERS = 720;
/** Comisión de inclusión, en stroops, de cada transacción. */
export const DEFAULT_INCLUSION_FEE = 100;
/** Tope de `--inclusion-fee`, en stroops (1 XLM): pasado eso, es un error de dedo. */
export const MAX_INCLUSION_FEE = 10_000_000;
/** Lo que se reserva para la firma de la cuenta que paga: una `DecoratedSignature`. */
export const SIGNATURE_BYTES = 72;
const UINT32_MAX = 4_294_967_295n;

export interface PlanOptions {
  manifestPath: string;
  deploymentsPath: string;
  lists: Record<string, string>;
  /** La cuenta que pagará y firmará (G…). */
  source: string;
  targetDays: number;
  /** Con él, el manifiesto tiene que tener exactamente sus clases (completitud, primer nivel). */
  keyClassesPath?: string | undefined;
  /** Comisión de inclusión por transacción, en stroops: de 100 a `MAX_INCLUSION_FEE`. */
  inclusionFee?: number | undefined;
  out: string;
  net: TtlNetwork;
  hooks?: WriteHooks | undefined;
}

export interface WriteHooks {
  /** Solo para los tests: corre con todo escrito en la temporal, justo antes de renombrarla. */
  beforeRename?: ((tmp: string) => void | Promise<void>) | undefined;
}

/**
 * Qué hace el plan con cada entrada: `extend` (va en una transacción), `covered` (su TTL ya
 * llega al objetivo), `absent` (no existe y su clase es optional), `archived` (debe vivir y está
 * archivada: queda fuera) y `outside-when` (su `when` no se cumple: puede archivarse).
 */
export type PlanAction = "extend" | "covered" | "absent" | "archived" | "outside-when";

export interface PlanEntry {
  contract: string;
  foreign: boolean;
  class: string;
  args: string[];
  key: string;
  status: EntryStatus;
  action: PlanAction;
  optional: boolean;
  when?: boolean | undefined;
  ttl?: number | undefined;
  liveUntilLedgerSeq?: number | undefined;
  size?: number | undefined;
  /** La transacción que la extiende, desde 1. */
  transaction?: number | undefined;
}

export interface PlanTransaction {
  file: string;
  /** Hash de la transacción sin firmar: el que tendrá en la red. */
  hash: string;
  sequence: string;
  entries: number;
  readBytes: number;
  /** Bytes del sobre con una firma. */
  signedBytes: number;
  /** Comisión máxima total (inclusión más recursos), en stroops. */
  fee: string;
  resourceFee: string;
}

export interface PlanDocument {
  schema: typeof PLAN_SCHEMA;
  planHash: string;
  network: { name: string; passphrase: string };
  /** El último ledger que vio el RPC al leer: el plan es de ese ledger. */
  ledger: number;
  inputs: { manifest: string; deployments: string; lists: Record<string, { sha256: string; ledger?: number | undefined }> };
  source: { account: string; sequence: string };
  limits: NetworkLimits;
  target: { days: number; ledgers: number; simulatedExtendTo: number };
  /** Las transacciones valen antes de este ledger (`ledgerBounds.maxLedger`, que no se incluye). */
  validity: { maxLedger: number };
  inclusionFee: number;
  entries: PlanEntry[];
  /** Las que deben vivir y están archivadas: quedan fuera del plan. */
  archived: PlanEntry[];
  transactions: PlanTransaction[];
  totals: {
    entries: number;
    extend: number;
    covered: number;
    absent: number;
    archived: number;
    outsideWhen: number;
    transactions: number;
    readBytes: number;
    fee: string;
  };
}

export interface PlanResult {
  out: string;
  plan: PlanDocument;
  archived: EntryState[];
}

export async function plan(options: PlanOptions): Promise<PlanResult> {
  if (!StrKey.isValidEd25519PublicKey(options.source)) throw new TtlError("USAGE", `--source tiene que ser una cuenta (G…) y llegó "${options.source}"`);
  if (!Number.isSafeInteger(options.targetDays) || options.targetDays < 1) {
    throw new TtlError("USAGE", `--target-days es un número entero de días, desde 1, y llegó ${options.targetDays}`);
  }
  const inclusionFee = options.inclusionFee ?? DEFAULT_INCLUSION_FEE;
  if (!Number.isSafeInteger(inclusionFee) || inclusionFee < DEFAULT_INCLUSION_FEE || inclusionFee > MAX_INCLUSION_FEE) {
    throw new TtlError("USAGE", `--inclusion-fee va en stroops, de ${DEFAULT_INCLUSION_FEE} a ${MAX_INCLUSION_FEE}, y llegó ${inclusionFee}`);
  }
  await assertOutFree(options.out);
  const s = await survey(options);
  const limits = s.limits;
  const target = daysToLedgers(options.targetDays, limits);
  const simulatedExtendTo = target + VALIDITY_LEDGERS;
  if (simulatedExtendTo > limits.maxEntryTtl - 1) {
    throw new TtlError(
      "USAGE",
      `--target-days ${options.targetDays} son ${target} ledgers y, con los ${VALIDITY_LEDGERS} de validez del plan, ` +
        `pasa del máximo de la red (maxEntryTtl − 1 = ${limits.maxEntryTtl - 1})`,
    );
  }
  const sequence = await sourceSequence(options.net, options.source);
  const ledger = s.latestLedger;
  const maxLedger = ledger + VALIDITY_LEDGERS + 1;
  const passphrase = s.manifest.networkPassphrase;
  const build = (seq: bigint, keys: xdr.LedgerKey[], extendTo: number, data?: xdr.SorobanTransactionData): Transaction =>
    buildExtension({ source: options.source, sequence: seq, passphrase, keys, extendTo, maxLedger, fee: inclusionFee, data });

  const actions = s.entries.map((e) => ({ entry: e, action: actionOf(e, target) }));
  const toExtend = actions.filter((a) => a.action === "extend").map((a) => a.entry);
  const chunks = chunk(toExtend, limits, build(sequence, [], simulatedExtendTo).toEnvelope().toXdr().length);

  // Simular cada transacción con los recursos de la extensión más larga.
  const simulated: { entries: EntryState[]; data: xdr.SorobanTransactionData }[] = [];
  const simulate = async (entries: EntryState[]): Promise<void> => {
    const keys = entries.map((e) => xdr.LedgerKey.fromXdr(e.key, "base64"));
    const n = simulated.length + 1;
    const sim = await call(`simulateTransaction de la transacción ${n}`, () => options.net.simulateTransaction(build(sequence, keys, simulatedExtendTo)));
    if (sim.error !== undefined || sim.transactionData === undefined) {
      throw new TtlError("SIMULATION", `la simulación de la transacción ${n} (${entries.length} entradas) falló: ${sim.error ?? "sin transactionData"}`);
    }
    const data = new SorobanDataBuilder(sim.transactionData).build();
    const footprint = data.resources.footprint;
    const asked = new Set(entries.map((e) => e.key));
    const got = footprint.readOnly.map((k) => k.toXdr("base64"));
    if (footprint.readWrite.length > 0 || got.length !== asked.size || got.some((k) => !asked.has(k))) {
      throw new TtlError("SIMULATION", `la simulación de la transacción ${n} devolvió otra huella que la pedida`);
    }
    if (BigInt(inclusionFee) + data.resourceFee > UINT32_MAX) {
      if (entries.length === 1) {
        throw new TtlError("LIMITS", `${entryLabel(entries[0] as EntryState)}: extenderla sola cuesta ${data.resourceFee} stroops, más de lo que cabe en la comisión (u32)`);
      }
      const half = Math.ceil(entries.length / 2);
      await simulate(entries.slice(0, half));
      await simulate(entries.slice(half));
      return;
    }
    simulated.push({ entries, data });
  };
  for (const c of chunks) await simulate(c);

  // Las transacciones finales: secuencias seguidas, extensión hasta el objetivo.
  const transactions: PlanTransaction[] = [];
  const files: [string, string][] = [];
  const txOf = new Map<string, number>();
  for (const [i, { entries, data }] of simulated.entries()) {
    const keys = entries.map((e) => xdr.LedgerKey.fromXdr(e.key, "base64"));
    const tx = build(sequence + BigInt(i), keys, target, data);
    const envelope = tx.toEnvelope().toXdr();
    const signedBytes = envelope.length + SIGNATURE_BYTES;
    if (signedBytes > limits.txMaxSizeBytes) {
      throw new TtlError("SIMULATION", `la transacción ${i + 1} firmada ocuparía ${signedBytes} B y el tope de la red es ${limits.txMaxSizeBytes}`);
    }
    const file = `tx-${String(i + 1).padStart(3, "0")}.xdr`;
    files.push([file, `${Buffer.from(envelope).toString("base64")}\n`]);
    for (const e of entries) txOf.set(e.key, i + 1);
    transactions.push({
      file,
      hash: Buffer.from(tx.hash()).toString("hex"),
      sequence: tx.sequence,
      entries: entries.length,
      readBytes: entries.reduce((sum, e) => sum + (e.size ?? 0), 0),
      signedBytes,
      fee: tx.fee,
      resourceFee: data.resourceFee.toString(),
    });
  }

  const planEntries: PlanEntry[] = actions.map(({ entry: e, action }) => ({
    contract: e.contract,
    foreign: e.foreign,
    class: e.class,
    args: e.args,
    key: e.key,
    status: e.status,
    action,
    optional: e.optional,
    when: e.when,
    ttl: e.ttl,
    liveUntilLedgerSeq: e.liveUntilLedgerSeq,
    size: e.size,
    transaction: txOf.get(e.key),
  }));
  const count = (action: PlanAction): number => planEntries.filter((e) => e.action === action).length;
  const body: Omit<PlanDocument, "planHash"> = {
    schema: PLAN_SCHEMA,
    network: { name: s.manifest.network, passphrase },
    ledger,
    inputs: s.inputs,
    source: { account: options.source, sequence: sequence.toString() },
    limits,
    target: { days: options.targetDays, ledgers: target, simulatedExtendTo },
    validity: { maxLedger },
    inclusionFee,
    entries: planEntries,
    archived: planEntries.filter((e) => e.action === "archived"),
    transactions,
    totals: {
      entries: planEntries.length,
      extend: count("extend"),
      covered: count("covered"),
      absent: count("absent"),
      archived: count("archived"),
      outsideWhen: count("outside-when"),
      transactions: transactions.length,
      readBytes: transactions.reduce((sum, t) => sum + t.readBytes, 0),
      fee: transactions.reduce((sum, t) => sum + BigInt(t.fee), 0n).toString(),
    },
  };
  const document: PlanDocument = { ...body, planHash: sha256Hex(compactJson(body)) };
  const archived = actions.filter((a) => a.action === "archived").map((a) => a.entry);
  files.push(["plan.json", canonicalJson(document)], ["instructions.md", instructions(document, archived, limits)]);
  await writePlan(options.out, files, options.hooks ?? {});
  return { out: options.out, plan: document, archived };
}

function actionOf(e: EntryState, target: number): PlanAction {
  if (e.status === "absent") return "absent";
  if (!e.mustLive) return "outside-when";
  if (e.status === "archived") return "archived";
  return (e.ttl ?? 0) >= target ? "covered" : "extend";
}

async function sourceSequence(net: TtlNetwork, source: string): Promise<bigint> {
  const reads = await readEntries(net, [accountKey(source)]);
  const read = [...reads.byKey.values()][0];
  if (read === undefined) throw new TtlError("SOURCE", `la cuenta ${source} (--source) no existe en la red: créala y fondéala antes de planificar`);
  const data = xdr.LedgerEntryData.fromXdr(read.xdr, "base64");
  if (data.type !== "account") throw new TtlError("RPC", `la entrada de la cuenta ${source} no es una cuenta`);
  return data.account.seqNum;
}

/**
 * Una transacción ExtendFootprintTTL sin firmar. Sin `data`, con recursos y comisión en 0: así se
 * simula. `ttl submit` la usa solo para comparar: rehace cada XDR del plan y lo exige idéntico.
 */
export function buildExtension(o: {
  source: string;
  sequence: bigint;
  passphrase: string;
  keys: xdr.LedgerKey[];
  extendTo: number;
  maxLedger: number;
  fee: number;
  data?: xdr.SorobanTransactionData | undefined;
}): Transaction {
  const data = o.data ?? new SorobanDataBuilder().setReadOnly(o.keys).setResources(0, 0, 0).setResourceFee(0).build();
  return new TransactionBuilder(new Account(o.source, o.sequence.toString()), { fee: String(o.fee), networkPassphrase: o.passphrase })
    .setSorobanData(data)
    .addOperation(Operation.extendFootprintTtl({ extendTo: o.extendTo }))
    .setLedgerbounds(0, o.maxLedger)
    .setTimeout(TimeoutInfinite)
    .build();
}

/** Trocea en orden: una transacción se cierra cuando la siguiente entrada la haría pasar de un tope. */
function chunk(entries: EntryState[], limits: NetworkLimits, baseEnvelopeBytes: number): EntryState[][] {
  const maxEntries = Math.min(limits.txMaxFootprintEntries, limits.txMaxDiskReadEntries);
  const empty = baseEnvelopeBytes + SIGNATURE_BYTES;
  const out: EntryState[][] = [];
  let current: EntryState[] = [];
  let bytes = 0;
  let size = empty;
  for (const e of entries) {
    const keyBytes = Buffer.from(e.key, "base64").length;
    const entryBytes = e.size ?? 0;
    if (entryBytes > limits.txMaxDiskReadBytes || empty + keyBytes > limits.txMaxSizeBytes) {
      throw new TtlError("LIMITS", `${entryLabel(e)} (${entryBytes} B) no cabe sola en una transacción con los topes de la red`);
    }
    if (current.length > 0 && (current.length + 1 > maxEntries || bytes + entryBytes > limits.txMaxDiskReadBytes || size + keyBytes > limits.txMaxSizeBytes)) {
      out.push(current);
      current = [];
      bytes = 0;
      size = empty;
    }
    current.push(e);
    bytes += entryBytes;
    size += keyBytes;
  }
  if (current.length > 0) out.push(current);
  return out;
}

function instructions(p: PlanDocument, archived: EntryState[], limits: NetworkLimits): string {
  const lines: string[] = [
    "# Plan de TTL",
    "",
    `Red: ${p.network.name} ("${p.network.passphrase}")`,
    `Ledger del plan: ${p.ledger}`,
    `Objetivo: ${p.target.days} días (${p.target.ledgers} ledgers)`,
    `Cuenta que paga: ${p.source.account}`,
    `planHash: ${p.planHash}`,
    "",
    "## Qué hace",
    "",
    `Entradas que deben vivir, con un TTL por debajo del objetivo, que se extienden hasta él: ${p.totals.extend}, en ` +
      `${p.totals.transactions === 1 ? "1 transacción" : `${p.totals.transactions} transacciones`} ExtendFootprintTTL sin firmar.`,
    "",
    `Ya llegan al objetivo: ${p.totals.covered}. No existen (su clase es optional): ${p.totals.absent}. ` +
      `Pueden archivarse porque su when no se cumple: ${p.totals.outsideWhen}.`,
    "",
    `Comisión de inclusión: ${p.inclusionFee} stroops por transacción. Comisión máxima de todo el plan: ${p.totals.fee} stroops.`,
    "",
    "## Cómo se firma y se envía",
    "",
    `Cada transacción vale antes del ledger ${p.validity.maxLedger}: ${VALIDITY_LEDGERS} ledgers desde el plan, unos ` +
      `${Math.round((VALIDITY_LEDGERS * limits.ledgerTargetCloseTimeMilliseconds) / 60_000)} minutos. Pasado ese ledger la red la rechaza y hay que generar otro plan.`,
    "",
    "Se firman tal cual, con la cuenta que paga, sin volver a simularlas ni cambiar la comisión, y se envían en este orden: " +
      "las secuencias van seguidas.",
    "",
    "| Archivo | Secuencia | Entradas | Comisión máxima (stroops) | Hash |",
    "| --- | --- | --- | --- | --- |",
    ...p.transactions.map((t) => `| ${t.file} | ${t.sequence} | ${t.entries} | ${t.fee} | ${t.hash} |`),
    "",
    `Con la CLI de Stellar (comprobado con la 30.0.1), por cada archivo:`,
    "",
    "```",
    `stellar tx sign --sign-with-key IDENTIDAD --network ${p.network.name} tx-001.xdr > tx-001.firmada.xdr`,
    `stellar tx send --network ${p.network.name} tx-001.firmada.xdr`,
    "```",
    "",
    "Las copias firmadas, fuera de esta carpeta: `ttl submit` no admite en ella un `.xdr` que no sea del plan.",
    "",
    "O con `ttl submit`, desde `tools/ttl` y con la clave en una variable de entorno (nunca en un argumento ni en un archivo):",
    "",
    "```",
    "node src/cli.ts submit --plan CARPETA_DEL_PLAN --secret-env NOMBRE_DE_LA_VARIABLE --out resultado.json",
    "```",
    "",
    "`ttl submit` comprueba antes que el plan sigue siendo el de este planHash, que la red, la secuencia y la " +
      "validez cuadran, y no firma nada que no esté aquí. Si se corta a mitad, se vuelve a correr igual: " +
      "reconoce por su hash lo que ya entró.",
  ];
  if (p.transactions.length === 0) lines.push("", "Este plan no tiene transacciones: no hay nada que extender.");
  if (archived.length > 0) {
    lines.push(
      "",
      "## Archivadas: quedan fuera",
      "",
      "Deben vivir y están archivadas. El plan no las extiende ni las restaura: hay que restaurarlas aparte " +
        "(RestoreFootprint) y volver a planificar.",
      "",
      ...archived.map((e) => `- ${entryLabel(e)}: archivada, ${e.size ?? 0} B`),
    );
  }
  return `${lines.join("\n")}\n`;
}

// ── Escritura: todo o nada ───────────────────────────────────────────────────

async function exists(path: string): Promise<boolean> {
  try {
    await stat(path);
    return true;
  } catch (e) {
    if ((e as NodeJS.ErrnoException).code === "ENOENT") return false;
    throw e;
  }
}

/** La carpeta del plan no puede tener ya algo: un plan no se sobrescribe. Vacía, sí vale. */
export async function assertOutFree(out: string): Promise<void> {
  if (!(await exists(out))) return;
  if (!(await stat(out)).isDirectory()) throw new TtlError("OUTPUT", `${out} existe y no es una carpeta`);
  if ((await readdir(out)).length > 0) throw new TtlError("OUTPUT", `${out} ya tiene contenido: un plan no se sobrescribe; elige otra carpeta o bórrala a mano`);
}

const sleep = (ms: number) => new Promise<void>((done) => setTimeout(done, ms));

/** En Windows, un antivirus o el indexador pueden tener abierta la carpeta (o el archivo) un instante. */
export async function renameDir(from: string, to: string): Promise<void> {
  for (let attempt = 1; ; attempt += 1) {
    try {
      await rename(from, to);
      return;
    } catch (e) {
      const code = (e as NodeJS.ErrnoException).code;
      if (attempt >= 5 || (code !== "EPERM" && code !== "EBUSY" && code !== "EACCES")) throw e;
      await sleep(100 * attempt);
    }
  }
}

async function writePlan(out: string, files: readonly [string, string][], hooks: WriteHooks): Promise<void> {
  const target = resolve(out);
  const parent = dirname(target);
  await assertOutFree(target);
  let created: string | undefined;
  let tmp: string | undefined;
  try {
    created = await mkdir(parent, { recursive: true });
    tmp = await mkdtemp(join(parent, `.${basename(target)}.tmp-`));
    for (const [name, content] of files) await writeFile(join(tmp, name), content, "utf8");
    await hooks.beforeRename?.(tmp);
    if (await exists(target)) {
      await assertOutFree(target);
      await rmdir(target);
    }
    await renameDir(tmp, target);
  } catch (e) {
    if (tmp !== undefined) await rm(tmp, { recursive: true, force: true });
    // Las carpetas que se crearon para el plan, de la más honda a la primera, si quedaron vacías.
    if (created !== undefined) {
      for (let dir = parent; ; dir = dirname(dir)) {
        try {
          await rmdir(dir);
        } catch {
          break;
        }
        if (resolve(dir) === resolve(created)) break;
      }
    }
    if (e instanceof TtlError) throw e;
    throw new TtlError("OUTPUT", `no se pudo escribir el plan en ${out}: ${describeError(e)}`);
  }
}

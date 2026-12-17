/**
 * `ttl submit`: firma y envía tal cual un plan de `ttl plan`, y relee (plan del SOW 2, 10.2).
 *
 * Antes de firmar comprueba el plan entero contra sí mismo (planHash, archivos y cada XDR, que
 * tiene que ser idéntico al que construye el plan) y contra la red (red, validez con margen y
 * secuencia). No construye nada que enviar: firma los XDR del plan, en orden, y espera el
 * resultado de cada uno antes de enviar el siguiente. Para en el primer fallo. Otra pasada con el
 * mismo plan reconoce por su hash lo que ya entró y sigue con el resto mientras el plan valga.
 *
 * La clave secreta llega ya leída de la variable de entorno: aquí no se imprime ni se guarda.
 */
import { randomBytes } from "node:crypto";
import { readdir, readFile, rm, writeFile } from "node:fs/promises";
import { basename, dirname, join } from "node:path";
import { FeeBumpTransaction, Keypair, type Operation, type Transaction, TransactionBuilder, StrKey, xdr } from "@stellar/stellar-sdk";
import { compactJson, sha256Hex } from "./canonical.ts";
import { describeError, TtlError } from "./errors.ts";
import { accountKey } from "./keys.ts";
import { call, readEntries, type Reads, type TtlNetwork, type TxStatus } from "./network.ts";
import { buildExtension, PLAN_SCHEMA, renameDir, type PlanDocument, type PlanTransaction } from "./plan.ts";
import { entryLabel } from "./survey.ts";

export const SUBMIT_SCHEMA = "raiz-ttl-submit/1";

/**
 * Ledgers de margen por cada transacción que queda por enviar: si quedan menos antes de que el
 * plan caduque, no se envía nada. Son unos 50 s a 5 s por ledger: una transacción entra
 * normalmente en el ledger siguiente, y el resto cubre reintentos y una red congestionada. Con
 * los 720 ledgers de validez del plan, uno recién hecho admite hasta 72 transacciones.
 */
export const SUBMIT_MARGIN_LEDGERS = 10;
/** Cada cuánto se reintenta un envío o se pregunta por una transacción en vuelo. */
export const POLL_MS = 2_000;
/** Reenvíos tras TRY_AGAIN_LATER antes de darla por rechazada. */
export const MAX_TRY_AGAIN = 30;
/** Consultas seguidas sin que el RPC pase de ledger antes de darlo por parado. */
export const MAX_STALE_POLLS = 60;

const RERUN = "vuelve a correr submit con el mismo plan, que reconoce por su hash lo que ya entró";

/**
 * applied: entró y extendió en esta pasada; applied-before: ya había entrado. failed: entró y
 * falló (cobra y no extiende); failed-before: igual, de antes. rejected: la red no la aceptó al
 * enviarla; lost: no entró antes de caducar; unknown: el RPC falló con ella en vuelo y no se sabe
 * si entró; not-sent: no se envió.
 */
export type TxOutcome = "applied" | "applied-before" | "failed" | "failed-before" | "rejected" | "lost" | "unknown" | "not-sent";

export interface SubmitTransaction {
  file: string;
  hash: string;
  sequence: string;
  /** La comisión máxima del plan. */
  maxFee: string;
  status: TxOutcome;
  ledger?: number | undefined;
  /** Lo que cobró la red, en stroops. */
  feeCharged?: string | undefined;
  /** El código del resultado de la red: txSuccess, txFailed, txBadSeq, txInsufficientFee… */
  resultCode?: string | undefined;
}

export interface SubmitEntry {
  contract: string;
  class: string;
  args: string[];
  key: string;
  /** La transacción del plan que la extiende (desde 1). */
  transaction: number;
  /** Del plan, en su ledger. */
  liveUntilBefore?: number | undefined;
  ttlBefore?: number | undefined;
  /** Al releer: hasta dónde tenía que llegar (el ledger de su transacción más el objetivo) y hasta dónde llega. */
  required?: number | undefined;
  liveUntilAfter?: number | undefined;
  ttlAfter?: number | undefined;
  ok?: boolean | undefined;
}

/** complete: todo entró y la relectura cuadra. reread-mismatch: todo entró y no cuadra. partial: entró una parte (o no se sabe). nothing-applied: no entró nada. */
export type SubmitOutcome = "complete" | "reread-mismatch" | "partial" | "nothing-applied";

export interface SubmitResult {
  schema: typeof SUBMIT_SCHEMA;
  planHash: string;
  network: { name: string; passphrase: string };
  account: string;
  outcome: SubmitOutcome;
  ledgers: { plan: number; maxLedger: number; reread?: number | undefined };
  target: { ledgers: number };
  transactions: SubmitTransaction[];
  entries: SubmitEntry[];
  problems: string[];
}

export interface SubmitOptions {
  planDir: string;
  /** La clave secreta, ya leída de la variable de entorno. */
  secret: string;
  /** El nombre de esa variable, para los mensajes. */
  secretEnv: string;
  net: TtlNetwork;
  /** El progreso, línea a línea. */
  log: (line: string) => void;
  sleep?: ((ms: number) => Promise<void>) | undefined;
}

export interface SubmitReport {
  result: SubmitResult;
  /** Lo que paró el envío y lo que no cuadra al releer. */
  errors: TtlError[];
}

const wait = (ms: number) => new Promise<void>((done) => setTimeout(done, ms));

function plural(n: number, one: string, many: string): string {
  return `${n} ${n === 1 ? one : many}`;
}

/**
 * Lanza un `TtlError` si para antes de que haya nada del plan en la red (no hay resultado que
 * guardar); si no, devuelve el resultado, con lo que lo paró.
 */
export async function submit(o: SubmitOptions): Promise<SubmitReport> {
  const { plan, texts } = await loadPlan(o.planDir);
  const account = plan.source.account;
  const keypair = signerFor(o.secret, o.secretEnv, account);
  const { passphrase } = await call("getNetwork", () => o.net.getNetwork());
  if (passphrase !== plan.network.passphrase) throw new TtlError("NETWORK", `el RPC es de la red "${passphrase}" y el plan, de "${plan.network.passphrase}"`);

  const sleep = o.sleep ?? wait;
  const maxLedger = plan.validity.maxLedger;
  const txs: SubmitTransaction[] = plan.transactions.map((t) => ({ file: t.file, hash: t.hash, sequence: t.sequence, maxFee: t.fee, status: "not-sent" }));
  const entries: SubmitEntry[] = plan.entries.flatMap((e) =>
    e.transaction === undefined
      ? []
      : [{ contract: e.contract, class: e.class, args: e.args, key: e.key, transaction: e.transaction, liveUntilBefore: e.liveUntilLedgerSeq, ttlBefore: e.ttl }],
  );
  let latest = 0;
  o.log(`Plan ${plan.planHash}: ${plural(txs.length, "transacción", "transacciones")} de ${account}, válidas antes del ledger ${maxLedger}.`);

  const settle = (t: SubmitTransaction, st: TxStatus, status: TxOutcome): void => {
    t.status = status;
    t.ledger = st.ledger;
    Object.assign(t, resultOf(st.resultXdr));
  };
  /** Un fallo del RPC con la transacción en vuelo: no se sabe si entró. */
  const inFlight = async <T>(t: SubmitTransaction, what: string, run: () => Promise<T>): Promise<T> => {
    try {
      return await run();
    } catch (e) {
      t.status = "unknown";
      throw new TtlError("RPC", `${t.file}: ${what} falló (${describeError(e)}); no se sabe si entró: ${RERUN}`);
    }
  };

  const send = async (i: number): Promise<void> => {
    const t = txs[i] as SubmitTransaction;
    if (latest + 1 >= maxLedger) throw new TtlError("EXPIRED", `${t.file}: el plan caducó antes de enviarla: vale antes del ledger ${maxLedger} y la red va por el ${latest}`);
    // El XDR comprobado, con una firma: nada más.
    const tx = TransactionBuilder.fromXDR(texts[i] as string, plan.network.passphrase) as Transaction;
    tx.sign(keypair);
    for (let attempt = 1; ; attempt += 1) {
      const r = await inFlight(t, "sendTransaction", () => o.net.sendTransaction(tx));
      latest = Math.max(latest, r.latestLedger);
      if (r.status === "PENDING" || r.status === "DUPLICATE") {
        o.log(`${t.file}: enviada (${r.status}).`);
        break;
      }
      if (r.status === "ERROR") {
        t.status = "rejected";
        t.resultCode = resultOf(r.errorResultXdr).resultCode;
        throw new TtlError("SUBMIT", `${t.file}: la red la rechazó al enviarla (${t.resultCode ?? "sin código"}); no entró`);
      }
      // TRY_AGAIN_LATER: la red no la aceptó todavía. Se reenvía el mismo sobre firmado.
      if (attempt >= MAX_TRY_AGAIN || latest + 1 >= maxLedger) {
        t.status = "rejected";
        t.resultCode = "TRY_AGAIN_LATER";
        throw new TtlError("SUBMIT", `${t.file}: la red pidió reintentar ${attempt} veces (TRY_AGAIN_LATER) y no la aceptó; no entró`);
      }
      o.log(`${t.file}: la red pide reintentar (TRY_AGAIN_LATER, intento ${attempt}).`);
      await sleep(POLL_MS);
    }
    let seen = latest;
    let stale = 0;
    for (;;) {
      await sleep(POLL_MS);
      const st = await inFlight(t, "getTransaction", () => o.net.getTransaction(t.hash));
      latest = Math.max(latest, st.latestLedger);
      if (st.status === "SUCCESS") {
        settle(t, st, "applied");
        o.log(`${t.file}: entró en el ledger ${t.ledger}; cobró ${t.feeCharged ?? "?"} stroops de un máximo de ${t.maxFee}.`);
        return;
      }
      if (st.status === "FAILED") {
        settle(t, st, "failed");
        throw new TtlError("SUBMIT", `${t.file}: entró en el ledger ${t.ledger} y falló (${t.resultCode ?? "sin código"}): cobró ${t.feeCharged ?? "?"} stroops y no extendió nada`);
      }
      // Solo se da por perdida cuando el último ledger cerrado llega a su maxLedger.
      if (st.latestLedger >= maxLedger) {
        t.status = "lost";
        throw new TtlError("SUBMIT", `${t.file}: no apareció en ningún ledger antes del ${maxLedger}: perdida; no entró`);
      }
      stale = st.latestLedger > seen ? 0 : stale + 1;
      seen = Math.max(seen, st.latestLedger);
      if (stale >= MAX_STALE_POLLS) {
        t.status = "unknown";
        throw new TtlError("RPC", `${t.file}: el RPC lleva ${stale} consultas sin pasar del ledger ${seen}; no se sabe si entró: ${RERUN}`);
      }
    }
  };

  let stop: TtlError | undefined;
  try {
    // 1. Lo que ya entró, por hash y en orden.
    let k = 0;
    for (; k < txs.length; k += 1) {
      const t = txs[k] as SubmitTransaction;
      const st = await call(`getTransaction de ${t.file}`, () => o.net.getTransaction(t.hash));
      latest = Math.max(latest, st.latestLedger);
      if (st.status === "NOT_FOUND") break;
      settle(t, st, st.status === "SUCCESS" ? "applied-before" : "failed-before");
      if (st.status === "FAILED") {
        throw new TtlError("SUBMIT", `${t.file}: ya había entrado en el ledger ${t.ledger} y falló (${t.resultCode ?? "sin código"}): el plan no se puede completar; genera otro`);
      }
      o.log(`${t.file}: ya había entrado, en el ledger ${t.ledger}.`);
    }
    if (k < txs.length) {
      // 2. Lo que falta, solo si el plan vale con margen y la secuencia es la que espera.
      const reads = await readEntries(o.net, [accountKey(account)]);
      latest = Math.max(latest, reads.latestLedger);
      const left = maxLedger - 1 - latest;
      const remaining = txs.length - k;
      if (left <= 0) throw new TtlError("EXPIRED", `el plan caducó: vale antes del ledger ${maxLedger} y la red va por el ${latest}; genera otro plan`);
      if (left < SUBMIT_MARGIN_LEDGERS * remaining) {
        throw new TtlError(
          "EXPIRED",
          `el plan caduca en ${left} ledgers y, para ${plural(remaining, "transacción", "transacciones")}, hacen falta al menos ` +
            `${SUBMIT_MARGIN_LEDGERS * remaining} (${SUBMIT_MARGIN_LEDGERS} por transacción); genera otro plan`,
        );
      }
      checkSequence(reads, account, BigInt(plan.source.sequence) + BigInt(k), k);
      // 3. En orden, una a una.
      for (let i = k; i < txs.length; i += 1) await send(i);
    }
  } catch (e) {
    stop = e instanceof TtlError ? e : new TtlError("RPC", describeError(e));
  }

  // 4. Relectura de lo que entró: cada entrada vive al menos hasta el ledger de su transacción más el objetivo.
  const appliedAt = new Map<number, number>();
  txs.forEach((t, i) => {
    if ((t.status === "applied" || t.status === "applied-before") && t.ledger !== undefined) appliedAt.set(i + 1, t.ledger);
  });
  const mismatches: string[] = [];
  let rereadLedger: number | undefined;
  const toCheck = entries.filter((e) => appliedAt.has(e.transaction));
  if (toCheck.length > 0) {
    try {
      const reads = await readEntries(
        o.net,
        toCheck.map((e) => xdr.LedgerKey.fromXdr(e.key, "base64")),
      );
      rereadLedger = reads.latestLedger;
      for (const e of toCheck) {
        const required = (appliedAt.get(e.transaction) as number) + plan.target.ledgers;
        const read = reads.byKey.get(e.key);
        const until = read?.liveUntilLedgerSeq;
        e.required = required;
        e.liveUntilAfter = until;
        e.ttlAfter = until === undefined ? undefined : Math.max(0, until - reads.latestLedger);
        e.ok = until !== undefined && until >= required && until > reads.latestLedger;
        if (!e.ok) {
          mismatches.push(
            read === undefined ? `${entryLabel(e)}: ya no está en la red` : `${entryLabel(e)}: vive hasta el ledger ${until ?? 0} y tenía que llegar al menos al ${required}`,
          );
        }
      }
      o.log(`Relectura en el ledger ${reads.latestLedger}: ${plural(toCheck.length, "entrada", "entradas")}, ${toCheck.length - mismatches.length} hasta el objetivo.`);
    } catch (e) {
      mismatches.push(`no se pudo releer: ${describeError(e)}`);
    }
  }

  const all = txs.every((t) => t.status === "applied" || t.status === "applied-before");
  const landed = txs.some((t) => ["applied", "applied-before", "failed", "failed-before", "unknown"].includes(t.status));
  const outcome: SubmitOutcome = all ? (mismatches.length === 0 ? "complete" : "reread-mismatch") : landed ? "partial" : "nothing-applied";
  // Sin nada del plan en la red ni enviado en esta pasada, no hay resultado que guardar.
  if (stop !== undefined && txs.every((t) => t.status === "not-sent")) throw stop;

  const errors: TtlError[] = [];
  if (stop !== undefined) errors.push(stop);
  if (mismatches.length > 0) errors.push(new TtlError("REREAD", `la relectura no cuadra:\n${mismatches.map((m) => `  - ${m}`).join("\n")}`));
  const result: SubmitResult = {
    schema: SUBMIT_SCHEMA,
    planHash: plan.planHash,
    network: plan.network,
    account,
    outcome,
    ledgers: { plan: plan.ledger, maxLedger, reread: rereadLedger },
    target: { ledgers: plan.target.ledgers },
    transactions: txs,
    entries,
    problems: [...(stop === undefined ? [] : [`${stop.code}: ${stop.message}`]), ...mismatches.map((m) => `REREAD: ${m}`)],
  };
  return { result, errors };
}

function checkSequence(reads: Reads, account: string, expected: bigint, applied: number): void {
  const read = reads.byKey.get(accountKey(account).toXdr("base64"));
  if (read === undefined) throw new TtlError("SEQUENCE", `la cuenta ${account}, que paga el plan, no existe en la red`);
  const data = xdr.LedgerEntryData.fromXdr(read.xdr, "base64");
  if (data.type !== "account") throw new TtlError("RPC", `la entrada de la cuenta ${account} no es una cuenta`);
  if (data.account.seqNum !== expected) {
    throw new TtlError(
      "SEQUENCE",
      `la secuencia de ${account} es ${data.account.seqNum} y el plan espera ${expected}` +
        `${applied > 0 ? ` (con ${plural(applied, "transacción suya ya aplicada", "transacciones suyas ya aplicadas")})` : ""}: ` +
        "otra transacción de esa cuenta la movió; genera otro plan",
    );
  }
}

function signerFor(secret: string, env: string, account: string): Keypair {
  let keypair: Keypair;
  try {
    keypair = Keypair.fromSecret(secret);
  } catch {
    // Sin el mensaje del SDK: no se repite nada de lo que llegó.
    throw new TtlError("SECRET", `${env} no tiene una clave secreta válida (S…)`);
  }
  if (keypair.publicKey() !== account) throw new TtlError("SECRET", `la clave de ${env} es de la cuenta ${keypair.publicKey()} y el plan lo paga ${account}`);
  return keypair;
}

/** El código y la comisión cobrada de un `TransactionResult` en XDR base64. */
function resultOf(b64: string | undefined): { resultCode?: string | undefined; feeCharged?: string | undefined } {
  if (b64 === undefined) return {};
  try {
    const r = xdr.TransactionResult.fromXdr(b64, "base64");
    return { resultCode: r.result.type, feeCharged: r.feeCharged.toString() };
  } catch {
    return {};
  }
}

/** El plan y el texto de cada XDR, comprobados. Cualquier cosa que no cuadre es un `TtlError("PLAN")`. */
export async function loadPlan(dir: string): Promise<{ plan: PlanDocument; texts: string[] }> {
  const bad = (message: string): never => {
    throw new TtlError("PLAN", message);
  };
  const file = join(dir, "plan.json");
  let raw: unknown;
  try {
    raw = JSON.parse(await readFile(file, "utf8"));
  } catch (e) {
    return bad(`${file}: ${e instanceof SyntaxError ? `no es JSON (${e.message})` : `no se puede leer (${describeError(e)})`}`);
  }
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) return bad(`${file}: no es un objeto JSON`);
  const { planHash, ...body } = raw as Record<string, unknown>;
  if (body["schema"] !== PLAN_SCHEMA) bad(`${file}: no es del esquema ${PLAN_SCHEMA}`);
  const actual = sha256Hex(compactJson(body));
  if (planHash !== actual) bad(`${file}: el planHash no cuadra con el contenido (dice ${JSON.stringify(planHash ?? null)} y da ${actual}): se tocó después de generarlo`);

  const plan = raw as PlanDocument;
  const isInt = (v: unknown): boolean => Number.isSafeInteger(v);
  const isDigits = (v: unknown): boolean => typeof v === "string" && /^\d+$/.test(v);
  const shaped =
    typeof plan.network?.name === "string" &&
    typeof plan.network.passphrase === "string" &&
    StrKey.isValidEd25519PublicKey(String(plan.source?.account)) &&
    isDigits(plan.source.sequence) &&
    isInt(plan.ledger) &&
    isInt(plan.validity?.maxLedger) &&
    isInt(plan.target?.ledgers) &&
    isInt(plan.inclusionFee) &&
    Array.isArray(plan.transactions) &&
    Array.isArray(plan.entries);
  if (!shaped) bad(`${file}: le faltan campos del esquema ${PLAN_SCHEMA} o no tienen su forma`);
  const n = plan.transactions.length;
  plan.transactions.forEach((t, i) => {
    const name = `tx-${String(i + 1).padStart(3, "0")}.xdr`;
    if (t?.file !== name || typeof t.hash !== "string" || !isDigits(t.sequence) || !isDigits(t.fee) || !isDigits(t.resourceFee)) {
      bad(`${file}: la transacción ${i + 1} no tiene la forma del plan (su archivo es ${name})`);
    }
  });
  const keysOf = new Map<number, string[]>();
  for (const e of plan.entries) {
    if (typeof e?.key !== "string" || typeof e.contract !== "string" || typeof e.class !== "string" || !Array.isArray(e.args)) bad(`${file}: una entrada no tiene la forma del plan`);
    const t = e.transaction;
    if ((e.action === "extend") !== (t !== undefined)) bad(`${file}: ${entryLabel(e)} tiene la acción ${e.action} y ${t === undefined ? "ninguna transacción" : `la transacción ${t}`}`);
    if (t === undefined) continue;
    if (!Number.isSafeInteger(t) || t < 1 || t > n) bad(`${file}: ${entryLabel(e)} va en la transacción ${t}, que no existe`);
    keysOf.set(t, [...(keysOf.get(t) ?? []), e.key]);
  }

  let names: string[];
  try {
    names = await readdir(dir);
  } catch (e) {
    return bad(`${dir}: no se puede leer la carpeta del plan (${describeError(e)})`);
  }
  const expected = plan.transactions.map((t) => t.file);
  const present = names.filter((name) => /\.xdr$/i.test(name));
  const problems = [...expected.filter((f) => !present.includes(f)).map((f) => `falta ${f}`), ...present.filter((f) => !expected.includes(f)).map((f) => `sobra ${f}`)];
  if (problems.length > 0) bad(`${dir}: la carpeta no tiene los archivos del plan: ${problems.join("; ")}`);

  const texts: string[] = [];
  for (const [i, meta] of plan.transactions.entries()) {
    let text: string;
    try {
      text = (await readFile(join(dir, meta.file), "utf8")).trim();
    } catch (e) {
      return bad(`${meta.file}: no se puede leer (${describeError(e)})`);
    }
    checkTransaction(plan, i, text, keysOf.get(i + 1) ?? [], bad);
    texts.push(text);
  }
  return { plan, texts };
}

/** Un XDR del plan, contra lo que el plan dice de él. */
function checkTransaction(plan: PlanDocument, i: number, text: string, keys: string[], bad: (message: string) => never): void {
  const meta = plan.transactions[i] as PlanTransaction;
  const f = meta.file;
  let parsed: Transaction | FeeBumpTransaction;
  try {
    parsed = TransactionBuilder.fromXDR(text, plan.network.passphrase);
  } catch (e) {
    return bad(`${f}: no es un sobre de transacción en XDR base64 (${describeError(e)})`);
  }
  if (parsed instanceof FeeBumpTransaction) return bad(`${f}: es una fee bump; el plan lleva transacciones simples`);
  const tx = parsed;
  if (tx.signatures.length > 0) bad(`${f}: ya lleva firmas (${tx.signatures.length}); el plan va sin firmar y submit firma una sola vez`);
  const hash = Buffer.from(tx.hash()).toString("hex");
  if (hash !== meta.hash) bad(`${f}: el hash es ${hash} y el plan dice ${meta.hash}`);
  if (tx.source !== plan.source.account) bad(`${f}: la paga ${tx.source} y el plan, ${plan.source.account}`);
  const sequence = BigInt(plan.source.sequence) + BigInt(i + 1);
  if (tx.sequence !== sequence.toString() || meta.sequence !== tx.sequence) bad(`${f}: lleva la secuencia ${tx.sequence} y le toca la ${sequence}`);
  if (tx.memo.type !== "none") bad(`${f}: lleva memo (${tx.memo.type}) y el plan no lleva`);
  const [op, ...more] = tx.operations;
  if (op === undefined || more.length > 0 || op.type !== "extendFootprintTtl") return bad(`${f}: tiene que llevar una sola operación, extendFootprintTtl`);
  const extend = op as Operation.ExtendFootprintTTL;
  if (extend.extendTo !== plan.target.ledgers) bad(`${f}: extiende hasta ${extend.extendTo} ledgers y el objetivo del plan es ${plan.target.ledgers}`);
  if (extend.source !== undefined) bad(`${f}: la operación lleva su propia cuenta de origen (${extend.source})`);
  const envelope = tx.toEnvelope();
  const ext = envelope.type === "envelopeTypeTx" ? envelope.v1.tx.ext : undefined;
  if (ext?.type !== "sorobanData") return bad(`${f}: no lleva datos de Soroban`);
  const data = ext.sorobanData;
  const footprint = data.resources.footprint;
  const readOnly = footprint.readOnly.map((k) => k.toXdr("base64"));
  const assigned = new Set(keys);
  if (footprint.readWrite.length > 0 || readOnly.length !== keys.length || new Set(readOnly).size !== readOnly.length || readOnly.some((k) => !assigned.has(k))) {
    bad(`${f}: la huella de lectura no es la del plan (lleva ${readOnly.length} de lectura y ${footprint.readWrite.length} de escritura; el plan le asigna ${keys.length})`);
  }
  if (data.resourceFee.toString() !== meta.resourceFee || tx.fee !== meta.fee || BigInt(tx.fee) !== BigInt(plan.inclusionFee) + data.resourceFee) {
    bad(`${f}: la comisión es ${tx.fee} (${data.resourceFee} de recursos) y el plan dice ${meta.fee} (${plan.inclusionFee} de inclusión y ${meta.resourceFee} de recursos)`);
  }
  const bounds = tx.ledgerBounds;
  if (bounds?.minLedger !== 0 || bounds.maxLedger !== plan.validity.maxLedger) {
    bad(`${f}: vale ${bounds === undefined ? "sin límite de ledgers" : `de ${bounds.minLedger} a ${bounds.maxLedger}`} y el plan, antes del ${plan.validity.maxLedger}`);
  }
  // Lo demás (otras precondiciones, plazos): tiene que ser, byte a byte, el XDR que construye el plan.
  const rebuilt = buildExtension({
    source: plan.source.account,
    sequence: sequence - 1n,
    passphrase: plan.network.passphrase,
    keys: [],
    extendTo: plan.target.ledgers,
    maxLedger: plan.validity.maxLedger,
    fee: plan.inclusionFee,
    data,
  });
  if (rebuilt.toEnvelope().toXdr("base64") !== envelope.toXdr("base64")) bad(`${f}: no es el XDR que construye el plan con estos datos (lleva precondiciones o campos de más)`);
}

/** Escribe el resultado entero o nada: un temporal junto al destino que se renombra encima. */
export async function writeResult(path: string, text: string): Promise<void> {
  const tmp = join(dirname(path), `.${basename(path)}.tmp-${process.pid}-${randomBytes(4).toString("hex")}`);
  try {
    await writeFile(tmp, text, { encoding: "utf8", flag: "wx" });
    await renameDir(tmp, path);
  } catch (e) {
    await rm(tmp, { force: true }).catch(() => undefined);
    throw e;
  }
}

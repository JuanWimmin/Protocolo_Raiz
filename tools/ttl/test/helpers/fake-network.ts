/**
 * Una red falsa, en memoria, que se comporta como el RPC 30 en lo que la CLI de TTL usa:
 *
 *  - `getLedgerEntries` devuelve solo las entradas que existen, en otro orden que el pedido,
 *    con `liveUntilLedgerSeq`; una entrada archivada vuelve con su valor y con el
 *    `liveUntilLedgerSeq` vencido o en 0 (desalojada), como la wallet passkey medida el 4-oct;
 *    más de 200 claves en una llamada fallan, como en el de verdad;
 *  - los topes de la red son entradas `ConfigSetting`, como en la red;
 *  - `simulateTransaction` responde a `config()` con el valor que el test le da a cada
 *    contrato, y a una extensión de TTL con los recursos y una comisión de alquiler
 *    determinista. Rechaza la extensión si pasa de algún tope, si lleva una entrada que no
 *    existe o está archivada: así un troceo mal hecho no
 *    pasa por bueno. Como la red, no rechaza una comisión que no cabe en un u32: eso lo ve
 *    quien construye la transacción.
 *
 * Los tests pueden hacer fallar una llamada con `failWhen`.
 *
 * Para `submit`, la red falsa lleva también un libro: `sendTransaction` comprueba la firma, la
 * secuencia y los `ledgerBounds` como la red y deja la transacción pendiente; cada
 * `getTransaction` con algo en vuelo cierra un ledger y aplica, en orden, lo pendiente que aún vale. Una
 * extensión aplicada lleva cada entrada viva a, al menos, su ledger más `extendTo`; una
 * archivada no se extiende. Los tests pueden forzar la respuesta de un envío (`sendAs`), dejar
 * una transacción sin entrar nunca (`stalled`) o hacer que falle al aplicarse (`failing`).
 */
import { createHash } from "node:crypto";
import { Address, Keypair, type Operation, SorobanDataBuilder, StrKey, type Transaction, xdr, type rpc } from "@stellar/stellar-sdk";
import type { LedgerEntryRead, SendResult, SendStatus, TtlNetwork, TxStatus } from "../../src/network.ts";

export const TESTNET_PASSPHRASE = "Test SDF Network ; September 2015";

export interface FakeLimits {
  maxEntryTtl: number;
  minPersistentTtl: number;
  txMaxFootprintEntries: number;
  txMaxDiskReadEntries: number;
  txMaxDiskReadBytes: number;
  txMaxSizeBytes: number;
  ledgerCloseMs: number;
}

/** Los de testnet, leídos el 10-dic-2026 (Anexo C del plan). */
export const TESTNET_LIMITS: FakeLimits = {
  maxEntryTtl: 3_110_400,
  minPersistentTtl: 120_960,
  txMaxFootprintEntries: 400,
  txMaxDiskReadEntries: 200,
  txMaxDiskReadBytes: 200_000,
  txMaxSizeBytes: 132_096,
  ledgerCloseMs: 5_000,
};

/** Lo que se reserva para la firma de la cuenta que paga: una `DecoratedSignature`. */
export const SIGNATURE_BYTES = 72;

interface Stored {
  data: xdr.LedgerEntryData;
  /** Ausente en las entradas que no tienen TTL (cuentas, ajustes de la red). */
  liveUntil?: number | undefined;
  /** Desalojada: el RPC la devuelve con `liveUntilLedgerSeq` 0. */
  evicted?: boolean | undefined;
  lastModified: number;
}

export type FakeMethod = "getNetwork" | "getLedgerEntries" | "simulateTransaction" | "sendTransaction" | "getTransaction";

/** Una invocación simulada que no es `config()`: el contrato, la función, sus argumentos y quién la paga. */
export interface FakeInvocation {
  contract: string;
  fn: string;
  args: xdr.ScVal[];
  source: string;
}

/** Lo que responde su simulación: su huella, o un error. */
export type FakeInvokeResult = { readOnly?: xdr.LedgerKey[]; readWrite?: xdr.LedgerKey[] } | { error: string };

/** Una transacción que llegó a la red falsa. */
interface Sent {
  tx: Transaction;
  state: "pending" | "dropped" | "SUCCESS" | "FAILED";
  ledger?: number | undefined;
  feeCharged?: bigint | undefined;
}

/** El `TransactionResult` en XDR base64. */
function txResult(feeCharged: bigint, result: xdr.TransactionResultResult): string {
  return new xdr.TransactionResult({ feeCharged, result, ext: xdr.TransactionResultExt.v0() }).toXdr("base64");
}

function readOnlyOf(tx: Transaction): string[] {
  const envelope = tx.toEnvelope();
  const ext = envelope.type === "envelopeTypeTx" ? envelope.v1.tx.ext : undefined;
  return ext?.type === "sorobanData" ? ext.sorobanData.resources.footprint.readOnly.map(keyB64) : [];
}

export function sha256(text: string): Buffer {
  return createHash("sha256").update(text, "utf8").digest();
}

export function keyB64(key: xdr.LedgerKey): string {
  return key.toXdr("base64");
}

export class FakeNetwork implements TtlNetwork {
  passphrase = TESTNET_PASSPHRASE;
  latestLedger = 1_000_000;
  limits: FakeLimits = { ...TESTNET_LIMITS };
  /** Alquiler falso, en stroops por byte y por ledger que se extiende. */
  rentPerByteLedger = 0.01;
  readonly entries = new Map<string, Stored>();
  /** Lo que devuelve `config()` de cada contrato (C…). */
  readonly configs = new Map<string, xdr.ScVal>();
  readonly calls: Record<FakeMethod, number> = { getNetwork: 0, getLedgerEntries: 0, simulateTransaction: 0, sendTransaction: 0, getTransaction: 0 };
  /** Lo que llegó con `sendTransaction`, por hash. */
  readonly sent = new Map<string, Sent>();
  /** Cada envío, en orden: el hash, el sobre firmado y cuántas había pendientes al llegar. */
  readonly sendLog: { hash: string; envelope: string; inFlight: number }[] = [];
  /** Fuerza la respuesta de un envío, por hash y número de intento (desde 1). */
  sendAs: ((hash: string, attempt: number) => SendStatus | undefined) | undefined;
  /** Estas no entran nunca en un ledger. */
  readonly stalled = new Set<string>();
  /** Estas entran en un ledger y fallan. */
  readonly failing = new Set<string>();
  /** Las extensiones simuladas, en orden: cuántas claves y hasta dónde. */
  readonly extensions: { keys: string[]; extendTo: number }[] = [];
  /** Si devuelve algo, la llamada número `n` (desde 1) de `method` lo lanza. */
  failWhen: ((method: FakeMethod, n: number) => unknown) | undefined;
  /** La simulación de las invocaciones que no son `config()`; sin ella, fallan. */
  invoke: ((call: FakeInvocation) => FakeInvokeResult | undefined) | undefined;
  /** Las invocaciones simuladas (salvo `config()`), en orden. */
  readonly invocations: FakeInvocation[] = [];

  put(key: xdr.LedgerKey, data: xdr.LedgerEntryData, liveUntil?: number, options: { evicted?: boolean } = {}): void {
    this.entries.set(keyB64(key), { data, liveUntil, evicted: options.evicted, lastModified: this.latestLedger - 10 });
  }

  /** Cambia el TTL de una entrada que ya está. */
  setLiveUntil(key: xdr.LedgerKey, liveUntil: number, options: { evicted?: boolean } = {}): void {
    const stored = this.entries.get(keyB64(key));
    if (stored === undefined) throw new Error("la entrada no existe en la red falsa");
    stored.liveUntil = liveUntil;
    stored.evicted = options.evicted;
  }

  remove(key: xdr.LedgerKey): void {
    this.entries.delete(keyB64(key));
  }

  private count(method: FakeMethod): void {
    this.calls[method] += 1;
    const error = this.failWhen?.(method, this.calls[method]);
    if (error !== undefined) throw error;
  }

  async getNetwork(): Promise<{ passphrase: string }> {
    this.count("getNetwork");
    return { passphrase: this.passphrase };
  }

  async getLedgerEntries(keys: readonly xdr.LedgerKey[]): Promise<{ latestLedger: number; entries: LedgerEntryRead[] }> {
    this.count("getLedgerEntries");
    if (keys.length > 200) throw { code: -32602, message: "too many ledger keys requested (max 200)" };
    const settings = this.settings();
    const entries: LedgerEntryRead[] = [];
    for (const key of keys) {
      const b64 = keyB64(key);
      const stored = settings.get(b64) ?? this.entries.get(b64);
      if (stored === undefined) continue;
      const read: LedgerEntryRead = { key: b64, xdr: stored.data.toXdr("base64"), lastModifiedLedgerSeq: stored.lastModified };
      if (stored.liveUntil !== undefined) read.liveUntilLedgerSeq = stored.evicted === true ? 0 : stored.liveUntil;
      entries.push(read);
    }
    return { latestLedger: this.latestLedger, entries: entries.reverse() };
  }

  async simulateTransaction(tx: Transaction): Promise<rpc.Api.RawSimulateTransactionResponse> {
    this.count("simulateTransaction");
    const base = { id: "1", latestLedger: this.latestLedger };
    const op = tx.operations[0];
    if (tx.operations.length !== 1 || op === undefined) return { ...base, error: "una sola operación por transacción" };
    if (op.type === "invokeHostFunction") {
      const fn = op.func;
      if (fn.type !== "hostFunctionTypeInvokeContract") return { ...base, error: "solo invocaciones" };
      const contract = Address.fromScAddress(fn.invokeContract.contractAddress).toString();
      const name = fn.invokeContract.functionName.toString();
      const config = this.configs.get(contract);
      const exists = this.entries.has(keyB64(instanceKeyOf(contract)));
      const call: FakeInvocation = { contract, fn: name, args: [...fn.invokeContract.args], source: tx.source };
      if (name !== "config") this.invocations.push(call);
      const answer = exists ? this.invoke?.(call) : undefined;
      if (answer === undefined) {
        if (name !== "config" || config === undefined || !exists) return { ...base, error: "HostError: Error(WasmVm, MissingValue)" };
        return {
          ...base,
          results: [{ xdr: config.toXdr("base64"), auth: [] }],
          transactionData: new SorobanDataBuilder().setReadOnly([instanceKeyOf(contract)]).setResourceFee(100).build().toXdr("base64"),
          minResourceFee: "100",
        };
      }
      if ("error" in answer) return { ...base, error: answer.error };
      const data = new SorobanDataBuilder()
        .setReadOnly(answer.readOnly ?? [])
        .setReadWrite(answer.readWrite ?? [])
        .setResourceFee(100)
        .build();
      const result = name === "config" && config !== undefined ? config : xdr.ScVal.scvVoid();
      return { ...base, results: [{ xdr: result.toXdr("base64"), auth: [] }], transactionData: data.toXdr("base64"), minResourceFee: "100" };
    }
    if (op.type !== "extendFootprintTtl") return { ...base, error: `operación no prevista: ${op.type}` };
    const envelope = tx.toEnvelope();
    const ext = envelope.type === "envelopeTypeTx" ? envelope.v1.tx.ext : undefined;
    if (ext?.type !== "sorobanData") return { ...base, error: "la extensión no lleva datos de Soroban" };
    const footprint = ext.sorobanData.resources.footprint;
    if (footprint.readWrite.length > 0) return { ...base, error: "una extensión no escribe: readWrite tiene que estar vacía" };
    const keys = footprint.readOnly.map(keyB64);
    const l = this.limits;
    if (keys.length > l.txMaxFootprintEntries) return { ...base, error: `la huella tiene ${keys.length} entradas y el tope es ${l.txMaxFootprintEntries}` };
    if (keys.length > l.txMaxDiskReadEntries) return { ...base, error: `lee ${keys.length} entradas y el tope es ${l.txMaxDiskReadEntries}` };
    let bytes = 0;
    let rent = 0;
    for (const key of keys) {
      const stored = this.entries.get(key);
      if (stored === undefined) return { ...base, error: `la entrada ${key} no existe` };
      if (stored.liveUntil === undefined || stored.evicted === true || stored.liveUntil < this.latestLedger) {
        return { ...base, error: `la entrada ${key} está archivada` };
      }
      const size = stored.data.toXdr().length;
      bytes += size;
      const until = this.latestLedger + 1 + op.extendTo;
      if (until > stored.liveUntil) rent += Math.ceil((until - stored.liveUntil) * size * this.rentPerByteLedger) + 1_000;
    }
    if (bytes > l.txMaxDiskReadBytes) return { ...base, error: `lee ${bytes} B y el tope es ${l.txMaxDiskReadBytes}` };
    const size = tx.toEnvelope().toXdr().length + SIGNATURE_BYTES;
    if (size > l.txMaxSizeBytes) return { ...base, error: `la transacción firmada ocuparía ${size} B y el tope es ${l.txMaxSizeBytes}` };
    const fee = rent + 10 * size;
    this.extensions.push({ keys, extendTo: op.extendTo });
    const transactionData = new SorobanDataBuilder().setReadOnly(footprint.readOnly).setResources(0, 0, 0).setResourceFee(fee).build();
    return { ...base, transactionData: transactionData.toXdr("base64"), minResourceFee: String(fee) };
  }

  async sendTransaction(tx: Transaction): Promise<SendResult> {
    this.count("sendTransaction");
    const hash = Buffer.from(tx.hash()).toString("hex");
    const inFlight = [...this.sent.values()].filter((s) => s.state === "pending").length;
    this.sendLog.push({ hash, envelope: tx.toEnvelope().toXdr("base64"), inFlight });
    const attempt = this.sendLog.filter((s) => s.hash === hash).length;
    const base = { hash, latestLedger: this.latestLedger };
    const forced = this.sendAs?.(hash, attempt);
    if (forced === "TRY_AGAIN_LATER") return { ...base, status: forced };
    if (forced === "ERROR") return { ...base, status: forced, errorResultXdr: txResult(0n, xdr.TransactionResultResult.txInsufficientFee()) };
    if (this.sent.get(hash)?.state === "pending") return { ...base, status: "DUPLICATE" };
    const rejected = this.rejection(tx);
    if (rejected !== undefined) return { ...base, status: "ERROR", errorResultXdr: txResult(0n, rejected) };
    this.sent.set(hash, { tx, state: "pending" });
    return { ...base, status: forced ?? "PENDING" };
  }

  async getTransaction(hash: string): Promise<TxStatus> {
    this.count("getTransaction");
    // El tiempo pasa mientras se espera algo en vuelo: con algo pendiente, cada consulta cierra un ledger.
    if ([...this.sent.values()].some((s) => s.state === "pending")) this.closeLedger();
    const s = this.sent.get(hash);
    if (s === undefined || s.state === "pending" || s.state === "dropped") return { status: "NOT_FOUND", latestLedger: this.latestLedger };
    const result = s.state === "SUCCESS" ? xdr.TransactionResultResult.txSuccess([]) : xdr.TransactionResultResult.txFailed([]);
    return { status: s.state, latestLedger: this.latestLedger, ledger: s.ledger, resultXdr: txResult(s.feeCharged ?? 0n, result) };
  }

  /** Por qué la red rechazaría la transacción al enviarla, o nada. */
  private rejection(tx: Transaction): xdr.TransactionResultResult | undefined {
    const sequence = this.sequenceOf(tx.source);
    if (sequence === undefined) return xdr.TransactionResultResult.txNoAccount();
    const [signature] = tx.signatures;
    if (tx.signatures.length !== 1 || signature === undefined || !Keypair.fromPublicKey(tx.source).verify(tx.hash(), Buffer.from(signature.signature.value))) {
      return xdr.TransactionResultResult.txBadAuth();
    }
    if (BigInt(tx.sequence) !== sequence + 1n) return xdr.TransactionResultResult.txBadSeq();
    const max = Number(tx.ledgerBounds?.maxLedger ?? 0);
    if (max !== 0 && this.latestLedger + 1 >= max) return xdr.TransactionResultResult.txTooLate();
    return undefined;
  }

  /** Cierra un ledger: aplica, en orden de llegada, lo pendiente que aún vale. */
  closeLedger(): void {
    this.latestLedger += 1;
    for (const [hash, s] of this.sent) {
      if (s.state !== "pending" || this.stalled.has(hash)) continue;
      const { tx } = s;
      const max = Number(tx.ledgerBounds?.maxLedger ?? 0);
      const sequence = this.sequenceOf(tx.source);
      if ((max !== 0 && this.latestLedger >= max) || sequence === undefined || BigInt(tx.sequence) !== sequence + 1n) {
        s.state = "dropped";
        continue;
      }
      this.setSequence(tx.source, BigInt(tx.sequence));
      s.ledger = this.latestLedger;
      // Como la red, devuelve parte de la comisión de recursos que no se usó.
      s.feeCharged = BigInt(tx.fee) - 1_000n;
      if (this.failing.has(hash)) {
        s.state = "FAILED";
        continue;
      }
      s.state = "SUCCESS";
      const op = tx.operations[0] as Operation.ExtendFootprintTTL;
      for (const key of readOnlyOf(tx)) {
        const stored = this.entries.get(key);
        if (stored?.liveUntil === undefined || stored.evicted === true || stored.liveUntil < this.latestLedger) continue;
        stored.liveUntil = Math.max(stored.liveUntil, this.latestLedger + op.extendTo);
      }
    }
  }

  /** La secuencia de una cuenta de la red falsa. */
  sequenceOf(account: string): bigint | undefined {
    const stored = this.entries.get(keyB64(accountKeyOf(account)));
    const data = stored?.data;
    return data?.type === "account" ? data.account.seqNum : undefined;
  }

  /** Cambia la secuencia de una cuenta, como haría otra transacción suya. */
  setSequence(account: string, sequence: bigint): void {
    const key = keyB64(accountKeyOf(account));
    const stored = this.entries.get(key);
    if (stored?.data.type !== "account") throw new Error("la cuenta no existe en la red falsa");
    const a = stored.data.account;
    const entry = new xdr.AccountEntry({
      accountId: a.accountId,
      balance: a.balance,
      seqNum: sequence,
      numSubEntries: a.numSubEntries,
      inflationDest: a.inflationDest,
      flags: a.flags,
      homeDomain: a.homeDomain,
      thresholds: a.thresholds,
      signers: a.signers,
      ext: a.ext,
    });
    this.entries.set(key, { ...stored, data: xdr.LedgerEntryData.account(entry) });
  }

  /** Los topes de la red, como las entradas `ConfigSetting` que lee la CLI. */
  private settings(): Map<string, Stored> {
    const l = this.limits;
    const entry = (setting: xdr.ConfigSettingEntry): Stored => ({ data: xdr.LedgerEntryData.configSetting(setting), lastModified: 1 });
    const out = new Map<string, Stored>();
    out.set(
      keyB64(configSettingKey(xdr.ConfigSettingId.configSettingStateArchival)),
      entry(
        xdr.ConfigSettingEntry.configSettingStateArchival(
          new xdr.StateArchivalSettings({
            maxEntryTtl: l.maxEntryTtl,
            minTemporaryTtl: 720,
            minPersistentTtl: l.minPersistentTtl,
            persistentRentRateDenominator: 1215n,
            tempRentRateDenominator: 2430n,
            maxEntriesToArchive: 1000,
            liveSorobanStateSizeWindowSampleSize: 30,
            liveSorobanStateSizeWindowSamplePeriod: 64,
            evictionScanSize: 500_000,
            startingEvictionScanLevel: 7,
          }),
        ),
      ),
    );
    out.set(
      keyB64(configSettingKey(xdr.ConfigSettingId.configSettingContractLedgerCostV0)),
      entry(
        xdr.ConfigSettingEntry.configSettingContractLedgerCostV0(
          new xdr.ConfigSettingContractLedgerCostV0({
            ledgerMaxDiskReadEntries: 2000,
            ledgerMaxDiskReadBytes: 400_000,
            ledgerMaxWriteLedgerEntries: 2000,
            ledgerMaxWriteBytes: 297_000,
            txMaxDiskReadEntries: l.txMaxDiskReadEntries,
            txMaxDiskReadBytes: l.txMaxDiskReadBytes,
            txMaxWriteLedgerEntries: 200,
            txMaxWriteBytes: 132_096,
            feeDiskReadLedgerEntry: 781n,
            feeWriteLedgerEntry: 1250n,
            feeDiskRead1Kb: 223n,
            sorobanStateTargetSizeBytes: 7_000_000_000n,
            rentFee1KbSorobanStateSizeLow: -17_000n,
            rentFee1KbSorobanStateSizeHigh: 10_000n,
            sorobanStateRentFeeGrowthFactor: 5000,
          }),
        ),
      ),
    );
    out.set(
      keyB64(configSettingKey(xdr.ConfigSettingId.configSettingContractLedgerCostExtV0)),
      entry(
        xdr.ConfigSettingEntry.configSettingContractLedgerCostExtV0(
          new xdr.ConfigSettingContractLedgerCostExtV0({ txMaxFootprintEntries: l.txMaxFootprintEntries, feeWrite1Kb: 437n }),
        ),
      ),
    );
    out.set(
      keyB64(configSettingKey(xdr.ConfigSettingId.configSettingContractBandwidthV0)),
      entry(
        xdr.ConfigSettingEntry.configSettingContractBandwidthV0(
          new xdr.ConfigSettingContractBandwidthV0({ ledgerMaxTxsSizeBytes: 864_000, txMaxSizeBytes: l.txMaxSizeBytes, feeTxSize1Kb: 203n }),
        ),
      ),
    );
    out.set(
      keyB64(configSettingKey(xdr.ConfigSettingId.configSettingScpTiming)),
      entry(
        xdr.ConfigSettingEntry.configSettingScpTiming(
          new xdr.ConfigSettingScpTiming({
            ledgerTargetCloseTimeMilliseconds: l.ledgerCloseMs,
            nominationTimeoutInitialMilliseconds: 1000,
            nominationTimeoutIncrementMilliseconds: 1000,
            ballotTimeoutInitialMilliseconds: 1000,
            ballotTimeoutIncrementMilliseconds: 1000,
          }),
        ),
      ),
    );
    return out;
  }
}

export function accountKeyOf(account: string): xdr.LedgerKey {
  return xdr.LedgerKey.account(new xdr.LedgerKeyAccount({ accountId: xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(account)) }));
}

export function configSettingKey(id: xdr.ConfigSettingId): xdr.LedgerKey {
  return xdr.LedgerKey.configSetting(new xdr.LedgerKeyConfigSetting({ configSettingId: id }));
}

export function instanceKeyOf(contract: string): xdr.LedgerKey {
  return xdr.LedgerKey.contractData(
    new xdr.LedgerKeyContractData({
      contract: new Address(contract).toScAddress(),
      key: xdr.ScVal.scvLedgerKeyContractInstance(),
      durability: xdr.ContractDataDurability.persistent,
    }),
  );
}

/** Un ID de contrato (C…) determinista para un rótulo. */
export function contractIdFor(label: string): string {
  return StrKey.encodeContract(sha256(`raiz/ttl-test/${label}`));
}

/** Una cuenta (G…) determinista para un rótulo. */
export function accountFor(label: string): string {
  return StrKey.encodeEd25519PublicKey(sha256(`raiz/ttl-test/${label}`));
}

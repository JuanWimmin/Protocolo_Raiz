/**
 * Lo que la CLI necesita de la red, detrás de una interfaz pequeña: la implementación real es
 * `rpc.Server` del SDK; los tests usan una falsa en memoria (test/helpers/fake-network.ts).
 *
 * `check` y `plan` solo leen y simulan; `submit` es lo único que envía, y solo lo que ya trae
 * firmado: aquí no se firma nada. `getLedgerEntries` y
 * `simulateTransaction` se piden en crudo (`_getLedgerEntries`, `_simulateTransaction`): las
 * entradas llegan en XDR base64, tal como las devuelve el RPC.
 */
import { rpc, type Transaction, type xdr } from "@stellar/stellar-sdk";
import { describeError, TtlError } from "./errors.ts";

export interface LedgerEntryRead {
  /** La clave (`LedgerKey`) en XDR base64. */
  key: string;
  /** El valor (`LedgerEntryData`) en XDR base64. */
  xdr: string;
  lastModifiedLedgerSeq?: number | undefined;
  /** Ausente en las entradas sin TTL; 0 en una entrada desalojada. */
  liveUntilLedgerSeq?: number | undefined;
}

/** Lo que responde `sendTransaction`. */
export type SendStatus = "PENDING" | "DUPLICATE" | "TRY_AGAIN_LATER" | "ERROR";

export interface SendResult {
  status: SendStatus;
  hash: string;
  latestLedger: number;
  /** `TransactionResult` en XDR base64, solo con `ERROR`. */
  errorResultXdr?: string | undefined;
}

/** Lo que responde `getTransaction`. */
export interface TxStatus {
  status: "SUCCESS" | "FAILED" | "NOT_FOUND";
  latestLedger: number;
  ledger?: number | undefined;
  /** `TransactionResult` en XDR base64, con `SUCCESS` y `FAILED`. */
  resultXdr?: string | undefined;
}

export interface TtlNetwork {
  /** La frase de la red del RPC, para no leer ni planificar en otra red por error. */
  getNetwork(): Promise<{ passphrase: string }>;
  /** Las entradas que existen de entre las pedidas, en cualquier orden. Como mucho 200 claves. */
  getLedgerEntries(keys: readonly xdr.LedgerKey[]): Promise<{ latestLedger: number; entries: LedgerEntryRead[] }>;
  simulateTransaction(tx: Transaction): Promise<rpc.Api.RawSimulateTransactionResponse>;
  /** Solo `submit`: envía una transacción ya firmada. */
  sendTransaction(tx: Transaction): Promise<SendResult>;
  getTransaction(hash: string): Promise<TxStatus>;
}

/** El tope de claves de una llamada a `getLedgerEntries` que publica el RPC. */
export const MAX_KEYS_PER_READ = 200;

/** Tiempo máximo de cada llamada al RPC. */
export const RPC_TIMEOUT_MS = 60_000;

export function createStellarNetwork(url: string): TtlNetwork {
  const server = new rpc.Server(url, { allowHttp: new URL(url).protocol === "http:", timeout: RPC_TIMEOUT_MS });
  return {
    getNetwork: () => server.getNetwork(),
    async getLedgerEntries(keys) {
      const raw = await server._getLedgerEntries(...keys);
      return {
        latestLedger: raw.latestLedger,
        entries: (raw.entries ?? []).map((e) => ({
          key: e.key,
          xdr: e.xdr,
          lastModifiedLedgerSeq: e.lastModifiedLedgerSeq,
          liveUntilLedgerSeq: e.liveUntilLedgerSeq,
        })),
      };
    },
    simulateTransaction: (tx) => server._simulateTransaction(tx),
    async sendTransaction(tx) {
      const raw = await server._sendTransaction(tx);
      return { status: raw.status, hash: raw.hash, latestLedger: raw.latestLedger, errorResultXdr: raw.errorResultXdr };
    },
    async getTransaction(hash) {
      const raw = await server._getTransaction(hash);
      const status = String(raw.status) as TxStatus["status"];
      return { status, latestLedger: raw.latestLedger, ledger: raw.ledger, resultXdr: raw.resultXdr };
    },
  };
}

/** Lo leído de un lote de claves: por clave (XDR base64) y el último ledger que vio el RPC. */
export interface Reads {
  latestLedger: number;
  byKey: Map<string, LedgerEntryRead>;
}

/** Lee las claves en tandas de 200. Un fallo del RPC es un `TtlError("RPC")`. */
export async function readEntries(net: TtlNetwork, keys: readonly xdr.LedgerKey[]): Promise<Reads> {
  const byKey = new Map<string, LedgerEntryRead>();
  let latestLedger = 0;
  for (let i = 0; i < keys.length; i += MAX_KEYS_PER_READ) {
    const batch = keys.slice(i, i + MAX_KEYS_PER_READ);
    let got: Awaited<ReturnType<TtlNetwork["getLedgerEntries"]>>;
    try {
      got = await net.getLedgerEntries(batch);
    } catch (e) {
      throw new TtlError("RPC", `getLedgerEntries falló: ${describeError(e)}`);
    }
    latestLedger = Math.max(latestLedger, got.latestLedger);
    const asked = new Set(batch.map((k) => k.toXdr("base64")));
    for (const entry of got.entries) {
      if (!asked.has(entry.key)) throw new TtlError("RPC", `getLedgerEntries devolvió una clave que no se pidió: ${entry.key}`);
      byKey.set(entry.key, entry);
    }
  }
  return { latestLedger, byKey };
}

/** Llama al RPC y convierte su fallo en un `TtlError("RPC")` que dice qué llamada falló. */
export async function call<T>(what: string, run: () => Promise<T>): Promise<T> {
  try {
    return await run();
  } catch (e) {
    if (e instanceof TtlError) throw e;
    throw new TtlError("RPC", `${what} falló: ${describeError(e)}`);
  }
}

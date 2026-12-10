// Lo único que `deploy` necesita de la red, detrás de una interfaz pequeña: simular, enviar y
// esperar, leer entradas del ledger, friendbot y el faucet de Blend. `RpcNetwork` lo hace contra un
// RPC de Stellar con `rpc.Server` y `fetch`; los tests usan una red falsa en memoria.
import { rpc, xdr, type Transaction } from "@stellar/stellar-sdk";
import { resultCode } from "./chain.ts";

export type RawSimulation = rpc.Api.RawSimulateTransactionResponse;

/** Una transacción ya incluida en un ledger, con los campos tal como los devuelve `getTransaction`. */
export interface TxOutcome {
  readonly status: "SUCCESS" | "FAILED";
  readonly hash: string;
  readonly ledger: number;
  readonly createdAt: number;
  readonly envelopeXdr: string;
  readonly resultXdr: string;
  readonly resultMetaXdr: string;
}

/** La red no aceptó la transacción, pidió reintentar o no la confirmó a tiempo. */
export class SubmitError extends Error {
  readonly code: string;
  readonly hash: string;

  constructor(message: string, code: string, hash: string) {
    super(message);
    this.name = "SubmitError";
    this.code = code;
    this.hash = hash;
  }
}

export interface LedgerEntryRead {
  readonly key: xdr.LedgerKey;
  readonly data: xdr.LedgerEntryData;
  readonly liveUntilLedgerSeq: number | null;
}

export interface Network {
  /** `simulateTransaction` tal cual (sin interpretar). */
  simulate(tx: Transaction): Promise<RawSimulation>;
  /**
   * Envía la transacción y espera a que entre en un ledger. Devuelve SUCCESS o FAILED; lanza
   * `SubmitError` si la red la rechaza, si pide reintentar o si no se confirma antes del plazo.
   * No reintenta nada.
   */
  submit(tx: Transaction): Promise<TxOutcome>;
  getLedgerEntries(keys: readonly xdr.LedgerKey[]): Promise<{ latestLedger: number; entries: LedgerEntryRead[] }>;
  /** Crea y fondea la cuenta con friendbot. */
  friendbot(address: string): Promise<void>;
  /** Pide al faucet de Blend la transacción que fondea la cuenta; devuelve el texto de la respuesta. */
  faucet(address: string): Promise<string>;
}

export interface RpcNetworkOptions {
  readonly rpcUrl: string;
  readonly friendbotUrl: string;
  readonly faucetUrl: string;
  /** Plazo para que una transacción enviada entre en un ledger (180 s si no se da). */
  readonly confirmTimeoutMs?: number;
  readonly pollIntervalMs?: number;
  /** Plazo de cada petición al RPC, a friendbot y al faucet (30 s si no se da). */
  readonly requestTimeoutMs?: number;
}

const DEFAULT_CONFIRM_TIMEOUT_MS = 180_000;
const DEFAULT_POLL_INTERVAL_MS = 2_000;
const DEFAULT_REQUEST_TIMEOUT_MS = 30_000;

function isLocalHttp(url: string): boolean {
  const parsed = new URL(url);
  return parsed.protocol === "http:" && (parsed.hostname === "127.0.0.1" || parsed.hostname === "localhost");
}

function delay(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/** Milisegundos como segundos para un mensaje: 800 → "0,8"; 30 000 → "30". */
function seconds(ms: number): string {
  return String(ms / 1000).replace(".", ",");
}

function reason(error: unknown): string {
  return snippet(error instanceof Error ? error.message : String(error));
}

const TIMED_OUT = Symbol("plazo agotado");

/** Lo que da `promise` si llega antes de `ms`; si no, TIMED_OUT. Si `promise` rechaza, rechaza igual. */
async function before<T>(promise: Promise<T>, ms: number): Promise<T | typeof TIMED_OUT> {
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    return await Promise.race([promise, new Promise<typeof TIMED_OUT>((resolve) => (timer = setTimeout(() => resolve(TIMED_OUT), ms)))]);
  } finally {
    clearTimeout(timer);
  }
}

function isTimeout(error: unknown): boolean {
  return error instanceof Error && (error.name === "TimeoutError" || error.name === "AbortError");
}

/** Texto corto y de una línea para un mensaje de error a partir de una respuesta remota. */
export function snippet(text: string, max = 120): string {
  const flat = text.replace(/[^\x20-\x7e]+/g, " ").trim();
  return flat.length > max ? `${flat.slice(0, max)}…` : flat;
}

export class RpcNetwork implements Network {
  private readonly server: rpc.Server;
  private readonly options: RpcNetworkOptions;

  constructor(options: RpcNetworkOptions) {
    for (const url of [options.rpcUrl, options.friendbotUrl, options.faucetUrl]) {
      const parsed = new URL(url);
      if (parsed.protocol !== "https:" && !isLocalHttp(url)) {
        throw new Error(`${url}: solo https (o http a 127.0.0.1 o localhost)`);
      }
    }
    this.options = options;
    // Cada petición al RPC tiene su plazo: sin él, una respuesta que no llega deja a deploy esperando
    // hasta que el job agota su tiempo.
    this.server = new rpc.Server(options.rpcUrl, { allowHttp: isLocalHttp(options.rpcUrl), timeout: this.requestTimeout() });
  }

  private requestTimeout(): number {
    return this.options.requestTimeoutMs ?? DEFAULT_REQUEST_TIMEOUT_MS;
  }

  simulate(tx: Transaction): Promise<RawSimulation> {
    return this.server._simulateTransaction(tx);
  }

  async submit(tx: Transaction): Promise<TxOutcome> {
    // Si sendTransaction no contesta (o contesta un error HTTP), la transacción pudo llegar o no: no
    // se reintenta, y el mensaje lleva el hash firmado para consultarlo.
    const signed = Buffer.from(tx.hash()).toString("hex");
    let sent: rpc.Api.RawSendTransactionResponse;
    try {
      sent = await this.server._sendTransaction(tx);
    } catch (error) {
      throw new SubmitError(
        `sendTransaction no respondió para la transacción ${signed} (${reason(error)}); puede que haya llegado a la red: no se reintenta, consulta ese hash`,
        "SIN_RESPUESTA",
        signed,
      );
    }
    const hash = sent.hash;
    if (sent.status === "ERROR") {
      const code = sent.errorResultXdr === undefined ? "ERROR" : resultCode(xdr.TransactionResult.fromXdr(sent.errorResultXdr, "base64"));
      throw new SubmitError(`la red rechazó la transacción ${hash}: ${code}`, code, hash);
    }
    if (sent.status !== "PENDING") {
      throw new SubmitError(`la red respondió ${sent.status} a la transacción ${hash}; no se reintenta`, sent.status, hash);
    }
    // Se pregunta hasta el plazo, y cada consulta acaba antes de él aunque el RPC no conteste. Una
    // consulta que falla no corta la espera: se recuerda su motivo y se vuelve a preguntar.
    const timeout = this.options.confirmTimeoutMs ?? DEFAULT_CONFIRM_TIMEOUT_MS;
    const interval = this.options.pollIntervalMs ?? DEFAULT_POLL_INTERVAL_MS;
    const deadline = Date.now() + timeout;
    let lastError: string | null = null;
    for (;;) {
      const remaining = deadline - Date.now();
      if (remaining <= 0) {
        throw new SubmitError(
          `la transacción ${hash} no entró en un ledger en ${seconds(timeout)} s (caducó o sigue pendiente${lastError === null ? "" : `; la última consulta falló: ${lastError}`}); no se reintenta`,
          "SIN_CONFIRMAR",
          hash,
        );
      }
      let got: rpc.Api.RawGetTransactionResponse | typeof TIMED_OUT;
      try {
        got = await before(this.server._getTransaction(hash), remaining);
      } catch (error) {
        lastError = reason(error);
        await delay(Math.max(0, Math.min(interval, deadline - Date.now())));
        continue;
      }
      if (got === TIMED_OUT) continue;
      if (got.status === "SUCCESS" || got.status === "FAILED") {
        if (
          got.ledger === undefined ||
          got.createdAt === undefined ||
          got.envelopeXdr === undefined ||
          got.resultXdr === undefined ||
          got.resultMetaXdr === undefined
        ) {
          throw new SubmitError(`getTransaction devolvió ${hash} sin sobre, resultado o metadatos`, "INCOMPLETO", hash);
        }
        return {
          status: got.status,
          hash,
          ledger: got.ledger,
          createdAt: Number(got.createdAt),
          envelopeXdr: got.envelopeXdr,
          resultXdr: got.resultXdr,
          resultMetaXdr: got.resultMetaXdr,
        };
      }
      await delay(Math.max(0, Math.min(interval, deadline - Date.now())));
    }
  }

  async getLedgerEntries(keys: readonly xdr.LedgerKey[]): Promise<{ latestLedger: number; entries: LedgerEntryRead[] }> {
    const raw = await this.server._getLedgerEntries(...keys);
    return {
      latestLedger: raw.latestLedger,
      entries: (raw.entries ?? []).map((e) => ({
        key: xdr.LedgerKey.fromXdr(e.key, "base64"),
        data: xdr.LedgerEntryData.fromXdr(e.xdr, "base64"),
        liveUntilLedgerSeq: e.liveUntilLedgerSeq ?? null,
      })),
    };
  }

  async friendbot(address: string): Promise<void> {
    const url = new URL(this.options.friendbotUrl);
    url.searchParams.set("addr", address);
    const { status, ok, text } = await this.get(url, "friendbot", address);
    if (!ok) throw new Error(`friendbot respondió ${status} para ${address}: ${snippet(text)}`);
  }

  async faucet(address: string): Promise<string> {
    const url = new URL(this.options.faucetUrl);
    url.searchParams.set("userId", address);
    const { status, ok, text } = await this.get(url, "el faucet", address);
    if (!ok) throw new Error(`el faucet respondió ${status} para ${address}: ${snippet(text)}`);
    return text;
  }

  /** Un GET con plazo, cuerpo incluido. `who` va en el mensaje: "friendbot", "el faucet". */
  private async get(url: URL, who: string, address: string): Promise<{ status: number; ok: boolean; text: string }> {
    const ms = this.requestTimeout();
    try {
      const response = await fetch(url, { signal: AbortSignal.timeout(ms) });
      return { status: response.status, ok: response.ok, text: await response.text() };
    } catch (error) {
      if (isTimeout(error)) throw new Error(`${who} no respondió en ${seconds(ms)} s para ${address}`);
      throw error;
    }
  }
}

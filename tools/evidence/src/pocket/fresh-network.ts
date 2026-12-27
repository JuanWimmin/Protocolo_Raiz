// Una red que no vuelve atrás y aguanta un corte. El RPC público son varios nodos, y uno que vaya un
// ledger por detrás leería la secuencia de una cuenta, o el estado del bolsillo, de antes de la última
// transacción. Se recuerda el ledger más alto visto y la lectura se repite mientras falle o conteste
// un nodo más atrasado. Un envío solo se repite si la red no llegó a aceptarlo.
import type { Transaction, xdr } from "@stellar/stellar-sdk";
import { SubmitError, type LedgerEntryRead, type Network, type RawSimulation, type TxOutcome } from "../network.ts";
import { accountKey } from "../session.ts";

export type Sleep = (ms: number) => Promise<void>;

const POLL_MS = 2_000;
const READ_ATTEMPTS = 30;
const SEND_ATTEMPTS = 5;
/** Rechazos de antes de la cola: el nodo está ocupado o aún no vio la transacción anterior de esa cuenta. */
const NOT_QUEUED = ["TRY_AGAIN_LATER", "txBadSeq", "txNoAccount"];

/** Repite `read` hasta que `ready`, con una pausa entre intentos; al agotarlos, lanza `problem`. */
export async function poll<T>(read: () => Promise<T>, ready: (value: T) => boolean, sleep: Sleep, attempts: number, problem: (last: T) => string): Promise<T> {
  for (let attempt = 1; ; attempt++) {
    const value = await read();
    if (ready(value)) return value;
    if (attempt === attempts) throw new Error(problem(value));
    await sleep(POLL_MS);
  }
}

export class FreshNetwork implements Network {
  private readonly inner: Network;
  private readonly sleep: Sleep;
  private newest = 0;

  constructor(inner: Network, sleep: Sleep) {
    this.inner = inner;
    this.sleep = sleep;
  }

  private async fresh<T extends { readonly latestLedger: number; readonly error?: string }>(read: () => Promise<T>): Promise<T> {
    for (let attempt = 1; ; attempt++) {
      let problem: string;
      try {
        const got = await read();
        if (got.latestLedger >= this.newest) {
          this.newest = got.latestLedger;
          return got;
        }
        // Una simulación que falla antes de leer el ledger contesta con el 0.
        problem = got.error === undefined ? `el RPC sigue en el ledger ${got.latestLedger} y ya se vio el ${this.newest}` : `la simulación falló: ${got.error}`;
      } catch (error) {
        problem = `el RPC no contesta: ${(error as Error).message}`;
      }
      if (attempt === READ_ATTEMPTS) throw new Error(problem);
      await this.sleep(POLL_MS);
    }
  }

  simulate(tx: Transaction): Promise<RawSimulation> {
    return this.fresh(() => this.inner.simulate(tx));
  }

  getLedgerEntries(keys: readonly xdr.LedgerKey[]): Promise<{ latestLedger: number; entries: LedgerEntryRead[] }> {
    return this.fresh(() => this.inner.getLedgerEntries(keys));
  }

  /** La misma transacción firmada no puede aplicarse dos veces: su secuencia solo vale una. */
  async submit(tx: Transaction): Promise<TxOutcome> {
    for (let attempt = 1; ; attempt++) {
      try {
        const outcome = await this.inner.submit(tx);
        this.newest = Math.max(this.newest, outcome.ledger);
        return outcome;
      } catch (error) {
        if (!(error instanceof SubmitError) || !NOT_QUEUED.includes(error.code) || attempt === SEND_ATTEMPTS) throw error;
        await this.sleep(POLL_MS);
      }
    }
  }

  /** Crea la cuenta y espera a que el RPC la vea. */
  async friendbot(address: string): Promise<void> {
    await this.inner.friendbot(address);
    await poll(
      () => this.getLedgerEntries([accountKey(address)]),
      (read) => read.entries.length > 0,
      this.sleep,
      READ_ATTEMPTS,
      () => `friendbot creó la cuenta ${address} y el RPC sigue sin verla`,
    );
  }

  faucet(address: string): Promise<string> {
    return this.inner.faucet(address);
  }
}

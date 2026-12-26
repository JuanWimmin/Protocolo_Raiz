// Una red que no vuelve atrás. El RPC público son varios nodos, y uno que vaya un ledger por detrás
// leería la secuencia de una cuenta, o el estado del bolsillo, de antes de la última transacción. Se
// recuerda el ledger más alto visto y se repite la lectura mientras conteste un nodo más atrasado.
// Es lo único que se repite: un envío que falla detiene el despliegue.
import type { Transaction, xdr } from "@stellar/stellar-sdk";
import type { LedgerEntryRead, Network, RawSimulation, TxOutcome } from "../network.ts";
import { accountKey } from "../session.ts";

export type Sleep = (ms: number) => Promise<void>;

const POLL_MS = 2_000;
const LAG_ATTEMPTS = 30;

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

  private async fresh<T extends { readonly latestLedger: number }>(read: () => Promise<T>): Promise<T> {
    const value = await poll(
      read,
      (got) => got.latestLedger >= this.newest,
      this.sleep,
      LAG_ATTEMPTS,
      (got) => `el RPC sigue en el ledger ${got.latestLedger} y ya se vio el ${this.newest}`,
    );
    this.newest = value.latestLedger;
    return value;
  }

  simulate(tx: Transaction): Promise<RawSimulation> {
    return this.fresh(() => this.inner.simulate(tx));
  }

  getLedgerEntries(keys: readonly xdr.LedgerKey[]): Promise<{ latestLedger: number; entries: LedgerEntryRead[] }> {
    return this.fresh(() => this.inner.getLedgerEntries(keys));
  }

  async submit(tx: Transaction): Promise<TxOutcome> {
    const outcome = await this.inner.submit(tx);
    this.newest = Math.max(this.newest, outcome.ledger);
    return outcome;
  }

  /** Crea la cuenta y espera a que el RPC la vea. */
  async friendbot(address: string): Promise<void> {
    await this.inner.friendbot(address);
    await poll(
      () => this.getLedgerEntries([accountKey(address)]),
      (read) => read.entries.length > 0,
      this.sleep,
      LAG_ATTEMPTS,
      () => `friendbot creó la cuenta ${address} y el RPC sigue sin verla`,
    );
  }

  faucet(address: string): Promise<string> {
    return this.inner.faucet(address);
  }
}

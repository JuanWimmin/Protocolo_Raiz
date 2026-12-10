/**
 * Un RPC falso, en memoria, que se comporta como `getEvents` del RPC 30:
 *
 *  - la primera página se pide por ledger y las demás por cursor, nunca las
 *    dos cosas a la vez;
 *  - recorre como mucho `scanLimit` ledgers por llamada (10.000 en el de
 *    verdad) y devuelve un cursor aunque la página venga vacía: el id del
 *    último evento si la página se llenó, el final del último ledger recorrido
 *    si no;
 *  - un ledger de inicio o un cursor fuera de lo que conserva hace fallar la
 *    llamada con el objeto de error de JSON-RPC, como lo relanza el SDK;
 *  - aplica los filtros de contrato, tipo y temas (`*` y `**`), salvo que el
 *    test pida un RPC que no filtra.
 *
 * Los tests pueden hacer fallar una llamada o retocar una respuesta.
 */
import { createHash } from "node:crypto";
import type { rpc } from "@stellar/stellar-sdk";
import type { GetEventsRequest, MetricRpc, RawGetEventsResponse, RpcHealth } from "../../src/rpc.ts";

export const TESTNET_PASSPHRASE = "Test SDF Network ; September 2015";

export interface ChainEvent {
  ledger: number;
  /** El orden de la transacción en el ledger (`transactionIndex`). */
  tx: number;
  op?: number;
  /** El índice del evento: los 10 últimos dígitos del id. */
  index: number;
  txHash: string;
  contractId: string;
  /** "contract" si no se dice. */
  type?: string;
  topic: string[];
  value: string;
  inSuccessfulContractCall?: boolean;
}

export function eventId(ledger: number, tx: number, op: number, index: number): string {
  const toid = (BigInt(ledger) << 32n) | (BigInt(tx) << 12n) | BigInt(op);
  return `${toid.toString().padStart(19, "0")}-${String(index).padStart(10, "0")}`;
}

/** El cursor que devuelve el RPC cuando una página no se llena: el final de ese ledger. */
export function endOfLedger(ledger: number): string {
  const toid = (BigInt(ledger) << 32n) | 0xffff_ffffn;
  return `${toid.toString().padStart(19, "0")}-4294967295`;
}

export function idOf(event: ChainEvent): string {
  return eventId(event.ledger, event.tx, event.op ?? 0, event.index);
}

export function txHashFor(label: string): string {
  return createHash("sha256").update(label).digest("hex");
}

export function rpcError(code: number, message: string): { code: number; message: string } {
  return { code, message };
}

function ledgerOf(cursor: string): number | undefined {
  const match = /^(\d{19})-\d{10}$/.exec(cursor);
  return match === null ? undefined : Number(BigInt(match[1] as string) >> 32n);
}

const closedAt = (ledger: number) => new Date((1_790_000_000 + ledger * 5) * 1000).toISOString().replace(".000Z", "Z");

function topicMatches(filter: readonly string[], topic: readonly string[]): boolean {
  for (const [i, segment] of filter.entries()) {
    if (segment === "**") return i === filter.length - 1;
    if (i >= topic.length) return false;
    if (segment !== "*" && segment !== topic[i]) return false;
  }
  return filter.length === topic.length;
}

function matches(event: ChainEvent, filters: readonly rpc.Api.EventFilter[]): boolean {
  if (filters.length === 0) return true;
  return filters.some(
    (f) =>
      (f.type === undefined || f.type === (event.type ?? "contract")) &&
      (f.contractIds === undefined || f.contractIds.length === 0 || f.contractIds.includes(event.contractId)) &&
      (f.topics === undefined || f.topics.length === 0 || f.topics.some((t) => topicMatches(t, event.topic))),
  );
}

export function toRawEvent(event: ChainEvent): rpc.Api.RawEventResponse {
  return {
    type: (event.type ?? "contract") as rpc.Api.EventType,
    ledger: event.ledger,
    ledgerClosedAt: closedAt(event.ledger),
    contractId: event.contractId,
    id: idOf(event),
    operationIndex: event.op ?? 0,
    transactionIndex: event.tx,
    txHash: event.txHash,
    topic: [...event.topic],
    value: event.value,
    ...(event.inSuccessfulContractCall === undefined ? {} : { inSuccessfulContractCall: event.inSuccessfulContractCall }),
  };
}

export interface FakeRpcOptions {
  events?: ChainEvent[];
  oldestLedger: number;
  latestLedger: number;
  passphrase?: string;
  scanLimit?: number;
  applyFilters?: boolean;
}

export class FakeRpc implements MetricRpc {
  oldestLedger: number;
  latestLedger: number;
  passphrase: string;
  scanLimit: number;
  applyFilters: boolean;
  events: ChainEvent[];
  readonly requests: GetEventsRequest[] = [];
  healthCalls = 0;
  /** Antes de servir cada getEvents (llamadas desde 1): si devuelve algo, eso se lanza. */
  failGetEvents: ((call: number, request: GetEventsRequest) => unknown) | undefined;
  /** Retoca la respuesta antes de devolverla. */
  alterResponse: ((call: number, response: RawGetEventsResponse) => RawGetEventsResponse) | undefined;
  /** Antes de responder cada getHealth (llamadas desde 1). */
  onHealth: ((call: number) => void) | undefined;

  constructor(options: FakeRpcOptions) {
    this.events = options.events ?? [];
    this.oldestLedger = options.oldestLedger;
    this.latestLedger = options.latestLedger;
    this.passphrase = options.passphrase ?? TESTNET_PASSPHRASE;
    this.scanLimit = options.scanLimit ?? 10_000;
    this.applyFilters = options.applyFilters ?? true;
  }

  async getNetwork(): Promise<{ passphrase: string }> {
    return { passphrase: this.passphrase };
  }

  async getHealth(): Promise<RpcHealth> {
    this.healthCalls += 1;
    this.onHealth?.(this.healthCalls);
    return { oldestLedger: this.oldestLedger, latestLedger: this.latestLedger, ledgerRetentionWindow: this.latestLedger - this.oldestLedger + 1 };
  }

  async getEvents(request: GetEventsRequest): Promise<RawGetEventsResponse> {
    this.requests.push(structuredClone(request));
    const call = this.requests.length;
    const failure = this.failGetEvents?.(call, request);
    if (failure !== undefined) throw failure;

    const cursor = request.cursor;
    if (cursor !== undefined && (request.startLedger !== undefined || request.endLedger !== undefined)) {
      throw rpcError(-32602, "ledger ranges and cursor cannot both be set");
    }
    const start = cursor === undefined ? request.startLedger : ledgerOf(cursor);
    if (start === undefined || start < this.oldestLedger || start > this.latestLedger) {
      throw rpcError(-32600, `startLedger must be within the ledger range: ${this.oldestLedger} - ${this.latestLedger}`);
    }
    let end = Math.min(start + this.scanLimit, this.latestLedger + 1);
    if (cursor === undefined && request.endLedger !== undefined) end = Math.min(end, request.endLedger);
    const limit = request.limit ?? 100;
    const page = [...this.events]
      .sort((a, b) => (idOf(a) < idOf(b) ? -1 : idOf(a) > idOf(b) ? 1 : 0))
      .filter((e) => e.ledger >= start && e.ledger < end)
      .filter((e) => cursor === undefined || idOf(e) > cursor)
      .filter((e) => !this.applyFilters || matches(e, request.filters))
      .slice(0, limit);
    const last = page.at(-1);
    const response: RawGetEventsResponse = {
      events: page.map(toRawEvent),
      cursor: page.length === limit && last !== undefined ? idOf(last) : endOfLedger(end - 1),
      latestLedger: this.latestLedger,
      oldestLedger: this.oldestLedger,
      latestLedgerCloseTime: String(1_790_000_000 + this.latestLedger * 5),
      oldestLedgerCloseTime: String(1_790_000_000 + this.oldestLedger * 5),
    };
    return this.alterResponse?.(call, response) ?? response;
  }
}

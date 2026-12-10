/**
 * Lo que la métrica necesita del RPC de Stellar, detrás de una interfaz
 * pequeña: la implementación real es `rpc.Server` del SDK; los tests usan una
 * falsa en memoria (test/helpers/fake-rpc.ts).
 *
 * `getEvents` se pide en crudo (`_getEvents` del SDK): temas y datos en XDR
 * base64, tal como los devuelve el RPC, que es lo que se archiva. Solo lee: no
 * hay nada aquí que firme o envíe una transacción.
 */
import { rpc } from "@stellar/stellar-sdk";

export type GetEventsRequest = rpc.Api.GetEventsRequest;
export type RawGetEventsResponse = rpc.Api.RawGetEventsResponse;

export interface RpcHealth {
  latestLedger: number;
  oldestLedger: number;
  ledgerRetentionWindow?: number | undefined;
}

export interface MetricRpc {
  /** La frase de la red del RPC, para no leer otra red por error. */
  getNetwork(): Promise<{ passphrase: string }>;
  /** Qué rango de ledgers conserva el RPC ahora mismo. */
  getHealth(): Promise<RpcHealth>;
  /** Una página de eventos, cruda. */
  getEvents(request: GetEventsRequest): Promise<RawGetEventsResponse>;
}

/** Tiempo máximo de cada llamada al RPC. */
export const RPC_TIMEOUT_MS = 60_000;

export function createStellarRpc(url: string): MetricRpc {
  const server = new rpc.Server(url, { allowHttp: new URL(url).protocol === "http:", timeout: RPC_TIMEOUT_MS });
  return {
    getNetwork: () => server.getNetwork(),
    getHealth: () => server.getHealth(),
    getEvents: (request) => server._getEvents(request),
  };
}

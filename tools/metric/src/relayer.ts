/**
 * Cliente pequeño y aislado de `GET /v1/metrics/contribution` del relayer
 * (plan 8, R6). La forma de la respuesta la fija el relayer 0.5.0, que todavía
 * no existe; este cliente se escribe contra la forma acordada:
 *
 *   { fromLedger, toLedger, total, contributing, complete }
 *
 * Si el relayer 0.5.0 sale con otra forma, cambia este archivo y nada más.
 */
import { MetricError } from "./errors.ts";

export interface RelayerContribution {
  fromLedger: number;
  toLedger: number;
  total: number;
  contributing: number;
  /** `false` si al índice del relayer le falta algo de ese rango. */
  complete: boolean;
}

export interface RelayerMetrics {
  contribution(fromLedger: number, toLedger: number): Promise<RelayerContribution>;
}

export const RELAYER_TIMEOUT_MS = 30_000;

function isCount(n: unknown): n is number {
  return typeof n === "number" && Number.isSafeInteger(n) && n >= 0;
}

/** La URL de la consulta. Respeta una ruta base (`https://host/relayer/`). */
export function contributionUrl(baseUrl: string, fromLedger: number, toLedger: number): URL {
  const base = new URL(baseUrl.endsWith("/") ? baseUrl : `${baseUrl}/`);
  const url = new URL("v1/metrics/contribution", base);
  url.searchParams.set("fromLedger", String(fromLedger));
  url.searchParams.set("toLedger", String(toLedger));
  return url;
}

export function createRelayerClient(baseUrl: string, fetchImpl: typeof fetch = fetch): RelayerMetrics {
  return {
    async contribution(fromLedger, toLedger) {
      const url = contributionUrl(baseUrl, fromLedger, toLedger);
      let response: Response;
      try {
        response = await fetchImpl(url, { headers: { accept: "application/json" }, signal: AbortSignal.timeout(RELAYER_TIMEOUT_MS) });
      } catch (e) {
        throw new MetricError("RELAYER", `no se pudo consultar ${url.href}: ${(e as Error).message}`);
      }
      const text = await response.text();
      if (!response.ok) {
        throw new MetricError("RELAYER", `${url.href} respondió ${response.status}: ${text.slice(0, 300)}`);
      }
      let body: unknown;
      try {
        body = JSON.parse(text);
      } catch {
        throw new MetricError("RELAYER", `${url.href} no respondió JSON: ${text.slice(0, 300)}`);
      }
      const b = (typeof body === "object" && body !== null ? body : {}) as Record<string, unknown>;
      if (!isCount(b.fromLedger) || !isCount(b.toLedger) || !isCount(b.total) || !isCount(b.contributing) || typeof b.complete !== "boolean") {
        throw new MetricError(
          "RELAYER",
          `la respuesta de ${url.href} no tiene la forma { fromLedger, toLedger, total, contributing, complete }: ${text.slice(0, 300)}`,
        );
      }
      return { fromLedger: b.fromLedger, toLedger: b.toLedger, total: b.total, contributing: b.contributing, complete: b.complete };
    },
  };
}

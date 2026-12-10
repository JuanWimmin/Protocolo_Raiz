/**
 * Hablar con el relayer: su origen, las peticiones y el sobre de sus respuestas. Con las mismas
 * cautelas que la CLI de invitaciones del relayer (src/cli/invites.ts de raiz-relayer): https,
 * salvo en esta misma máquina; solo el origen, sin ruta, usuario ni parámetros; sin seguir
 * redirecciones (una petición firmada no se reenvía a donde diga la respuesta); y con un tope de
 * tiempo por petición.
 *
 * Ningún mensaje repite la URL que se leyó: podría llevar algo que no debe salir en un log.
 */
import { SeedError } from "./errors.ts";

export const HEALTH_PATH = "/v1/health";
export const TERRITORIES_PATH = "/v1/operator/territories";
export const REGISTER_MERCHANT_PATH = "/v1/register-merchant";
export const LOOPBACK_HOSTS = ["localhost", "127.0.0.1", "[::1]"];
/**
 * Tope de cada petición. Más que JOB_TIMEOUT_MS del relayer (90 s por defecto): un registro espera
 * a su transacción hasta ese tope y, si no llega, el relayer responde 503 TX_TIMEOUT.
 */
export const REQUEST_TIMEOUT_MS = 120_000;

export type Fetch = (input: string, init: RequestInit) => Promise<Response>;

export type Reply =
  /** No llegó respuesta (red caída, corte, tiempo agotado): no se sabe si la petición se atendió. */
  | { answered: false; why: string }
  | { answered: true; status: number; body: unknown; retryAfter: string | null; date: string | null };

export type RelayerFailure = { code: string; message: string; details: Record<string, unknown> };

const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);

/** El origen del relayer a partir de RAIZ_RELAYER_URL. */
export function relayerOrigin(text: string): string {
  let url: URL;
  try {
    url = new URL(text);
  } catch {
    throw new SeedError("USAGE", "RAIZ_RELAYER_URL no es una URL válida.");
  }
  const local = LOOPBACK_HOSTS.includes(url.hostname);
  if (url.protocol !== "https:" && !(url.protocol === "http:" && local)) {
    throw new SeedError("USAGE", "RAIZ_RELAYER_URL tiene que ser https:// (http:// solo vale para esta misma máquina).");
  }
  if (url.username !== "" || url.password !== "" || url.search !== "" || url.hash !== "" || (url.pathname !== "/" && url.pathname !== "")) {
    throw new SeedError("USAGE", "RAIZ_RELAYER_URL es solo el origen del relayer, por ejemplo https://relayer.example.org (sin ruta, usuario ni parámetros).");
  }
  return url.origin;
}

/** El sobre de error del relayer, `{ ok: false, error: { code, message, retryable, details } }`, si lo trae. */
export function errorOf(body: unknown): RelayerFailure | undefined {
  if (!isRecord(body) || !isRecord(body.error)) return undefined;
  const { code, message, details } = body.error;
  if (typeof code !== "string" || typeof message !== "string") return undefined;
  return { code, message, details: isRecord(details) ? details : {} };
}

export class RelayerClient {
  readonly origin: string;
  private readonly fetchImpl: Fetch;
  private readonly timeoutMs: number;

  constructor(origin: string, fetchImpl: Fetch = fetch, timeoutMs = REQUEST_TIMEOUT_MS) {
    this.origin = origin;
    this.fetchImpl = fetchImpl;
    this.timeoutMs = timeoutMs;
  }

  get(path: string): Promise<Reply> {
    return this.send(path, { method: "GET" });
  }

  /** `body` es el texto EXACTO que viaja: es lo que cubre la firma, cuando la lleva. */
  post(path: string, body: string, headers: Record<string, string>): Promise<Reply> {
    return this.send(path, { method: "POST", headers: { "content-type": "application/json", ...headers }, body });
  }

  private async send(path: string, init: RequestInit): Promise<Reply> {
    try {
      const res = await this.fetchImpl(`${this.origin}${path}`, { ...init, redirect: "error", signal: AbortSignal.timeout(this.timeoutMs) });
      const text = await res.text();
      let body: unknown;
      try {
        body = JSON.parse(text) as unknown;
      } catch {
        body = undefined;
      }
      return { answered: true, status: res.status, body, retryAfter: res.headers.get("retry-after"), date: res.headers.get("date") };
    } catch (e) {
      const cause = e instanceof Error && e.cause instanceof Error ? `: ${e.cause.message}` : "";
      return { answered: false, why: e instanceof Error ? `${e.name}: ${e.message}${cause}` : "error de red" };
    }
  }
}

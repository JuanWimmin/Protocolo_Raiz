/**
 * Un relayer falso para los tests: HTTP de verdad en 127.0.0.1, sin salir a ninguna red. Sirve lo
 * que usa la siembra, como lo documenta raiz-relayer (docs/api.md) y como lo hace su código:
 *
 *  - GET /v1/health, con los campos de la v2 (deploymentsSchema, signerAccount, contracts.pool,
 *    invites.audience…);
 *  - POST /v1/operator/territories, firmada por una llave de propósito registry: verifica la
 *    firma con su propia copia del mensaje (no usa src/sign.ts), la ventana de ±120 s y el nonce
 *    de un solo uso; la llave de la tarea es `<territoryId>:<sha256 del nombre>`;
 *  - POST /v1/register-merchant con el esquema 2 y cuerpo estricto, con su diario por
 *    `idempotency-key`: misma llave y mismo cuerpo responden por la tarea que ya consta (src/app.ts,
 *    `relay`), otra llave con el comercio ya en la cadena da 409 MERCHANT_EXISTS en el preflight.
 *
 * Como en el relayer, el cupo diario se mira antes del preflight y se consume solo cuando sale un
 * envío; responder por una tarea que ya consta no lo toca. Lo que pasa "en la cadena" son dos
 * mapas: `territories` y `merchants`.
 */
import { createHash } from "node:crypto";
import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import type { AddressInfo } from "node:net";
import { Keypair, StrKey } from "@stellar/stellar-sdk";

export const HEALTH_PATH = "/v1/health";
export const TERRITORIES_PATH = "/v1/operator/territories";
export const REGISTER_MERCHANT_PATH = "/v1/register-merchant";

const sha256 = (data: string | Uint8Array): string => createHash("sha256").update(data).digest("hex");

export type RecordedRequest = { method: string; path: string; headers: Record<string, string>; body: string };

export type FakeRelayerOptions = {
  network?: string;
  /** La cuenta del operador: la que firma en v2 y la de la audiencia. */
  operator: string;
  pool: string;
  /** id de la llave → clave pública, de propósito registry. */
  registryKeys?: Record<string, string>;
  /** CONSENT_HASHES del relayer. */
  allowedConsents?: readonly string[];
  /** Registros de comercio que caben hoy (cupo por IP y día). */
  quota?: number;
  /** Campos de /v1/health que se cambian (de primer nivel). */
  health?: Record<string, unknown>;
};

type Job = {
  requestHash: string;
  state: "succeeded" | "in_flight" | "needs_review";
  txHash: string;
  ledger: number;
  /** TX_TIMEOUT que todavía dará mientras siga en vuelo. */
  timeoutsLeft: number;
  /** Lo que hace en la cadena cuando se aplica. */
  land: () => void;
  response: Record<string, unknown>;
};

export type ChainMerchant = {
  territoryId: string;
  name: string | undefined;
  category: string;
  latE3: number;
  lngE3: number;
  consent: string;
  txHash: string;
};

const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);
const nameOk = (name: string, optional: boolean): boolean => {
  if (name === "") return optional;
  const chars = [...name].length;
  return name.isWellFormed() && chars >= 2 && chars <= 40;
};
const canonical = (v: Record<string, unknown>): string => JSON.stringify(Object.fromEntries(Object.entries(v).sort(([a], [b]) => a.localeCompare(b))));

export class FakeRelayer {
  readonly requests: RecordedRequest[] = [];
  readonly territories = new Map<string, string>();
  readonly merchants = new Map<string, ChainMerchant>();
  /** Cuántos TX_TIMEOUT da el registro de esa dirección antes de aplicarse. */
  readonly timeouts = new Map<string, number>();
  /** Direcciones cuyo registro queda en `needs_review`: TX_OUTCOME_UNKNOWN para siempre. */
  readonly outcomeUnknown = new Set<string>();
  /** Errores de preflight por dirección. */
  readonly failures = new Map<string, { status: number; code: string }>();
  quota: number;
  quotaUsed = 0;
  url = "";

  private readonly options: FakeRelayerOptions;
  private readonly journal = new Map<string, Job>();
  private readonly nonces = new Set<string>();
  private ledger = 1000;
  private txCount = 0;
  private server: Server | undefined;

  constructor(options: FakeRelayerOptions) {
    this.options = options;
    this.quota = options.quota ?? 10;
  }

  get network(): string {
    return this.options.network ?? "testnet";
  }

  get audience(): string {
    return `${this.network}:${this.options.operator}`;
  }

  async start(): Promise<string> {
    this.server = createServer((req, res) => {
      this.handle(req, res).catch(() => {
        res.writeHead(500, { "content-type": "application/json" });
        res.end(JSON.stringify({ ok: false, error: { code: "INTERNAL", message: "Error interno.", retryable: false } }));
      });
    });
    await new Promise<void>((resolve) => this.server!.listen(0, "127.0.0.1", resolve));
    const { port } = this.server.address() as AddressInfo;
    this.url = `http://127.0.0.1:${port}`;
    return this.url;
  }

  async close(): Promise<void> {
    const server = this.server;
    if (server === undefined) return;
    this.server = undefined;
    server.closeAllConnections();
    await new Promise<void>((resolve) => server.close(() => resolve()));
  }

  /** Pasa el día (UTC): el cupo vuelve a empezar. */
  nextDay(): void {
    this.quotaUsed = 0;
  }

  /** Pasa IDEMPOTENCY_TTL_MS: el diario ya no responde por las tareas que terminaron bien. */
  forgetFinishedJobs(): void {
    for (const [key, job] of this.journal) if (job.state === "succeeded") this.journal.delete(key);
  }

  /** Las peticiones de registro que llegaron para una dirección. */
  merchantRequests(address?: string): RecordedRequest[] {
    return this.requests.filter(
      (r) => r.method === "POST" && r.path === REGISTER_MERCHANT_PATH && (address === undefined || (JSON.parse(r.body) as { address?: string }).address === address),
    );
  }

  private nextTx(kind: string): { txHash: string; ledger: number } {
    this.txCount += 1;
    this.ledger += 1;
    return { txHash: sha256(`fake/${kind}/${this.txCount}`), ledger: this.ledger };
  }

  private healthBody(): Record<string, unknown> {
    const other = (n: number): string => StrKey.encodeContract(Buffer.alloc(32, 200 + n));
    return {
      ok: true,
      network: this.network,
      deploymentsSchema: 2,
      release: "v0.5.0-prueba",
      protocolVersion: 23,
      protocolVerified: true,
      admin: Keypair.fromRawEd25519Seed(Buffer.alloc(32, 99)).publicKey(),
      signerAccount: this.options.operator,
      signer: this.options.operator,
      signerAuthorized: true,
      contracts: { pool: this.options.pool, governance: other(1), treasury: other(2), rewards: other(3), yield_adapter: other(4) },
      invites: { enabled: true, audience: this.audience, rejected: {} },
      limits: { registerDaily: 20, registerPerIpDaily: 10 },
      jobs: { inFlight: 0, needsReview: 0 },
      version: "0.5.0-prueba",
      uptimeSeconds: 1,
      ...this.options.health,
    };
  }

  private async handle(req: IncomingMessage, res: ServerResponse): Promise<void> {
    const chunks: Buffer[] = [];
    for await (const chunk of req) chunks.push(chunk as Buffer);
    const bytes = Buffer.concat(chunks);
    const path = req.url ?? "/";
    const headers: Record<string, string> = {};
    for (const [k, v] of Object.entries(req.headers)) headers[k] = Array.isArray(v) ? v.join(", ") : (v ?? "");
    this.requests.push({ method: req.method ?? "", path, headers, body: bytes.toString("utf8") });

    if (req.method === "GET" && path === HEALTH_PATH) return send(res, 200, this.healthBody());
    if (req.method === "POST" && path === TERRITORIES_PATH) return this.territory(res, bytes, headers);
    if (req.method === "POST" && path === REGISTER_MERCHANT_PATH) return this.merchant(res, bytes, headers);
    return fail(res, 404, "NOT_FOUND", "Ruta no encontrada.");
  }

  private territory(res: ServerResponse, bytes: Buffer, h: Record<string, string>): void {
    const unauthorized = (): void => fail(res, 401, "OPERATOR_UNAUTHORIZED", "Petición de operador no autorizada.");
    const keyId = h["x-raiz-key-id"] ?? "";
    const publicKey = this.options.registryKeys?.[keyId];
    const timestamp = h["x-raiz-timestamp"] ?? "";
    const nonce = h["x-raiz-nonce"] ?? "";
    const signature = h["x-raiz-signature"] ?? "";
    if (publicKey === undefined) return unauthorized();
    if (!/^\d{1,12}$/.test(timestamp) || Math.abs(Date.now() / 1000 - Number(timestamp)) > 120) return unauthorized();
    if (!/^[A-Za-z0-9_-]{22}$/.test(nonce) || this.nonces.has(nonce)) return unauthorized();
    this.nonces.add(nonce);
    const message = ["raiz-relayer-operator-v1", this.audience, "POST", TERRITORIES_PATH, timestamp, nonce, sha256(bytes)].join("\n");
    let valid = false;
    try {
      valid = Keypair.fromPublicKey(publicKey).verifyMessage(message, Buffer.from(signature, "base64"));
    } catch {
      valid = false;
    }
    if (!valid) return unauthorized();

    let input: unknown;
    try {
      input = JSON.parse(bytes.toString("utf8"));
    } catch {
      return fail(res, 400, "VALIDATION_ERROR", "Body inválido: se esperaba JSON bien formado.");
    }
    if (
      !isRecord(input) ||
      Object.keys(input).sort().join(",") !== "name,territoryId" ||
      typeof input.territoryId !== "string" ||
      !/^[0-9a-f]{64}$/.test(input.territoryId) ||
      typeof input.name !== "string" ||
      !nameOk(input.name, false)
    ) {
      return fail(res, 400, "VALIDATION_ERROR", "Body inválido: territoryId o name.");
    }
    const id = input.territoryId;
    const name = input.name;
    const key = `register-territory:${id}:${sha256(name)}`;
    const known = this.journal.get(key);
    if (known !== undefined) return this.replay(res, known);
    if (this.territories.has(id)) return fail(res, 409, "TERRITORY_EXISTS", "El territorio ya está registrado.");
    const { txHash, ledger } = this.nextTx("territory");
    const job: Job = {
      requestHash: canonical(input),
      state: "succeeded",
      txHash,
      ledger,
      timeoutsLeft: 0,
      land: () => this.territories.set(id, name),
      response: { ok: true, txHash, ledger, territory: { id, name } },
    };
    this.journal.set(key, job);
    job.land();
    return send(res, 200, job.response);
  }

  private merchant(res: ServerResponse, bytes: Buffer, h: Record<string, string>): void {
    const key = h["idempotency-key"];
    if (key !== undefined && key.length > 64) return fail(res, 400, "VALIDATION_ERROR", "La cabecera idempotency-key debe tener como máximo 64 caracteres.");
    let input: unknown;
    try {
      input = JSON.parse(bytes.toString("utf8"));
    } catch {
      return fail(res, 400, "VALIDATION_ERROR", "Body inválido: se esperaba JSON bien formado.");
    }
    const allowed = ["address", "territoryId", "name", "category", "latE3", "lngE3", "consent"];
    const required = ["address", "territoryId", "category", "latE3", "lngE3", "consent"];
    if (!isRecord(input) || Object.keys(input).some((k) => !allowed.includes(k)) || required.some((k) => !(k in input))) {
      return fail(res, 400, "VALIDATION_ERROR", "Body inválido: campos.");
    }
    const { address, territoryId, name, category, latE3, lngE3, consent } = input;
    const valid =
      typeof address === "string" &&
      (StrKey.isValidEd25519PublicKey(address) || StrKey.isValidContract(address)) &&
      typeof territoryId === "string" &&
      /^[0-9a-fA-F]{64}$/.test(territoryId) &&
      (name === undefined || (typeof name === "string" && nameOk(name, true))) &&
      typeof category === "string" &&
      /^[A-Za-z0-9_]{1,32}$/.test(category) &&
      Number.isInteger(latE3) &&
      Math.abs(latE3 as number) <= 90_000 &&
      Number.isInteger(lngE3) &&
      Math.abs(lngE3 as number) <= 180_000 &&
      typeof consent === "string" &&
      /^[0-9a-fA-F]{64}$/.test(consent) &&
      !/^0{64}$/.test(consent);
    if (!valid) return fail(res, 400, "VALIDATION_ERROR", "Body inválido: algún campo no vale.");

    const requestHash = canonical(input);
    if (key !== undefined && key !== "") {
      const known = this.journal.get(`register-merchant:${key}`);
      if (known !== undefined) {
        if (known.requestHash !== requestHash) return fail(res, 422, "IDEMPOTENCY_MISMATCH", "La cabecera idempotency-key ya se usó con un body distinto.");
        return this.replay(res, known);
      }
    }

    // Ejecutar: el cupo, antes del preflight.
    if (this.quotaUsed >= this.quota) {
      return fail(res, 429, "RATE_LIMITED", "Cupo agotado (register-per-ip-daily). Reintenta en 3600 s.", { limit: "register-per-ip-daily", retryAfterSeconds: 3600 }, {
        "retry-after": "3600",
      });
    }
    const tid = territoryId.toLowerCase();
    if (!this.territories.has(tid)) return fail(res, 404, "TERRITORY_NOT_FOUND", "El territorio no existe.");
    if (this.merchants.has(address)) return fail(res, 409, "MERCHANT_EXISTS", "El comercio ya está registrado.");
    if (this.options.allowedConsents !== undefined && !this.options.allowedConsents.includes(consent.toLowerCase())) {
      return fail(res, 422, "CONSENT_NOT_ALLOWED", "Ese consentimiento no está entre los que acepta este relayer.");
    }
    const scripted = this.failures.get(address);
    if (scripted !== undefined) return fail(res, scripted.status, scripted.code, "Error de prueba.");

    this.quotaUsed += 1;
    const { txHash, ledger } = this.nextTx("merchant");
    const job: Job = {
      requestHash,
      state: "succeeded",
      txHash,
      ledger,
      timeoutsLeft: 0,
      land: () =>
        this.merchants.set(address, {
          territoryId: tid,
          name: name as string | undefined,
          category,
          latE3: latE3 as number,
          lngE3: lngE3 as number,
          consent: consent.toLowerCase(),
          txHash,
        }),
      response: { ok: true, txHash, ledger, merchant: { address, territoryId: tid } },
    };
    if (key !== undefined && key !== "") this.journal.set(`register-merchant:${key}`, job);
    if (this.outcomeUnknown.has(address)) {
      job.state = "needs_review";
      return fail(res, 503, "TX_OUTCOME_UNKNOWN", "No se pudo saber si la transacción se aplicó.", { txHash, jobId: this.txCount });
    }
    const timeouts = this.timeouts.get(address) ?? 0;
    if (timeouts > 0) {
      job.state = "in_flight";
      job.timeoutsLeft = timeouts - 1;
      return fail(res, 503, "TX_TIMEOUT", "La transacción fue enviada pero no se confirmó dentro del tiempo del relayer.", { txHash });
    }
    job.land();
    return send(res, 200, job.response);
  }

  /** Responde por una tarea que ya consta, sin ejecutar nada (y sin tocar el cupo). */
  private replay(res: ServerResponse, job: Job): void {
    if (job.state === "needs_review") {
      return fail(res, 503, "TX_OUTCOME_UNKNOWN", "No se pudo saber si la transacción se aplicó.", { txHash: job.txHash, jobId: 1 });
    }
    if (job.state === "in_flight") {
      if (job.timeoutsLeft > 0) {
        job.timeoutsLeft -= 1;
        return fail(res, 503, "TX_TIMEOUT", "La transacción sigue en vuelo.", { txHash: job.txHash });
      }
      job.land();
      job.state = "succeeded";
    }
    return send(res, 200, job.response);
  }
}

function send(res: ServerResponse, status: number, body: unknown, headers: Record<string, string> = {}): void {
  res.writeHead(status, { "content-type": "application/json; charset=utf-8", ...headers });
  res.end(JSON.stringify(body));
}

function fail(res: ServerResponse, status: number, code: string, message: string, details?: Record<string, unknown>, headers: Record<string, string> = {}): void {
  const retryable = ["RATE_LIMITED", "RPC_UNREACHABLE", "QUEUE_FULL", "TX_TIMEOUT", "TX_EXPIRED"].includes(code);
  send(res, status, { ok: false, error: { code, message, retryable, ...(details === undefined ? {} : { details }) } }, headers);
}

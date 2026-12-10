/**
 * La siembra: dar de alta el territorio del fixture y registrar sus comercios por el relayer.
 *
 *  1. GET /v1/health, y antes de firmar nada se comprueba que el relayer es el de deployments.json:
 *     la red, el esquema 2, el Pool, la cuenta por la que firma (el operador) y la audiencia, que
 *     se espera `<red>:<operador>` y se compara con `invites.audience`, no se copia.
 *  2. POST /v1/operator/territories, firmada con la llave registry, una firma nueva en cada intento
 *     (el relayer acepta cada nonce una sola vez). 409 TERRITORY_EXISTS cuenta como hecho.
 *  3. Cada comercio, en orden, con POST /v1/register-merchant (esquema 2; la ruta es pública y no
 *     va firmada) y una idempotency-key estable: el prefijo `raiz-seed-` y 48 hex del SHA-256 del
 *     Pool, el slug, la dirección y el SHA-256 del cuerpo. Mismo fixture, mismo despliegue y mismo
 *     consentimiento dan la misma llave en cualquier pasada. 409 MERCHANT_EXISTS cuenta como hecho.
 *
 * Qué hace con cada respuesta (docs/api.md del relayer):
 *  - 200: registrado; o "ya estaba", si el txHash ya consta en la evidencia de una pasada anterior
 *    (dentro de IDEMPOTENCY_TTL_MS el relayer repite la respuesta guardada);
 *  - 409 *_EXISTS: ya estaba;
 *  - 503 TX_TIMEOUT y TX_OUTCOME_UNKNOWN: reintenta tras 5, 15, 30 y 60 s, con el mismo cuerpo y la
 *    misma llave (el territorio, firmado de nuevo). Con esa llave el relayer no vuelve a firmar
 *    nada: responde por la tarea que ya consta. Pasado el tope, para con ese código;
 *  - 429 RATE_LIMITED: para y dice cuántos faltan; la pasada siguiente sigue donde se quedó;
 *  - cualquier otro error: para con el código del relayer.
 *
 * Al log van la dirección y el estado de cada comercio, nunca su nombre ni sus coordenadas.
 */
import type { Keypair } from "@stellar/stellar-sdk";
import type { SeedDeployments } from "./deployments.ts";
import { SeedError } from "./errors.ts";
import type { ItemStatus } from "./evidence.ts";
import { type Fixture, sha256Hex } from "./fixture.ts";
import { errorOf, HEALTH_PATH, REGISTER_MERCHANT_PATH, type RelayerClient, type Reply, TERRITORIES_PATH } from "./relayer.ts";
import { operatorAudience, signOperatorRequest } from "./sign.ts";

export const IDEMPOTENCY_PREFIX = "raiz-seed-";
/** Esperas entre reintentos de TX_TIMEOUT y TX_OUTCOME_UNKNOWN: cinco intentos en total. */
export const RETRY_DELAYS_MS: readonly number[] = [5_000, 15_000, 30_000, 60_000];
const RETRIED_CODES = new Set(["TX_TIMEOUT", "TX_OUTCOME_UNKNOWN"]);
/** Ventana de la firma en el relayer: ±120 s. Se avisa con algo de margen. */
const CLOCK_DRIFT_WARNING_S = 90;

export type PlannedMerchant = { index: number; address: string; body: string; idempotencyKey: string };

export type SeedPlan = {
  slug: string;
  territoryId: string;
  /** El cuerpo exacto del alta: es lo que cubre la firma. */
  territoryBody: string;
  audience: string;
  merchants: PlannedMerchant[];
};

export type ItemResult = { status: ItemStatus; txHash: string | null; ledger: number | null; pendingTxHash: string | null };

export type Stop = {
  code: string;
  httpStatus: number | null;
  message: string;
  retryAfterSeconds: number | null;
  /** Qué revisar, línea a línea. */
  hints: string[];
};

export type SeedOutcome = {
  relayer: { version: string | null; release: string | null };
  territory: ItemResult;
  merchants: (PlannedMerchant & ItemResult)[];
  stoppedBy: Stop | null;
};

export type SeedDeps = {
  client: RelayerClient;
  keypair: Keypair;
  keyId: string;
  /** txHash de pasadas anteriores contra el mismo Pool. */
  known: ReadonlySet<string>;
  sleep: (ms: number) => Promise<void>;
  now: () => number;
  log: (line: string) => void;
  retryDelaysMs: readonly number[];
};

const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);
const shown = (v: unknown): string => JSON.stringify(v ?? null);

export function idempotencyKeyFor(pool: string, slug: string, address: string, body: string): string {
  return IDEMPOTENCY_PREFIX + sha256Hex(["raiz-seed/1", pool, slug, address, sha256Hex(body)].join("\n")).slice(0, 48);
}

/** Lo que se va a enviar, sin tocar la red: sirve igual a --dry-run que a la siembra. */
export function planSeed(fixture: Fixture, deployments: SeedDeployments, consent: string): SeedPlan {
  const { slug, id } = fixture.territory;
  const merchants = fixture.merchants.map((m, i): PlannedMerchant => {
    const body = JSON.stringify({
      address: m.address,
      territoryId: id,
      name: m.name,
      category: m.category,
      latE3: m.latE3,
      lngE3: m.lngE3,
      consent,
    });
    return { index: i + 1, address: m.address, body, idempotencyKey: idempotencyKeyFor(deployments.pool, slug, m.address, body) };
  });
  return {
    slug,
    territoryId: id,
    territoryBody: JSON.stringify({ territoryId: id, name: fixture.territory.name }),
    audience: operatorAudience(deployments.network, deployments.operator),
    merchants,
  };
}

/** Comprueba que el relayer es el de deployments.json antes de firmar nada. */
export async function checkHealth(client: RelayerClient, deployments: SeedDeployments, audience: string): Promise<SeedOutcome["relayer"]> {
  const reply = await client.get(HEALTH_PATH);
  if (!reply.answered) throw new SeedError("HEALTH", `/v1/health no respondió (${reply.why}).`);
  if (reply.status !== 200 || !isRecord(reply.body) || reply.body.ok !== true) {
    const e = errorOf(reply.body);
    throw new SeedError("HEALTH", `/v1/health respondió ${reply.status}${e === undefined ? "" : ` ${e.code}`}: el relayer no está listo.`);
  }
  const h = reply.body;
  const problems: string[] = [];
  if (h.network !== deployments.network) problems.push(`es de la red ${shown(h.network)} y deployments.json de ${deployments.network}`);
  if (h.deploymentsSchema !== 2) problems.push(`lee un deployments.json de esquema ${shown(h.deploymentsSchema)}, y el alta de territorios solo existe con el esquema 2`);
  const pool = isRecord(h.contracts) ? h.contracts.pool : undefined;
  if (pool !== deployments.pool) problems.push(`su Pool es ${shown(pool)} y el de deployments.json ${deployments.pool}`);
  if (h.signerAccount !== deployments.operator) problems.push(`firma por la cuenta ${shown(h.signerAccount)} y el operador de deployments.json es ${deployments.operator}`);
  const theirs = isRecord(h.invites) ? h.invites.audience : undefined;
  if (theirs !== audience) problems.push(`su audiencia es ${shown(theirs)} y la esperada ${audience}: si no es el relayer que esperabas, no sigas`);
  if (h.signerAuthorized === false) problems.push("su clave no puede firmar por la cuenta del operador (signerAuthorized es false)");
  if (problems.length > 0) throw new SeedError("HEALTH", `el relayer de RAIZ_RELAYER_URL no cuadra con deployments.json: ${problems.join("; ")}.`);
  return { version: typeof h.version === "string" ? h.version : null, release: typeof h.release === "string" ? h.release : null };
}

type Attempt =
  | { kind: "done"; txHash: string; ledger: number | null }
  | { kind: "exists" }
  | { kind: "retry"; code: string; message: string; pendingTxHash: string | null }
  | { kind: "stop"; stop: Stop; pendingTxHash: string | null; serverDate: string | null };

function retryAfterOf(reply: Reply & { answered: true }, details: Record<string, unknown>): number | null {
  const fromBody = details.retryAfterSeconds;
  if (typeof fromBody === "number" && Number.isFinite(fromBody)) return fromBody;
  return reply.retryAfter !== null && /^\d{1,9}$/.test(reply.retryAfter) ? Number(reply.retryAfter) : null;
}

function classify(reply: Reply, existsCode: string): Attempt {
  if (!reply.answered) {
    return {
      kind: "stop",
      stop: {
        code: "NETWORK",
        httpStatus: null,
        message: `no llegó respuesta del relayer (${reply.why}).`,
        retryAfterSeconds: null,
        hints: ["No se sabe si la petición se atendió. Se puede volver a correr la siembra: con la misma idempotency-key no registra dos veces."],
      },
      pendingTxHash: null,
      serverDate: null,
    };
  }
  const body = reply.body;
  if (reply.status === 200 && isRecord(body) && body.ok === true && typeof body.txHash === "string" && /^[0-9a-f]{64}$/.test(body.txHash)) {
    return { kind: "done", txHash: body.txHash, ledger: Number.isInteger(body.ledger) ? (body.ledger as number) : null };
  }
  const e = errorOf(body);
  if (reply.status === 409 && e?.code === existsCode) return { kind: "exists" };
  const pendingTxHash = typeof e?.details.txHash === "string" ? e.details.txHash : null;
  if (reply.status === 503 && e !== undefined && RETRIED_CODES.has(e.code)) return { kind: "retry", code: e.code, message: e.message, pendingTxHash };
  const code = e?.code ?? (reply.status === 200 ? "BAD_RESPONSE" : `HTTP_${reply.status}`);
  return {
    kind: "stop",
    stop: {
      code,
      httpStatus: reply.status,
      message: e?.message ?? "respuesta inesperada del relayer.",
      retryAfterSeconds: reply.status === 429 ? retryAfterOf(reply, e?.details ?? {}) : null,
      hints: [],
    },
    pendingTxHash,
    serverDate: reply.date,
  };
}

const missing = (pendingTxHash: string | null = null): ItemResult => ({ status: "falta", txHash: null, ledger: null, pendingTxHash });

/** Una petición con sus reintentos. `send` se llama en cada intento (el territorio se firma de nuevo). */
async function attempt(
  label: string,
  send: () => Promise<Reply>,
  existsCode: string,
  retryNote: string,
  deps: SeedDeps,
): Promise<{ result: ItemResult; stop: Stop | null; serverDate: string | null }> {
  const delays = deps.retryDelaysMs;
  for (let n = 0; ; n++) {
    const a = classify(await send(), existsCode);
    if (a.kind === "done") {
      const status: ItemStatus = deps.known.has(a.txHash) ? "ya estaba" : "registrado";
      return { result: { status, txHash: a.txHash, ledger: a.ledger, pendingTxHash: null }, stop: null, serverDate: null };
    }
    if (a.kind === "exists") return { result: { status: "ya estaba", txHash: null, ledger: null, pendingTxHash: null }, stop: null, serverDate: null };
    if (a.kind === "stop") return { result: missing(a.pendingTxHash), stop: a.stop, serverDate: a.serverDate };
    const delay = delays[n];
    if (delay === undefined) {
      const hints =
        a.code === "TX_OUTCOME_UNKNOWN"
          ? [
              `El relayer no sabe si la transacción ${a.pendingTxHash ?? "(sin hash)"} se aplicó: la tarea queda en revisión (jobs.needsReview en /v1/health) y la cierra quien opera el relayer (raiz-relayer jobs list).`,
              "Cuando esté cerrada, vuelve a correr la siembra: seguirá donde se quedó.",
            ]
          : [
              `La transacción ${a.pendingTxHash ?? "(sin hash)"} sigue sin confirmar. Vuelve a correr la siembra en unos minutos: con la misma idempotency-key el relayer responde lo que pasó en la cadena.`,
            ];
      return {
        result: missing(a.pendingTxHash),
        stop: { code: a.code, httpStatus: 503, message: `${a.message} (tras ${delays.length + 1} intentos)`, retryAfterSeconds: null, hints },
        serverDate: null,
      };
    }
    deps.log(`${label}: ${a.code}; reintento ${n + 1} de ${delays.length} dentro de ${delay / 1000} s, ${retryNote}`);
    await deps.sleep(delay);
  }
}

export function describeResult(r: ItemResult): string {
  if (r.status === "falta") return r.pendingTxHash === null ? "falta" : `falta (transacción pendiente ${r.pendingTxHash})`;
  return r.txHash === null ? r.status : `${r.status} (tx ${r.txHash})`;
}

/** Siembra el plan. No lanza por las respuestas del relayer: las devuelve en `stoppedBy`. */
export async function runSeed(plan: SeedPlan, deployments: SeedDeployments, deps: SeedDeps): Promise<SeedOutcome> {
  const relayer = await checkHealth(deps.client, deployments, plan.audience);

  const territoryLabel = `territorio ${plan.slug}`;
  const territory = await attempt(
    territoryLabel,
    () => {
      const headers = signOperatorRequest(deps.keypair, {
        keyId: deps.keyId,
        audience: plan.audience,
        method: "POST",
        path: TERRITORIES_PATH,
        body: Buffer.from(plan.territoryBody, "utf8"),
        now: deps.now(),
      });
      return deps.client.post(TERRITORIES_PATH, plan.territoryBody, headers);
    },
    "TERRITORY_EXISTS",
    "con el mismo cuerpo, firmado de nuevo",
    deps,
  );
  deps.log(`${territoryLabel}: ${describeResult(territory.result)}`);
  const total = plan.merchants.length;
  const label = (m: PlannedMerchant): string => `comercio ${m.index}/${total} ${m.address}`;

  if (territory.stop !== null) {
    if (territory.stop.code === "OPERATOR_UNAUTHORIZED") territory.stop.hints.push(...unauthorizedHints(deps, territory.serverDate));
    for (const m of plan.merchants) deps.log(`${label(m)}: falta`);
    return { relayer, territory: territory.result, merchants: plan.merchants.map((m) => ({ ...m, ...missing() })), stoppedBy: territory.stop };
  }

  const merchants: SeedOutcome["merchants"] = [];
  let stop: Stop | null = null;
  for (const m of plan.merchants) {
    if (stop !== null) {
      merchants.push({ ...m, ...missing() });
      deps.log(`${label(m)}: falta`);
      continue;
    }
    const r = await attempt(
      label(m),
      () => deps.client.post(REGISTER_MERCHANT_PATH, m.body, { "idempotency-key": m.idempotencyKey }),
      "MERCHANT_EXISTS",
      "con la misma idempotency-key",
      deps,
    );
    merchants.push({ ...m, ...r.result });
    deps.log(`${label(m)}: ${describeResult(r.result)}`);
    if (r.stop !== null) r.stop.hints.push(...merchantHints(r.stop.code));
    stop = r.stop;
  }
  return { relayer, territory: territory.result, merchants, stoppedBy: stop };
}

/** Qué revisar con los errores que se pueden esperar al registrar un comercio (docs/api.md y docs/deployment.md del relayer). */
function merchantHints(code: string): string[] {
  switch (code) {
    case "NOT_FOUND":
      return [
        "Con el esquema 2, el relayer responde 404 al registro cuando CONSENT_HASHES está vacía: el registro de comercios está apagado. " +
          "Pon en CONSENT_HASHES el hash del manifiesto vigente y reinicia el relayer.",
      ];
    case "CONSENT_NOT_ALLOWED":
      return ["El hash de --consent no está en CONSENT_HASHES del relayer: comprueba que es el del manifiesto vigente, o añádelo a la lista y reinicia el relayer."];
    case "TERRITORY_NOT_FOUND":
      return ["El Pool no tiene el territorio aunque el alta respondió bien: comprueba que el relayer y deployments.json son del mismo despliegue."];
    case "IDEMPOTENCY_MISMATCH":
      return ["Esa idempotency-key ya se usó con otro cuerpo en las últimas 24 h. No debería pasar: la llave lleva el hash del cuerpo."];
    default:
      return [];
  }
}

/** Un 401 del relayer dice siempre lo mismo, a propósito: aquí se dice qué revisar. */
function unauthorizedHints(deps: SeedDeps, serverDate: string | null): string[] {
  const hints = [
    `Revisa que la llave "${deps.keyId}" conste en OPERATOR_KEYS del relayer como activa y con propósito "registry" (una de invitaciones no sirve aquí), ` +
      `y que RAIZ_REGISTRY_SECRET sea la clave de esa llave (su clave pública es ${deps.keypair.publicKey()}).`,
  ];
  const theirs = serverDate === null ? Number.NaN : Date.parse(serverDate);
  if (!Number.isNaN(theirs)) {
    const drift = Math.round((deps.now() - theirs) / 1000);
    if (Math.abs(drift) > CLOCK_DRIFT_WARNING_S) {
      hints.push(`El reloj de esta máquina va ${Math.abs(drift)} s ${drift > 0 ? "por delante" : "por detrás"} del relayer, y una firma solo vale con menos de 120 s de desfase.`);
    }
  }
  return hints;
}

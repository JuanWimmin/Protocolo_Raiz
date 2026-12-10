/**
 * La línea de órdenes de la siembra del territorio de la demo (E3, D3; plan 9.6).
 *
 *   node src/cli.ts --consent <sha256> [--fixture <archivo>] [--deployments <archivo>] [--out <carpeta>] [--dry-run]
 *
 * Lo que hace está en src/seed.ts; aquí se leen los argumentos, el fixture, deployments.json y las
 * variables de entorno, se imprime el resumen y se escribe la evidencia.
 *
 * La clave secreta de la llave registry llega por RAIZ_REGISTRY_SECRET y no sale nunca: ningún
 * mensaje repite lo que se leyó de una variable o de un argumento que no valga, y la salida pasa
 * además por un filtro que tapa la clave y cualquier cosa con forma de clave secreta.
 */
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { parseArgs } from "node:util";
import { Keypair, StrKey } from "@stellar/stellar-sdk";
import { readDeployments } from "./deployments.ts";
import { SeedError } from "./errors.ts";
import { type EvidenceRecord, EVIDENCE_SCHEMA, knownTxHashes, writeEvidence } from "./evidence.ts";
import { loadFixture } from "./fixture.ts";
import { type Fetch, RelayerClient, relayerOrigin } from "./relayer.ts";
import { planSeed, RETRY_DELAYS_MS, runSeed, type SeedOutcome } from "./seed.ts";

export type CliIo = { out: (line: string) => void; err: (line: string) => void };

export type CliDeps = {
  env?: Record<string, string | undefined>;
  fetch?: Fetch;
  sleep?: (ms: number) => Promise<void>;
  now?: () => number;
  retryDelaysMs?: readonly number[];
};

const REPO_ROOT = fileURLToPath(new URL("../../../", import.meta.url));
export const DEFAULT_FIXTURE = join(REPO_ROOT, "fixtures", "la-candelaria.testnet.json");
export const DEFAULT_DEPLOYMENTS = join(REPO_ROOT, "deployments.json");
export const DEFAULT_OUT = join(REPO_ROOT, "evidence", "e3", "seed");

/** Como OPERATOR_KEY_ID_RE del relayer (src/operator/keys.ts). */
const KEY_ID_RE = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;
/** Algo con forma de clave secreta de Stellar, en cualquier parte del texto. */
const SECRET_SHAPE = /S[A-Z2-7]{55}/;
const SECRET_SHAPE_GLOBAL = /\bS[A-Z2-7]{55}\b/g;
const HIDDEN = "[clave secreta oculta]";

const USAGE = [
  "uso: node src/cli.ts --consent <sha256> [--fixture <archivo>] [--deployments <archivo>] [--out <carpeta>] [--dry-run]",
  "",
  "Siembra el territorio del fixture y sus comercios por el relayer (plan 9.6): el alta del territorio,",
  "firmada con una llave registry del operador; cada comercio, con POST /v1/register-merchant y una",
  "idempotency-key estable. Se puede correr las veces que haga falta: lo ya registrado sale como \"ya estaba\".",
  "",
  "  --consent      SHA-256 (hex, 64 caracteres) del manifiesto de consentimiento vigente. Obligatorio.",
  "  --fixture      el fixture; por defecto, fixtures/la-candelaria.testnet.json del repo",
  "  --deployments  por defecto, deployments.json del repo; tiene que ser del esquema 2",
  "  --out          carpeta de la evidencia; por defecto, evidence/e3/seed/ del repo",
  "  --dry-run      dice qué haría, sin tocar la red y sin escribir nada",
  "",
  "Variables de entorno (con --dry-run no hacen falta):",
  "  RAIZ_RELAYER_URL      origen del relayer: https://… (http:// solo en esta máquina)",
  "  RAIZ_REGISTRY_KEY_ID  id de la llave de propósito registry, tal como está en OPERATOR_KEYS",
  "  RAIZ_REGISTRY_SECRET  su clave secreta (S…). No se imprime nunca.",
  "",
  "Salida:",
  "  0  todo hecho: cada cosa registrada o ya estaba",
  "  1  error: para con el código del relayer (o de esta herramienta)",
  "  2  argumentos o variables que faltan o no valen",
  "  3  cupo del relayer agotado (429): vuelve a correrla cuando pase y seguirá donde se quedó",
];

const usage = (message: string): SeedError => new SeedError("USAGE", message);

type Args = { fixture: string; deployments: string; out: string; consent: string; dryRun: boolean; help: boolean };

function parseArgsMessage(e: unknown): string {
  const code = (e as { code?: unknown }).code;
  const message = e instanceof Error ? e.message : "";
  if (code === "ERR_PARSE_ARGS_UNEXPECTED_POSITIONAL") return "sobra un argumento suelto (no se repite aquí). Mira --help.";
  if (code === "ERR_PARSE_ARGS_UNKNOWN_OPTION") {
    // Solo se repite el nombre si es uno corriente: en minúsculas y guiones.
    const name = /'(--?[a-z][a-z-]{0,30})'/.exec(message)?.[1];
    return name === undefined ? "opción desconocida (no se repite aquí). Mira --help." : `opción desconocida: ${name}. Mira --help.`;
  }
  if (code === "ERR_PARSE_ARGS_INVALID_OPTION_VALUE") return "a una opción le falta su valor. Mira --help.";
  return "argumentos no válidos. Mira --help.";
}

function parse(argv: string[]): Args {
  let parsed;
  try {
    parsed = parseArgs({
      args: argv,
      options: {
        fixture: { type: "string" },
        deployments: { type: "string" },
        consent: { type: "string" },
        out: { type: "string" },
        "dry-run": { type: "boolean" },
        help: { type: "boolean" },
      },
      strict: true,
      allowPositionals: false,
      tokens: true,
    });
  } catch (e) {
    throw usage(parseArgsMessage(e));
  }
  const seen = new Set<string>();
  for (const token of parsed.tokens) {
    if (token.kind !== "option") continue;
    if (seen.has(token.name)) throw usage(`--${token.name} está repetido.`);
    seen.add(token.name);
  }
  const v = parsed.values;
  for (const name of ["fixture", "deployments", "out", "consent"] as const) {
    if (v[name] !== undefined && v[name].trim() === "") throw usage(`--${name} está vacío.`);
  }
  const help = v.help === true;
  if (!help && v.consent === undefined) throw usage("falta --consent: el SHA-256 (hex, 64 caracteres) del manifiesto de consentimiento vigente.");
  const consent = (v.consent ?? "").trim();
  if (!help) {
    if (!/^[0-9a-fA-F]{64}$/.test(consent)) throw usage("--consent no es un SHA-256 en hex (64 caracteres). No se repite aquí.");
    if (/^0{64}$/.test(consent)) throw usage("--consent no puede ser cero: el Pool lo rechaza (ConsentRequired).");
  }
  return {
    fixture: v.fixture ?? DEFAULT_FIXTURE,
    deployments: v.deployments ?? DEFAULT_DEPLOYMENTS,
    out: v.out ?? DEFAULT_OUT,
    consent: consent.toLowerCase(),
    dryRun: v["dry-run"] === true,
    help,
  };
}

type Connection = { origin: string; keyId: string; keypair: Keypair };
type EnvValues = { url: string; keyId: string; secret: string };

const envValues = (env: Record<string, string | undefined>): EnvValues => ({
  url: (env.RAIZ_RELAYER_URL ?? "").trim(),
  keyId: (env.RAIZ_REGISTRY_KEY_ID ?? "").trim(),
  secret: (env.RAIZ_REGISTRY_SECRET ?? "").trim(),
});

function checkKeyId(keyId: string): void {
  if (SECRET_SHAPE.test(keyId)) {
    throw usage(
      "RAIZ_REGISTRY_KEY_ID tiene la forma de una clave secreta (no se repite aquí). Ahí va el id de la llave, su nombre público " +
        "(por ejemplo op-registro-2026-12); la clave secreta va en RAIZ_REGISTRY_SECRET.",
    );
  }
  if (!KEY_ID_RE.test(keyId)) {
    throw usage("RAIZ_REGISTRY_KEY_ID no es un id de llave: de 1 a 64 letras sin tilde, dígitos, '.', '_' o '-', empezando por letra o dígito.");
  }
}

function keypairOf(secret: string): Keypair {
  if (!StrKey.isValidEd25519SecretSeed(secret)) {
    throw usage("RAIZ_REGISTRY_SECRET no es una clave secreta de Stellar (S…, 56 caracteres). No se repite aquí.");
  }
  return Keypair.fromSecret(secret);
}

/** Las tres variables, todas presentes y válidas. Ningún mensaje repite su valor. */
function connection(values: EnvValues): Connection {
  if (values.url === "" && values.keyId === "" && values.secret === "") {
    throw usage("faltan RAIZ_RELAYER_URL, RAIZ_REGISTRY_KEY_ID y RAIZ_REGISTRY_SECRET (con --dry-run no hacen falta).");
  }
  if (values.url === "") throw usage("falta RAIZ_RELAYER_URL: el origen del relayer, por ejemplo https://relayer.example.org.");
  const origin = relayerOrigin(values.url);
  if (values.keyId === "") throw usage("falta RAIZ_REGISTRY_KEY_ID: el id de la llave registry, tal como está en OPERATOR_KEYS del relayer.");
  checkKeyId(values.keyId);
  if (values.secret === "") throw usage("falta RAIZ_REGISTRY_SECRET: la clave secreta (S…) de la llave registry.");
  return { origin, keyId: values.keyId, keypair: keypairOf(values.secret) };
}

/** Tapa la clave secreta (y lo que tenga su forma) en todo lo que sale por la salida. */
function guarded(io: CliIo, values: EnvValues): CliIo {
  const secrets = [values.secret, values.keyId].filter((s) => s.length >= 10 && (s === values.secret || SECRET_SHAPE.test(s)));
  const scrub = (line: string): string => {
    let text = line;
    for (const s of secrets) text = text.split(s).join(HIDDEN);
    return text.replace(SECRET_SHAPE_GLOBAL, HIDDEN);
  };
  return { out: (line) => io.out(scrub(line)), err: (line) => io.err(scrub(line)) };
}

const plural = (n: number, one: string, many: string): string => `${n} ${n === 1 ? one : many}`;

export async function main(argv: string[], io: CliIo = consoleIo, deps: CliDeps = {}): Promise<number> {
  const env = deps.env ?? process.env;
  const values = envValues(env);
  const safe = guarded(io, values);
  try {
    return await run(argv, safe, deps, values);
  } catch (e) {
    if (e instanceof SeedError) {
      safe.err(`error (${e.code}) ${e.message}`);
      return e.code === "USAGE" ? 2 : 1;
    }
    safe.err(`error (INTERNAL) ${e instanceof Error ? `${e.name}: ${e.message}` : "error inesperado"}`);
    return 1;
  }
}

async function run(argv: string[], io: CliIo, deps: CliDeps, values: EnvValues): Promise<number> {
  const args = parse(argv);
  if (args.help) {
    for (const line of USAGE) io.out(line);
    return 0;
  }
  const loaded = await loadFixture(args.fixture);
  const deployments = await readDeployments(args.deployments);
  if (loaded.fixture.network !== deployments.network) {
    throw new SeedError("DEPLOYMENTS", `el fixture es de ${loaded.fixture.network} y ${args.deployments} de ${deployments.network}.`);
  }
  const plan = planSeed(loaded.fixture, deployments, args.consent);
  const total = plan.merchants.length;

  if (args.dryRun) {
    io.out("simulación (--dry-run): no se envía nada y no se escribe nada.");
    io.out(`fixture: ${loaded.fileName} (sha256 ${loaded.sha256}), ${plural(total, "comercio", "comercios")}`);
    io.out(`territorio ${plan.slug} (${plan.territoryId})`);
    io.out(`despliegue: ${deployments.network}, release ${deployments.release}, Pool ${deployments.pool}, operador ${deployments.operator}`);
    io.out(`audiencia esperada: ${plan.audience} (se compara con invites.audience de /v1/health antes de firmar)`);
    io.out(`consentimiento: ${args.consent}`);
    io.out(`evidencia: se escribiría en ${args.out} si la pasada registra algo`);
    const absent = [
      values.url === "" ? "RAIZ_RELAYER_URL" : undefined,
      values.keyId === "" ? "RAIZ_REGISTRY_KEY_ID" : undefined,
      values.secret === "" ? "RAIZ_REGISTRY_SECRET" : undefined,
    ].filter((n): n is string => n !== undefined);
    if (values.url !== "") io.out(`relayer: ${relayerOrigin(values.url)}`);
    if (values.keyId !== "") checkKeyId(values.keyId);
    if (values.secret !== "") {
      const keypair = keypairOf(values.secret);
      io.out(`llave registry ${values.keyId === "" ? "(sin id)" : values.keyId}, clave pública ${keypair.publicKey()}`);
    }
    if (absent.length > 0) {
      const list = absent.length === 1 ? absent[0] : `${absent.slice(0, -1).join(", ")} y ${absent.at(-1)}`;
      io.out(`${absent.length === 1 ? "falta" : "faltan"} ${list}: sin ${absent.length === 1 ? "ella" : "ellas"} no se puede sembrar de verdad.`);
    }
    io.out("peticiones, en orden:");
    io.out(`  1. GET /v1/health`);
    io.out(`  2. POST /v1/operator/territories  territorio ${plan.slug}  firmada con la llave registry`);
    for (const m of plan.merchants) {
      io.out(`  ${m.index + 2}. POST /v1/register-merchant  comercio ${m.index}/${total} ${m.address}  idempotency-key ${m.idempotencyKey}`);
    }
    return 0;
  }

  const conn = connection(values);
  const now = deps.now ?? Date.now;
  io.out(`relayer ${conn.origin}; llave registry ${conn.keyId}, clave pública ${conn.keypair.publicKey()}`);
  io.out(`fixture ${loaded.fileName} (sha256 ${loaded.sha256}): territorio ${plan.slug} y ${plural(total, "comercio", "comercios")}`);
  const known = await knownTxHashes(args.out, deployments.pool);
  const startedAt = new Date(now()).toISOString();
  const outcome = await runSeed(plan, deployments, {
    client: new RelayerClient(conn.origin, deps.fetch ?? fetch),
    keypair: conn.keypair,
    keyId: conn.keyId,
    known,
    sleep: deps.sleep ?? ((ms) => new Promise((resolve) => setTimeout(resolve, ms))),
    now,
    log: io.out,
    retryDelaysMs: deps.retryDelaysMs ?? RETRY_DELAYS_MS,
  });
  const finishedAt = new Date(now()).toISOString();

  const count = (status: string): number => outcome.merchants.filter((m) => m.status === status).length;
  const registered = count("registrado");
  io.out(
    `resumen: territorio ${outcome.territory.status}; comercios: ${registered} registrados, ${count("ya estaba")} ya estaban, ${count("falta")} faltan`,
  );

  if (registered > 0 || outcome.territory.status === "registrado") {
    const path = await writeEvidence(args.out, evidenceRecord(outcome, { loaded, deployments, plan, conn, consent: args.consent, startedAt, finishedAt }));
    io.out(`evidencia: ${path}`);
  } else {
    io.out("nada nuevo: no se escribe evidencia");
  }

  const stop = outcome.stoppedBy;
  if (stop === null) return 0;
  io.err(`error (${stop.code}${stop.httpStatus === null ? "" : `, HTTP ${stop.httpStatus}`}) ${stop.message}`);
  for (const hint of stop.hints) io.err(`  ${hint}`);
  if (stop.httpStatus === 429) {
    const left = count("falta");
    const wait = stop.retryAfterSeconds === null ? "cuando pase el cupo" : `dentro de ${stop.retryAfterSeconds} s`;
    io.err(`  Cupo agotado: ${left === 1 ? "falta 1 comercio" : `faltan ${left} comercios`}. Vuelve a correr la siembra ${wait}: seguirá donde se quedó.`);
    return 3;
  }
  return 1;
}

function evidenceRecord(
  outcome: SeedOutcome,
  ctx: {
    loaded: Awaited<ReturnType<typeof loadFixture>>;
    deployments: Awaited<ReturnType<typeof readDeployments>>;
    plan: ReturnType<typeof planSeed>;
    conn: Connection;
    consent: string;
    startedAt: string;
    finishedAt: string;
  },
): EvidenceRecord {
  const item = (r: { status: EvidenceRecord["territory"]["status"]; txHash: string | null; ledger: number | null; pendingTxHash: string | null }) => ({
    status: r.status,
    txHash: r.txHash,
    ledger: r.ledger,
    ...(r.pendingTxHash === null ? {} : { pendingTxHash: r.pendingTxHash }),
  });
  const stop = outcome.stoppedBy;
  return {
    schema: EVIDENCE_SCHEMA,
    startedAt: ctx.startedAt,
    finishedAt: ctx.finishedAt,
    complete: stop === null,
    stoppedBy: stop === null ? null : { code: stop.code, httpStatus: stop.httpStatus, retryAfterSeconds: stop.retryAfterSeconds },
    fixture: { file: ctx.loaded.fileName, sha256: ctx.loaded.sha256, slug: ctx.plan.slug },
    deployment: { network: ctx.deployments.network, release: ctx.deployments.release, pool: ctx.deployments.pool, operator: ctx.deployments.operator },
    relayer: { origin: ctx.conn.origin, version: outcome.relayer.version, release: outcome.relayer.release, audience: ctx.plan.audience },
    registryKeyId: ctx.conn.keyId,
    consent: ctx.consent,
    territory: { id: ctx.plan.territoryId, ...item(outcome.territory) },
    merchants: outcome.merchants.map((m) => ({ index: m.index, address: m.address, idempotencyKey: m.idempotencyKey, ...item(m) })),
  };
}

const consoleIo: CliIo = {
  out: (line) => console.log(line),
  err: (line) => console.error(line),
};

if (import.meta.main) process.exitCode = await main(process.argv.slice(2));

/**
 * `verify`: sin red. Recalcula la métrica desde las páginas crudas archivadas
 * y la compara con `metric.json`. Una carpeta que no existe, vacía o con solo
 * `.gitkeep` todavía no tiene métrica archivada. Si la tiene, comprueba, por
 * este orden:
 *
 *  1. que `metric.json` tiene la forma esperada y, si se da `deployments.json`,
 *     que es de su Pool (`contracts.pool.id`) y de su red;
 *  2. que están las páginas que lista, ni una más ni una menos, y que el
 *     contenido de cada una tiene la huella anotada;
 *  3. que las páginas forman una cadena que cubre el rango (chain.ts): la
 *     primera se pidió desde `desde`, cada una con el cursor de la anterior,
 *     todas con el filtro del Pool y `payment_v2`, el RPC conservaba `desde` al
 *     servir la primera, los cursores avanzan y la última es la primera cuyo
 *     cursor recorrió `hasta`;
 *  4. que la definición, aplicada a los eventos de las páginas, da los mismos
 *     conteos, el mismo cociente y el mismo desglose de lo que no entró.
 *
 * Devuelve la lista de problemas; vacía si todo coincide.
 */
import { readdir, readFile, stat } from "node:fs/promises";
import { join } from "node:path";
import { contentSha256, holdsNoMetric, METRIC_FILE, METRIC_SCHEMA, type MetricFile, PAGES_DIR } from "./archive.ts";
import { chainProblems, isLedgerNumber, type PageRecord } from "./chain.ts";
import { computeMetric, NO_DATA } from "./definition.ts";
import { type MetricDeployments, readDeployments } from "./deployments.ts";
import { MetricError } from "./errors.ts";
import { PAYMENT_V2 } from "./payment-v2.ts";

export type VerifyResult =
  /** La carpeta no existe, está vacía o tiene solo `.gitkeep`: todavía no hay métrica archivada. */
  | { status: "absent"; dir: string }
  | { status: "ok"; dir: string; metric: MetricFile }
  | { status: "mismatch"; dir: string; problems: string[] };

export interface VerifyOptions {
  /**
   * `deployments.json` de esquema 2. Si se da, la métrica archivada tiene que
   * ser de su Pool (`contracts.pool.id`) y de su red (`networkPassphrase`).
   * Solo se lee si hay métrica archivada.
   */
  deploymentsPath?: string | undefined;
}

const EXCLUDED_KEYS = ["notContract", "otherContract", "otherTopic", "failedCall", "outOfRange"] as const;

function isCount(n: unknown): n is number {
  return typeof n === "number" && Number.isSafeInteger(n) && n >= 0;
}

/** La forma de metric.json. Devuelve los problemas; vacía si la tiene. */
function shapeProblems(value: unknown): string[] {
  if (typeof value !== "object" || value === null || Array.isArray(value)) return ["metric.json no es un objeto JSON"];
  const m = value as Record<string, unknown>;
  const problems: string[] = [];
  const need = (ok: boolean, what: string) => {
    if (!ok) problems.push(`metric.json: ${what}`);
  };
  need(m.schema === METRIC_SCHEMA, `el esquema no es ${METRIC_SCHEMA}`);
  need(typeof m.network === "string" && typeof m.networkPassphrase === "string", "falta la red");
  need(typeof m.contract === "string", "falta el contrato");
  need(m.event === PAYMENT_V2, `el evento no es ${PAYMENT_V2}`);
  need(isLedgerNumber(m.fromLedger) && isLedgerNumber(m.toLedger) && (m.fromLedger as number) <= (m.toLedger as number), "el rango no son dos ledgers en orden");
  need(isCount(m.total) && isCount(m.contributing), "faltan los dos conteos");
  need(m.ratio === NO_DATA || typeof m.ratio === "number", `el cociente no es un número ni "${NO_DATA}"`);
  const rpc = m.rpc as Record<string, unknown> | undefined;
  need(typeof rpc === "object" && rpc !== null && isLedgerNumber(rpc.oldestLedger) && isLedgerNumber(rpc.latestLedger), "falta qué ledgers conservaba el RPC");
  const events = m.events as Record<string, unknown> | undefined;
  const excluded = (typeof events === "object" && events !== null ? events.excluded : undefined) as Record<string, unknown> | undefined;
  need(
    typeof events === "object" &&
      events !== null &&
      isCount(events.served) &&
      isCount(events.duplicates) &&
      typeof excluded === "object" &&
      excluded !== null &&
      EXCLUDED_KEYS.every((key) => isCount(excluded[key])),
    "falta el desglose de los eventos servidos",
  );
  need(
    Array.isArray(m.pages) &&
      m.pages.length > 0 &&
      m.pages.every((p: unknown) => typeof p === "object" && p !== null && typeof (p as Record<string, unknown>).file === "string" && typeof (p as Record<string, unknown>).sha256 === "string"),
    "falta la lista de páginas",
  );
  return problems;
}

async function readJson(path: string): Promise<unknown> {
  const text = await readFile(path, "utf8");
  try {
    return JSON.parse(text);
  } catch (e) {
    throw new MetricError("ARCHIVE", `${path} no es JSON (${(e as Error).message})`);
  }
}

async function isDirectory(path: string): Promise<boolean> {
  try {
    return (await stat(path)).isDirectory();
  } catch (e) {
    if ((e as NodeJS.ErrnoException).code === "ENOENT") return false;
    throw e;
  }
}

/** ¿Es la métrica archivada del Pool y de la red de deployments.json? */
function bindingProblems(metric: MetricFile, deployments: MetricDeployments, path: string): string[] {
  const problems: string[] = [];
  if (metric.contract !== deployments.pool) problems.push(`metric.json: es del Pool ${metric.contract} y el de ${path} es ${deployments.pool}`);
  if (metric.networkPassphrase !== deployments.networkPassphrase) {
    problems.push(`metric.json: es de la red "${metric.networkPassphrase}" y ${path} es de "${deployments.networkPassphrase}"`);
  }
  return problems;
}

export async function verifyArchive(dir: string, options: VerifyOptions = {}): Promise<VerifyResult> {
  if (!(await isDirectory(dir)) || holdsNoMetric(await readdir(dir))) return { status: "absent", dir };
  const path = options.deploymentsPath;
  const binding = path === undefined ? undefined : { path, deployments: await readDeployments(path) };
  const metricPath = join(dir, METRIC_FILE);
  let parsed: unknown;
  try {
    parsed = await readJson(metricPath);
  } catch (e) {
    if (e instanceof MetricError) return { status: "mismatch", dir, problems: [e.message] };
    return { status: "mismatch", dir, problems: [`no se puede leer ${METRIC_FILE}: ${(e as Error).message}`] };
  }
  const shape = shapeProblems(parsed);
  if (shape.length > 0) return { status: "mismatch", dir, problems: shape };
  const metric = parsed as MetricFile;
  // 1. Con deployments.json, la métrica tiene que ser la de su Pool y su red; si no lo es, lo demás no importa.
  if (binding !== undefined) {
    const unbound = bindingProblems(metric, binding.deployments, binding.path);
    if (unbound.length > 0) return { status: "mismatch", dir, problems: unbound };
  }
  const problems: string[] = [];

  // 2. Las páginas: las que lista metric.json, con su huella, y ninguna más.
  const listed = new Set(metric.pages.map((p) => p.file));
  const onDisk = (await isDirectory(join(dir, PAGES_DIR))) ? (await readdir(join(dir, PAGES_DIR))).map((name) => `${PAGES_DIR}/${name}`) : [];
  for (const file of onDisk) {
    if (!listed.has(file)) problems.push(`${file} está en la carpeta y metric.json no la lista`);
  }
  const pages: PageRecord[] = [];
  for (const entry of metric.pages) {
    if (!onDisk.includes(entry.file)) {
      problems.push(`${entry.file} falta en la carpeta`);
      continue;
    }
    let content: unknown;
    try {
      content = await readJson(join(dir, entry.file));
    } catch (e) {
      problems.push(e instanceof MetricError ? e.message : `${entry.file}: no se puede leer (${(e as Error).message})`);
      continue;
    }
    if (contentSha256(content) !== entry.sha256) problems.push(`${entry.file}: su contenido cambió (la huella no coincide con la de metric.json)`);
    const record = content as Record<string, unknown>;
    if (typeof record !== "object" || record === null || typeof record.request !== "object" || typeof record.response !== "object" || record.request === null || record.response === null) {
      problems.push(`${entry.file}: no tiene la forma { request, response }`);
      continue;
    }
    pages.push({ file: entry.file, request: record.request as Record<string, unknown>, response: record.response as Record<string, unknown> });
  }
  if (problems.length > 0) return { status: "mismatch", dir, problems };

  // 3. La cadena cubre el rango.
  problems.push(...chainProblems(metric, pages));
  const first = pages[0] as PageRecord;
  const last = pages.at(-1) as PageRecord;
  if (metric.rpc.oldestLedger !== first.response.oldestLedger) {
    problems.push(`rpc.oldestLedger: metric.json dice ${metric.rpc.oldestLedger} y la primera página, ${String(first.response.oldestLedger)}`);
  }
  if (metric.rpc.latestLedger !== last.response.latestLedger) {
    problems.push(`rpc.latestLedger: metric.json dice ${metric.rpc.latestLedger} y la última página, ${String(last.response.latestLedger)}`);
  }

  // 4. La definición, otra vez.
  const events = pages.flatMap((page) => (Array.isArray(page.response.events) ? (page.response.events as unknown[]) : []));
  try {
    const { result } = computeMetric(events, { contractId: metric.contract, fromLedger: metric.fromLedger, toLedger: metric.toLedger });
    const compare = (what: string, recorded: unknown, recomputed: unknown) => {
      if (recorded !== recomputed) problems.push(`${what}: metric.json dice ${JSON.stringify(recorded)} y el recálculo da ${JSON.stringify(recomputed)}`);
    };
    compare("total", metric.total, result.total);
    compare("encendidos (contributing)", metric.contributing, result.contributing);
    compare("cociente (ratio)", metric.ratio, result.ratio);
    compare("eventos servidos", metric.events.served, result.served);
    compare("copias repetidas", metric.events.duplicates, result.duplicates);
    for (const key of EXCLUDED_KEYS) compare(`excluidos por ${key}`, metric.events.excluded[key], result.excluded[key]);
  } catch (e) {
    if (!(e instanceof MetricError)) throw e;
    problems.push(`la definición no se puede aplicar a los eventos archivados: ${e.message}`);
  }

  return problems.length > 0 ? { status: "mismatch", dir, problems } : { status: "ok", dir, metric };
}

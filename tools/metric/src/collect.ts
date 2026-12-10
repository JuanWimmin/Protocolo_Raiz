/**
 * `collect`: lee del RPC los eventos `payment_v2` del Pool en `[desde, hasta]`,
 * aplica la definición y archiva las páginas crudas y `metric.json`.
 *
 * Cómo se comporta `getEvents` (documentación vigente del RPC y medido contra
 * el RPC 30.0.1 de testnet el 2026-12-09):
 *
 *  - `startLedger` incluido; `endLedger` excluido. Un cursor no se puede
 *    combinar con `startLedger` ni con `endLedger` ("ledger ranges and cursor
 *    cannot both be set"): la primera página se pide por ledger y las demás por
 *    cursor, y lo que pase de `hasta` se descarta al aplicar la definición.
 *  - Recorre como mucho 10.000 ledgers por llamada y devuelve un cursor aunque
 *    la página venga vacía. Una página corta no significa que no haya más: se
 *    sigue mientras el cursor no haya recorrido `hasta`.
 *  - Un ledger de inicio (o un cursor) por debajo del más antiguo que conserva,
 *    o por encima del último, hace fallar la llamada (-32600). El mensaje no se
 *    interpreta: se le pregunta a `getHealth` qué conserva y se decide con eso.
 *  - Hasta 10.000 eventos por página (100 por defecto); se piden 200, como el
 *    índice del relayer. Hasta 5 filtros y 5 contratos por filtro; en los temas,
 *    `*` vale por uno y `**`, solo al final, por cualquier número. Se pide
 *    `[payment_v2, "**"]`: un `payment_v2` con otra forma llega y hace fallar
 *    el cálculo, en vez de no llegar.
 *  - El RPC 30 ya no devuelve `inSuccessfulContractCall` (se quitó en la
 *    30.0.0, obsoleto desde el protocolo 23) y desde el protocolo 23 tampoco
 *    devuelve eventos de diagnóstico: los de tipo `contract` son los que
 *    quedaron en el ledger, y un evento de contrato solo queda si la
 *    transacción tuvo éxito. No hay un campo que distinga un evento de una
 *    transacción fallida; si un RPC anterior lo trae en `false`, no cuenta.
 */
import { readFile } from "node:fs/promises";
import { type ArchivedPage, assertOutFree, contentSha256, METRIC_SCHEMA, type MetricFile, pageFile, type WriteHooks, writeArchive } from "./archive.ts";
import { chainProblems, eventFilters, isLedgerNumber, type PageRecord } from "./chain.ts";
import { parsePosition, scannedThrough, type EventPosition } from "./cursor.ts";
import { computeMetric } from "./definition.ts";
import { readDeployments } from "./deployments.ts";
import { describeError, MetricError } from "./errors.ts";
import { PAYMENT_V2 } from "./payment-v2.ts";
import type { GetEventsRequest, MetricRpc, RawGetEventsResponse, RpcHealth } from "./rpc.ts";

/** Eventos por página. */
export const PAGE_LIMIT = 200;
/** Un tope para no quedarse dando vueltas con un RPC que avanza de a poco. */
export const MAX_PAGES = 10_000;
/** Intentos de cada llamada al RPC y esperas entre ellos. */
export const DEFAULT_RETRY = { attempts: 3, delaysMs: [2_000, 5_000] } as const;

export const DEFINITION_DOC = "docs/metric.md";

export interface CollectOptions {
  rpc: MetricRpc;
  /** Solo para anotar en metric.json el esquema y el host del RPC. */
  rpcUrl: string;
  deploymentsPath: string;
  fromLedger: number;
  toLedger: number;
  out: string;
  pageLimit?: number | undefined;
  retry?: { attempts: number; delaysMs: readonly number[] } | undefined;
  sleep?: ((ms: number) => Promise<void>) | undefined;
  now?: (() => Date) | undefined;
  hooks?: WriteHooks | undefined;
}

const realSleep = (ms: number) => new Promise<void>((done) => setTimeout(done, ms));

async function toolInfo(): Promise<{ name: string; version: string }> {
  const pkg = JSON.parse(await readFile(new URL("../package.json", import.meta.url), "utf8")) as { name: string; version: string };
  return { name: pkg.name, version: pkg.version };
}

function retentionError(fromLedger: number, oldest: number): MetricError {
  return new MetricError(
    "RETENTION",
    `el RPC ya no conserva el principio del rango: conserva desde el ledger ${oldest} y el rango empieza en el ${fromLedger}. ` +
      "Un valor parcial no se publica como completo: la métrica de ese rango solo se puede recomprobar desde los eventos archivados.",
  );
}

function checkHealth(health: RpcHealth): RpcHealth {
  if (!isLedgerNumber(health.oldestLedger) || !isLedgerNumber(health.latestLedger) || health.oldestLedger > health.latestLedger) {
    throw new MetricError("RPC", "getHealth no dijo qué rango de ledgers conserva el RPC");
  }
  return health;
}

/** El ledger al que apunta una petición: el de inicio o el de su cursor. */
function askedLedger(request: GetEventsRequest): number | undefined {
  return request.cursor === undefined ? request.startLedger : parsePosition(request.cursor)?.ledger;
}

/** Comprueba la forma de una página y devuelve la posición de su cursor. */
function checkPage(response: RawGetEventsResponse, request: GetEventsRequest): EventPosition {
  if (typeof response !== "object" || response === null || !Array.isArray(response.events)) {
    throw new MetricError("RPC", "getEvents devolvió una respuesta sin lista de eventos");
  }
  if (!isLedgerNumber(response.latestLedger) || !isLedgerNumber(response.oldestLedger)) {
    throw new MetricError("RPC", "getEvents no dijo qué rango de ledgers conserva (latestLedger, oldestLedger)");
  }
  const position = typeof response.cursor === "string" ? parsePosition(response.cursor) : undefined;
  if (position === undefined) throw new MetricError("RPC", `getEvents devolvió un cursor sin la forma esperada: ${JSON.stringify(response.cursor)}`);
  if (position.ledger > response.latestLedger) {
    throw new MetricError("RPC", `getEvents devolvió un cursor en el ledger ${position.ledger}, por delante del último que dice tener (${response.latestLedger})`);
  }
  const asked = askedLedger(request);
  if (asked !== undefined && position.ledger < asked) {
    throw new MetricError("RPC", `getEvents devolvió un cursor en el ledger ${position.ledger}, por detrás del pedido (${asked})`);
  }
  return position;
}

export async function collect(options: CollectOptions): Promise<MetricFile> {
  const { rpc, fromLedger, toLedger } = options;
  if (!isLedgerNumber(fromLedger) || !isLedgerNumber(toLedger)) throw new MetricError("USAGE", "los ledgers del rango son enteros positivos");
  if (fromLedger > toLedger) throw new MetricError("USAGE", `el rango está al revés: desde ${fromLedger} hasta ${toLedger}`);
  const limit = options.pageLimit ?? PAGE_LIMIT;
  const retry = options.retry ?? DEFAULT_RETRY;
  const sleep = options.sleep ?? realSleep;
  const deployments = await readDeployments(options.deploymentsPath);
  await assertOutFree(options.out);

  /** Una llamada al RPC con sus reintentos. `onError` decide si un fallo es definitivo. */
  async function call<T>(what: string, fn: () => Promise<T>, onError?: (e: unknown) => Promise<void>): Promise<T> {
    let last: unknown;
    for (let attempt = 1; attempt <= retry.attempts; attempt += 1) {
      try {
        return await fn();
      } catch (e) {
        if (e instanceof MetricError) throw e;
        last = e;
        await onError?.(e);
        if (attempt < retry.attempts) await sleep(retry.delaysMs[attempt - 1] ?? retry.delaysMs.at(-1) ?? 0);
      }
    }
    throw new MetricError("RPC", `${what} falló ${retry.attempts} veces; la última: ${describeError(last)}`);
  }

  const network = await call("getNetwork", () => rpc.getNetwork());
  if (network.passphrase !== deployments.networkPassphrase) {
    throw new MetricError(
      "NETWORK",
      `el RPC es de la red "${network.passphrase}" y deployments.json es de "${deployments.networkPassphrase}"`,
    );
  }
  const health = checkHealth(await call("getHealth", () => rpc.getHealth()));
  if (fromLedger < health.oldestLedger) throw retentionError(fromLedger, health.oldestLedger);
  if (toLedger > health.latestLedger) {
    throw new MetricError("RANGE_OPEN", `el rango todavía no terminó: acaba en el ledger ${toLedger} y el RPC va por el ${health.latestLedger}`);
  }

  const filters = eventFilters(deployments.pool);
  const pages: ArchivedPage[] = [];
  let request: GetEventsRequest = { filters, startLedger: fromLedger, limit };
  let stalls = 0;
  for (;;) {
    if (pages.length >= MAX_PAGES) throw new MetricError("RPC", `el rango no se terminó de leer en ${MAX_PAGES} páginas`);
    const current: GetEventsRequest = request;
    const response: RawGetEventsResponse = await call("getEvents", () => rpc.getEvents(current), async () => {
      // ¿Falló porque lo pedido ya no está? Lo dice el rango que conserva el RPC, no el mensaje.
      const now = checkHealth(await call("getHealth", () => rpc.getHealth()));
      const asked = askedLedger(current);
      if (asked !== undefined && asked < now.oldestLedger) throw retentionError(fromLedger, now.oldestLedger);
    });
    const position = checkPage(response, current);
    if (pages.length === 0 && response.oldestLedger > fromLedger) throw retentionError(fromLedger, response.oldestLedger);
    const through = scannedThrough(position);
    const advanced = current.cursor === undefined || response.cursor > current.cursor;
    if (!advanced && through < toLedger) {
      // El mismo cursor sin haber llegado a `hasta`: un nodo detrás del balanceador que va atrasado. Se espera y se repite.
      stalls += 1;
      if (stalls >= retry.attempts) {
        throw new MetricError("RPC", `getEvents no avanza del ledger ${position.ledger} y el rango acaba en el ${toLedger}`);
      }
      await sleep(retry.delaysMs[stalls - 1] ?? retry.delaysMs.at(-1) ?? 0);
      continue;
    }
    stalls = 0;
    pages.push({ request: current, response });
    if (through >= toLedger) break;
    request = { filters, cursor: response.cursor, limit };
  }

  // La misma comprobación de cadena que hace verify, sobre las páginas tal como
  // quedarán escritas: collect no escribe una carpeta que verify rechazaría.
  const records: PageRecord[] = pages.map((page, index) => ({
    file: pageFile(index),
    ...(JSON.parse(JSON.stringify(page)) as Omit<PageRecord, "file">),
  }));
  const broken = chainProblems({ contract: deployments.pool, fromLedger, toLedger }, records);
  if (broken.length > 0) {
    throw new MetricError("ARCHIVE", `las páginas leídas no forman la cadena que exige verify; no se archiva nada: ${broken.join("; ")}`);
  }

  const events = pages.flatMap((page) => page.response.events);
  const { result } = computeMetric(events, { contractId: deployments.pool, fromLedger, toLedger });
  const first = pages[0] as ArchivedPage;
  const last = pages.at(-1) as ArchivedPage;
  const metric: MetricFile = {
    schema: METRIC_SCHEMA,
    definition: DEFINITION_DOC,
    network: deployments.network,
    networkPassphrase: deployments.networkPassphrase,
    contract: deployments.pool,
    event: PAYMENT_V2,
    fromLedger,
    toLedger,
    total: result.total,
    contributing: result.contributing,
    ratio: result.ratio,
    rpc: { origin: new URL(options.rpcUrl).origin, oldestLedger: first.response.oldestLedger, latestLedger: last.response.latestLedger },
    events: { served: result.served, duplicates: result.duplicates, excluded: result.excluded },
    pages: pages.map((page, index) => ({ file: pageFile(index), sha256: contentSha256(page) })),
    collectedAt: (options.now?.() ?? new Date()).toISOString(),
    tool: await toolInfo(),
  };
  await writeArchive(options.out, metric, pages, options.hooks);
  return metric;
}

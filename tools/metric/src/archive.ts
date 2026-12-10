/**
 * La carpeta de evidencia (`evidence/e3/metric/`):
 *
 *   metric.json        el resultado, con la lista de páginas y su huella
 *   pages/0001.json    cada página de getEvents: { request, response }, la
 *   pages/0002.json    respuesta tal como la devolvió el RPC
 *   …
 *
 * Se escribe todo o nada: en una carpeta temporal junto a la de destino, que
 * se renombra al final. Si algo falla antes, la temporal se borra y la de
 * destino no llega a existir.
 *
 * La huella de cada página es el SHA-256 de su contenido JSON en una línea
 * (`JSON.stringify` sin espacios), no de los bytes del archivo: así no cambia
 * si git convierte los finales de línea al sacar el repo en Windows.
 */
import { createHash } from "node:crypto";
import { mkdir, mkdtemp, readdir, rename, rm, rmdir, stat, writeFile } from "node:fs/promises";
import { basename, dirname, join, resolve } from "node:path";
import type { Excluded, NO_DATA } from "./definition.ts";
import { MetricError } from "./errors.ts";
import type { GetEventsRequest, RawGetEventsResponse } from "./rpc.ts";

export const METRIC_SCHEMA = "raiz-metric/1";
export const METRIC_FILE = "metric.json";
export const PAGES_DIR = "pages";
/** El archivo vacío que mantiene en git una carpeta sin contenido. */
export const PLACEHOLDER = ".gitkeep";

/**
 * ¿Están en la carpeta solo cosas que no son una métrica? Una carpeta de
 * evidencia vacía, o con solo `.gitkeep`, todavía no tiene métrica archivada.
 */
export function holdsNoMetric(entries: readonly string[]): boolean {
  return entries.every((name) => name === PLACEHOLDER);
}

export interface ArchivedPage {
  /** La petición que se hizo, sin la URL del RPC. */
  request: GetEventsRequest;
  /** La respuesta, tal como la devolvió el RPC. */
  response: RawGetEventsResponse;
}

export interface PageEntry {
  /** Ruta relativa a la carpeta, con barras normales: `pages/0001.json`. */
  file: string;
  /** SHA-256 del contenido JSON de la página en una línea. */
  sha256: string;
}

export interface MetricFile {
  schema: typeof METRIC_SCHEMA;
  /** Dónde está publicada la definición. */
  definition: string;
  network: string;
  networkPassphrase: string;
  /** El Pool (C…). */
  contract: string;
  event: string;
  fromLedger: number;
  toLedger: number;
  total: number;
  contributing: number;
  ratio: number | typeof NO_DATA;
  rpc: {
    /** Esquema y host del RPC, sin ruta ni consulta: una clave de un proveedor no acaba en el repo. */
    origin: string;
    /** El ledger más antiguo que conservaba el RPC al servir la primera página. */
    oldestLedger: number;
    /** El último ledger que tenía el RPC al servir la última página. */
    latestLedger: number;
  };
  events: {
    served: number;
    duplicates: number;
    excluded: Excluded;
  };
  pages: PageEntry[];
  collectedAt: string;
  tool: { name: string; version: string };
}

export function pageFile(index: number): string {
  return `${PAGES_DIR}/${String(index + 1).padStart(4, "0")}.json`;
}

export function contentSha256(value: unknown): string {
  return createHash("sha256").update(JSON.stringify(value), "utf8").digest("hex");
}

export function jsonText(value: unknown): string {
  return `${JSON.stringify(value, null, 2)}\n`;
}

async function exists(path: string): Promise<boolean> {
  try {
    await stat(path);
    return true;
  } catch (e) {
    if ((e as NodeJS.ErrnoException).code === "ENOENT") return false;
    throw e;
  }
}

/**
 * La carpeta de destino no puede tener ya algo: la evidencia no se
 * sobrescribe. Una carpeta vacía, o con solo `.gitkeep`, sí vale.
 */
export async function assertOutFree(out: string): Promise<void> {
  if (!(await exists(out))) return;
  const info = await stat(out);
  if (!info.isDirectory()) throw new MetricError("ARCHIVE", `${out} existe y no es una carpeta`);
  if (!holdsNoMetric(await readdir(out))) {
    throw new MetricError("ARCHIVE", `${out} ya tiene contenido: la evidencia archivada no se sobrescribe; elige otra carpeta o bórrala a mano`);
  }
}

const sleep = (ms: number) => new Promise<void>((done) => setTimeout(done, ms));

/** En Windows, un antivirus o el indexador pueden tener abierta la carpeta un instante. */
async function renameDir(from: string, to: string): Promise<void> {
  for (let attempt = 1; ; attempt += 1) {
    try {
      await rename(from, to);
      return;
    } catch (e) {
      const code = (e as NodeJS.ErrnoException).code;
      if (attempt >= 5 || (code !== "EPERM" && code !== "EBUSY" && code !== "EACCES")) throw e;
      await sleep(100 * attempt);
    }
  }
}

export interface WriteHooks {
  /** Solo para los tests: corre con todo escrito en la temporal, justo antes de renombrarla. */
  beforeRename?: ((tmp: string) => void | Promise<void>) | undefined;
}

/** Escribe la carpeta entera o nada. */
export async function writeArchive(out: string, metric: MetricFile, pages: readonly ArchivedPage[], hooks: WriteHooks = {}): Promise<void> {
  const target = resolve(out);
  const parent = dirname(target);
  await mkdir(parent, { recursive: true });
  const tmp = await mkdtemp(join(parent, `.${basename(target)}.tmp-`));
  try {
    await mkdir(join(tmp, PAGES_DIR));
    for (const [index, page] of pages.entries()) {
      await writeFile(join(tmp, pageFile(index)), jsonText(page), "utf8");
    }
    await writeFile(join(tmp, METRIC_FILE), jsonText(metric), "utf8");
    await hooks.beforeRename?.(tmp);
    // Si la de destino existe, está vacía o tiene solo .gitkeep: se quita para poder renombrar encima.
    if (await exists(target)) {
      await assertOutFree(target);
      await rm(join(target, PLACEHOLDER), { force: true });
      await rmdir(target);
    }
    await renameDir(tmp, target);
  } catch (e) {
    await rm(tmp, { recursive: true, force: true });
    if (e instanceof MetricError) throw e;
    throw new MetricError("ARCHIVE", `no se pudo escribir la evidencia en ${out}: ${(e as Error).message}`);
  }
}

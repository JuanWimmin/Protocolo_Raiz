/**
 * Escritura de un archivo nuevo, entero o nada: lo usan footprints y report, que no pisan un archivo
 * que ya existe (el plan tampoco pisa su carpeta; submit sí reescribe su resultado, a propósito).
 */
import { rename, rm, stat, writeFile } from "node:fs/promises";
import { describeError, TtlError } from "./errors.ts";

async function exists(path: string): Promise<boolean> {
  try {
    await stat(path);
    return true;
  } catch {
    return false;
  }
}

/** Falla si `path` ya existe: se comprueba antes de trabajar, para no hacerlo en balde. */
export async function assertFileFree(path: string): Promise<void> {
  if (await exists(path)) throw new TtlError("OUTPUT", `${path} ya existe: no se pisa; elige otro nombre o bórralo a mano`);
}

/** Escribe `text` en `path`, que no puede existir, por un temporal y un renombrado: o queda entero, o no queda. */
export async function writeNewFile(path: string, text: string): Promise<void> {
  await assertFileFree(path);
  const temp = `${path}.${process.pid}.tmp`;
  try {
    await writeFile(temp, text, { encoding: "utf8", flag: "wx" });
    await assertFileFree(path);
    await rename(temp, path);
  } catch (e) {
    await rm(temp, { force: true });
    if (e instanceof TtlError) throw e;
    throw new TtlError("OUTPUT", `no se pudo escribir ${path}: ${describeError(e)}`);
  }
}

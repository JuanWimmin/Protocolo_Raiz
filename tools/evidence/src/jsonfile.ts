// JSON de los archivos que escribe la herramienta: dos espacios, claves en el orden en que se
// construye cada objeto, LF y salto de línea final. La forma canónica de un valor es una sola.
import { readFileSync, writeFileSync } from "node:fs";

export function toCanonicalJson(value: unknown): string {
  return `${JSON.stringify(value, null, 2)}\n`;
}

export const NOT_CANONICAL = "no está en la forma canónica (JSON con dos espacios, LF, salto de línea final y las claves en el orden del esquema)";

export function writeCanonicalJson(path: string, value: unknown): void {
  writeFileSync(path, toCanonicalJson(value), "utf8");
}

export type JsonRead = { ok: true; text: string; value: unknown } | { ok: false; message: string };

export function readJson(path: string): JsonRead {
  let text: string;
  try {
    text = readFileSync(path, "utf8");
  } catch (error) {
    return { ok: false, message: `no se pudo leer: ${(error as NodeJS.ErrnoException).code ?? (error as Error).message}` };
  }
  try {
    return { ok: true, text, value: JSON.parse(text) as unknown };
  } catch (error) {
    return { ok: false, message: `no es JSON válido: ${(error as Error).message}` };
  }
}

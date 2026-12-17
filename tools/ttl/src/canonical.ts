/**
 * JSON canónico: las claves de cada objeto ordenadas, sin `undefined`, y siempre igual para el
 * mismo valor. `canonicalJson` es la forma en disco (dos espacios, LF y salto final);
 * `compactJson`, la que se resume con SHA-256 (sin espacios), para que la huella no cambie si
 * git convierte los finales de línea al sacar el repo en Windows.
 */
import { createHash } from "node:crypto";

function sorted(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(sorted);
  if (typeof value === "object" && value !== null) {
    const out: Record<string, unknown> = {};
    for (const key of Object.keys(value).sort()) {
      const v = (value as Record<string, unknown>)[key];
      if (v !== undefined) out[key] = sorted(v);
    }
    return out;
  }
  if (typeof value === "bigint") throw new TypeError("JSON canónico: un bigint va como cadena");
  return value;
}

export function canonicalJson(value: unknown): string {
  return `${JSON.stringify(sorted(value), null, 2)}\n`;
}

export function compactJson(value: unknown): string {
  return JSON.stringify(sorted(value));
}

export function sha256Hex(text: string | Uint8Array): string {
  return createHash("sha256").update(text).digest("hex");
}

/** La huella del contenido de un valor JSON: SHA-256 de su forma compacta y canónica. */
export function contentSha256(value: unknown): string {
  return sha256Hex(compactJson(value));
}

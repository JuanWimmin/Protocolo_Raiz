// Las piezas con las que se arman los mensajes de docs/protocol/pocket-envelope-v1.md. Los enteros van
// en big-endian y con ancho fijo. Un valor que no cabe es un error: nunca se recorta.
import { createHash } from "node:crypto";

export const ascii = (text: string): Buffer => Buffer.from(text, "ascii");

export function sha256(...parts: Uint8Array[]): Buffer {
  const hash = createHash("sha256");
  for (const part of parts) hash.update(part);
  return hash.digest();
}

function unsigned(value: bigint, bytes: number, max: bigint): Buffer {
  if (value < 0n || value > max) throw new RangeError(`${value} no cabe`);
  return Buffer.from(value.toString(16).padStart(2 * bytes, "0"), "hex");
}

export function u32(value: number): Buffer {
  if (!Number.isInteger(value)) throw new RangeError(`${value} no es un entero`);
  return unsigned(BigInt(value), 4, 2n ** 32n - 1n);
}

/** Un monto: i128 del contrato, mayor que cero. */
export function i128(value: bigint): Buffer {
  if (value <= 0n) throw new RangeError(`el monto ${value} no es mayor que cero`);
  return unsigned(value, 16, 2n ** 127n - 1n);
}

/** El mismo monto en el contenedor, que solo admite los que caben en un i64. */
export function i64(value: bigint): Buffer {
  if (value <= 0n) throw new RangeError(`el monto ${value} no es mayor que cero`);
  return unsigned(value, 8, 2n ** 63n - 1n);
}

export function exactly(value: Uint8Array, bytes: number, what: string): Uint8Array {
  if (value.length !== bytes) throw new RangeError(`${what}: ${value.length} bytes, y son ${bytes}`);
  return value;
}

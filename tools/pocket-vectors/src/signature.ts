// La firma del sobre: ECDSA P-256 sobre el SHA-256 del mensaje.
import { createPublicKey, verify, type KeyObject } from "node:crypto";

/** n, el orden de la curva P-256. */
export const P256_ORDER = 0xffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551n;
export const P256_HALF_ORDER = P256_ORDER / 2n;

const toScalar = (bytes: Uint8Array): bigint => BigInt("0x" + Buffer.from(bytes).toString("hex"));
const fromScalar = (value: bigint): Buffer => Buffer.from(value.toString(16).padStart(64, "0"), "hex");

export const isLowS = (signature: Uint8Array): boolean => toScalar(signature.subarray(32)) <= P256_HALF_ORDER;

/** Lee un entero de DER en su única forma válida. Devuelve su valor y dónde acaba. */
function readInteger(der: Uint8Array, at: number): [bigint, number] {
  const length = der[at + 1] ?? 0;
  const bytes = der.subarray(at + 2, at + 2 + length);
  if (der[at] !== 0x02 || length < 1 || length > 33 || bytes.length !== length) throw new Error("DER: entero mal formado");
  if (bytes[0]! > 0x7f) throw new Error("DER: entero negativo");
  if (bytes[0] === 0 && (length === 1 || bytes[1]! < 0x80)) throw new Error("DER: entero cero o con ceros de sobra");
  const value = toScalar(bytes);
  if (value >= P256_ORDER) throw new Error("DER: valor fuera de la curva");
  return [value, at + 2 + length];
}

/**
 * De la firma DER que da el Keystore de Android a los 64 bytes r ‖ s que pide la red, con s en la mitad
 * baja: si s > n/2, se usa n − s, que es la misma firma. La red rechaza la otra forma.
 */
export function derToRaw(der: Uint8Array): Buffer {
  if (der[0] !== 0x30 || der[1] !== der.length - 2 || der.length > 72) throw new Error("DER: secuencia mal formada");
  const [r, afterR] = readInteger(der, 2);
  const [s, end] = readInteger(der, afterR);
  if (end !== der.length) throw new Error("DER: sobran bytes");
  return Buffer.concat([fromScalar(r), fromScalar(s > P256_HALF_ORDER ? P256_ORDER - s : s)]);
}

/** Lo que precede a los 65 bytes de la clave en su SubjectPublicKeyInfo. */
const SPKI_PREFIX = Buffer.from("3059301306072a8648ce3d020106082a8648ce3d030107034200", "hex");

/** Con la criptografía de Node (OpenSSL), que no es la que firma los vectores. */
export function verifyEnvelope(publicKey: Uint8Array, message: Uint8Array, signature: Uint8Array): boolean {
  if (publicKey.length !== 65 || signature.length !== 64 || !isLowS(signature)) return false;
  let key: KeyObject;
  try {
    key = createPublicKey({ key: Buffer.concat([SPKI_PREFIX, publicKey]), format: "der", type: "spki" });
  } catch {
    return false; // No es un punto de la curva.
  }
  return verify("sha256", message, { key, dsaEncoding: "ieee-p1363" }, signature);
}

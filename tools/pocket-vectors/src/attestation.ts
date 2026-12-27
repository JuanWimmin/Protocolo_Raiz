// Lo que liga la atestación de las llaves al bolsillo: el reto y el paquete de certificados.
import { ascii, sha256, u32 } from "./bytes.ts";
import { pocketRefBytes, type PocketRef } from "./envelope.ts";

export const ATTEST_DOMAIN = "RAIZ/POCKET/ATTEST/v1";
export const BUNDLE_DOMAIN = "RAIZ/POCKET/BUNDLE/v1";

/** El mismo para todas las llaves del bolsillo. Se elige `pocket_id` antes de generarlas. */
export const attestationChallenge = (pocket: PocketRef): Buffer => sha256(ascii(ATTEST_DOMAIN), pocketRefBytes(pocket));

/** Las cadenas de certificados (DER), en el orden de los índices y cada una desde el de la llave. */
export function attestationBundle(chains: Uint8Array[][]): Buffer {
  return Buffer.concat([
    ascii(BUNDLE_DOMAIN),
    u32(chains.length),
    ...chains.flatMap((chain) => [
      u32(chain.length),
      ...chain.flatMap((certificate) => [u32(certificate.length), certificate]),
    ]),
  ]);
}

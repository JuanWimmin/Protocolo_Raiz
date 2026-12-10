/**
 * La firma de las peticiones del operador, la misma que hace `signOperatorRequest` del relayer
 * (src/operator/auth.ts de raiz-relayer, documentada en su docs/api.md, "Firma de las
 * peticiones del operador"). Aquí solo hace falta firmar, no verificar.
 *
 * El mensaje son siete líneas unidas por "\n", sin salto final:
 *
 *   raiz-relayer-operator-v1
 *   <audiencia>          red:cuenta del operador, p. ej. testnet:GBLS…
 *   <MÉTODO>             en mayúsculas
 *   <ruta>               con la query, tal cual va en la petición
 *   <timestamp>          segundos Unix
 *   <nonce>              16 bytes aleatorios en base64url, 22 caracteres
 *   <sha256 del cuerpo>  hex en minúsculas, de los bytes exactos que se envían
 *
 * y se firma como mensaje SEP-53 (`Keypair.signMessage`), no como ed25519 del texto pelado.
 * El relayer acepta cada nonce una sola vez y el timestamp a ±120 s: cada intento se firma de
 * nuevo.
 */
import { createHash, randomBytes } from "node:crypto";
import type { Keypair } from "@stellar/stellar-sdk";

export const OPERATOR_AUTH_SCHEME = "raiz-relayer-operator-v1";

export type OperatorMessageParts = {
  audience: string;
  method: string;
  path: string;
  timestamp: number | string;
  nonce: string;
  body: Buffer | string;
};

export type SignParts = Omit<OperatorMessageParts, "timestamp" | "nonce"> & {
  keyId: string;
  /** Milisegundos Unix; por defecto, ahora. Solo los tests la fijan. */
  now?: number;
  /** Por defecto, 16 bytes aleatorios. Solo los tests lo fijan. */
  nonce?: string;
};

export function operatorAudience(network: string, operatorAccount: string): string {
  return `${network}:${operatorAccount}`;
}

export function operatorMessage(p: OperatorMessageParts): string {
  const bodyHash = createHash("sha256").update(p.body).digest("hex");
  return [OPERATOR_AUTH_SCHEME, p.audience, p.method.toUpperCase(), p.path, String(p.timestamp), p.nonce, bodyHash].join("\n");
}

/** Las cuatro cabeceras `x-raiz-*` de una petición del operador. */
export function signOperatorRequest(keypair: Keypair, p: SignParts): Record<string, string> {
  const timestamp = Math.floor((p.now ?? Date.now()) / 1000);
  const nonce = p.nonce ?? randomBytes(16).toString("base64url");
  const message = operatorMessage({ audience: p.audience, method: p.method, path: p.path, timestamp, nonce, body: p.body });
  const signature = keypair.signMessage(message);
  return {
    "x-raiz-key-id": p.keyId,
    "x-raiz-timestamp": String(timestamp),
    "x-raiz-nonce": nonce,
    "x-raiz-signature": Buffer.from(signature).toString("base64"),
  };
}

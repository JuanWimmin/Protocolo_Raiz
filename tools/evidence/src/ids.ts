// Identificadores que se calculan sin red: salts, IDs de contrato, territorio y consentimiento.
import { createHash } from "node:crypto";
import { Address, StrKey, xdr } from "@stellar/stellar-sdk";
import { SEED_CONSENT_TEXT, type ContractName } from "./constants.ts";

export function sha256(data: Uint8Array | string): Uint8Array {
  const hasher = createHash("sha256");
  hasher.update(typeof data === "string" ? Buffer.from(data, "utf8") : data);
  return new Uint8Array(hasher.digest());
}

export function toHex(bytes: Uint8Array): string {
  return Buffer.from(bytes).toString("hex");
}

export function fromHex(hex: string): Uint8Array {
  return new Uint8Array(Buffer.from(hex, "hex"));
}

export function isHex32(value: string): boolean {
  return /^[0-9a-f]{64}$/.test(value);
}

/** Salt de cada contrato: SHA-256("raiz/v2/<nombre>/<release>"). */
export function contractSalt(name: ContractName, release: string): Uint8Array {
  return sha256(`raiz/v2/${name}/${release}`);
}

/** Identificador de territorio por convención: SHA-256("raiz/territory/<slug>") (plan 4.6). */
export function territoryId(slug: string): Uint8Array {
  return sha256(`raiz/territory/${slug}`);
}

/** Consentimiento de los comercios de prueba de la evidencia. */
export function consentHash(): Uint8Array {
  return sha256(SEED_CONSENT_TEXT);
}

/**
 * ID del contrato que despliega `deployer` con `salt` en la red de `networkPassphrase`:
 * SHA-256 del `HashIdPreimage` ENVELOPE_TYPE_CONTRACT_ID con preimagen "desde dirección", como
 * lo calcula el host (y `stellar contract id wasm`).
 */
export function deriveContractId(deployer: string, salt: Uint8Array, networkPassphrase: string): string {
  const preimage = xdr.HashIdPreimage.envelopeTypeContractId(
    new xdr.HashIdPreimageContractId({
      networkId: sha256(networkPassphrase),
      contractIdPreimage: xdr.ContractIdPreimage.contractIdPreimageFromAddress(
        new xdr.ContractIdPreimageFromAddress({
          address: new Address(deployer).toScAddress(),
          salt,
        }),
      ),
    }),
  );
  return StrKey.encodeContract(sha256(preimage.toXdr()));
}

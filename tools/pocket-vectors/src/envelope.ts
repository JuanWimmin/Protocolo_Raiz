// El mensaje que firma cada llave del bolsillo. El contrato lo rearma desde sus argumentos.
import { Address, StrKey } from "@stellar/stellar-sdk";
import { ascii, exactly, i128, sha256, u32 } from "./bytes.ts";

export const ENVELOPE_DOMAIN = "RAIZ/POCKET/ENVELOPE/v1";

/** Un bolsillo concreto: en qué red, en qué contrato y cuál. */
export interface PocketRef {
  networkPassphrase: string;
  contract: string;
  pocketId: Uint8Array;
}

export interface Payment {
  keyIndex: number;
  merchant: string;
  amount: bigint;
  contribute: boolean;
}

export const networkId = (passphrase: string): Buffer => sha256(Buffer.from(passphrase, "utf8"));

/**
 * El XDR de `ScVal::Address`: 44 bytes para una cuenta y 40 para un contrato. Es lo que da `to_xdr` en el
 * contrato. Las demás direcciones de Stellar (`M…`, saldos reclamables, pools) no son válidas aquí.
 */
export function addressXdr(address: string): Buffer {
  if (!StrKey.isValidEd25519PublicKey(address) && !StrKey.isValidContract(address)) {
    throw new TypeError(`no es una cuenta ni un contrato: ${address}`);
  }
  return Buffer.from(Address.fromString(address).toScVal().toXDR());
}

/** Red, contrato y bolsillo: lo que comparten el sobre, el recibo y el reto de la atestación. */
export function pocketRefBytes(pocket: PocketRef): Buffer {
  return Buffer.concat([
    networkId(pocket.networkPassphrase),
    addressXdr(pocket.contract),
    exactly(pocket.pocketId, 32, "pocket_id"),
  ]);
}

export function envelopeMessage(pocket: PocketRef, payment: Payment): Buffer {
  return Buffer.concat([
    ascii(ENVELOPE_DOMAIN),
    pocketRefBytes(pocket),
    u32(payment.keyIndex),
    addressXdr(payment.merchant),
    i128(payment.amount),
    Buffer.from([payment.contribute ? 1 : 0]),
  ]);
}

/** El identificador del sobre: es lo que el contrato guarda al pagarlo. */
export const envelopeDigest = (pocket: PocketRef, payment: Payment): Buffer => sha256(envelopeMessage(pocket, payment));

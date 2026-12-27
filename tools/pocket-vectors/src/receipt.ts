// El recibo: lo que el operador firma sobre una llave del bolsillo, para comprobarla sin señal.
import { ascii, exactly, i128, u32 } from "./bytes.ts";
import { addressXdr, pocketRefBytes, type PocketRef } from "./envelope.ts";

export const RECEIPT_DOMAIN = "RAIZ/POCKET/RECEIPT/v1";

export type Level = "A" | "B";
export const LEVEL_BYTE: Record<Level, number> = { A: 1, B: 2 };

export interface ReceiptFields {
  asset: string;
  keyIndex: number;
  publicKey: Uint8Array;
  cap: bigint;
  validUntil: number;
  redeemUntil: number;
  level: Level;
  observedLedger: number;
}

/** Los 264 bytes que se firman con Ed25519, sin pasarlos antes por un hash. */
export function receiptStatement(pocket: PocketRef, receipt: ReceiptFields): Buffer {
  return Buffer.concat([
    ascii(RECEIPT_DOMAIN),
    pocketRefBytes(pocket),
    addressXdr(receipt.asset),
    u32(receipt.keyIndex),
    exactly(receipt.publicKey, 65, "clave pública"),
    i128(receipt.cap),
    u32(receipt.validUntil),
    u32(receipt.redeemUntil),
    Buffer.from([LEVEL_BYTE[receipt.level]]),
    u32(receipt.observedLedger),
  ]);
}

// Lo que viaja en el QR: el sobre y su recibo, sin repetir campos. No lleva los mensajes firmados: quien
// lo lee los rearma. Así nadie da por buena una firma sobre unos bytes que el contrato no reproduciría.
import { Keypair, StrKey } from "@stellar/stellar-sdk";
import { exactly, i64, u32 } from "./bytes.ts";
import { envelopeMessage, type Payment } from "./envelope.ts";
import { LEVEL_BYTE, receiptStatement, type Level, type ReceiptFields } from "./receipt.ts";
import { verifyEnvelope } from "./signature.ts";

export const CONTAINER_PREFIX = "raiz:sobre:2:";
export const CONTAINER_BYTES = 324;
export const MAX_KEY_INDEX = 15;
/** Los ledgers que el comercio exige entre valid_until y redeem_until: unas 48 horas para cobrar. */
export const MIN_REDEEM_WINDOW = 34_560;

export interface Container {
  contract: string;
  pocketId: Buffer;
  payment: Payment;
  signature: Buffer;
  receipt: Omit<ReceiptFields, "asset" | "keyIndex">;
  /** Los últimos 4 bytes de la clave pública con la que el operador firmó el recibo. */
  operatorHint: Buffer;
  receiptSignature: Buffer;
}

/** Por qué se rechaza un contenedor. Los nombres son los de la especificación. */
export type Reason =
  "format" | "field" | "contract" | "merchant" | "operator_key" | "receipt" | "signature" | "cap" | "window";

export class Rejection extends Error {
  readonly reason: Reason;
  constructor(reason: Reason) {
    super(reason);
    this.reason = reason;
  }
}

const ACCOUNT = 0;
const CONTRACT = 1;

export function encodeContainer(container: Container): string {
  const { payment, receipt } = container;
  if (payment.keyIndex > MAX_KEY_INDEX) throw new RangeError(`índice de llave ${payment.keyIndex}`);
  if (exactly(receipt.publicKey, 65, "clave pública")[0] !== 4) throw new RangeError("la clave pública no empieza por 0x04");
  const toContract = StrKey.isValidContract(payment.merchant);
  const bytes = Buffer.concat([
    StrKey.decodeContract(container.contract),
    exactly(container.pocketId, 32, "pocket_id"),
    Buffer.from([payment.keyIndex, toContract ? CONTRACT : ACCOUNT]),
    toContract ? StrKey.decodeContract(payment.merchant) : StrKey.decodeEd25519PublicKey(payment.merchant),
    i64(payment.amount),
    Buffer.from([payment.contribute ? 1 : 0]),
    exactly(container.signature, 64, "firma del sobre"),
    receipt.publicKey.subarray(1),
    i64(receipt.cap),
    u32(receipt.validUntil),
    u32(receipt.redeemUntil),
    Buffer.from([LEVEL_BYTE[receipt.level]]),
    u32(receipt.observedLedger),
    exactly(container.operatorHint, 4, "pista de la llave"),
    exactly(container.receiptSignature, 64, "firma del recibo"),
  ]);
  return CONTAINER_PREFIX + bytes.toString("base64url");
}

/** Lee la forma. No comprueba ninguna firma. */
export function decodeContainer(text: string): Container {
  const body = text.slice(CONTAINER_PREFIX.length);
  // 432 caracteres son justo 324 bytes: no hay relleno ni bits sueltos, así que cada contenedor tiene un solo texto.
  if (!text.startsWith(CONTAINER_PREFIX) || !/^[A-Za-z0-9_-]{432}$/.test(body)) throw new Rejection("format");
  const bytes = Buffer.from(body, "base64url");
  let at = 0;
  const take = (length: number): Buffer => bytes.subarray(at, (at += length));
  const byte = <T>(values: Record<number, T>): T => {
    const value = values[take(1)[0]!];
    if (value === undefined) throw new Rejection("field");
    return value;
  };
  const amount = (): bigint => {
    const value = take(8).readBigInt64BE();
    if (value <= 0n) throw new Rejection("field");
    return value;
  };
  const ledger = (): number => take(4).readUInt32BE();

  const contract = StrKey.encodeContract(take(32));
  const pocketId = take(32);
  const keyIndex = take(1)[0]!;
  if (keyIndex > MAX_KEY_INDEX) throw new Rejection("field");
  const encode = byte({
    [ACCOUNT]: (raw: Buffer) => StrKey.encodeEd25519PublicKey(raw),
    [CONTRACT]: (raw: Buffer) => StrKey.encodeContract(raw),
  });
  return {
    contract,
    pocketId,
    payment: { keyIndex, merchant: encode(take(32)), amount: amount(), contribute: byte({ 0: false, 1: true }) },
    signature: take(64),
    receipt: {
      publicKey: Buffer.concat([Buffer.from([4]), take(64)]),
      cap: amount(),
      validUntil: ledger(),
      redeemUntil: ledger(),
      level: byte<Level>({ [LEVEL_BYTE.A]: "A", [LEVEL_BYTE.B]: "B" }),
      observedLedger: ledger(),
    },
    operatorHint: take(4),
    receiptSignature: take(64),
  };
}

/** Lo que el comercio sabe sin señal: su dirección y lo que trae la app. */
export interface Reader {
  networkPassphrase: string;
  contract: string;
  asset: string;
  merchant: string;
  operatorKeys: string[];
}

/**
 * Las comprobaciones 1 a 9 del comercio sin señal. Las otras dos (que no haya vencido y que no se haya visto
 * antes) dependen del teléfono y no tienen vectores.
 */
export function checkContainer(text: string, reader: Reader): Container {
  const container = decodeContainer(text);
  const { payment, receipt } = container;
  if (container.contract !== reader.contract) throw new Rejection("contract");
  if (payment.merchant !== reader.merchant) throw new Rejection("merchant");
  const operators = reader.operatorKeys
    .map((key) => Keypair.fromPublicKey(key))
    .filter((key) => Buffer.from(key.signatureHint()).equals(container.operatorHint));
  if (operators.length === 0) throw new Rejection("operator_key");
  const pocket = { networkPassphrase: reader.networkPassphrase, contract: container.contract, pocketId: container.pocketId };
  const statement = receiptStatement(pocket, { ...receipt, asset: reader.asset, keyIndex: payment.keyIndex });
  if (!operators.some((key) => key.verify(statement, container.receiptSignature))) throw new Rejection("receipt");
  if (!verifyEnvelope(receipt.publicKey, envelopeMessage(pocket, payment), container.signature))
    throw new Rejection("signature");
  if (payment.amount > receipt.cap) throw new Rejection("cap");
  if (receipt.redeemUntil - receipt.validUntil < MIN_REDEEM_WINDOW) throw new Rejection("window");
  return container;
}

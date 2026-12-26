// Arma contracts/vectors/pocket/envelope-v1.json. Todo sale de textos públicos, también las claves
// privadas: el archivo es siempre el mismo y ninguna de esas claves vale nada.
import { fileURLToPath } from "node:url";
import { p256 } from "@noble/curves/nist.js";
import { Keypair, StrKey } from "@stellar/stellar-sdk";
import { attestationBundle, attestationChallenge } from "./attestation.ts";
import { ascii, sha256 } from "./bytes.ts";
import { CONTAINER_PREFIX, encodeContainer, MIN_REDEEM_WINDOW, type Container, type Reason } from "./container.ts";
import { ENVELOPE_DOMAIN, envelopeMessage, networkId, type Payment, type PocketRef } from "./envelope.ts";
import { RECEIPT_DOMAIN, receiptStatement, type Level, type ReceiptFields } from "./receipt.ts";
import { derToRaw, P256_HALF_ORDER, P256_ORDER } from "./signature.ts";

export const FIXTURE_PATH = fileURLToPath(new URL("../../../contracts/vectors/pocket/envelope-v1.json", import.meta.url));

const role = (name: string): Buffer => sha256(ascii(`raiz/vectors/pocket/${name}`));
const TESTNET = "Test SDF Network ; September 2015";
const PUBLIC = "Public Global Stellar Network ; September 2015";
const pocket: PocketRef = {
  networkPassphrase: TESTNET,
  contract: StrKey.encodeContract(role("contract")),
  pocketId: role("pocket-id"),
};
const ASSET = StrKey.encodeContract(role("asset"));
const ACCOUNT_MERCHANT = StrKey.encodeEd25519PublicKey(role("merchant"));
const CONTRACT_MERCHANT = StrKey.encodeContract(role("merchant-contract"));
/** Los mismos 32 bytes que la cuenta, como contrato. */
const MERCHANT_TWIN = StrKey.encodeContract(role("merchant"));
const OTHER_CONTRACT = StrKey.encodeContract(role("another-contract"));
const OTHER_POCKET = role("another-pocket");
const CAP = 260_000_000n;
const OPENED_AT = 5_000_000;
const VALID_UNTIL = OPENED_AT + 17_280;
const REDEEM_UNTIL = VALID_UNTIL + 34_560;
const constants = {
  maxKeys: 16,
  maxWindowLedgers: 120_960,
  minRedeemWindowLedgers: MIN_REDEEM_WINDOW,
  refundMarginLedgers: 518_400,
  contributionBps: 200,
};

const secret = (index: number): Buffer => role(`key/${index}`);
const publicKey = (index: number): Buffer => Buffer.from(p256.getPublicKey(secret(index), false));
/** La clave 0 con y + 1: ya no es un punto de la curva. */
const offCurve = publicKey(0);
offCurve[64]! += 1;
/** Determinista (RFC 6979) y sin normalizar s, como podría salir del Keystore. */
const signDer = (message: Uint8Array, index: number): Buffer =>
  Buffer.from(p256.sign(message, secret(index), { format: "der", lowS: false }));
const operator = Keypair.fromRawEd25519Seed(role("operator"));
const stranger = Keypair.fromRawEd25519Seed(role("another-operator"));

const hex = (bytes: Uint8Array): string => Buffer.from(bytes).toString("hex");
const scalar = (value: bigint): Buffer => Buffer.from(value.toString(16).padStart(64, "0"), "hex");
const integer = (value: bigint): Buffer => {
  const digits = value.toString(16);
  const bytes = Buffer.from(digits.padStart(digits.length + (digits.length % 2), "0"), "hex");
  const body = bytes[0]! > 0x7f ? Buffer.concat([Buffer.alloc(1), bytes]) : bytes;
  return Buffer.concat([Buffer.from([2, body.length]), body]);
};
const der = (...parts: Buffer[]): Buffer => {
  const body = Buffer.concat(parts);
  return Buffer.concat([Buffer.from([0x30, body.length]), body]);
};

const receiptFor = (keyIndex: number, level: Level): ReceiptFields => ({
  asset: ASSET,
  keyIndex,
  publicKey: publicKey(keyIndex),
  cap: CAP,
  validUntil: VALID_UNTIL,
  redeemUntil: REDEEM_UNTIL,
  level,
  observedLedger: OPENED_AT + 3,
});

/** Un contenedor entero y bien firmado, para escribirlo tal cual o estropearle una cosa. */
function seal(payment: Payment, level: Level, signer = operator, change: Partial<ReceiptFields> = {}): Container {
  const receipt = { ...receiptFor(payment.keyIndex, level), ...change };
  return {
    contract: pocket.contract,
    pocketId: Buffer.from(pocket.pocketId),
    payment,
    receipt,
    signature: derToRaw(signDer(envelopeMessage(pocket, payment), payment.keyIndex)),
    operatorHint: Buffer.from(signer.signatureHint()),
    receiptSignature: Buffer.from(signer.sign(receiptStatement(pocket, receipt))),
  };
}

const base: Payment = { keyIndex: 0, merchant: ACCOUNT_MERCHANT, amount: 125_000_000n, contribute: true };
const VALID: { name: string; payment: Payment; level: Level }[] = [
  { name: "account_with_contribution", payment: base, level: "A" },
  {
    name: "smallest_amount_without_contribution",
    payment: { keyIndex: 1, merchant: ACCOUNT_MERCHANT, amount: 1n, contribute: false },
    level: "B",
  },
  {
    name: "contract_at_the_cap",
    payment: { keyIndex: 2, merchant: CONTRACT_MERCHANT, amount: CAP, contribute: true },
    level: "A",
  },
  {
    name: "contribution_rounds_to_zero",
    payment: { keyIndex: 3, merchant: ACCOUNT_MERCHANT, amount: 49n, contribute: true },
    level: "B",
  },
  {
    name: "last_key_index",
    payment: { keyIndex: 15, merchant: CONTRACT_MERCHANT, amount: 10_000_000n, contribute: false },
    level: "A",
  },
];

function validEnvelopes() {
  return VALID.map(({ name, payment, level }) => {
    const message = envelopeMessage(pocket, payment);
    const signatureDer = signDer(message, payment.keyIndex);
    const receipt = receiptFor(payment.keyIndex, level);
    const sealed = seal(payment, level);
    return {
      name,
      keyIndex: payment.keyIndex,
      merchant: payment.merchant,
      amount: payment.amount.toString(),
      contribute: payment.contribute,
      contribution: (payment.contribute ? (payment.amount * BigInt(constants.contributionBps)) / 10_000n : 0n).toString(),
      message: hex(message),
      digest: hex(sha256(message)),
      signatureDer: hex(signatureDer),
      signature: hex(derToRaw(signatureDer)),
      receipt: {
        level,
        observedLedger: receipt.observedLedger,
        statement: hex(receiptStatement(pocket, receipt)),
        signature: hex(sealed.receiptSignature),
      },
      container: encodeContainer(sealed),
    };
  });
}

function invalidEnvelopes() {
  const message = envelopeMessage(pocket, base);
  const good = derToRaw(signDer(message, 0));
  const r = good.subarray(0, 32);
  const s = good.subarray(32);
  const zero = Buffer.alloc(32);
  /** Lo que se presenta en `pocket`, con una firma buena de otra cosa. */
  const signedOver = (name: string, why: string, signedMessage: Buffer, presented: Payment = base, signer = 0) => ({
    name,
    why,
    presented,
    signature: derToRaw(signDer(signedMessage, signer)),
    signed: { keyIndex: signer, message: hex(signedMessage) },
  });
  const malformed = (name: string, why: string, ...parts: Buffer[]) => ({
    name,
    why,
    presented: base,
    signature: Buffer.concat(parts),
    signed: null,
  });
  return [
    signedOver(
      "other_version",
      "Se firmó con el dominio de otra versión.",
      Buffer.concat([ascii("RAIZ/POCKET/ENVELOPE/v2"), message.subarray(ENVELOPE_DOMAIN.length)]),
    ),
    signedOver(
      "other_network",
      "Se firmó para la red pública.",
      envelopeMessage({ ...pocket, networkPassphrase: PUBLIC }, base),
    ),
    signedOver(
      "other_contract",
      "Se firmó para otro contrato.",
      envelopeMessage({ ...pocket, contract: OTHER_CONTRACT }, base),
    ),
    signedOver("other_pocket", "Se firmó para otro bolsillo.", envelopeMessage({ ...pocket, pocketId: OTHER_POCKET }, base)),
    signedOver("other_key", "El sobre de la llave 0 se presenta con el índice 1.", message, { ...base, keyIndex: 1 }),
    signedOver("wrong_signer", "El mensaje dice llave 0 y lo firma la llave 1.", message, base, 1),
    signedOver("tampered_merchant", "Se cambia el comercio.", message, { ...base, merchant: CONTRACT_MERCHANT }),
    signedOver("tampered_amount", "Se cambia el monto en una unidad.", message, { ...base, amount: base.amount + 1n }),
    signedOver("tampered_contribute", "Se apaga el aporte.", message, { ...base, contribute: false }),
    malformed(
      "high_s",
      "La misma firma con s en la mitad alta (n − s): la red no la admite.",
      r,
      scalar(P256_ORDER - BigInt("0x" + hex(s))),
    ),
    malformed("zero_signature", "Una firma de ceros.", zero, zero),
    malformed("r_is_zero", "r vale cero.", zero, s),
    malformed("s_is_zero", "s vale cero.", r, zero),
    malformed("r_is_the_order", "r es el orden de la curva.", scalar(P256_ORDER), s),
  ].map(({ name, why, presented, signature, signed }) => ({
    name,
    why,
    keyIndex: presented.keyIndex,
    merchant: presented.merchant,
    amount: presented.amount.toString(),
    contribute: presented.contribute,
    message: hex(envelopeMessage(pocket, presented)),
    signature: hex(signature),
    signed,
  }));
}

function derVectors() {
  const one = integer(1n);
  const valid = (name: string, r: bigint, s: bigint, low = s) => ({
    name,
    der: hex(der(integer(r), integer(s))),
    signature: hex(Buffer.concat([scalar(r), scalar(low)])),
  });
  const invalid = (name: string, bytes: Uint8Array) => ({ name, der: hex(bytes) });
  return {
    valid: [
      valid("shortest", 1n, 1n),
      valid("longest", P256_ORDER - 1n, P256_ORDER - 1n, 1n),
      valid("s_is_half_the_order", 5n, P256_HALF_ORDER),
      valid("s_is_just_above_half", 5n, P256_HALF_ORDER + 1n, P256_HALF_ORDER),
    ],
    invalid: [
      invalid("empty", Buffer.alloc(0)),
      invalid("wrong_sequence_tag", Buffer.concat([Buffer.from([0x31]), der(one, one).subarray(1)])),
      invalid("truncated", der(one, one).subarray(0, 7)),
      invalid("trailing_byte", Buffer.concat([der(one, one), Buffer.alloc(1)])),
      invalid("sequence_length_too_long", Buffer.concat([Buffer.from([0x30, 7]), one, one])),
      invalid("third_integer", der(one, one, one)),
      invalid("single_integer", der(one)),
      invalid("long_form_length", Buffer.concat([Buffer.from([0x30, 0x81, 6]), one, one])),
      invalid("wrong_integer_tag", der(Buffer.from([3, 1, 1]), one)),
      invalid("oversized_integer", der(Buffer.concat([Buffer.from([2, 34, 1]), Buffer.alloc(33)]), one)),
      invalid("empty_integer", der(Buffer.from([2, 0]), one)),
      invalid("negative_integer", der(Buffer.from([2, 1, 0x80]), one)),
      invalid("leading_zero_not_needed", der(Buffer.from([2, 2, 0, 1]), one)),
      invalid("leading_zero_before_7f", der(Buffer.from([2, 2, 0, 0x7f]), one)),
      invalid("r_is_zero", der(Buffer.from([2, 1, 0]), one)),
      invalid("s_is_zero", der(one, Buffer.from([2, 1, 0]))),
      invalid("r_is_the_order", der(integer(P256_ORDER), one)),
      invalid("s_is_the_order", der(one, integer(P256_ORDER))),
    ],
  };
}

function invalidContainers() {
  const good = seal(base, "A");
  const text = encodeContainer(good);
  const body = Buffer.from(text.slice(CONTAINER_PREFIX.length), "base64url");
  const patched = (...patches: [at: number, bytes: ArrayLike<number>][]): string => {
    const copy = Buffer.from(body);
    for (const [at, bytes] of patches) copy.set(bytes, at);
    return CONTAINER_PREFIX + copy.toString("base64url");
  };
  const zeros = Buffer.alloc(8);
  const vector = (name: string, reason: Reason, why: string, container: string) => ({ name, reason, why, container });
  /** El mismo contenedor, con un recibo que el operador firmó sobre otra cosa. */
  const otherReceipt = (name: string, why: string, statement: Buffer) =>
    vector(name, "receipt", why, encodeContainer({ ...good, receiptSignature: Buffer.from(operator.sign(statement)) }));
  const statement = (change: Partial<ReceiptFields>, inPocket = pocket): Buffer =>
    receiptStatement(inPocket, { ...receiptFor(0, "A"), ...change });
  return [
    vector("empty", "format", "Nada.", ""),
    vector("v0_prefix", "format", "El prefijo del prototipo v0.", text.replace(CONTAINER_PREFIX, "raiz:sobre:1:")),
    vector("truncated", "format", "Faltan los últimos 3 bytes.", text.slice(0, -4)),
    vector("trailing_bytes", "format", "Sobran 3 bytes.", text + "AAAA"),
    vector("padded", "format", "Con relleno de base64.", text.slice(0, -1) + "="),
    vector("standard_base64", "format", "Con un carácter de base64 que no es de base64url.", text.slice(0, -1) + "+"),
    vector("inner_space", "format", "Con un espacio dentro.", text.slice(0, 40) + " " + text.slice(41)),
    vector("leading_space", "format", "Con un espacio delante.", " " + text),
    vector("trailing_newline", "format", "Con un salto de línea al final.", text + "\n"),
    vector("key_index_16", "field", "Un índice que ningún bolsillo tiene.", patched([64, [16]])),
    vector("unknown_merchant_kind", "field", "El comercio no es ni cuenta ni contrato.", patched([65, [2]])),
    vector("zero_amount", "field", "Monto cero.", patched([98, zeros])),
    vector("negative_amount", "field", "Un monto que no cabe en 63 bits.", patched([98, [0x80]])),
    vector("unknown_contribute", "field", "El aporte no es ni 0 ni 1.", patched([106, [2]])),
    vector("zero_cap", "field", "Tope cero.", patched([235, zeros])),
    vector("negative_cap", "field", "Un tope que no cabe en 63 bits.", patched([235, [0x80]])),
    vector("level_zero", "field", "Un nivel que no existe.", patched([251, [0]])),
    vector("level_three", "field", "Un nivel que no existe.", patched([251, [3]])),
    vector(
      "other_contract",
      "contract",
      "De otro contrato, o de otra red: el identificador del contrato depende de ella.",
      encodeContainer({ ...good, contract: OTHER_CONTRACT }),
    ),
    vector(
      "other_merchant",
      "merchant",
      "Un sobre bueno, para otro comercio.",
      encodeContainer(seal({ ...base, merchant: CONTRACT_MERCHANT }, "A")),
    ),
    vector(
      "merchant_of_another_kind",
      "merchant",
      "Un sobre bueno para un contrato que tiene los mismos 32 bytes que este comercio, que es una cuenta.",
      encodeContainer(seal({ ...base, merchant: MERCHANT_TWIN }, "A")),
    ),
    vector(
      "unknown_operator_key",
      "operator_key",
      "El recibo lo firma una llave que la app no trae.",
      encodeContainer(seal(base, "A", stranger)),
    ),
    vector(
      "receipt_with_borrowed_hint",
      "receipt",
      "El recibo lo firma otra llave, con la pista de la del operador.",
      encodeContainer({ ...seal(base, "A", stranger), operatorHint: good.operatorHint }),
    ),
    otherReceipt(
      "receipt_of_another_version",
      "El recibo lleva el dominio de otra versión.",
      Buffer.concat([ascii("RAIZ/POCKET/RECEIPT/v2"), statement({}).subarray(RECEIPT_DOMAIN.length)]),
    ),
    otherReceipt(
      "receipt_of_another_network",
      "El recibo es de otra red.",
      statement({}, { ...pocket, networkPassphrase: PUBLIC }),
    ),
    otherReceipt(
      "receipt_of_another_contract",
      "El recibo es de otro contrato.",
      statement({}, { ...pocket, contract: OTHER_CONTRACT }),
    ),
    otherReceipt(
      "receipt_of_another_pocket",
      "El recibo es de otro bolsillo.",
      statement({}, { ...pocket, pocketId: OTHER_POCKET }),
    ),
    otherReceipt("receipt_of_another_asset", "El recibo es de otro activo.", statement({ asset: OTHER_CONTRACT })),
    otherReceipt("receipt_of_another_index", "El recibo es de otro índice.", statement({ keyIndex: 1 })),
    otherReceipt("receipt_of_another_key", "El recibo es de otra clave pública.", statement({ publicKey: publicKey(1) })),
    otherReceipt(
      "receipt_with_lower_cap",
      "El recibo es de un tope menor que el que dice el contenedor.",
      statement({ cap: CAP - 1n }),
    ),
    otherReceipt(
      "receipt_with_earlier_valid_until",
      "El recibo es de un plazo menor para pagar.",
      statement({ validUntil: VALID_UNTIL - 1 }),
    ),
    otherReceipt(
      "receipt_with_earlier_redeem_until",
      "El recibo es de un plazo menor para cobrar.",
      statement({ redeemUntil: REDEEM_UNTIL - 1 }),
    ),
    otherReceipt("receipt_with_worse_level", "El recibo es de nivel B y el contenedor dice A.", statement({ level: "B" })),
    otherReceipt("receipt_of_another_ledger", "El recibo se hizo en otro ledger.", statement({ observedLedger: OPENED_AT })),
    vector(
      "tampered_amount",
      "signature",
      "Se cambia el monto.",
      encodeContainer({ ...good, payment: { ...base, amount: base.amount + 1n } }),
    ),
    vector(
      "tampered_contribute",
      "signature",
      "Se apaga el aporte.",
      encodeContainer({ ...good, payment: { ...base, contribute: false } }),
    ),
    vector(
      "high_s",
      "signature",
      "La firma lleva s en la mitad alta: el contrato no la pagaría.",
      encodeContainer({
        ...good,
        signature: Buffer.concat([
          good.signature.subarray(0, 32),
          scalar(P256_ORDER - BigInt("0x" + hex(good.signature.subarray(32)))),
        ]),
      }),
    ),
    vector(
      "public_key_off_the_curve",
      "signature",
      "El recibo es bueno, pero la clave de ese bolsillo no es un punto de la curva.",
      encodeContainer(seal(base, "A", operator, { publicKey: offCurve })),
    ),
    vector(
      "amount_over_cap",
      "cap",
      "Bien firmado, pero por más del tope.",
      encodeContainer(seal({ ...base, amount: CAP + 1n }, "A")),
    ),
    vector(
      "short_redeem_window",
      "window",
      "El bolsillo deja un ledger menos del mínimo para cobrar.",
      encodeContainer(seal(base, "A", operator, { redeemUntil: VALID_UNTIL + MIN_REDEEM_WINDOW - 1 })),
    ),
    vector(
      "redeem_until_before_valid_until",
      "window",
      "Los plazos están al revés. Ningún bolsillo los tiene así.",
      encodeContainer(seal(base, "A", operator, { redeemUntil: VALID_UNTIL - 1 })),
    ),
    // Dos fallos a la vez: cuenta el primero de la tabla.
    vector(
      "other_contract_with_bad_level",
      "field",
      "Un nivel que no existe, y de otro contrato.",
      patched([0, StrKey.decodeContract(OTHER_CONTRACT)], [251, [0]]),
    ),
    vector(
      "other_contract_and_merchant",
      "contract",
      "De otro contrato y para otro comercio.",
      encodeContainer({ ...seal({ ...base, merchant: CONTRACT_MERCHANT }, "A"), contract: OTHER_CONTRACT }),
    ),
    vector(
      "other_merchant_and_operator_key",
      "merchant",
      "Para otro comercio, y con el recibo de una llave que la app no trae.",
      encodeContainer(seal({ ...base, merchant: CONTRACT_MERCHANT }, "A", stranger)),
    ),
    vector(
      "tampered_receipt_and_amount",
      "receipt",
      "Se cambian el nivel, que firma el operador, y el monto, que firma la llave.",
      encodeContainer({
        ...good,
        payment: { ...base, amount: base.amount + 1n },
        receipt: { ...good.receipt, level: "B" },
      }),
    ),
    vector(
      "tampered_amount_over_cap",
      "signature",
      "Se cambia el monto por uno que pasa del tope.",
      encodeContainer({ ...good, payment: { ...base, amount: CAP + 1n } }),
    ),
    vector(
      "over_cap_with_short_window",
      "cap",
      "Bien firmado, por más del tope y sin margen para cobrar.",
      encodeContainer(
        seal({ ...base, amount: CAP + 1n }, "A", operator, { redeemUntil: VALID_UNTIL + MIN_REDEEM_WINDOW - 1 }),
      ),
    ),
  ];
}

export function buildFixture() {
  const chains = [[Buffer.from("3003020101", "hex"), Buffer.from("3003020102", "hex")], [Buffer.from("3003020103", "hex")]];
  const bundle = attestationBundle(chains);
  return {
    schema: "raiz-vectors/pocket-envelope/1",
    notes: [
      "Generado por tools/pocket-vectors. No se edita a mano: node src/cli.ts write. La especificación es docs/protocol/pocket-envelope-v1.md.",
      "Los bytes van en hexadecimal; los montos, como texto, en la unidad mínima del activo.",
      'Las claves privadas son SHA-256("raiz/vectors/pocket/key/<índice>") y, como semilla Ed25519 del operador, SHA-256("raiz/vectors/pocket/operator"). Son públicas: no protegen nada.',
      "signatureDer es la firma como la daría el Keystore, con s sin normalizar (RFC 6979). signature es la que se envía: r ‖ s con s en la mitad baja.",
      "envelopes.invalid: message es el que rearma quien verifica, con los campos que se presentan en este bolsillo, y la llave de keyIndex no lo firmó con signature. signed dice qué se firmó de verdad y con qué llave; null si la firma está mal formada.",
      "containers.invalid: el comercio containers.reader, con la clave operatorKey, rechaza cada uno por reason. Los nombres son los de la especificación.",
      "attestation.bundle: los certificados son bytes de relleno, no certificados de verdad.",
    ],
    constants,
    pocket: {
      networkPassphrase: TESTNET,
      networkId: hex(networkId(TESTNET)),
      contract: pocket.contract,
      pocketId: hex(pocket.pocketId),
      asset: ASSET,
      cap: CAP.toString(),
      validUntil: VALID_UNTIL,
      redeemUntil: REDEEM_UNTIL,
      publicKeys: Array.from({ length: constants.maxKeys }, (_, index) => hex(publicKey(index))),
    },
    attestation: {
      challenge: hex(attestationChallenge(pocket)),
      bundle: { chains: chains.map((chain) => chain.map(hex)), bytes: hex(bundle), sha256: hex(sha256(bundle)) },
    },
    operatorKey: operator.publicKey(),
    envelopes: { valid: validEnvelopes(), invalid: invalidEnvelopes() },
    der: derVectors(),
    containers: { reader: ACCOUNT_MERCHANT, invalid: invalidContainers() },
  };
}

export type Fixture = ReturnType<typeof buildFixture>;
export const serialize = (fixture: Fixture): string => JSON.stringify(fixture, null, 2) + "\n";

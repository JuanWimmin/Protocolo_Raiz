// El mensaje del sobre, campo por campo, contra la tabla de docs/protocol/pocket-envelope-v1.md.
// Los bytes esperados están escritos a mano: no salen del código que se prueba.
import { StrKey } from "@stellar/stellar-sdk";
import { describe, expect, it } from "vitest";
import { attestationBundle, attestationChallenge } from "../src/attestation.ts";
import { sha256 } from "../src/bytes.ts";
import { envelopeMessage, networkId, type Payment, type PocketRef } from "../src/envelope.ts";
import { receiptStatement } from "../src/receipt.ts";

const TESTNET = "Test SDF Network ; September 2015";
const TESTNET_ID = "cee0302d59844d32bdca915c8203dd44b33fbb7edc19051ea37abedf28ecd472";
const hex = (byte: string): string => byte.repeat(32);
const pocket: PocketRef = {
  networkPassphrase: TESTNET,
  contract: StrKey.encodeContract(Buffer.alloc(32, 0xaa)),
  pocketId: Buffer.alloc(32, 0xbb),
};
const account = StrKey.encodeEd25519PublicKey(Buffer.alloc(32, 0xcc));
const contract = StrKey.encodeContract(Buffer.alloc(32, 0xdd));
const payment: Payment = { keyIndex: 15, merchant: account, amount: 125_000_000n, contribute: true };
const text = (value: string): string => Buffer.from(value, "ascii").toString("hex");

describe("mensaje del sobre", () => {
  it("con un comercio de cuenta son 192 bytes, en el orden de la tabla", () => {
    const message = envelopeMessage(pocket, payment);
    expect(message.toString("hex")).toBe(
      text("RAIZ/POCKET/ENVELOPE/v1") +
        TESTNET_ID +
        "0000001200000001" +
        hex("aa") +
        hex("bb") +
        "0000000f" +
        "000000120000000000000000" +
        hex("cc") +
        "0000000000000000" +
        "0000000007735940" +
        "01",
    );
    expect(message.length).toBe(192);
  });

  it("con un comercio de contrato son 188 bytes", () => {
    const message = envelopeMessage(pocket, { ...payment, merchant: contract, contribute: false });
    expect(message.length).toBe(188);
    expect(message.subarray(131, 171).toString("hex")).toBe("0000001200000001" + hex("dd"));
    expect(message.at(-1)).toBe(0);
  });

  it("la red va como el SHA-256 de su frase", () => {
    expect(networkId(TESTNET).toString("hex")).toBe(TESTNET_ID);
  });

  it("un monto de más de 64 bits ocupa los 16 bytes, en big-endian", () => {
    const message = envelopeMessage(pocket, { ...payment, amount: 2n ** 127n - 1n });
    expect(message.subarray(175, 191).toString("hex")).toBe("7f" + "ff".repeat(15));
  });

  it.each([
    ["una dirección multiplexada", { merchant: StrKey.encodeMed25519PublicKey(Buffer.alloc(40, 1)) }],
    ["un texto que no es una dirección", { merchant: "GABC" }],
    ["un monto cero", { amount: 0n }],
    ["un monto negativo", { amount: -1n }],
    ["un monto que no cabe en un i128", { amount: 2n ** 127n }],
    ["un índice negativo", { keyIndex: -1 }],
    ["un índice que no es entero", { keyIndex: 0.5 }],
    ["un índice que no cabe en un u32", { keyIndex: 2 ** 32 }],
  ])("no codifica %s", (_name, change) => {
    expect(() => envelopeMessage(pocket, { ...payment, ...change })).toThrow();
  });

  it("no codifica un identificador de bolsillo que no tenga 32 bytes", () => {
    expect(() => envelopeMessage({ ...pocket, pocketId: Buffer.alloc(31) }, payment)).toThrow();
  });
});

describe("recibo", () => {
  it("son 264 bytes, en el orden de la tabla", () => {
    const publicKey = Buffer.concat([Buffer.from([4]), Buffer.alloc(64, 0xee)]);
    const statement = receiptStatement(pocket, {
      asset: contract,
      keyIndex: 2,
      publicKey,
      cap: 260_000_000n,
      validUntil: 17_280,
      redeemUntil: 51_840,
      level: "B",
      observedLedger: 7,
    });
    expect(statement.toString("hex")).toBe(
      text("RAIZ/POCKET/RECEIPT/v1") +
        TESTNET_ID +
        "0000001200000001" +
        hex("aa") +
        hex("bb") +
        "0000001200000001" +
        hex("dd") +
        "00000002" +
        "04" +
        "ee".repeat(64) +
        "0000000000000000" +
        "000000000f7f4900" +
        "00004380" +
        "0000ca80" +
        "02" +
        "00000007",
    );
    expect(statement.length).toBe(264);
  });
});

describe("atestación", () => {
  it("el reto liga la llave a la red, al contrato y al bolsillo", () => {
    const preimage = text("RAIZ/POCKET/ATTEST/v1") + TESTNET_ID + "0000001200000001" + hex("aa") + hex("bb");
    expect(attestationChallenge(pocket).toString("hex")).toBe(sha256(Buffer.from(preimage, "hex")).toString("hex"));
  });

  it("el paquete lleva cuántas llaves, cuántos certificados y el largo de cada uno", () => {
    const bundle = attestationBundle([[Buffer.from("a1a2", "hex"), Buffer.from("a3", "hex")], [Buffer.from("b1", "hex")]]);
    expect(bundle.toString("hex")).toBe(
      text("RAIZ/POCKET/BUNDLE/v1") +
        "00000002" +
        "00000002" +
        "00000002" +
        "a1a2" +
        "00000001" +
        "a3" +
        "00000001" +
        "00000001" +
        "b1",
    );
  });
});

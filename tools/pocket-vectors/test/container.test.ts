// El contenedor del QR: 324 bytes en base64url, tras el prefijo. Lo que se comprueba aquí es la forma, y
// que el lector rearma los mensajes desde los campos. Los motivos de rechazo, con sus vectores, están en
// fixture.test.ts.
import { StrKey } from "@stellar/stellar-sdk";
import { describe, expect, it } from "vitest";
import { CONTAINER_BYTES, CONTAINER_PREFIX, decodeContainer, encodeContainer, type Container } from "../src/container.ts";

const fill = (byte: number, length: number): Buffer => Buffer.alloc(length, byte);
const container: Container = {
  contract: StrKey.encodeContract(fill(0xaa, 32)),
  pocketId: fill(0xbb, 32),
  payment: { keyIndex: 15, merchant: StrKey.encodeEd25519PublicKey(fill(0xcc, 32)), amount: 125_000_000n, contribute: true },
  signature: fill(0x11, 64),
  receipt: {
    publicKey: Buffer.concat([Buffer.from([4]), fill(0xee, 64)]),
    cap: 260_000_000n,
    validUntil: 17_280,
    redeemUntil: 51_840,
    level: "B",
    observedLedger: 7,
  },
  operatorHint: fill(0x22, 4),
  receiptSignature: fill(0x33, 64),
};

describe("contenedor", () => {
  it("lleva los campos en el orden de la tabla", () => {
    const text = encodeContainer(container);
    expect(Buffer.from(text.slice(CONTAINER_PREFIX.length), "base64url").toString("hex")).toBe(
      "aa".repeat(32) +
        "bb".repeat(32) +
        "0f" +
        "00" +
        "cc".repeat(32) +
        "0000000007735940" +
        "01" +
        "11".repeat(64) +
        "ee".repeat(64) +
        "000000000f7f4900" +
        "00004380" +
        "0000ca80" +
        "02" +
        "00000007" +
        "22".repeat(4) +
        "33".repeat(64),
    );
  });

  it("mide siempre lo mismo y cabe en un QR de versión 16 con corrección M, que admite 450 caracteres", () => {
    const toContract = { ...container, payment: { ...container.payment, merchant: StrKey.encodeContract(fill(0xdd, 32)) } };
    for (const each of [container, toContract]) {
      expect(encodeContainer(each).length).toBe(445);
      expect(Buffer.from(encodeContainer(each).slice(CONTAINER_PREFIX.length), "base64url").length).toBe(CONTAINER_BYTES);
    }
  });

  it("se lee lo que se escribió", () => {
    expect(decodeContainer(encodeContainer(container))).toEqual(container);
  });

  it.each([
    ["un monto que no cabe en un i64", { payment: { ...container.payment, amount: 2n ** 63n } }],
    ["un índice mayor que 15", { payment: { ...container.payment, keyIndex: 16 } }],
    ["una firma de otro largo", { signature: fill(1, 63) }],
    ["una clave comprimida", { receipt: { ...container.receipt, publicKey: fill(2, 33) } }],
    ["una clave sin el 0x04", { receipt: { ...container.receipt, publicKey: fill(2, 65) } }],
  ])("no escribe %s", (_name, change) => {
    expect(() => encodeContainer({ ...container, ...change } as Container)).toThrow();
  });
});

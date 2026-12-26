// El archivo publicado: es el que sale del código, y sus vectores prueban lo que dicen. Las firmas las hace
// @noble/curves y aquí se comprueban con OpenSSL.
import { readFileSync } from "node:fs";
import { p256 } from "@noble/curves/nist.js";
import { Keypair } from "@stellar/stellar-sdk";
import { describe, expect, it } from "vitest";
import { attestationBundle, attestationChallenge } from "../src/attestation.ts";
import { sha256 } from "../src/bytes.ts";
import { checkContainer, decodeContainer, Rejection, type Reader } from "../src/container.ts";
import { envelopeMessage, networkId, type PocketRef } from "../src/envelope.ts";
import { buildFixture, FIXTURE_PATH, serialize, type Fixture } from "../src/fixture.ts";
import { derToRaw, isLowS, verifyEnvelope } from "../src/signature.ts";

const file = readFileSync(FIXTURE_PATH, "utf8");
const fixture = JSON.parse(file) as Fixture;
const { pocket, envelopes, containers } = fixture;
const bytes = (hex: string): Buffer => Buffer.from(hex, "hex");
const ref: PocketRef = {
  networkPassphrase: pocket.networkPassphrase,
  contract: pocket.contract,
  pocketId: bytes(pocket.pocketId),
};
const reader = (merchant: string): Reader => ({
  networkPassphrase: pocket.networkPassphrase,
  contract: pocket.contract,
  asset: pocket.asset,
  merchant,
  operatorKeys: [fixture.operatorKey],
});
const names = (vectors: { name: string }[]): string[] => vectors.map((vector) => vector.name);
const rejection = (text: string, merchant: string): string => {
  try {
    checkContainer(text, reader(merchant));
  } catch (error) {
    if (error instanceof Rejection) return error.reason;
    throw error;
  }
  return "accepted";
};

it("el archivo publicado es, byte a byte, el que sale del código", () => {
  expect(file).toBe(serialize(buildFixture()));
});

it("ningún nombre se repite", () => {
  for (const list of [
    names(envelopes.valid),
    names(envelopes.invalid),
    names(fixture.der.valid),
    names(fixture.der.invalid),
    names(containers.invalid),
  ]) {
    expect(new Set(list).size).toBe(list.length);
  }
});

// A mano, para que un cambio en el código no pase por regenerar el archivo.
it("las constantes son las de la especificación", () => {
  expect(fixture.constants).toEqual({
    maxKeys: 16,
    maxWindowLedgers: 120_960,
    minRedeemWindowLedgers: 34_560,
    refundMarginLedgers: 518_400,
    contributionBps: 200,
  });
  expect(pocket).toMatchObject({ cap: "260000000", validUntil: 5_017_280, redeemUntil: 5_051_840 });
});

it("el aporte es el 2 %, redondeado hacia abajo, o nada", () => {
  expect(envelopes.valid.map(({ amount, contribute, contribution }) => [amount, contribute, contribution])).toEqual([
    ["125000000", true, "2500000"],
    ["1", false, "0"],
    ["260000000", true, "5200000"],
    ["49", true, "0"],
    ["10000000", false, "0"],
  ]);
});

describe("bolsillo", () => {
  it("lleva la red como su SHA-256 y 16 claves distintas", () => {
    expect(pocket.networkId).toBe(networkId(pocket.networkPassphrase).toString("hex"));
    expect(new Set(pocket.publicKeys).size).toBe(fixture.constants.maxKeys);
  });

  it("el reto y el paquete de la atestación salen de sus campos", () => {
    const { challenge, bundle } = fixture.attestation;
    expect(challenge).toBe(attestationChallenge(ref).toString("hex"));
    expect(bundle.bytes).toBe(attestationBundle(bundle.chains.map((chain) => chain.map(bytes))).toString("hex"));
    expect(bundle.sha256).toBe(sha256(bytes(bundle.bytes)).toString("hex"));
  });
});

describe.each(envelopes.valid)("sobre válido $name", (vector) => {
  const payment = { ...vector, amount: BigInt(vector.amount) };
  const publicKey = bytes(pocket.publicKeys[vector.keyIndex]!);

  it("el mensaje y el digest salen de sus campos", () => {
    expect(vector.message).toBe(envelopeMessage(ref, payment).toString("hex"));
    expect(vector.digest).toBe(sha256(bytes(vector.message)).toString("hex"));
  });

  it("la firma en DER da los 64 bytes, y verifica con la clave de su índice", () => {
    expect(derToRaw(bytes(vector.signatureDer)).toString("hex")).toBe(vector.signature);
    expect(verifyEnvelope(publicKey, bytes(vector.message), bytes(vector.signature))).toBe(true);
  });

  it("su comercio acepta el contenedor, y lo que lee es esto", () => {
    const read = checkContainer(vector.container, reader(vector.merchant));
    expect(read.payment).toEqual({
      keyIndex: vector.keyIndex,
      merchant: vector.merchant,
      amount: payment.amount,
      contribute: vector.contribute,
    });
    expect(read.signature.toString("hex")).toBe(vector.signature);
    expect(Buffer.from(read.receipt.publicKey).toString("hex")).toBe(pocket.publicKeys[vector.keyIndex]);
    expect(read.receipt).toMatchObject({
      level: vector.receipt.level,
      observedLedger: vector.receipt.observedLedger,
      cap: BigInt(pocket.cap),
      validUntil: pocket.validUntil,
      redeemUntil: pocket.redeemUntil,
    });
    expect(
      Keypair.fromPublicKey(fixture.operatorKey).verify(bytes(vector.receipt.statement), bytes(vector.receipt.signature)),
    ).toBe(true);
  });
});

it("entre las firmas del Keystore las hay con s alto y con s bajo", () => {
  const lowInDer = envelopes.valid.map(({ signatureDer, signature }) => signatureDer.endsWith(signature.slice(64)));
  expect(new Set(lowInDer).size).toBe(2);
});

it.each(envelopes.invalid)("sobre inválido $name: el mensaje rearmado no lo firma esa llave", (vector) => {
  expect(vector.message).toBe(envelopeMessage(ref, { ...vector, amount: BigInt(vector.amount) }).toString("hex"));
  expect(verifyEnvelope(bytes(pocket.publicKeys[vector.keyIndex]!), bytes(vector.message), bytes(vector.signature))).toBe(
    false,
  );
});

// Sin esto, un vector podría fallar por otra cosa: la firma es buena, pero de otro mensaje o de otra llave.
it.each(envelopes.invalid.filter((vector) => vector.signed))(
  "sobre inválido $name: la firma es buena para lo que de verdad se firmó",
  (vector) => {
    const { keyIndex, message } = vector.signed!;
    expect(verifyEnvelope(bytes(pocket.publicKeys[keyIndex]!), bytes(message), bytes(vector.signature))).toBe(true);
  },
);

it("hay un sobre inválido por cada campo del mensaje", () => {
  expect(names(envelopes.invalid)).toEqual(
    expect.arrayContaining([
      "other_version",
      "other_network",
      "other_contract",
      "other_pocket",
      "other_key",
      "tampered_merchant",
      "tampered_amount",
      "tampered_contribute",
      "high_s",
    ]),
  );
  const high = envelopes.invalid.find((vector) => vector.name === "high_s")!;
  expect(isLowS(bytes(high.signature))).toBe(false);
});

describe("de DER a r ‖ s", () => {
  it.each(fixture.der.valid)("$name", ({ der, signature }) => {
    expect(derToRaw(bytes(der)).toString("hex")).toBe(signature);
  });
  it.each(fixture.der.invalid)("rechaza $name", ({ der }) => {
    expect(() => derToRaw(bytes(der))).toThrow();
  });
});

describe("contenedores que el comercio rechaza", () => {
  it("hay un recibo inválido por cada campo que firma el operador", () => {
    const fields = [
      "version",
      "network",
      "contract",
      "pocket",
      "asset",
      "index",
      "key",
      "cap",
      "valid_until",
      "redeem_until",
      "level",
      "ledger",
    ];
    for (const field of fields) {
      expect(
        containers.invalid.filter(({ name, reason }) => reason === "receipt" && name.endsWith(`_${field}`)),
        field,
      ).toHaveLength(1);
    }
  });

  it.each(containers.invalid)("$name: $reason", ({ container, reason }) => {
    expect(rejection(container, containers.reader)).toBe(reason);
  });

  it("hay al menos uno por motivo", () => {
    expect(new Set(containers.invalid.map((vector) => vector.reason))).toEqual(
      new Set(["format", "field", "contract", "merchant", "operator_key", "receipt", "signature", "cap", "window"]),
    );
  });

  it("la clave de public_key_off_the_curve no es un punto, y no hay otra así", () => {
    const isPoint = ({ container }: { container: string }): boolean =>
      p256.utils.isValidPublicKey(decodeContainer(container).receipt.publicKey, false);
    const readable = containers.invalid.filter(({ reason }) => reason !== "format" && reason !== "field");
    expect(names(readable.filter((vector) => !isPoint(vector)))).toEqual(["public_key_off_the_curve"]);
  });

  // Con dos fallos a la vez, cuenta el primero de la tabla.
  it.each([
    ["other_contract_with_bad_level", "field"],
    ["other_contract_and_merchant", "contract"],
    ["other_merchant_and_operator_key", "merchant"],
    ["unknown_operator_key", "operator_key"],
    ["tampered_receipt_and_amount", "receipt"],
    ["tampered_amount_over_cap", "signature"],
    ["over_cap_with_short_window", "cap"],
  ])("%s tiene dos fallos y se rechaza por %s", (name, reason) => {
    expect(containers.invalid.find((vector) => vector.name === name)?.reason).toBe(reason);
  });
});

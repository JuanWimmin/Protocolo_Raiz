/**
 * La firma de las peticiones del operador (src/sign.ts) es la de `signOperatorRequest` del
 * relayer: el vector del anexo B del plan, el mismo que comprueba el relayer en
 * test/operator/auth.test.ts (llave de prueba en test/helpers/operator.ts).
 */
import { createHash } from "node:crypto";
import { Keypair } from "@stellar/stellar-sdk";
import { describe, expect, it } from "vitest";
import { OPERATOR_AUTH_SCHEME, operatorMessage, signOperatorRequest } from "../src/sign.ts";

/** Clave SOLO de prueba (anexo B): semilla de 32 bytes, de 0x01 a 0x20. */
const VECTOR_KEYPAIR = Keypair.fromRawEd25519Seed(Buffer.from(Array.from({ length: 32 }, (_, i) => i + 1)));

/** El vector del anexo B, tal cual lo copia el relayer. */
const VECTOR = {
  keyId: "op-2026-12",
  publicKey: "GB43KVROR7TFJ6KAPCYRF2FJROTZAH4FHLTJLPWX4DRZCC5NASLGITR6",
  audience: "testnet:GBLS7PL5Y65DHQIPMJO6HVQLX4FXEEHQDWHGSBUTGT4V6ZV2IOACYC2P",
  method: "POST",
  path: "/v1/operator/invites",
  timestamp: 1_796_688_000,
  nonce: "AAECAwQFBgcICQoLDA0ODw",
  body: '{"territoryId":"ce47120000000000000000000000000000000000000000000000000000000001","expiresAt":1798761600,"codeHashes":["209fcfc30859fb2b9fb3d7b153151e0095b1d37e1fe94ab3774a8bb4a4a91758"]}',
  bodySha256: "eafe898a3eb3b4b88539a8ca883f944bf29672275c3263ab28c7df4972b3862c",
  message: [
    "raiz-relayer-operator-v1",
    "testnet:GBLS7PL5Y65DHQIPMJO6HVQLX4FXEEHQDWHGSBUTGT4V6ZV2IOACYC2P",
    "POST",
    "/v1/operator/invites",
    "1796688000",
    "AAECAwQFBgcICQoLDA0ODw",
    "eafe898a3eb3b4b88539a8ca883f944bf29672275c3263ab28c7df4972b3862c",
  ].join("\n"),
  signature: "3MkpoTjYNE1iDFA9MAOLRrr1DK8CDnKjYw6Dtb4MytwCMbW5vU3mhc0P6KpZJ84uLuSBpM0dxguglzACFcJNAA==",
} as const;

const body = Buffer.from(VECTOR.body, "utf8");

describe("vector del anexo B", () => {
  it("la clave de prueba es la del anexo", () => {
    expect(VECTOR_KEYPAIR.publicKey()).toBe(VECTOR.publicKey);
  });

  it("el mensaje son siete líneas sin salto final, y la última es el SHA-256 del cuerpo exacto", () => {
    expect(createHash("sha256").update(body).digest("hex")).toBe(VECTOR.bodySha256);
    const message = operatorMessage({
      audience: VECTOR.audience,
      method: VECTOR.method,
      path: VECTOR.path,
      timestamp: VECTOR.timestamp,
      nonce: VECTOR.nonce,
      body,
    });
    expect(message).toBe(VECTOR.message);
    expect(message.split("\n")).toHaveLength(7);
    expect(message.split("\n")[0]).toBe(OPERATOR_AUTH_SCHEME);
    expect(message.endsWith("\n")).toBe(false);
    // El método se firma en mayúsculas, se escriba como se escriba.
    expect(operatorMessage({ audience: VECTOR.audience, method: "post", path: VECTOR.path, timestamp: VECTOR.timestamp, nonce: VECTOR.nonce, body })).toBe(
      VECTOR.message,
    );
  });

  it("signOperatorRequest da exactamente las cuatro cabeceras del vector (ed25519 es determinista)", () => {
    const headers = signOperatorRequest(VECTOR_KEYPAIR, {
      keyId: VECTOR.keyId,
      audience: VECTOR.audience,
      method: VECTOR.method,
      path: VECTOR.path,
      body,
      now: VECTOR.timestamp * 1000 + 999,
      nonce: VECTOR.nonce,
    });
    expect(headers).toEqual({
      "x-raiz-key-id": VECTOR.keyId,
      "x-raiz-timestamp": String(VECTOR.timestamp),
      "x-raiz-nonce": VECTOR.nonce,
      "x-raiz-signature": VECTOR.signature,
    });
  });

  it("la firma es SEP-53: verifica como mensaje de Stellar y no como ed25519 del texto pelado", () => {
    const raw = Buffer.from(VECTOR.signature, "base64");
    expect(Keypair.fromPublicKey(VECTOR.publicKey).verifyMessage(VECTOR.message, raw)).toBe(true);
    expect(Keypair.fromPublicKey(VECTOR.publicKey).verify(Buffer.from(VECTOR.message, "utf8"), raw)).toBe(false);
  });
});

describe("el alta de un territorio", () => {
  const territoryBody = Buffer.from('{"territoryId":"32371b845c1dfcd76314af492b3ac3690b86f06978f354708891982fbc1571c8","name":"La Candelaria"}', "utf8");

  it("firma la ruta, el método y el hash de los bytes exactos del cuerpo", () => {
    const headers = signOperatorRequest(VECTOR_KEYPAIR, {
      keyId: "op-registro-2026-12",
      audience: VECTOR.audience,
      method: "POST",
      path: "/v1/operator/territories",
      body: territoryBody,
      now: VECTOR.timestamp * 1000,
      nonce: VECTOR.nonce,
    });
    const lines = operatorMessage({
      audience: VECTOR.audience,
      method: "POST",
      path: "/v1/operator/territories",
      timestamp: headers["x-raiz-timestamp"]!,
      nonce: headers["x-raiz-nonce"]!,
      body: territoryBody,
    }).split("\n");
    expect(lines).toEqual([
      "raiz-relayer-operator-v1",
      VECTOR.audience,
      "POST",
      "/v1/operator/territories",
      String(VECTOR.timestamp),
      VECTOR.nonce,
      createHash("sha256").update(territoryBody).digest("hex"),
    ]);
    const signature = Buffer.from(headers["x-raiz-signature"]!, "base64");
    expect(VECTOR_KEYPAIR.verifyMessage(lines.join("\n"), signature)).toBe(true);
    // Un byte más en el cuerpo y deja de valer.
    const other = operatorMessage({
      audience: VECTOR.audience,
      method: "POST",
      path: "/v1/operator/territories",
      timestamp: headers["x-raiz-timestamp"]!,
      nonce: headers["x-raiz-nonce"]!,
      body: Buffer.concat([territoryBody, Buffer.from(" ")]),
    });
    expect(VECTOR_KEYPAIR.verifyMessage(other, signature)).toBe(false);
  });

  it("sin nonce dado, uno nuevo en cada firma: 16 bytes en base64url, 22 caracteres", () => {
    const sign = () =>
      signOperatorRequest(VECTOR_KEYPAIR, { keyId: "op-registro-2026-12", audience: VECTOR.audience, method: "POST", path: "/v1/operator/territories", body: territoryBody });
    const a = sign();
    const b = sign();
    expect(a["x-raiz-nonce"]).toMatch(/^[A-Za-z0-9_-]{22}$/);
    expect(a["x-raiz-nonce"]).not.toBe(b["x-raiz-nonce"]);
    expect(a["x-raiz-signature"]).toMatch(/^[A-Za-z0-9+/]{86}==$/);
  });
});

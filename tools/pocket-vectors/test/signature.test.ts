// La firma del Keystore llega en DER y con s en cualquiera de las dos mitades. La red pide r ‖ s, con
// s en la mitad baja (CAP-0051).
import { generateKeyPairSync, sign } from "node:crypto";
import { describe, expect, it } from "vitest";
import { derToRaw, isLowS, P256_HALF_ORDER, P256_ORDER, verifyEnvelope } from "../src/signature.ts";

const scalar = (value: bigint): Buffer => Buffer.from(value.toString(16).padStart(64, "0"), "hex");
const raw = (r: bigint, s: bigint): string => Buffer.concat([scalar(r), scalar(s)]).toString("hex");
function integer(value: bigint): Buffer {
  let bytes = Buffer.from(
    value.toString(16).padStart(value.toString(16).length + (value.toString(16).length % 2), "0"),
    "hex",
  );
  if (bytes[0]! > 0x7f) bytes = Buffer.concat([Buffer.from([0]), bytes]);
  return Buffer.concat([Buffer.from([2, bytes.length]), bytes]);
}
function der(...integers: Buffer[]): Buffer {
  const body = Buffer.concat(integers);
  return Buffer.concat([Buffer.from([0x30, body.length]), body]);
}

describe("de DER a r ‖ s", () => {
  it.each([
    ["r y s de un byte", 1n, 1n],
    ["r con el bit alto, que en DER lleva un cero delante", P256_ORDER - 1n, 2n],
    ["s justo en la mitad", 5n, P256_HALF_ORDER],
  ])("conserva %s", (_name, r, s) => {
    expect(derToRaw(der(integer(r), integer(s))).toString("hex")).toBe(raw(r, s));
  });

  it("lleva s a la mitad baja", () => {
    expect(derToRaw(der(integer(5n), integer(P256_HALF_ORDER + 1n))).toString("hex")).toBe(raw(5n, P256_HALF_ORDER));
    expect(derToRaw(der(integer(5n), integer(P256_ORDER - 1n))).toString("hex")).toBe(raw(5n, 1n));
  });

  const one = integer(1n);
  it.each([
    ["nada", Buffer.alloc(0)],
    ["otra etiqueta en la secuencia", Buffer.concat([Buffer.from([0x31]), der(one, one).subarray(1)])],
    ["un largo que no es el que hay", Buffer.concat([der(one, one), Buffer.from([0])])],
    ["una secuencia cortada", der(one, one).subarray(0, 7)],
    ["un tercer entero", der(one, one, one)],
    ["un solo entero", der(one)],
    ["otra etiqueta en un entero", der(Buffer.from([3, 1, 1]), one)],
    ["un entero vacío", der(Buffer.from([2, 0]), one)],
    ["un entero negativo", der(Buffer.from([2, 1, 0x80]), one)],
    ["ceros de sobra", der(Buffer.from([2, 2, 0, 1]), one)],
    ["r igual a cero", der(Buffer.from([2, 1, 0]), one)],
    ["s igual a cero", der(one, Buffer.from([2, 1, 0]))],
    ["r igual al orden de la curva", der(integer(P256_ORDER), one)],
    ["s igual al orden de la curva", der(one, integer(P256_ORDER))],
    ["un entero de 34 bytes", der(Buffer.concat([Buffer.from([2, 34, 1]), Buffer.alloc(33)]), one)],
    ["un largo en forma larga", Buffer.concat([Buffer.from([0x30, 0x81, 6]), one, one])],
  ])("rechaza %s", (_name, bytes) => {
    expect(() => derToRaw(bytes)).toThrow();
  });
});

describe("verificación", () => {
  const { publicKey, privateKey } = generateKeyPairSync("ec", { namedCurve: "P-256" });
  const point = publicKey.export({ type: "spki", format: "der" }).subarray(-65);
  const message = Buffer.from("un mensaje");

  it("acepta lo que firma otra implementación, con s alto o bajo de origen", () => {
    const seen = new Set<boolean>();
    for (let i = 0; i < 200 && seen.size < 2; i++) {
      const signature = sign("sha256", message, privateKey);
      seen.add(isLowS(sign("sha256", message, { key: privateKey, dsaEncoding: "ieee-p1363" })));
      expect(verifyEnvelope(point, message, derToRaw(signature))).toBe(true);
    }
    expect(seen.size).toBe(2);
  });

  it("rechaza la misma firma con s alto", () => {
    const low = derToRaw(sign("sha256", message, privateKey));
    const s = P256_ORDER - BigInt("0x" + low.subarray(32).toString("hex"));
    expect(verifyEnvelope(point, message, Buffer.concat([low.subarray(0, 32), scalar(s)]))).toBe(false);
  });

  it("rechaza otro mensaje, una firma corta y una clave que no es un punto de la curva", () => {
    const signature = derToRaw(sign("sha256", message, privateKey));
    expect(verifyEnvelope(point, Buffer.from("otro"), signature)).toBe(false);
    expect(verifyEnvelope(point, message, signature.subarray(1))).toBe(false);
    expect(verifyEnvelope(Buffer.concat([Buffer.from([4]), Buffer.alloc(64, 1)]), message, signature)).toBe(false);
    expect(verifyEnvelope(point.subarray(1), message, signature)).toBe(false);
  });
});

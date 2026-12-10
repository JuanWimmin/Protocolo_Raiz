import { Address, xdr } from "@stellar/stellar-sdk";
import { describe, expect, it } from "vitest";
import { MetricError } from "../src/errors.ts";
import { decodePaymentV2, isPaymentV2Topic, PAYMENT_V2_TOPIC } from "../src/payment-v2.ts";
import { withField } from "./helpers/scenario.ts";
import { eventVectors, field, paymentVectors, type VectorEvent } from "./helpers/vectors.ts";

function expectMatchesVector(event: VectorEvent): void {
  const decoded = decodePaymentV2(
    event.topics.map((t) => t.xdr),
    event.data.xdr,
  );
  expect(decoded).toEqual({
    territory: event.topics[1]?.value,
    merchant: event.topics[2]?.value,
    asset: field(event, "asset"),
    price: field(event, "price"),
    contribution: field(event, "contribution"),
    contribute: field(event, "contribute"),
  });
}

function shapeError(fn: () => unknown): MetricError {
  try {
    fn();
  } catch (e) {
    expect(e).toBeInstanceOf(MetricError);
    expect((e as MetricError).code).toBe("EVENT_SHAPE");
    return e as MetricError;
  }
  throw new Error("se esperaba un error de forma");
}

describe("decodificación de payment_v2 contra los vectores", () => {
  it("el tema del filtro es el XDR del símbolo payment_v2 de los vectores", () => {
    for (const c of paymentVectors.cases) expect(c.event.topics[0]?.xdr).toBe(PAYMENT_V2_TOPIC);
  });

  it.each(paymentVectors.cases.map((c) => [c.name, c] as const))("decodifica el caso %s de payment_v2.json", (_name, c) => {
    expectMatchesVector(c.event);
  });

  it("decodifica el payment_v2 de events.json", () => {
    const payments = eventVectors.events.filter((e) => e.event.name === "payment_v2");
    expect(payments).toHaveLength(1);
    expectMatchesVector((payments[0] as (typeof payments)[number]).event);
  });

  it("el borde de redondeo llega como contribute: true y contribution: 0", () => {
    const c = paymentVectors.cases.find((x) => x.name === "rounds-to-zero");
    const decoded = decodePaymentV2(c?.event.topics.map((t) => t.xdr) ?? [], c?.event.data.xdr ?? "");
    expect(decoded.contribute).toBe(true);
    expect(decoded.contribution).toBe("0");
    expect(decoded.price).toBe("49");
  });

  it("ningún otro evento de events.json tiene el primer tema payment_v2", () => {
    const others = eventVectors.events.filter((e) => e.event.name !== "payment_v2");
    expect(others.length).toBeGreaterThan(0);
    for (const e of others) expect(isPaymentV2Topic(e.event.topics[0]?.xdr ?? "")).toBe(false);
  });

  it("el primer tema se compara como símbolo decodificado, no como texto base64", () => {
    expect(isPaymentV2Topic(PAYMENT_V2_TOPIC.replace(/=+$/, ""))).toBe(true);
    expect(isPaymentV2Topic(xdr.ScVal.scvString("payment_v2").toXdr("base64"))).toBe(false);
    expect(isPaymentV2Topic(xdr.ScVal.scvSymbol("payment").toXdr("base64"))).toBe(false);
    shapeError(() => isPaymentV2Topic(PAYMENT_V2_TOPIC.slice(0, 8)));
  });
});

describe("un payment_v2 con otra forma no se decodifica", () => {
  const base = paymentVectors.cases[1]?.event as VectorEvent;
  const topics = base.topics.map((t) => t.xdr);

  it("con un tema de menos o de más", () => {
    expect(shapeError(() => decodePaymentV2(topics.slice(0, 2), base.data.xdr)).message).toContain("3 temas");
    expect(shapeError(() => decodePaymentV2([...topics, topics[1] as string], base.data.xdr)).message).toContain("3 temas");
  });

  it("con un territorio que no mide 32 bytes", () => {
    const short = xdr.ScVal.scvBytes(new Uint8Array(31)).toXdr("base64");
    expect(shapeError(() => decodePaymentV2([topics[0] as string, short, topics[2] as string], base.data.xdr)).message).toContain("31 bytes");
  });

  it("con contribute que no es un bool", () => {
    const data = xdr.ScVal.fromXdr(base.data.xdr, "base64");
    if (data.type !== "scvMap" || data.map === null) throw new Error("los datos del vector no son un mapa");
    const entries = data.map.map((e) =>
      e.key.type === "scvSymbol" && e.key.sym.toString() === "contribute" ? new xdr.ScMapEntry({ key: e.key, val: xdr.ScVal.scvU32(1) }) : e,
    );
    const value = xdr.ScVal.scvMap(entries).toXdr("base64");
    expect(shapeError(() => decodePaymentV2(topics, value)).message).toContain("contribute");
  });

  it("con un dato de menos o una clave de más", () => {
    const data = xdr.ScVal.fromXdr(base.data.xdr, "base64");
    if (data.type !== "scvMap" || data.map === null) throw new Error("los datos del vector no son un mapa");
    const missing = xdr.ScVal.scvMap(data.map.slice(1)).toXdr("base64");
    expect(shapeError(() => decodePaymentV2(topics, missing)).message).toContain("claves");
    const extra = xdr.ScVal.scvMap([
      ...data.map,
      new xdr.ScMapEntry({ key: xdr.ScVal.scvSymbol("payer"), val: new Address(paymentVectors.addresses.payer as string).toScVal() }),
    ]).toXdr("base64");
    expect(shapeError(() => decodePaymentV2(topics, extra)).message).toContain("claves");
  });

  it("con XDR que no se puede leer", () => {
    shapeError(() => decodePaymentV2(topics, "no es base64 de un ScVal"));
  });

  it("el ayudante de los tests cambia la bandera sin tocar lo demás", () => {
    const flipped = decodePaymentV2(topics, withField(base.data.xdr, "contribute", false));
    expect(flipped.contribute).toBe(false);
    expect(flipped.price).toBe(field(base, "price"));
  });
});

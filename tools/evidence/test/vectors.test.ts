import { readFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { describe, expect, it } from "vitest";
import { Address, Keypair, xdr } from "@stellar/stellar-sdk";
import { payMerchantArgs, registerMerchantArgs, registerTerritoryArgs } from "../src/deploy.ts";
import { SECTION4_POOL_FUNCTIONS } from "../src/interface.ts";
import { readPaymentV2 } from "../src/verify.ts";
import { merchantRegisteredEvent, paymentV2Event, territoryRegisteredEvent } from "./support/fake-network.ts";

// El evento payment_v2 que verify espera, los eventos que imita la red falsa y los argumentos que
// deploy construye, contra los vectores que genera contracts/vectors con los contratos de verdad.

const VECTORS = fileURLToPath(new URL("../../../contracts/vectors/", import.meta.url));

interface VectorArg {
  readonly name: string;
  readonly type: string;
  readonly value: string | number | boolean;
  readonly xdr: string;
}
interface VectorEvent {
  readonly name: string;
  readonly contract_id: string;
  readonly topics: readonly VectorArg[];
  readonly data: { readonly xdr: string; readonly fields: ReadonlyArray<Omit<VectorArg, "xdr">> };
}
interface PaymentCase {
  readonly name: string;
  readonly invocation: { readonly function: string; readonly args: readonly VectorArg[] };
  readonly event: VectorEvent;
}

const payments = JSON.parse(readFileSync(join(VECTORS, "payment_v2.json"), "utf8")) as { schema: string; cases: PaymentCase[] };
const events = JSON.parse(readFileSync(join(VECTORS, "events.json"), "utf8")) as {
  schema: string;
  events: Array<{ contract: string; function: string; event: VectorEvent }>;
};

const field = (e: VectorEvent, name: string) => {
  const found = e.data.fields.find((f) => f.name === name);
  if (found === undefined) throw new Error(`el vector ${e.name} no tiene el campo ${name}`);
  return found.value;
};

/** El evento del vector como ContractEvent, con sus temas y datos tal como los da getEvents. */
function contractEvent(e: VectorEvent): xdr.ContractEvent {
  const sc = new Address(e.contract_id).toScAddress();
  if (sc.type !== "scAddressTypeContract") throw new Error(`${e.contract_id} no es un contrato`);
  return new xdr.ContractEvent({
    ext: xdr.ExtensionPoint.v0(),
    contractId: sc.contractId,
    type: xdr.ContractEventType.contract,
    body: xdr.ContractEventBody.v0(
      new xdr.ContractEventV0({ topics: e.topics.map((t) => xdr.ScVal.fromXdr(t.xdr, "base64")), data: xdr.ScVal.fromXdr(e.data.xdr, "base64") }),
    ),
  });
}

function sameXdr(event: xdr.ContractEvent, vector: VectorEvent): void {
  const body = event.body.v0;
  expect(body.topics.map((t) => t.toXdr("base64")), `${vector.name}: temas`).toEqual(vector.topics.map((t) => t.xdr));
  expect(body.data.toXdr("base64"), `${vector.name}: datos`).toBe(vector.data.xdr);
  expect(event.toXdr("base64")).toBe(contractEvent(vector).toXdr("base64"));
}

describe("vectores de contracts/vectors", () => {
  it("son los esquemas que se leen aquí", () => {
    expect(payments.schema).toBe("raiz-vectors/payment_v2/1");
    expect(events.schema).toBe("raiz-vectors/events/1");
    expect(payments.cases.length).toBeGreaterThanOrEqual(2);
    expect(payments.cases.some((c) => field(c.event, "contribute") === true)).toBe(true);
    expect(payments.cases.some((c) => field(c.event, "contribute") === false)).toBe(true);
  });

  it("verify lee cada payment_v2 de los vectores con sus valores", () => {
    for (const c of payments.cases) {
      const read = readPaymentV2(contractEvent(c.event));
      expect(read, c.name).toEqual({
        ok: true,
        value: {
          territory: c.event.topics[1]!.value,
          merchant: c.event.topics[2]!.value,
          asset: field(c.event, "asset"),
          price: BigInt(field(c.event, "price") as string),
          contribution: BigInt(field(c.event, "contribution") as string),
          contribute: field(c.event, "contribute"),
        },
      });
    }
    const fromEvents = events.events.find((e) => e.event.name === "payment_v2");
    expect(fromEvents).toBeDefined();
    expect(readPaymentV2(contractEvent(fromEvents!.event)).ok).toBe(true);
  });

  it("la red falsa emite payment_v2, territory_registered y merchant_registered con el XDR de los vectores", () => {
    for (const c of payments.cases) {
      const e = c.event;
      sameXdr(
        paymentV2Event(
          e.contract_id,
          e.topics[1]!.value as string,
          e.topics[2]!.value as string,
          field(e, "asset") as string,
          BigInt(field(e, "price") as string),
          BigInt(field(e, "contribution") as string),
          field(e, "contribute") as boolean,
        ),
        e,
      );
    }
    const territory = events.events.find((e) => e.event.name === "territory_registered")!.event;
    sameXdr(territoryRegisteredEvent(territory.contract_id, territory.topics[1]!.value as string, field(territory, "name") as string), territory);
    const merchant = events.events.find((e) => e.event.name === "merchant_registered")!.event;
    sameXdr(
      merchantRegisteredEvent(
        merchant.contract_id,
        merchant.topics[1]!.value as string,
        merchant.topics[2]!.value as string,
        field(merchant, "category") as string,
        field(merchant, "lat_e3") as number,
        field(merchant, "lng_e3") as number,
        field(merchant, "consent") as string,
      ),
      merchant,
    );
  });

  it("deploy construye los argumentos de pay_merchant con el XDR de los vectores", () => {
    for (const c of payments.cases) {
      const [payer, merchant, price, contribute] = c.invocation.args;
      expect(c.invocation.function).toBe("pay_merchant");
      const args = payMerchantArgs(payer!.value as string, merchant!.value as string, BigInt(price!.value as string), contribute!.value as boolean);
      expect(args.map((a) => a.toXdr("base64")), c.name).toEqual(c.invocation.args.map((a) => a.xdr));
    }
  });

  it("los argumentos de register_territory y register_merchant tienen los tipos de la sección 4", () => {
    const scType: Record<string, string> = {
      Address: "scvAddress",
      "BytesN<32>": "scvBytes",
      String: "scvString",
      Symbol: "scvSymbol",
      i32: "scvI32",
    };
    const id = Buffer.alloc(32, 7);
    const territory = registerTerritoryArgs(id, "Evidencia E2");
    expect(territory.map((a) => a.type)).toEqual(SECTION4_POOL_FUNCTIONS["register_territory"]!.map((a) => scType[a.type]));
    const merchant = registerMerchantArgs(Keypair.random().publicKey(), id, "Comercio de prueba A", "test", 4597, -74075, Buffer.alloc(32, 9));
    expect(merchant.map((a) => a.type)).toEqual(SECTION4_POOL_FUNCTIONS["register_merchant"]!.map((a) => scType[a.type]));
    for (const value of [...territory, ...merchant]) {
      if (value.type === "scvBytes") expect(value.bytes.value).toHaveLength(32);
    }
  });
});

// La orden `read`: qué cuenta de un sobre bueno, y que de uno que no lo es solo dice por qué.
import { StrKey } from "@stellar/stellar-sdk";
import { describe, expect, it } from "vitest";
import { CONTAINER_PREFIX, Rejection } from "../src/container.ts";
import { buildFixture } from "../src/fixture.ts";
import { explain, shipped } from "../src/read.ts";

const { pocket, envelopes, containers, operatorKey } = buildFixture();
const app = { ...pocket, operatorKeys: [operatorKey] };
const [first, smallest] = envelopes.valid;

describe("read", () => {
  it("cuenta el nivel de la llave, el pago y los plazos", () => {
    const said = explain(first!.container, app);
    expect(said).toContain("nivel A");
    expect(said).toContain(`12,5 USDC con aporte, a ${first!.merchant}`);
    expect(said).toContain("hasta 26 USDC");
    expect(said).toContain(`pagar hasta el ledger ${pocket.validUntil} y cobrar hasta el ${pocket.redeemUntil}`);
    expect(said).toContain(`${pocket.pocketId}, llave 0`);
  });

  it("no redondea: un stroop son 0,0000001 USDC", () => {
    const said = explain(smallest!.container, app);
    expect(said).toContain("nivel B");
    expect(said).toContain("0,0000001 USDC sin aporte");
  });

  it("no explica un recibo al que le cambiaron el nivel", () => {
    const bytes = Buffer.from(smallest!.container.slice(CONTAINER_PREFIX.length), "base64url");
    bytes[251] = 1;
    expect(() => explain(CONTAINER_PREFIX + bytes.toString("base64url"), app)).toThrow(new Rejection("receipt"));
  });

  it("no explica los contenedores que rechaza el comercio. Los de otro comercio sí: aquí no cobra nadie", () => {
    const outcome = (container: string): string => {
      try {
        explain(container, app);
        return "bueno";
      } catch (error) {
        if (error instanceof Rejection) return error.reason;
        throw error;
      }
    };
    const forAnother: Record<string, string> = {
      other_merchant: "bueno",
      merchant_of_another_kind: "bueno",
      other_merchant_and_operator_key: "operator_key",
    };
    expect(containers.invalid.map(({ name, container }) => [name, outcome(container)])).toEqual(
      containers.invalid.map(({ name, reason }) => [name, forAnother[name] ?? reason]),
    );
  });

  it("lee del repositorio lo mismo que trae la app", () => {
    const { contract, asset, operatorKeys, networkPassphrase } = shipped();
    expect([contract, asset].every((id) => StrKey.isValidContract(id))).toBe(true);
    expect(operatorKeys.length).toBeGreaterThan(0);
    expect(operatorKeys.every((key) => StrKey.isValidEd25519PublicKey(key))).toBe(true);
    expect(networkPassphrase).toBe("Test SDF Network ; September 2015");
  });
});

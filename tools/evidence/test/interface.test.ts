import { describe, expect, it } from "vitest";
import { checkInterface } from "../src/interface.ts";
import { CONTRACT_NAMES } from "../src/constants.ts";
import {
  POOL_SPEC_85F6688,
  SECTION4_SPECS,
  section4Wasms,
  wasmWithSpec,
  wasmWithoutSpec,
} from "./support/wasm.ts";

describe("interfaz de la sección 4 leída del Wasm", () => {
  it("los cinco Wasm con la interfaz de la sección 4 pasan", () => {
    const wasms = section4Wasms();
    for (const name of CONTRACT_NAMES) {
      expect(checkInterface(name, wasms[name])).toEqual([]);
    }
  });

  it("con el Pool de 85f6688 (pago y comercio de v1) se detiene y dice qué difiere", () => {
    const problems = checkInterface("pool", wasmWithSpec(POOL_SPEC_85F6688, "pool-85f6688"));
    expect(problems).toHaveLength(2);
    expect(problems.join("\n")).toContain("pool.register_merchant");
    expect(problems.join("\n")).toContain("(data: MerchantData)");
    expect(problems.join("\n")).toContain("pool.pay_merchant");
    expect(problems.join("\n")).toContain("price: i128, contribute: bool");
    expect(problems.join("\n")).toContain("amount: i128, contribution_bps: u32");
    expect(problems.join("\n")).not.toContain("register_territory");
  });

  it("detecta un constructor con los argumentos en otro orden", () => {
    const specs = [
      {
        name: "__constructor",
        inputs: [
          ["admin", "Address"],
          ["governance", "Address"],
          ["pool", "Address"],
        ] as const,
      },
    ];
    const problems = checkInterface("treasury", wasmWithSpec(specs, "treasury-orden"));
    expect(problems).toEqual([
      "treasury.__constructor: la sección 4 pide (admin: Address, pool: Address, governance: Address) y el Wasm tiene (admin: Address, governance: Address, pool: Address)",
    ]);
  });

  it("detecta una función que falta", () => {
    const pool = SECTION4_SPECS.pool.filter((f) => f.name !== "register_territory");
    const problems = checkInterface("pool", wasmWithSpec(pool, "pool-sin-territorio"));
    expect(problems).toEqual(["pool: el Wasm no tiene la función register_territory que pide la sección 4"]);
  });

  it("un Wasm sin sección de especificación no pasa", () => {
    const problems = checkInterface("rewards", wasmWithoutSpec());
    expect(problems).toHaveLength(1);
    expect(problems[0]).toContain("rewards: no se pudo leer la sección de especificación");
  });
});

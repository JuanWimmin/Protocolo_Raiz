/**
 * El codificador de claves contra la referencia de Rust: `contracts/vectors/storage_keys.json`,
 * que escriben los propios contratos (test `storage_keys_json` de contracts/vectors). Una clave
 * mal codificada se lee como "no existe" y nunca se extiende.
 */
import { readFile } from "node:fs/promises";
import { join } from "node:path";
import { describe, expect, it } from "vitest";
import { parseManifest, type ArgType } from "../src/manifest.ts";
import { argText, classKey, codeKey, contractDataKey, encodeArg, instanceKey } from "../src/keys.ts";
import { MANIFEST_FILE, REPO_DIR } from "./helpers/scenario.ts";

interface VectorArg {
  type: ArgType;
  value: string;
}
interface VectorClass {
  variant: string;
  args: VectorArg[];
  durability: "instance" | "persistent";
  key: string;
  ledger_key?: string;
}
interface VectorContract {
  id: string;
  instance?: { ledger_key: string };
  wasm?: { hash: string; ledger_key: string };
  classes: VectorClass[];
}
interface Vectors {
  schema: string;
  contracts: Record<string, VectorContract>;
  foreign: Record<string, VectorContract>;
}

const VECTORS_FILE = join(REPO_DIR, "contracts", "vectors", "storage_keys.json");

async function vectors(): Promise<Vectors> {
  return JSON.parse(await readFile(VECTORS_FILE, "utf8")) as Vectors;
}

function encode(c: VectorClass): string {
  return classKey(
    c.variant,
    c.args.map((a) => encodeArg(a.type, a.value)),
  ).toXdr("base64");
}

describe("la codificación de las claves", () => {
  it("la referencia es la de los contratos", async () => {
    const v = await vectors();
    expect(v.schema).toBe("raiz-vectors/storage-keys/1");
    expect(Object.keys(v.contracts)).toEqual(["pool", "governance", "treasury", "rewards", "yield_adapter"]);
  });

  it("cada clase de los cinco contratos sale igual que en Rust: la clave y la de su entrada", async () => {
    const v = await vectors();
    let checked = 0;
    for (const [name, contract] of Object.entries(v.contracts)) {
      for (const c of contract.classes) {
        const label = `${name}.${c.variant}`;
        expect(encode(c), label).toBe(c.key);
        if (c.durability === "persistent") {
          expect(contractDataKey(contract.id, classKey(c.variant, c.args.map((a) => encodeArg(a.type, a.value)))).toXdr("base64"), label).toBe(c.ledger_key);
        } else {
          expect(c.ledger_key, label).toBeUndefined();
        }
        checked += 1;
      }
    }
    // Las 43 clases de key-classes.json.
    expect(checked).toBe(43);
  });

  it("la instancia y el Wasm de cada contrato salen igual que en Rust", async () => {
    const v = await vectors();
    for (const [name, contract] of Object.entries(v.contracts)) {
      expect(instanceKey(contract.id).toXdr("base64"), name).toBe(contract.instance?.ledger_key);
      expect(codeKey(contract.wasm?.hash ?? "").toXdr("base64"), name).toBe(contract.wasm?.ledger_key);
    }
  });

  it("el saldo de un contrato en el contrato del activo sale igual que en el host", async () => {
    const v = await vectors();
    const asset = v.foreign["asset"] as VectorContract;
    const balance = asset.classes[0] as VectorClass;
    expect(balance.variant).toBe("Balance");
    expect(encode(balance)).toBe(balance.key);
    expect(contractDataKey(asset.id, classKey("Balance", balance.args.map((a) => encodeArg(a.type, a.value)))).toXdr("base64")).toBe(balance.ledger_key);
  });

  it("cada clase del manifiesto tiene su ejemplo en la referencia, con los mismos tipos, y se codifica igual", async () => {
    const v = await vectors();
    const manifest = parseManifest(JSON.parse(await readFile(MANIFEST_FILE, "utf8")), "ttl-manifest.json");
    const groups: [string, Record<string, { classes: { variant: string; args: ArgType[] }[] }>, Record<string, VectorContract>][] = [
      ["contracts", manifest.contracts, v.contracts],
      ["foreign", manifest.foreign, v.foreign],
    ];
    for (const [group, declared, reference] of groups) {
      for (const [name, contract] of Object.entries(declared)) {
        for (const c of contract.classes) {
          const label = `${group}.${name}.${c.variant}`;
          const example = reference[name]?.classes.find((e) => e.variant === c.variant);
          expect(example, label).toBeDefined();
          expect(c.args, label).toEqual(example?.args.map((a) => a.type));
          const values = example?.args.map((a) => a.value) ?? [];
          expect(classKey(c.variant, c.args.map((type, i) => encodeArg(type, values[i] ?? ""))).toXdr("base64"), label).toBe(example?.key);
        }
      }
    }
  });

  it("los argumentos se leen de vuelta como texto, igual que en la referencia", async () => {
    const v = await vectors();
    for (const contract of Object.values(v.contracts)) {
      for (const c of contract.classes) {
        for (const a of c.args) expect(argText(a.type, encodeArg(a.type, a.value))).toBe(a.value);
      }
    }
  });

  it("un argumento con otra forma no se codifica, y dice por qué", () => {
    expect(() => encodeArg("BytesN<32>", "ab")).toThrow(`BytesN<32>: "ab" no son 64 cifras hexadecimales en minúscula`);
    expect(() => encodeArg("Address", "GNOESUNACUENTA")).toThrow(`Address: "GNOESUNACUENTA" no es una dirección G… ni C…`);
    expect(() => encodeArg("u64", "18446744073709551616")).toThrow(`u64: "18446744073709551616" no es un entero entre 0 y 18446744073709551615`);
    expect(() => encodeArg("u64", "-1")).toThrow(`u64: "-1" no es un entero entre 0 y 18446744073709551615`);
    expect(() => encodeArg("u32", "4294967296")).toThrow(`u32: "4294967296" no es un entero entre 0 y 4294967295`);
    expect(argText("u64", encodeArg("u32", "7"))).toBeUndefined();
  });
});

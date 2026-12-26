// Wasm sintéticos para los tests: un módulo mínimo (cabecera y una sección personalizada
// `contractspecv0`) con la especificación que se quiera. La herramienta solo lee esa sección y el
// SHA-256 de los bytes; la red falsa no ejecuta nada.
import { xdr } from "@stellar/stellar-sdk";
import type { ContractName } from "../../src/constants.ts";
import type { ArgSpec } from "../../src/interface.ts";
import { POCKET_FUNCTIONS } from "../../src/pocket/calls.ts";

export type TypeName = "Address" | `BytesN<${number}>` | `Vec<BytesN<${number}>>` | "String" | "Symbol" | "i32" | "i128" | "bool" | "u32" | `udt:${string}`;

function typeDef(name: TypeName): xdr.ScSpecTypeDef {
  const [, vec, size] = /^(Vec<)?BytesN<(\d+)>/.exec(name) ?? [];
  if (size !== undefined) {
    const bytes = xdr.ScSpecTypeDef.scSpecTypeBytesN(new xdr.ScSpecTypeBytesN({ n: Number(size) }));
    return vec === undefined ? bytes : xdr.ScSpecTypeDef.scSpecTypeVec(new xdr.ScSpecTypeVec({ elementType: bytes }));
  }
  switch (name) {
    case "Address":
      return xdr.ScSpecTypeDef.scSpecTypeAddress();
    case "String":
      return xdr.ScSpecTypeDef.scSpecTypeString();
    case "Symbol":
      return xdr.ScSpecTypeDef.scSpecTypeSymbol();
    case "i32":
      return xdr.ScSpecTypeDef.scSpecTypeI32();
    case "i128":
      return xdr.ScSpecTypeDef.scSpecTypeI128();
    case "bool":
      return xdr.ScSpecTypeDef.scSpecTypeBool();
    case "u32":
      return xdr.ScSpecTypeDef.scSpecTypeU32();
    default:
      return xdr.ScSpecTypeDef.scSpecTypeUdt(new xdr.ScSpecTypeUdt({ name: name.slice(4) }));
  }
}

export interface FunctionSpec {
  readonly name: string;
  readonly inputs: ReadonlyArray<readonly [string, TypeName]>;
  readonly outputs?: readonly TypeName[];
}

function functionEntry(spec: FunctionSpec): xdr.ScSpecEntry {
  return xdr.ScSpecEntry.scSpecEntryFunctionV0(
    new xdr.ScSpecFunctionV0({
      doc: "",
      name: spec.name,
      inputs: spec.inputs.map(
        ([name, type]) => new xdr.ScSpecFunctionInputV0({ doc: "", name, type: typeDef(type) }),
      ),
      outputs: (spec.outputs ?? []).map(typeDef),
    }),
  );
}

function uleb128(value: number): number[] {
  const out: number[] = [];
  let rest = value;
  do {
    let byte = rest & 0x7f;
    rest >>>= 7;
    if (rest !== 0) byte |= 0x80;
    out.push(byte);
  } while (rest !== 0);
  return out;
}

function customSection(name: string, payload: Uint8Array): number[] {
  const nameBytes = [...Buffer.from(name, "utf8")];
  const body = [...uleb128(nameBytes.length), ...nameBytes, ...payload];
  return [0x00, ...uleb128(body.length), ...body];
}

/** Módulo Wasm con una sección `contractspecv0` hecha de `functions` y una marca que lo distingue. */
export function wasmWithSpec(functions: readonly FunctionSpec[], marker: string): Uint8Array {
  const entries = functions.map((f) => functionEntry(f).toXdr());
  const spec = Buffer.concat(entries);
  const header = [0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00];
  // Una segunda sección personalizada con la marca: cambia los bytes (y el SHA-256) sin tocar la
  // especificación.
  return new Uint8Array([
    ...header,
    ...customSection("contractspecv0", spec),
    ...customSection("raiz-test", Buffer.from(marker, "utf8")),
  ]);
}

/** Módulo Wasm válido sin sección de especificación. */
export function wasmWithoutSpec(): Uint8Array {
  return new Uint8Array([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
}

const config: FunctionSpec = { name: "config", inputs: [], outputs: ["udt:Config"] };

/** Constructores y funciones del Pool tal como los fija la sección 4 del plan. */
export const SECTION4_SPECS: Record<ContractName, readonly FunctionSpec[]> = {
  pool: [
    {
      name: "__constructor",
      inputs: [
        ["admin", "Address"],
        ["operator", "Address"],
        ["asset", "Address"],
        ["treasury", "Address"],
        ["rewards", "Address"],
        ["yield_adapter", "Address"],
      ],
    },
    { name: "register_territory", inputs: [["id", "BytesN<32>"], ["name", "String"]] },
    {
      name: "register_merchant",
      inputs: [
        ["merchant", "Address"],
        ["territory_id", "BytesN<32>"],
        ["name", "String"],
        ["category", "Symbol"],
        ["lat_e3", "i32"],
        ["lng_e3", "i32"],
        ["consent", "BytesN<32>"],
      ],
    },
    {
      name: "pay_merchant",
      inputs: [
        ["payer", "Address"],
        ["merchant", "Address"],
        ["price", "i128"],
        ["contribute", "bool"],
      ],
      outputs: ["i128"],
    },
    config,
  ],
  governance: [
    { name: "__constructor", inputs: [["admin", "Address"], ["operator", "Address"], ["treasury", "Address"]] },
    config,
  ],
  treasury: [
    { name: "__constructor", inputs: [["admin", "Address"], ["pool", "Address"], ["governance", "Address"]] },
    config,
  ],
  rewards: [
    { name: "__constructor", inputs: [["admin", "Address"], ["operator", "Address"], ["pool", "Address"]] },
    config,
  ],
  yield_adapter: [
    {
      name: "__constructor",
      inputs: [["admin", "Address"], ["pool", "Address"], ["blend_pool", "Address"], ["asset", "Address"]],
    },
    config,
  ],
};

/**
 * La interfaz del Pool en 85f6688, copiada de contracts/pool/src/lib.rs: constructor de v2, pero
 * el registro de comercio y el pago todavía de v1 (el bloque C3 los cambia).
 */
export const POOL_SPEC_85F6688: readonly FunctionSpec[] = [
  SECTION4_SPECS.pool[0]!,
  { name: "register_territory", inputs: [["id", "BytesN<32>"], ["name", "String"]] },
  { name: "register_merchant", inputs: [["data", "udt:MerchantData"]] },
  {
    name: "pay_merchant",
    inputs: [
      ["payer", "Address"],
      ["merchant", "Address"],
      ["amount", "i128"],
      ["contribution_bps", "u32"],
    ],
  },
  config,
];

/** Un Wasm con esas funciones: por defecto, las de `pocket` que usa `deploy-pocket`. */
export function pocketWasm(functions: Readonly<Record<string, readonly ArgSpec[]>> = POCKET_FUNCTIONS): Uint8Array {
  const specs = Object.entries(functions).map(([name, args]) => ({ name, inputs: args.map((arg) => [arg.name, arg.type as TypeName] as const) }));
  return wasmWithSpec(specs, "pocket");
}

/** Los cinco Wasm con la interfaz de la sección 4. */
export function section4Wasms(marker = "v2"): Record<ContractName, Uint8Array> {
  return {
    pool: wasmWithSpec(SECTION4_SPECS.pool, `pool-${marker}`),
    governance: wasmWithSpec(SECTION4_SPECS.governance, `governance-${marker}`),
    treasury: wasmWithSpec(SECTION4_SPECS.treasury, `treasury-${marker}`),
    rewards: wasmWithSpec(SECTION4_SPECS.rewards, `rewards-${marker}`),
    yield_adapter: wasmWithSpec(SECTION4_SPECS.yield_adapter, `yield_adapter-${marker}`),
  };
}

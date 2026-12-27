// La interfaz v2 congelada (sección 4 del plan) que el despliegue exige a los Wasm antes de tocar la
// red: argumentos de cada constructor y, en el Pool, de las tres funciones que usa la siembra y el
// pago. Se lee de la sección de especificación (`contractspecv0`) de cada Wasm.
import { contract, xdr } from "@stellar/stellar-sdk";
import type { ContractName } from "./constants.ts";

export interface ArgSpec {
  readonly name: string;
  readonly type: string;
}

const address = (name: string): ArgSpec => ({ name, type: "Address" });

/** Argumentos de `__constructor` de cada contrato (plan 4.2, 4.3 y 4.4), en orden. */
export const SECTION4_CONSTRUCTORS: Record<ContractName, readonly ArgSpec[]> = {
  pool: ["admin", "operator", "asset", "treasury", "rewards", "yield_adapter"].map(address),
  governance: ["admin", "operator", "treasury"].map(address),
  treasury: ["admin", "pool", "governance"].map(address),
  rewards: ["admin", "operator", "pool"].map(address),
  yield_adapter: ["admin", "pool", "blend_pool", "asset"].map(address),
};

/** Funciones del Pool que usa el despliegue (plan 4.2), con sus argumentos en orden. */
export const SECTION4_POOL_FUNCTIONS: Readonly<Record<string, readonly ArgSpec[]>> = {
  register_territory: [
    { name: "id", type: "BytesN<32>" },
    { name: "name", type: "String" },
  ],
  register_merchant: [
    { name: "merchant", type: "Address" },
    { name: "territory_id", type: "BytesN<32>" },
    { name: "name", type: "String" },
    { name: "category", type: "Symbol" },
    { name: "lat_e3", type: "i32" },
    { name: "lng_e3", type: "i32" },
    { name: "consent", type: "BytesN<32>" },
  ],
  pay_merchant: [
    { name: "payer", type: "Address" },
    { name: "merchant", type: "Address" },
    { name: "price", type: "i128" },
    { name: "contribute", type: "bool" },
  ],
};

const SIMPLE_TYPES: Readonly<Record<string, string>> = {
  scSpecTypeVal: "Val",
  scSpecTypeBool: "bool",
  scSpecTypeVoid: "()",
  scSpecTypeError: "Error",
  scSpecTypeU32: "u32",
  scSpecTypeI32: "i32",
  scSpecTypeU64: "u64",
  scSpecTypeI64: "i64",
  scSpecTypeTimepoint: "Timepoint",
  scSpecTypeDuration: "Duration",
  scSpecTypeU128: "u128",
  scSpecTypeI128: "i128",
  scSpecTypeU256: "u256",
  scSpecTypeI256: "i256",
  scSpecTypeBytes: "Bytes",
  scSpecTypeString: "String",
  scSpecTypeSymbol: "Symbol",
  scSpecTypeAddress: "Address",
  scSpecTypeMuxedAddress: "MuxedAddress",
};

/** Nombre legible de un tipo de la especificación, con la sintaxis de Rust de la sección 4. */
export function typeName(def: xdr.ScSpecTypeDef): string {
  const simple = SIMPLE_TYPES[def.type];
  if (simple !== undefined) return simple;
  switch (def.type) {
    case "scSpecTypeBytesN":
      return `BytesN<${def.bytesN.n}>`;
    case "scSpecTypeUdt":
      return def.udt.name.toString();
    case "scSpecTypeOption":
      return `Option<${typeName(def.option.valueType)}>`;
    case "scSpecTypeResult":
      return `Result<${typeName(def.result.okType)}, ${typeName(def.result.errorType)}>`;
    case "scSpecTypeVec":
      return `Vec<${typeName(def.vec.elementType)}>`;
    case "scSpecTypeMap":
      return `Map<${typeName(def.map.keyType)}, ${typeName(def.map.valueType)}>`;
    case "scSpecTypeTuple":
      return `(${def.tuple.valueTypes.map(typeName).join(", ")})`;
    default:
      return def.type;
  }
}

function render(args: readonly ArgSpec[]): string {
  return `(${args.map((a) => `${a.name}: ${a.type}`).join(", ")})`;
}

/** Funciones de la especificación del Wasm con sus argumentos. Lanza si no hay especificación. */
export function readSpecFunctions(wasm: Uint8Array): Map<string, ArgSpec[]> {
  const spec = contract.Spec.fromWasm(wasm);
  const functions = new Map<string, ArgSpec[]>();
  for (const fn of spec.funcs()) {
    functions.set(
      fn.name.toString(),
      fn.inputs.map((input) => ({ name: input.name.toString(), type: typeName(input.type) })),
    );
  }
  return functions;
}

function compare(contractName: string, fnName: string, expected: readonly ArgSpec[], functions: Map<string, ArgSpec[]>, source: string): string[] {
  const actual = functions.get(fnName);
  if (actual === undefined) {
    return [`${contractName}: el Wasm no tiene la función ${fnName} que pide ${source}`];
  }
  const same =
    actual.length === expected.length &&
    actual.every((arg, i) => arg.name === expected[i]?.name && arg.type === expected[i]?.type);
  if (same) return [];
  return [
    `${contractName}.${fnName}: ${source} pide ${render(expected)} y el Wasm tiene ${render(actual)}`,
  ];
}

/**
 * Compara las funciones `expected` con las del Wasm: nombres, orden y tipos de los argumentos.
 * `source` es quien las pide, para el mensaje. Devuelve una frase por cada diferencia; vacío si todo
 * coincide.
 */
export function checkFunctions(name: string, wasm: Uint8Array, expected: Readonly<Record<string, readonly ArgSpec[]>>, source: string): string[] {
  let functions: Map<string, ArgSpec[]>;
  try {
    functions = readSpecFunctions(wasm);
  } catch (error) {
    return [`${name}: no se pudo leer la sección de especificación (contractspecv0) del Wasm: ${(error as Error).message}`];
  }
  return Object.entries(expected).flatMap(([fnName, args]) => compare(name, fnName, args, functions, source));
}

/** El constructor y, en el Pool, `register_territory`, `register_merchant` y `pay_merchant`, contra la sección 4. */
export function checkInterface(name: ContractName, wasm: Uint8Array): string[] {
  const expected = { __constructor: SECTION4_CONSTRUCTORS[name], ...(name === "pool" ? SECTION4_POOL_FUNCTIONS : {}) };
  return checkFunctions(name, wasm, expected, "la sección 4");
}

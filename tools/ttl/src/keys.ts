/**
 * La codificación de las claves: lo que más importa acertar, porque una clave mal codificada se
 * lee como "no existe" y nunca se extiende. Se prueba contra la referencia de Rust,
 * `contracts/vectors/storage_keys.json`, que escriben los propios contratos.
 *
 * En cadena, una clave de `#[contracttype] enum DataKey` (y de `raiz_common::Role`) es un
 * `ScVal::Vec` con el nombre de la variante como símbolo y después sus argumentos; una variante
 * sin argumentos es un vector de un solo símbolo. La entrada persistente de esa clave es un
 * `LedgerKey::ContractData` con el contrato, la clave y la durabilidad `persistent`.
 *
 * Los argumentos van como texto en el manifiesto, en las listas y en el plan: `BytesN<32>` en
 * hexadecimal en minúscula, `Address` como `G…` o `C…`, y los enteros en decimal.
 */
import { Address, StrKey, xdr } from "@stellar/stellar-sdk";

export type ArgType = "Address" | "BytesN<32>" | "u32" | "u64";
export const ARG_TYPES: readonly ArgType[] = ["Address", "BytesN<32>", "u32", "u64"];

const DECIMAL = /^(0|[1-9][0-9]*)$/;
const HEX32 = /^[0-9a-f]{64}$/;
const MAX: Record<"u32" | "u64", bigint> = { u32: 4_294_967_295n, u64: 18_446_744_073_709_551_615n };

/** Qué le falta a `text` para ser un argumento del tipo `type`, o `undefined` si lo es. */
export function argProblem(type: ArgType, text: string): string | undefined {
  switch (type) {
    case "Address":
      return StrKey.isValidEd25519PublicKey(text) || StrKey.isValidContract(text) ? undefined : `Address: "${text}" no es una dirección G… ni C…`;
    case "BytesN<32>":
      return HEX32.test(text) ? undefined : `BytesN<32>: "${text}" no son 64 cifras hexadecimales en minúscula`;
    case "u32":
    case "u64":
      return DECIMAL.test(text) && BigInt(text) <= MAX[type] ? undefined : `${type}: "${text}" no es un entero entre 0 y ${MAX[type]}`;
  }
}

/** El `ScVal` de un argumento escrito como texto. Lanza un `Error` que dice por qué no, si no lo es. */
export function encodeArg(type: ArgType, text: string): xdr.ScVal {
  const problem = argProblem(type, text);
  if (problem !== undefined) throw new Error(problem);
  switch (type) {
    case "Address":
      return new Address(text).toScVal();
    case "BytesN<32>":
      return xdr.ScVal.scvBytes(Buffer.from(text, "hex"));
    case "u32":
      return xdr.ScVal.scvU32(Number(text));
    case "u64":
      return xdr.ScVal.scvU64(BigInt(text));
  }
}

/** El texto de un argumento leído de la cadena, o `undefined` si el valor no es de ese tipo. */
export function argText(type: ArgType, value: xdr.ScVal): string | undefined {
  switch (type) {
    case "Address": {
      if (value.type !== "scvAddress") return undefined;
      const text = Address.fromScAddress(value.address).toString();
      return text.startsWith("G") || text.startsWith("C") ? text : undefined;
    }
    case "BytesN<32>":
      return value.type === "scvBytes" && value.bytes.value.length === 32 ? Buffer.from(value.bytes.value).toString("hex") : undefined;
    case "u32":
      return value.type === "scvU32" ? String(value.u32) : undefined;
    case "u64":
      return value.type === "scvU64" ? value.u64.toString() : undefined;
  }
}

/** El nombre del tipo de un `ScVal`, para los mensajes: `u32`, `vec`, `map`, `Address`… */
export function scValTypeName(value: xdr.ScVal): string {
  if (value.type === "scvAddress") return "Address";
  return value.type.replace(/^scv/, "").replace(/^./, (c) => c.toLowerCase());
}

/** La clave de una variante: el vector con su nombre y sus argumentos. */
export function classKey(variant: string, args: readonly xdr.ScVal[]): xdr.ScVal {
  return xdr.ScVal.scvVec([xdr.ScVal.scvSymbol(variant), ...args]);
}

/** La entrada persistente de una clave de un contrato. */
export function contractDataKey(contract: string, key: xdr.ScVal): xdr.LedgerKey {
  return xdr.LedgerKey.contractData(
    new xdr.LedgerKeyContractData({ contract: new Address(contract).toScAddress(), key, durability: xdr.ContractDataDurability.persistent }),
  );
}

/** La entrada de instancia de un contrato. */
export function instanceKey(contract: string): xdr.LedgerKey {
  return contractDataKey(contract, xdr.ScVal.scvLedgerKeyContractInstance());
}

/** La entrada del código de un Wasm, por su hash. */
export function codeKey(hashHex: string): xdr.LedgerKey {
  return xdr.LedgerKey.contractCode(new xdr.LedgerKeyContractCode({ hash: Buffer.from(hashHex, "hex") }));
}

/** La entrada de una cuenta. */
export function accountKey(account: string): xdr.LedgerKey {
  return xdr.LedgerKey.account(new xdr.LedgerKeyAccount({ accountId: xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(account)) }));
}

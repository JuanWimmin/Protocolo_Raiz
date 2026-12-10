/**
 * El evento `payment_v2` del Pool, tal como lo fija la sección 4.2 del plan y
 * como lo emiten los contratos (contracts/vectors/payment_v2.json):
 *
 *   temas  [Symbol "payment_v2", BytesN<32> territorio, Address comercio]
 *   datos  mapa { asset: Address, contribute: bool, contribution: i128, price: i128 }
 *
 * No lleva la dirección del pagador. Decodificar es estricto y solo de forma:
 * el número y el tipo de cada tema y de cada dato tienen que ser exactamente
 * esos. Lo que no cuadra lanza `MetricError` con el código `EVENT_SHAPE`: un
 * evento que entra en la métrica y no se puede leer no se descarta en silencio.
 */
import { Address, StrKey, scValToBigInt, xdr } from "@stellar/stellar-sdk";
import { MetricError } from "./errors.ts";

export const PAYMENT_V2 = "payment_v2";

/** El primer tema del evento en XDR base64, tal como lo escribe el SDK: lo que va en el filtro de `getEvents`. */
export const PAYMENT_V2_TOPIC: string = xdr.ScVal.scvSymbol(PAYMENT_V2).toXdr("base64");

const DATA_KEYS = ["asset", "contribute", "contribution", "price"] as const;

export interface PaymentV2 {
  /** El territorio, en hexadecimal de 64 caracteres. */
  territory: string;
  /** El comercio: una cuenta (G…) o un contrato (C…). */
  merchant: string;
  /** El activo del pago. */
  asset: string;
  /** El precio, en unidades mínimas del activo (i128 como texto decimal). */
  price: string;
  /** El aporte que llegó al Pool (i128 como texto decimal). Puede ser 0 con la bandera encendida. */
  contribution: string;
  /** La bandera que eligió el pagador. Es lo único que mira la métrica. */
  contribute: boolean;
}

function fail(what: string): never {
  throw new MetricError("EVENT_SHAPE", what);
}

function parse(base64: string, what: string): xdr.ScVal {
  try {
    return xdr.ScVal.fromXdr(base64, "base64");
  } catch (e) {
    return fail(`${what} no es un ScVal en XDR base64 (${(e as Error).message})`);
  }
}

/**
 * Una cuenta (G…) o un contrato (C…): lo único que un contrato puede recibir
 * como `Address`. El XDR admite más tipos de dirección; aquí no se aceptan.
 */
function address(value: xdr.ScVal, what: string): string {
  if (value.type !== "scvAddress") fail(`${what} es ${value.type} y se esperaba una dirección`);
  let strkey: string;
  try {
    strkey = Address.fromScVal(value).toString();
  } catch (e) {
    return fail(`${what} no se puede leer como dirección (${(e as Error).message})`);
  }
  if (!StrKey.isValidEd25519PublicKey(strkey) && !StrKey.isValidContract(strkey)) {
    fail(`${what} no es una cuenta ni un contrato`);
  }
  return strkey;
}

function i128(value: xdr.ScVal, what: string): string {
  if (value.type !== "scvI128") fail(`${what} es ${value.type} y se esperaba un i128`);
  return scValToBigInt(value).toString();
}

function symbolText(value: xdr.ScVal): string | undefined {
  if (value.type !== "scvSymbol") return undefined;
  try {
    return value.sym.toStringStrict();
  } catch {
    return undefined;
  }
}

/**
 * ¿El primer tema es el símbolo `payment_v2`? Se decodifica y se compara el
 * símbolo, no el texto base64: el mismo ScVal puede llegar escrito de otra
 * forma (por ejemplo, sin el relleno "="). Si no es un ScVal en XDR, lanza
 * `MetricError` con el código `EVENT_SHAPE`.
 */
export function isPaymentV2Topic(firstTopic: string): boolean {
  return symbolText(parse(firstTopic, "el primer tema")) === PAYMENT_V2;
}

/**
 * Decodifica un `payment_v2` a partir de sus temas y sus datos en XDR base64,
 * que es como los entrega `getEvents`.
 */
export function decodePaymentV2(topics: readonly string[], value: string): PaymentV2 {
  if (topics.length !== 3) fail(`se esperaban 3 temas y llegaron ${topics.length}`);
  const [name, territory, merchant] = topics.map((topic, i) => parse(topic, `el tema ${i}`)) as [xdr.ScVal, xdr.ScVal, xdr.ScVal];
  if (symbolText(name) !== PAYMENT_V2) fail(`el primer tema no es el símbolo "${PAYMENT_V2}"`);
  if (territory.type !== "scvBytes") fail(`el territorio es ${territory.type} y se esperaban 32 bytes`);
  const territoryBytes = territory.bytes.value;
  if (territoryBytes.length !== 32) fail(`el territorio mide ${territoryBytes.length} bytes y se esperaban 32`);

  const data = parse(value, "los datos");
  if (data.type !== "scvMap" || data.map === null) fail(`los datos son ${data.type} y se esperaba un mapa`);
  const fields = new Map<string, xdr.ScVal>();
  for (const entry of data.map) {
    const key = symbolText(entry.key);
    if (key === undefined) fail("una clave de los datos no es un símbolo");
    if (fields.has(key)) fail(`la clave "${key}" está repetida en los datos`);
    fields.set(key, entry.val);
  }
  const keys = [...fields.keys()].sort();
  if (keys.length !== DATA_KEYS.length || keys.some((key, i) => key !== DATA_KEYS[i])) {
    fail(`los datos traen las claves [${keys.join(", ")}] y se esperaban [${DATA_KEYS.join(", ")}]`);
  }
  const contribute = fields.get("contribute") as xdr.ScVal;
  if (contribute.type !== "scvBool") fail(`contribute es ${contribute.type} y se esperaba un bool`);

  return {
    territory: Buffer.from(territoryBytes).toString("hex"),
    merchant: address(merchant, "el comercio"),
    asset: address(fields.get("asset") as xdr.ScVal, "el activo"),
    price: i128(fields.get("price") as xdr.ScVal, "el precio"),
    contribution: i128(fields.get("contribution") as xdr.ScVal, "el aporte"),
    contribute: contribute.b,
  };
}

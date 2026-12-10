/**
 * Lo que comparten los tests: carpetas temporales, un deployments.json de
 * esquema 2, pagos `payment_v2` hechos con los datos de los vectores y una
 * cadena de ejemplo.
 */
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { nativeToScVal, StrKey, xdr } from "@stellar/stellar-sdk";
import { type ChainEvent, FakeRpc, TESTNET_PASSPHRASE, txHashFor } from "./fake-rpc.ts";
import { eventVectors, paymentVectors, vectorCase } from "./vectors.ts";

/** El Pool de los vectores: es el que emite los eventos de ejemplo. */
export const POOL = paymentVectors.addresses.pool as string;
/** Otro contrato de los vectores (Governance). */
export const OTHER_CONTRACT = eventVectors.addresses.governance as string;
/** Un Pool que no es el de los vectores: el de un deployments.json equivocado o viejo. */
export const OTHER_POOL = StrKey.encodeContract(Buffer.alloc(32, 9));

const created: string[] = [];

export async function tempDir(): Promise<string> {
  const dir = await mkdtemp(join(tmpdir(), "raiz-metric-"));
  created.push(dir);
  return dir;
}

export async function removeTempDirs(): Promise<void> {
  await Promise.all(created.splice(0).map((dir) => rm(dir, { recursive: true, force: true })));
}

export async function writeDeployments(dir: string, overrides: Record<string, unknown> = {}, name = "deployments.json"): Promise<string> {
  const path = join(dir, name);
  const file = {
    schema: "raiz-deployments/2",
    network: "testnet",
    networkPassphrase: TESTNET_PASSPHRASE,
    release: "v0.5.0-alpha.1",
    contracts: { pool: { id: POOL, wasmHash: "00".repeat(32) } },
    ...overrides,
  };
  await writeFile(path, JSON.stringify(file, null, 2), "utf8");
  return path;
}

/**
 * Un `payment_v2` del Pool con los temas y los datos de un caso de
 * payment_v2.json. En una transacción de `pay_merchant` antes van los eventos
 * de las transferencias del token: por eso el índice por defecto es 2.
 */
export function payment(caseName: string, ledger: number, tx: number, extra: Partial<ChainEvent> = {}): ChainEvent {
  const event = vectorCase(caseName).event;
  return {
    ledger,
    tx,
    index: 2,
    txHash: txHashFor(`${caseName}/${ledger}/${tx}`),
    contractId: POOL,
    topic: event.topics.map((t) => t.xdr),
    value: event.data.xdr,
    ...extra,
  };
}

/** Otro evento del Pool (no un pago), sacado de events.json. */
export function otherPoolEvent(name: string, ledger: number, tx: number): ChainEvent {
  const found = eventVectors.events.find((e) => e.contract === "pool" && e.event.name === name);
  if (found === undefined) throw new Error(`no hay evento ${name} del Pool en events.json`);
  return {
    ledger,
    tx,
    index: 0,
    txHash: txHashFor(`${name}/${ledger}/${tx}`),
    contractId: POOL,
    topic: found.event.topics.map((t) => t.xdr),
    value: found.event.data.xdr,
  };
}

/** Cambia un dato del mapa de un `payment_v2` (XDR base64), con los constructores del SDK. */
export function withField(valueXdr: string, name: "contribute" | "price" | "contribution", value: boolean | bigint): string {
  const data = xdr.ScVal.fromXdr(valueXdr, "base64");
  if (data.type !== "scvMap" || data.map === null) throw new Error("los datos no son un mapa");
  const replacement = typeof value === "boolean" ? xdr.ScVal.scvBool(value) : nativeToScVal(value, { type: "i128" });
  const entries = data.map.map((entry) =>
    entry.key.type === "scvSymbol" && entry.key.sym.toString() === name ? new xdr.ScMapEntry({ key: entry.key, val: replacement }) : entry,
  );
  return xdr.ScVal.scvMap(entries).toXdr("base64");
}

/**
 * La cadena de ejemplo. El rango declarado es [1010, 1090]; el RPC conserva
 * 1000–1100 y recorre 30 ledgers por llamada.
 *
 *   1010  aporte encendido            (el borde de abajo)
 *   1015  territory_registered        (otro tema)
 *   1020  aporte apagado
 *   1020  encendido que redondea a 0  (mismo ledger, otra transacción)
 *   1033  encendido, c = 1
 *   1040  payment_v2 de otro contrato
 *   1050  encendido por defecto
 *   1090  aporte encendido            (el borde de arriba)
 *   1091  aporte encendido            (fuera del rango)
 *
 * En el rango: 6 pagos v2 del Pool, 5 con el aporte encendido.
 */
export const RANGE = { fromLedger: 1010, toLedger: 1090 } as const;

export function exampleChain(): ChainEvent[] {
  return [
    payment("contribution-on", 1010, 1),
    otherPoolEvent("territory_registered", 1015, 1),
    payment("contribution-off", 1020, 3),
    payment("rounds-to-zero", 1020, 5),
    payment("first-contribution", 1033, 1),
    payment("default", 1040, 2, { contractId: OTHER_CONTRACT, txHash: txHashFor("otro-contrato") }),
    payment("default", 1050, 2),
    payment("contribution-on", 1090, 4),
    payment("contribution-on", 1091, 1),
  ];
}

export function exampleRpc(overrides: Partial<ConstructorParameters<typeof FakeRpc>[0]> = {}): FakeRpc {
  return new FakeRpc({ events: exampleChain(), oldestLedger: 1000, latestLedger: 1100, scanLimit: 30, ...overrides });
}

export async function readJsonFile<T = unknown>(path: string): Promise<T> {
  return JSON.parse(await readFile(path, "utf8")) as T;
}

export const noSleep = async (): Promise<void> => {};

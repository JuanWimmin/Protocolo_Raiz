/**
 * Lo que comparten los tests de la siembra: carpetas temporales, un deployments.json de esquema 2,
 * el fixture real, un relayer falso en marcha y una forma de correr la línea de órdenes con la
 * salida capturada.
 *
 * La llave registry de cada escenario es de usar y tirar: `Keypair.random()`, solo en memoria.
 */
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { mkdtemp, readdir, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { Keypair, StrKey } from "@stellar/stellar-sdk";
import { expect } from "vitest";
import { type CliDeps, main } from "../../src/cli.ts";
import { FakeRelayer, type FakeRelayerOptions } from "./fake-relayer.ts";

export const SEED_DIR = fileURLToPath(new URL("../../", import.meta.url));
export const FIXTURE_PATH = fileURLToPath(new URL("../../../../fixtures/la-candelaria.testnet.json", import.meta.url));
export const FIXTURE_BYTES = readFileSync(FIXTURE_PATH);

type RawMerchant = { address: string; name: string; category: string; latE3: number; lngE3: number };
type RawFixture = { territory: { slug: string; id: string; name: string; polygon: { latE3: number; lngE3: number }[] }; merchants: RawMerchant[] };
/** El fixture leído como JSON, sin pasar por src/: es lo que se compara con lo que llega al relayer. */
export const FIXTURE = JSON.parse(FIXTURE_BYTES.toString("utf8")) as RawFixture;
export const MERCHANTS = FIXTURE.merchants;
export const TERRITORY_ID = "32371b845c1dfcd76314af492b3ac3690b86f06978f354708891982fbc1571c8";

export const POOL = StrKey.encodeContract(Buffer.alloc(32, 1));
export const OTHER_POOL = StrKey.encodeContract(Buffer.alloc(32, 2));
/** La cuenta del operador del despliegue de prueba: aquí solo es un nombre. */
export const OPERATOR = Keypair.fromRawEd25519Seed(Buffer.alloc(32, 3)).publicKey();
export const OTHER_ACCOUNT = Keypair.fromRawEd25519Seed(Buffer.alloc(32, 4)).publicKey();
export const CONSENT = createHash("sha256").update("raiz/e3/seed-test: consentimiento de prueba", "utf8").digest("hex");
export const REGISTRY_KEY_ID = "op-registro-prueba";
export const TESTNET_PASSPHRASE = "Test SDF Network ; September 2015";

const dirs: string[] = [];
const relayers: FakeRelayer[] = [];

export async function tempDir(): Promise<string> {
  const dir = await mkdtemp(join(tmpdir(), "raiz-seed-"));
  dirs.push(dir);
  return dir;
}

/** Cierra los relayers falsos y borra las carpetas temporales (afterEach). */
export async function cleanup(): Promise<void> {
  await Promise.all(relayers.splice(0).map((r) => r.close()));
  await Promise.all(dirs.splice(0).map((dir) => rm(dir, { recursive: true, force: true })));
}

export async function writeDeployments(dir: string, overrides: Record<string, unknown> = {}, name = "deployments.json"): Promise<string> {
  const path = join(dir, name);
  const contract = (n: number) => ({ id: StrKey.encodeContract(Buffer.alloc(32, 100 + n)), wasmHash: "00".repeat(32) });
  const file = {
    schema: "raiz-deployments/2",
    network: "testnet",
    networkPassphrase: TESTNET_PASSPHRASE,
    release: "v0.5.0-prueba",
    admin: Keypair.fromRawEd25519Seed(Buffer.alloc(32, 99)).publicKey(),
    operator: OPERATOR,
    contracts: { pool: { id: POOL, wasmHash: "00".repeat(32) }, governance: contract(1), treasury: contract(2), rewards: contract(3), yield_adapter: contract(4) },
    ...overrides,
  };
  await writeFile(path, `${JSON.stringify(file, null, 2)}\n`, "utf8");
  return path;
}

export function captureIo() {
  const out: string[] = [];
  const err: string[] = [];
  return { out, err, io: { out: (line: string) => out.push(line), err: (line: string) => err.push(line) } };
}

export type Run = { code: number; out: string; err: string; all: string };

export async function runCli(argv: string[], deps: CliDeps): Promise<Run> {
  const t = captureIo();
  const code = await main(argv, t.io, deps);
  return { code, out: t.out.join("\n"), err: t.err.join("\n"), all: [...t.out, ...t.err].join("\n") };
}

/** Un relayer falso en marcha, un deployments.json que cuadra con él y una llave registry de usar y tirar. */
export async function scenario(options: Partial<FakeRelayerOptions> = {}) {
  const dir = await tempDir();
  const keypair = Keypair.random();
  const relayer = new FakeRelayer({
    operator: OPERATOR,
    pool: POOL,
    registryKeys: { [REGISTRY_KEY_ID]: keypair.publicKey() },
    allowedConsents: [CONSENT],
    ...options,
  });
  await relayer.start();
  relayers.push(relayer);
  const deployments = await writeDeployments(dir);
  const out = join(dir, "evidence", "e3", "seed");
  const env: Record<string, string> = {
    RAIZ_RELAYER_URL: relayer.url,
    RAIZ_REGISTRY_KEY_ID: REGISTRY_KEY_ID,
    RAIZ_REGISTRY_SECRET: keypair.secret(),
  };
  const sleeps: number[] = [];
  const args = (extra: string[] = []): string[] => ["--fixture", FIXTURE_PATH, "--deployments", deployments, "--consent", CONSENT, "--out", out, ...extra];
  const run = (extra: string[] = [], envOverride: Record<string, string> = {}): Promise<Run> =>
    runCli(args(extra), {
      env: { ...env, ...envOverride },
      sleep: async (ms) => {
        sleeps.push(ms);
      },
    });
  return { dir, out, deployments, relayer, keypair, env, sleeps, args, run };
}

/** Los archivos de evidencia de la carpeta, en orden. */
export async function evidenceFiles(dir: string): Promise<string[]> {
  let names: string[];
  try {
    names = await readdir(dir);
  } catch {
    return [];
  }
  return names
    .filter((n) => n.endsWith(".json"))
    .sort()
    .map((n) => join(dir, n));
}

export async function readJson<T = any>(path: string): Promise<T> {
  return JSON.parse(await readFile(path, "utf8")) as T;
}

/** Ni nombres ni coordenadas de los comercios (ni el nombre ni el polígono del territorio). */
export function expectNoMerchantData(text: string): void {
  for (const m of MERCHANTS) {
    expect(text).not.toContain(m.name);
    expect(text).not.toMatch(new RegExp(`(?<![0-9a-f])${m.latE3}(?![0-9a-f])`));
    expect(text).not.toContain(String(m.lngE3));
  }
  expect(text).not.toContain(FIXTURE.territory.name);
  for (const v of FIXTURE.territory.polygon) expect(text).not.toContain(String(v.lngE3));
}

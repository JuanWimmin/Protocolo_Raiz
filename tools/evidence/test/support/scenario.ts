// Un despliegue completo contra la red falsa, en una carpeta temporal: Wasm sintéticos con la
// interfaz de la sección 4, un inventario de claves cualquiera y las opciones de testnet.
import { createHash } from "node:crypto";
import { cpSync, mkdirSync, mkdtempSync, readdirSync, rmSync, statSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Keypair, Networks } from "@stellar/stellar-sdk";
import { BLEND_TESTNET_PROVENANCE, CONTRACT_NAMES, type ContractName } from "../../src/constants.ts";
import { deploy, type DeployOptions, type DeployResult } from "../../src/deploy.ts";
import { FakeNetwork, type FakeOptions } from "./fake-network.ts";
import { section4Wasms } from "./wasm.ts";

export const TEST_IMAGE = `docker.io/stellar/stellar-cli@sha256:${"64719baf40d73d2eaada518b3e8e71612324716fb199966a4d82ee602af05fe3"}`;
/** La forma de la orden que imprime contracts/scripts/build-wasm.sh --print-command. */
export const TEST_COMMAND = `cd contracts && stellar contract build --locked --image ${TEST_IMAGE} --out-dir wasm-out`;
export const TEST_COMMIT = createHash("sha1").update("raiz/test/commit").digest("hex");

const temps: string[] = [];

export function tempDir(prefix = "raiz-evidence-"): string {
  const dir = mkdtempSync(join(tmpdir(), prefix));
  temps.push(dir);
  return dir;
}

export function cleanTemps(): void {
  for (const dir of temps.splice(0)) rmSync(dir, { recursive: true, force: true });
}

export interface Scenario {
  readonly root: string;
  readonly wasmDir: string;
  readonly outDir: string;
  readonly operator: Keypair;
  readonly options: DeployOptions;
  readonly fake: FakeNetwork;
  readonly lines: string[];
  /** Cuentas de un solo uso que creó el despliegue (desplegador, comercios, pagador). */
  readonly created: Keypair[];
  readonly random: () => Keypair;
}

export interface ScenarioInput {
  readonly fake?: Partial<Omit<FakeOptions, "wasms" | "asset">>;
  readonly wasms?: Record<ContractName, Uint8Array>;
  readonly operator?: Keypair;
  /** La red, si no basta con la de los cinco contratos de v2. */
  readonly makeNetwork?: (options: FakeOptions) => FakeNetwork;
}

export function makeScenario(input: ScenarioInput = {}): Scenario {
  const root = tempDir();
  const wasmDir = join(root, "wasm");
  mkdirSync(wasmDir);
  const wasms = input.wasms ?? section4Wasms();
  for (const name of CONTRACT_NAMES) writeFileSync(join(wasmDir, `${name}.wasm`), wasms[name]);
  mkdirSync(join(root, "contracts"));
  writeFileSync(join(root, "contracts", "key-classes.json"), '{"schema":"raiz-key-classes/1","classes":[]}\n');
  const operator = input.operator ?? Keypair.random();
  const asset = {
    contract: BLEND_TESTNET_PROVENANCE.assetContract,
    code: BLEND_TESTNET_PROVENANCE.assetCode,
    issuer: BLEND_TESTNET_PROVENANCE.assetIssuer,
  };
  const options: DeployOptions = {
    network: "testnet",
    networkPassphrase: Networks.TESTNET,
    wasmDir,
    keyClassesPath: join(root, "contracts", "key-classes.json"),
    outDir: join(root, "salida"),
    admin: Keypair.random().publicKey(),
    release: "v0.5.0-alpha.1",
    commit: TEST_COMMIT,
    build: { image: TEST_IMAGE, cliVersion: "30.0.1", command: TEST_COMMAND },
    asset,
    blendPool: BLEND_TESTNET_PROVENANCE.blendPool,
  };
  const fakeOptions = { wasms, asset, ...input.fake };
  const fake = input.makeNetwork?.(fakeOptions) ?? new FakeNetwork(fakeOptions);
  const created: Keypair[] = [];
  const random = () => {
    const kp = Keypair.random();
    created.push(kp);
    return kp;
  };
  return { root, wasmDir, outDir: options.outDir, operator, options, fake, lines: [], created, random };
}

export function runScenario(s: Scenario): Promise<DeployResult> {
  return deploy(s.options, s.operator, s.fake, { out: (line) => s.lines.push(line) }, s.random);
}

/** Todos los archivos bajo `dir`, con su ruta. */
export function allFiles(dir: string): string[] {
  const out: string[] = [];
  for (const entry of readdirSync(dir)) {
    const path = join(dir, entry);
    if (statSync(path).isDirectory()) out.push(...allFiles(path));
    else out.push(path);
  }
  return out;
}

/** Copia la salida de un despliegue a una carpeta nueva (para alterarla en un test). */
export function copyOut(from: string): string {
  const to = tempDir("raiz-evidence-copia-");
  cpSync(from, to, { recursive: true });
  return to;
}

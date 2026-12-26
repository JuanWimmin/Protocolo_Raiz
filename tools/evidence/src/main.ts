// Los comandos de la herramienta: `deploy` y `verify`, de los cinco contratos de v2, y `deploy-pocket` y
// `verify-pocket`, de `pocket`. `cli.ts` solo llama a `main` con el proceso real; los tests la llaman con
// su propia salida y, para desplegar, con la red falsa.
import { isAbsolute, relative, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { Keypair } from "@stellar/stellar-sdk";
import { parseArgs, type ParsedArgs } from "./args.ts";
import { BLEND_TESTNET_PROVENANCE, TESTNET_DEFAULTS } from "./constants.ts";
import { DeployStop, deploy, type DeployOptions } from "./deploy.ts";
import { RpcNetwork, type Network, type RpcNetworkOptions } from "./network.ts";
import { POCKET_DEPLOYMENT_FILE, POCKET_EVIDENCE, deployPocket } from "./pocket/deploy.ts";
import type { Sleep } from "./pocket/fresh-network.ts";
import { verifyPocket } from "./pocket/verify.ts";
import { verify, type VerifyResult } from "./verify.ts";

/** Raíz del repositorio: las rutas relativas de las opciones se resuelven desde aquí. */
export const REPO_ROOT = fileURLToPath(new URL("../../../", import.meta.url));

export interface MainIo {
  readonly out: (line: string) => void;
  readonly err: (line: string) => void;
}

export interface MainDeps {
  readonly makeNetwork?: (options: RpcNetworkOptions) => Network;
  readonly random?: () => Keypair;
  readonly repoRoot?: string;
  readonly sleep?: Sleep;
}

export const USAGE = [
  "Uso:",
  "  node src/cli.ts verify [--manifest manifest.json] [--deployments deployments.json] [--dir evidence/e2] [--check]",
  "  OPERATOR_SECRET=S… node src/cli.ts deploy --wasm-dir <dir> --admin <G…> --release <vX.Y.Z> --commit <sha>",
  "      --build-image <imagen@sha256:…> --cli-version <X.Y.Z> --build-command <comando> --out <dir>",
  "      [--rpc-url …] [--network testnet] [--network-passphrase …] [--friendbot-url …] [--blend-faucet-url …]",
  "      [--asset-contract C…] [--asset-code USDC] [--asset-issuer G…] [--blend-pool C…] [--key-classes contracts/key-classes.json]",
  `  node src/cli.ts verify-pocket [--dir ${POCKET_EVIDENCE}] [--deployment ${POCKET_DEPLOYMENT_FILE}] [--v2-manifest manifest.json] [--check]`,
  "  node src/cli.ts deploy-pocket --wasm-dir <dir> --release <vX.Y.Z> --commit <sha>",
  "      --build-image <imagen@sha256:…> --cli-version <X.Y.Z> --build-command <comando> --out <dir>",
  "      [--v2-manifest manifest.json] [--rpc-url …] [--network testnet] [--network-passphrase …] [--friendbot-url …] [--blend-faucet-url …]",
  "Las rutas relativas se resuelven desde la raíz del repositorio. La clave del operador solo se acepta en OPERATOR_SECRET.",
].join("\n");

/** Ninguna línea de salida lleva una clave secreta: ni la del operador ni nada con su forma. */
export function redact(line: string, secret: string | null): string {
  let out = line;
  if (secret !== null && secret.length > 0) out = out.split(secret).join("[clave oculta]");
  return out.replace(/S[A-Z2-7]{55}/g, "[clave oculta]");
}

function display(root: string, path: string): string {
  const rel = relative(root, path);
  return (rel === "" || rel.startsWith("..") || isAbsolute(rel) ? path : rel).split(sep).join("/");
}

function misused(errors: readonly string[], io: MainIo): number {
  for (const e of errors) io.err(e);
  io.err(USAGE);
  return 2;
}

/** Corre una verificación con esas opciones, además de `--check`, y cuenta cómo fue. */
function runCheck(
  command: string,
  values: readonly string[],
  argv: readonly string[],
  io: MainIo,
  root: string,
  run: (at: (name: string, fallback: string) => string, check: boolean) => VerifyResult,
): number {
  const args = parseArgs(argv, { values, flags: ["check"] });
  if (args.errors.length > 0) return misused(args.errors, io);
  let result: VerifyResult;
  try {
    result = run((name, fallback) => resolve(root, args.values.get(name) ?? fallback), args.flags.has("check"));
  } catch (error) {
    // La verificación convierte en problema todo lo que sabe leer; esto es lo que no previó.
    io.err(`${command}: error inesperado: ${(error as Error).message}`);
    return 1;
  }
  if (result.status === "none") {
    io.out(result.message);
    return 0;
  }
  if (result.status === "failed") {
    for (const p of result.problems) io.err(`${p.file}: ${p.message}`);
    io.err(`${command}: ${result.problems.length} problema(s)`);
    return 1;
  }
  io.out(result.wrote ? `${command}: todo cuadra; escrito ${display(root, result.reportPath)}` : `${command}: todo cuadra y ${display(root, result.reportPath)} está al día`);
  if (result.note !== undefined) io.out(`${command}: ${result.note}`);
  return 0;
}

const runVerify = (argv: readonly string[], io: MainIo, root: string): number =>
  runCheck("verify", ["manifest", "deployments", "dir"], argv, io, root, (at, check) =>
    verify({
      manifestPath: at("manifest", "manifest.json"),
      deploymentsPath: at("deployments", "deployments.json"),
      evidenceDir: at("dir", "evidence/e2"),
      check,
      displayRoot: root,
    }),
  );

const runVerifyPocket = (argv: readonly string[], io: MainIo, root: string): number =>
  runCheck("verify-pocket", ["dir", "deployment", "v2-manifest"], argv, io, root, (at, check) =>
    verifyPocket({
      evidenceDir: at("dir", POCKET_EVIDENCE),
      deploymentPath: at("deployment", POCKET_DEPLOYMENT_FILE),
      v2ManifestPath: at("v2-manifest", "manifest.json"),
      check,
      displayRoot: root,
    }),
  );

/** Lo que pide cualquier despliegue y la red contra la que va. */
const BUILT_VALUES = ["wasm-dir", "release", "commit", "build-image", "cli-version", "build-command", "out"] as const;
const NETWORK_VALUES = ["network", "network-passphrase", "rpc-url", "friendbot-url", "blend-faucet-url"] as const;
const DEPLOY_REQUIRED = [...BUILT_VALUES, "admin"] as const;
const DEPLOY_VALUES = [...DEPLOY_REQUIRED, ...NETWORK_VALUES, "asset-contract", "asset-code", "asset-issuer", "blend-pool", "key-classes"] as const;
const POCKET_VALUES = [...BUILT_VALUES, ...NETWORK_VALUES, "v2-manifest"] as const;

const missing = (args: ParsedArgs, required: readonly string[]): string[] => required.filter((name) => !args.values.has(name)).map((name) => `falta --${name}`);

/** Las opciones comunes a los dos despliegues, con los valores de testnet por defecto. */
function commonOptions(args: ParsedArgs, root: string) {
  const v = (name: (typeof BUILT_VALUES)[number] | (typeof NETWORK_VALUES)[number], fallback = ""): string => args.values.get(name) ?? fallback;
  return {
    network: v("network", TESTNET_DEFAULTS.network),
    networkPassphrase: v("network-passphrase", TESTNET_DEFAULTS.networkPassphrase),
    wasmDir: resolve(root, v("wasm-dir")),
    outDir: resolve(root, v("out")),
    release: v("release"),
    commit: v("commit"),
    build: { image: v("build-image"), cliVersion: v("cli-version"), command: v("build-command") },
  };
}

/** Lanza un despliegue contra la red de esas opciones y cuenta dónde se detuvo, si se detuvo. */
async function launch(args: ParsedArgs, io: MainIo, deps: MainDeps, root: string, run: (network: Network) => Promise<unknown>): Promise<number> {
  let network: Network;
  try {
    const options: RpcNetworkOptions = {
      rpcUrl: args.values.get("rpc-url") ?? TESTNET_DEFAULTS.rpcUrl,
      friendbotUrl: args.values.get("friendbot-url") ?? TESTNET_DEFAULTS.friendbotUrl,
      faucetUrl: args.values.get("blend-faucet-url") ?? TESTNET_DEFAULTS.blendFaucetUrl,
    };
    network = deps.makeNetwork?.(options) ?? new RpcNetwork(options);
  } catch (error) {
    io.err(`red: ${(error as Error).message}`);
    return 2;
  }
  try {
    await run(network);
    return 0;
  } catch (error) {
    if (!(error instanceof DeployStop)) {
      io.err(`error inesperado: ${(error as Error).message}`);
      return 1;
    }
    io.err(`el despliegue se detuvo en "${error.step}": ${error.reason}`);
    if (error.partialDir !== null) io.err(`lo escrito hasta aquí está en ${display(root, error.partialDir)} (no es evidencia válida; no se reintenta nada)`);
    return 1;
  }
}

async function runDeployPocket(argv: readonly string[], io: MainIo, deps: MainDeps, root: string): Promise<number> {
  const args = parseArgs(argv, { values: POCKET_VALUES, flags: [] });
  const errors = [...args.errors, ...missing(args, BUILT_VALUES)];
  if (errors.length > 0) return misused(errors, io);
  const options = { ...commonOptions(args, root), v2ManifestPath: resolve(root, args.values.get("v2-manifest") ?? "manifest.json") };
  return launch(args, io, deps, root, (network) =>
    deployPocket(options, {
      network,
      io: { out: io.out },
      random: deps.random ?? (() => Keypair.random()),
      sleep: deps.sleep ?? ((ms) => new Promise((done) => setTimeout(done, ms))),
    }),
  );
}

async function runDeploy(argv: readonly string[], env: Readonly<Record<string, string | undefined>>, io: MainIo, deps: MainDeps, root: string): Promise<number> {
  const args = parseArgs(argv, { values: DEPLOY_VALUES, flags: [] });
  const errors = [...args.errors, ...missing(args, DEPLOY_REQUIRED)];
  const secret = env["OPERATOR_SECRET"];
  if (secret === undefined || secret.trim() === "") errors.push("falta OPERATOR_SECRET: la clave del operador solo se acepta en esa variable de entorno");
  if (errors.length > 0) return misused(errors, io);
  let operator: Keypair;
  try {
    operator = Keypair.fromSecret(secret!.trim());
  } catch {
    io.err("OPERATOR_SECRET no es una clave secreta de Stellar válida (S…)");
    return 2;
  }
  const v = (name: (typeof DEPLOY_VALUES)[number], fallback?: string): string => args.values.get(name) ?? fallback ?? "";
  const options: DeployOptions = {
    ...commonOptions(args, root),
    keyClassesPath: resolve(root, v("key-classes", TESTNET_DEFAULTS.keyClasses)),
    admin: v("admin"),
    asset: {
      contract: v("asset-contract", BLEND_TESTNET_PROVENANCE.assetContract),
      code: v("asset-code", BLEND_TESTNET_PROVENANCE.assetCode),
      issuer: v("asset-issuer", BLEND_TESTNET_PROVENANCE.assetIssuer),
    },
    blendPool: v("blend-pool", BLEND_TESTNET_PROVENANCE.blendPool),
  };
  return launch(args, io, deps, root, (network) => {
    io.out(`operador: ${operator.publicKey()}`);
    return deploy(options, operator, network, { out: io.out }, deps.random ?? (() => Keypair.random()));
  });
}

export async function main(
  argv: readonly string[],
  env: Readonly<Record<string, string | undefined>>,
  io: MainIo,
  deps: MainDeps = {},
): Promise<number> {
  const secret = env["OPERATOR_SECRET"]?.trim() ?? null;
  const safe: MainIo = {
    out: (line) => io.out(redact(line, secret)),
    err: (line) => io.err(redact(line, secret)),
  };
  const root = deps.repoRoot ?? REPO_ROOT;
  const [command, ...rest] = argv;
  if (command === "verify") return runVerify(rest, safe, root);
  if (command === "deploy") return runDeploy(rest, env, safe, deps, root);
  if (command === "verify-pocket") return runVerifyPocket(rest, safe, root);
  if (command === "deploy-pocket") return runDeployPocket(rest, safe, deps, root);
  if (command === "--help" || command === "help") {
    safe.out(USAGE);
    return 0;
  }
  safe.err(command === undefined ? "falta el comando" : "comando desconocido");
  safe.err(USAGE);
  return 2;
}

// Los dos comandos de la herramienta. `cli.ts` solo llama a `main` con el proceso real; los tests
// la llaman con su propia salida y, para `deploy`, con la red falsa.
import { isAbsolute, relative, resolve, sep } from "node:path";
import { fileURLToPath } from "node:url";
import { Keypair } from "@stellar/stellar-sdk";
import { parseArgs } from "./args.ts";
import { BLEND_TESTNET_PROVENANCE, TESTNET_DEFAULTS } from "./constants.ts";
import { DeployStop, deploy, type DeployOptions } from "./deploy.ts";
import { RpcNetwork, type Network, type RpcNetworkOptions } from "./network.ts";
import { verify } from "./verify.ts";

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
}

export const USAGE = [
  "Uso:",
  "  node src/cli.ts verify [--manifest manifest.json] [--deployments deployments.json] [--dir evidence/e2] [--check]",
  "  OPERATOR_SECRET=S… node src/cli.ts deploy --wasm-dir <dir> --admin <G…> --release <vX.Y.Z> --commit <sha>",
  "      --build-image <imagen@sha256:…> --cli-version <X.Y.Z> --build-command <comando> --out <dir>",
  "      [--rpc-url …] [--network testnet] [--network-passphrase …] [--friendbot-url …] [--blend-faucet-url …]",
  "      [--asset-contract C…] [--asset-code USDC] [--asset-issuer G…] [--blend-pool C…] [--key-classes contracts/key-classes.json]",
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

async function runVerify(argv: readonly string[], io: MainIo, root: string): Promise<number> {
  const args = parseArgs(argv, { values: ["manifest", "deployments", "dir"], flags: ["check"] });
  if (args.errors.length > 0) {
    for (const e of args.errors) io.err(e);
    io.err(USAGE);
    return 2;
  }
  const at = (name: string, fallback: string) => resolve(root, args.values.get(name) ?? fallback);
  let result: ReturnType<typeof verify>;
  try {
    result = verify({
      manifestPath: at("manifest", "manifest.json"),
      deploymentsPath: at("deployments", "deployments.json"),
      evidenceDir: at("dir", "evidence/e2"),
      check: args.flags.has("check"),
      displayRoot: root,
    });
  } catch (error) {
    // verify convierte en problema todo lo que sabe leer; esto es lo que no previó.
    io.err(`verify: error inesperado: ${(error as Error).message}`);
    return 1;
  }
  if (result.status === "none") {
    io.out(result.message);
    return 0;
  }
  if (result.status === "failed") {
    for (const p of result.problems) io.err(`${p.file}: ${p.message}`);
    io.err(`verify: ${result.problems.length} problema(s)`);
    return 1;
  }
  io.out(result.wrote ? `verify: todo cuadra; escrito ${display(root, result.reportPath)}` : `verify: todo cuadra y ${display(root, result.reportPath)} está al día`);
  return 0;
}

const DEPLOY_VALUES = [
  "rpc-url",
  "network-passphrase",
  "network",
  "friendbot-url",
  "wasm-dir",
  "admin",
  "release",
  "commit",
  "build-image",
  "cli-version",
  "build-command",
  "asset-contract",
  "asset-code",
  "asset-issuer",
  "blend-pool",
  "blend-faucet-url",
  "key-classes",
  "out",
] as const;
const DEPLOY_REQUIRED = ["wasm-dir", "admin", "release", "commit", "build-image", "cli-version", "build-command", "out"] as const;

async function runDeploy(argv: readonly string[], env: Readonly<Record<string, string | undefined>>, io: MainIo, deps: MainDeps, root: string): Promise<number> {
  const args = parseArgs(argv, { values: DEPLOY_VALUES, flags: [] });
  const errors = [...args.errors];
  for (const name of DEPLOY_REQUIRED) if (!args.values.has(name)) errors.push(`falta --${name}`);
  const secret = env["OPERATOR_SECRET"];
  if (secret === undefined || secret.trim() === "") errors.push("falta OPERATOR_SECRET: la clave del operador solo se acepta en esa variable de entorno");
  if (errors.length > 0) {
    for (const e of errors) io.err(e);
    io.err(USAGE);
    return 2;
  }
  let operator: Keypair;
  try {
    operator = Keypair.fromSecret(secret!.trim());
  } catch {
    io.err("OPERATOR_SECRET no es una clave secreta de Stellar válida (S…)");
    return 2;
  }
  const v = (name: (typeof DEPLOY_VALUES)[number], fallback?: string): string => args.values.get(name) ?? fallback ?? "";
  const options: DeployOptions = {
    network: v("network", TESTNET_DEFAULTS.network),
    networkPassphrase: v("network-passphrase", TESTNET_DEFAULTS.networkPassphrase),
    wasmDir: resolve(root, v("wasm-dir")),
    keyClassesPath: resolve(root, v("key-classes", TESTNET_DEFAULTS.keyClasses)),
    outDir: resolve(root, v("out")),
    admin: v("admin"),
    release: v("release"),
    commit: v("commit"),
    build: { image: v("build-image"), cliVersion: v("cli-version"), command: v("build-command") },
    asset: {
      contract: v("asset-contract", BLEND_TESTNET_PROVENANCE.assetContract),
      code: v("asset-code", BLEND_TESTNET_PROVENANCE.assetCode),
      issuer: v("asset-issuer", BLEND_TESTNET_PROVENANCE.assetIssuer),
    },
    blendPool: v("blend-pool", BLEND_TESTNET_PROVENANCE.blendPool),
  };
  let network: Network;
  try {
    const networkOptions: RpcNetworkOptions = {
      rpcUrl: v("rpc-url", TESTNET_DEFAULTS.rpcUrl),
      friendbotUrl: v("friendbot-url", TESTNET_DEFAULTS.friendbotUrl),
      faucetUrl: v("blend-faucet-url", TESTNET_DEFAULTS.blendFaucetUrl),
    };
    network = deps.makeNetwork?.(networkOptions) ?? new RpcNetwork(networkOptions);
  } catch (error) {
    io.err(`red: ${(error as Error).message}`);
    return 2;
  }
  io.out(`operador: ${operator.publicKey()}`);
  try {
    await deploy(options, operator, network, { out: io.out }, deps.random ?? (() => Keypair.random()));
    return 0;
  } catch (error) {
    if (error instanceof DeployStop) {
      io.err(`el despliegue se detuvo en "${error.step}": ${error.reason}`);
      if (error.partialDir !== null) io.err(`lo escrito hasta aquí está en ${display(root, error.partialDir)} (no es evidencia válida; no se reintenta nada)`);
      return 1;
    }
    io.err(`error inesperado: ${(error as Error).message}`);
    return 1;
  }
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
  if (command === "--help" || command === "help") {
    safe.out(USAGE);
    return 0;
  }
  safe.err(command === undefined ? "falta el comando (verify o deploy)" : "comando desconocido (verify o deploy)");
  safe.err(USAGE);
  return 2;
}

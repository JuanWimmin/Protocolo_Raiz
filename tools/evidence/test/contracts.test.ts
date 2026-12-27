import { readFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { Account, Keypair, Operation, StrKey, TransactionBuilder, xdr } from "@stellar/stellar-sdk";
import { metaParts, symbolMap, symbolOf } from "../src/chain.ts";
import { CONTRACT_NAMES, CONTRIBUTION_BPS, type ContractName } from "../src/constants.ts";
import { SECTION4_CONSTRUCTORS, SECTION4_POOL_FUNCTIONS, type ArgSpec } from "../src/interface.ts";
import type { DeployResult } from "../src/deploy.ts";
import { MAX_KEYS, MAX_WINDOW, POCKET_FUNCTIONS, configValue } from "../src/pocket/calls.ts";
import { FAKE_POINTS_DIVISOR } from "./support/fake-network.ts";
import { cleanTemps, makeScenario, runScenario, type Scenario } from "./support/scenario.ts";

// Lo que deploy invoca y lo que la red falsa imita, contra el código de contracts/ del árbol.

afterAll(cleanTemps);

/** Un contrato cualquiera. */
const POCKET = StrKey.encodeContract(Keypair.random().rawPublicKey());

const CONTRACTS = fileURLToPath(new URL("../../../contracts/", import.meta.url));
const rust = (contract: string): string => readFileSync(join(CONTRACTS, contract, "src", "lib.rs"), "utf8");

/** Argumentos de `pub fn <fn>(env: Env, …)` en el código Rust, sin `env`. */
function rustArgs(code: string, fn: string): ArgSpec[] {
  const found = [...code.matchAll(new RegExp(`pub fn ${fn}\\s*\\(([^)]*)\\)`, "g"))];
  if (found.length !== 1) throw new Error(`pub fn ${fn} aparece ${found.length} veces`);
  return found[0]![1]!
    .split(",")
    .map((part) => part.trim())
    .filter((part) => part !== "")
    .map((part) => {
      const [name, type] = part.split(":").map((x) => x.trim());
      return { name: name!, type: type! };
    })
    .filter((arg) => arg.type !== "Env");
}

/** Campos de `pub struct <name> { … }`, en orden. */
function rustFields(code: string, name: string): string[] {
  const found = new RegExp(`pub struct ${name}\\s*\\{([^}]*)\\}`).exec(code);
  if (found === null) throw new Error(`no está pub struct ${name}`);
  return [...found[1]!.matchAll(/pub (\w+):/g)].map((m) => m[1]!);
}

/** `const <name>: <tipo> = <valor>;` como número. */
function rustConst(code: string, name: string): bigint {
  const found = new RegExp(`const ${name}: \\w+ = ([0-9_]+);`).exec(code);
  if (found === null) throw new Error(`no está const ${name}`);
  return BigInt(found[1]!.replace(/_/g, ""));
}

const CONFIG_STRUCTS: Record<ContractName, string> = {
  pool: "PoolConfig",
  governance: "GovernanceConfig",
  treasury: "TreasuryConfig",
  rewards: "RewardsConfig",
  yield_adapter: "AdapterConfig",
};

describe("deploy contra el código de los contratos", () => {
  it("cada __constructor tiene los argumentos (nombre, tipo y orden) que deploy le pasa", () => {
    for (const name of CONTRACT_NAMES) {
      expect(rustArgs(rust(name), "__constructor"), name).toEqual(SECTION4_CONSTRUCTORS[name]);
    }
  });

  it("register_territory, register_merchant (siete argumentos) y pay_merchant (con contribute) del Pool", () => {
    const pool = rust("pool");
    for (const [fn, expected] of Object.entries(SECTION4_POOL_FUNCTIONS)) {
      expect(rustArgs(pool, fn), fn).toEqual(expected);
    }
    expect(SECTION4_POOL_FUNCTIONS["register_merchant"]).toHaveLength(7);
    expect(SECTION4_POOL_FUNCTIONS["pay_merchant"]!.map((a) => a.name)).toEqual(["payer", "merchant", "price", "contribute"]);
  });

  it("config() de cada contrato trae un campo por argumento del constructor (deploy los compara uno a uno)", () => {
    for (const name of CONTRACT_NAMES) {
      const fields = rustFields(rust(name), CONFIG_STRUCTS[name]);
      for (const arg of SECTION4_CONSTRUCTORS[name]) expect(fields, `${name}.config().${arg.name}`).toContain(arg.name);
    }
  });

  it("las funciones de pocket que llama deploy-pocket, los campos de su config() y sus límites", () => {
    const pocket = rust("pocket");
    for (const [fn, expected] of Object.entries(POCKET_FUNCTIONS)) expect(rustArgs(pocket, fn), fn).toEqual(expected);
    const config = configValue({ admin: Keypair.random().publicKey(), pool: POCKET, asset: { contract: POCKET, code: "USDC", issuer: "" } });
    expect(symbolMap(config)!.map(([k]) => k)).toEqual(rustFields(pocket, "PocketConfig").sort());
    expect(["CONTRIBUTION_BPS", "MAX_KEYS", "MAX_WINDOW"].map((name) => rustConst(pocket, name))).toEqual([CONTRIBUTION_BPS, BigInt(MAX_KEYS), BigInt(MAX_WINDOW)]);
  });

  it("el aporte (200 bps) y los puntos (aporte / 100 000) son los del código", () => {
    expect(rustConst(rust("pool"), "CONTRIBUTION_BPS")).toBe(CONTRIBUTION_BPS);
    expect(rustConst(rust("rewards"), "POINTS_PER_STROOP_DIVISOR")).toBe(FAKE_POINTS_DIVISOR);
  });

  // pocket también es un cdylib del workspace. Se despliega aparte y deploy no lo toca.
  it("contracts/scripts/build-wasm.sh compila los cinco contratos y pocket: son los cdylib del workspace", () => {
    const workspace = readFileSync(join(CONTRACTS, "Cargo.toml"), "utf8");
    const members = [.../members\s*=\s*\[([^\]]*)\]/.exec(workspace)![1]!.matchAll(/"([^"]+)"/g)].map((m) => m[1]!);
    const cdylib = members.filter((member) => /crate-type\s*=\s*\[[^\]]*"cdylib"/.test(readFileSync(join(CONTRACTS, member, "Cargo.toml"), "utf8")));
    const expected = [...CONTRACT_NAMES, "pocket"].sort();
    expect(cdylib.sort()).toEqual(expected);
    const script = readFileSync(join(CONTRACTS, "scripts", "build-wasm.sh"), "utf8");
    // Sin --package: stellar contract build compila todos los cdylib del workspace.
    expect(script).toMatch(/COMMAND=\(stellar contract build --locked --image "\$\{IMAGE\}" --out-dir "\$\{OUT_DIR\}"\)/);
    // Exige un Wasm por cada contrato con presupuesto, ni uno más.
    expect(script).toContain('[ "${built}" != "${expected}" ]');
    const budget = readFileSync(join(CONTRACTS, "wasm-budget.txt"), "utf8");
    expect([...budget.matchAll(/^(\w+) \d+\r?$/gm)].map((m) => m[1]).sort()).toEqual(expected);
  });
});

describe("la red falsa contra el código de los contratos", () => {
  let s: Scenario;
  let result: DeployResult;

  beforeAll(async () => {
    s = makeScenario();
    result = await runScenario(s);
  });

  async function configOf(id: string): Promise<string[]> {
    const tx = new TransactionBuilder(new Account(s.operator.publicKey(), "0"), { fee: "100", networkPassphrase: s.options.networkPassphrase })
      .addOperation(Operation.invokeContractFunction({ contract: id, function: "config", args: [] }))
      .setTimeout(0)
      .build();
    const raw = (await s.fake.simulate(tx)).results?.[0]?.xdr;
    if (raw === undefined) throw new Error(`config() de ${id} no devolvió valor`);
    return symbolMap(xdr.ScVal.fromXdr(raw, "base64"))!.map(([k]) => k);
  }

  /** Claves del mapa de la entrada de datos `<tag>(…)` que escribe la transacción `file`. */
  function storedFields(file: string, tag: string): string[] {
    const ev = JSON.parse(readFileSync(join(result.evidenceDir, file), "utf8")) as Record<string, string>;
    for (const change of metaParts(xdr.TransactionMeta.fromXdr(ev["resultMetaXdr"]!, "base64")).changes) {
      const entry = change.type === "ledgerEntryCreated" ? change.created : change.type === "ledgerEntryUpdated" ? change.updated : null;
      if (entry === null || entry.data.type !== "contractData") continue;
      const key = entry.data.contractData.key;
      if (key.type !== "scvVec" || key.vec === null || key.vec[0] === undefined || symbolOf(key.vec[0]) !== tag) continue;
      return symbolMap(entry.data.contractData.val)!.map(([k]) => k);
    }
    throw new Error(`${file} no escribe ninguna entrada ${tag}(…)`);
  }

  it("config() devuelve los campos de cada estructura de configuración", async () => {
    for (const name of CONTRACT_NAMES) {
      const fields = rustFields(rust(name), CONFIG_STRUCTS[name]);
      expect(await configOf(result.manifest.contracts[name].id), name).toEqual([...fields].sort());
    }
  });

  it("Territory(id) guarda TerritoryData y Merchant(address), MerchantData", () => {
    expect(storedFields("11-register-territory.json", "Territory")).toEqual(rustFields(rust("pool"), "TerritoryData").sort());
    expect(storedFields("17-payment-a-contribute-on.json", "Territory")).toEqual(rustFields(rust("pool"), "TerritoryData").sort());
    expect(storedFields("13-register-merchant-a.json", "Merchant")).toEqual(rustFields(rust("pool"), "MerchantData").sort());
  });
});

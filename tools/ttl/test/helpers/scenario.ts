/**
 * Un despliegue de v2 en la red falsa: los cinco contratos y el activo, con un estado como el
 * del fixture del E3 (dos territorios, comercios, propuestas, credenciales, ejecuciones, premios
 * y porciones), y en disco el manifiesto versionado (`ttl-manifest.json`) con los ID y hashes de
 * este despliegue en lugar del relleno, su `deployments.json` y la lista de credenciales.
 *
 * Las claves se codifican aquí con el SDK, a mano, sin pasar por `src/keys.ts`: así los tests
 * de enumeración no prueban el codificador consigo mismo. El codificador se prueba contra la
 * referencia de Rust en `keys.test.ts`.
 */
import { mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { Address, Keypair, StrKey, xdr } from "@stellar/stellar-sdk";
import { PENDING } from "../../src/manifest.ts";
import { accountFor, accountKeyOf, contractIdFor, FakeNetwork, instanceKeyOf, sha256, TESTNET_PASSPHRASE } from "./fake-network.ts";

export const TTL_DIR = join(dirname(fileURLToPath(import.meta.url)), "..", "..");
export const MANIFEST_FILE = join(TTL_DIR, "ttl-manifest.json");
/** El manifiesto de `pocket`, que se despliega aparte. */
export const POCKET_MANIFEST_FILE = join(TTL_DIR, "pocket-manifest.json");
export const REPO_DIR = join(TTL_DIR, "..", "..");

/**
 * El manifiesto versionado tal como estaba antes de un despliegue: con el relleno donde van los ID y
 * los hashes. Así los tests de `fill` valen lleve lo que lleve el archivo del repositorio.
 */
export async function unfilledManifest(): Promise<string> {
  let text = await readFile(MANIFEST_FILE, "utf8");
  const manifest = JSON.parse(text) as { contracts: Record<string, { id: string; wasmHash: string }>; foreign: { asset: { id: string } } };
  const values = [...Object.values(manifest.contracts).flatMap((c) => [c.id, c.wasmHash]), manifest.foreign.asset.id];
  for (const value of values) text = text.split(`"${value}"`).join(`"${PENDING}"`);
  return text;
}

const created: string[] = [];

export async function tempDir(): Promise<string> {
  const dir = await mkdtemp(join(tmpdir(), "raiz-ttl-"));
  created.push(dir);
  return dir;
}

export async function removeTempDirs(): Promise<void> {
  await Promise.all(created.splice(0).map((dir) => rm(dir, { recursive: true, force: true })));
}

export const NAMES = ["pool", "governance", "treasury", "rewards", "yield_adapter"] as const;
export type Name = (typeof NAMES)[number];

export const DAY = 17_280;

// ── Valores ──────────────────────────────────────────────────────────────────

export const sym = (name: string): xdr.ScVal => xdr.ScVal.scvSymbol(name);
export const addr = (strkey: string): xdr.ScVal => new Address(strkey).toScVal();
export const bytes32 = (hex: string): xdr.ScVal => xdr.ScVal.scvBytes(Buffer.from(hex, "hex"));
export const u64 = (n: number): xdr.ScVal => xdr.ScVal.scvU64(BigInt(n));
export const u32 = (n: number): xdr.ScVal => xdr.ScVal.scvU32(n);
export const vec = (items: xdr.ScVal[]): xdr.ScVal => xdr.ScVal.scvVec(items);
export const variantKey = (variant: string, ...args: xdr.ScVal[]): xdr.ScVal => vec([sym(variant), ...args]);
/** Un struct de `#[contracttype]`: un mapa con los nombres de los campos, en orden. */
export function struct(fields: Record<string, xdr.ScVal>): xdr.ScVal {
  const names = Object.keys(fields).sort();
  return xdr.ScVal.scvMap(names.map((name) => new xdr.ScMapEntry({ key: sym(name), val: fields[name] as xdr.ScVal })));
}
/** Un enum sin datos, como lo guarda `#[contracttype]`: un vector con el nombre de la variante. */
export const unit = (variant: string): xdr.ScVal => vec([sym(variant)]);

export function dataKey(contract: string, key: xdr.ScVal): xdr.LedgerKey {
  return xdr.LedgerKey.contractData(
    new xdr.LedgerKeyContractData({ contract: new Address(contract).toScAddress(), key, durability: xdr.ContractDataDurability.persistent }),
  );
}

export function codeKeyOf(hashHex: string): xdr.LedgerKey {
  return xdr.LedgerKey.contractCode(new xdr.LedgerKeyContractCode({ hash: Buffer.from(hashHex, "hex") }));
}

export { accountKeyOf };

export function dataEntry(contract: string, key: xdr.ScVal, val: xdr.ScVal): xdr.LedgerEntryData {
  return xdr.LedgerEntryData.contractData(
    new xdr.ContractDataEntry({
      ext: xdr.ExtensionPoint.v0(),
      contract: new Address(contract).toScAddress(),
      key,
      durability: xdr.ContractDataDurability.persistent,
      val,
    }),
  );
}

export function instanceEntry(contract: string, executable: xdr.ContractExecutable, storage: Record<string, xdr.ScVal>): xdr.LedgerEntryData {
  const entries = Object.keys(storage)
    .sort()
    .map((name) => new xdr.ScMapEntry({ key: unit(name), val: storage[name] as xdr.ScVal }));
  return dataEntry(
    contract,
    xdr.ScVal.scvLedgerKeyContractInstance(),
    xdr.ScVal.scvContractInstance(new xdr.ScContractInstance({ executable, storage: entries })),
  );
}

// ── El escenario ─────────────────────────────────────────────────────────────

export interface Scenario {
  net: FakeNetwork;
  dir: string;
  manifestPath: string;
  deploymentsPath: string;
  listPath: string;
  ids: Record<Name | "asset" | "blend", string>;
  hashes: Record<Name, string>;
  admin: string;
  operator: string;
  source: string;
  /** La clave secreta de la cuenta que paga (solo de los tests). */
  sourceSecret: string;
  sourceSequence: bigint;
  merchants: [string, string];
  residents: [string, string];
  territories: [string, string];
  /** La clave persistente de una clase de un contrato del escenario. */
  key(contract: Name | "asset", variant: string, ...args: xdr.ScVal[]): xdr.LedgerKey;
  /** Los argumentos comunes de `check` y `plan`. */
  common(): string[];
  /** Reescribe el manifiesto del escenario. */
  writeManifest(edit: (manifest: Record<string, any>) => void): Promise<void>;
  writeDeployments(edit: (deployments: Record<string, any>) => void): Promise<void>;
  writeList(edit: (list: Record<string, any>) => void): Promise<void>;
}

export interface ScenarioOptions {
  /** TTL de las entradas de datos, en ledgers desde el último. Por defecto, 100 días. */
  dataTtl?: number;
  /** TTL de las instancias y los Wasm. Por defecto, 150 días. */
  codeTtl?: number;
}

export async function scenario(options: ScenarioOptions = {}): Promise<Scenario> {
  const net = new FakeNetwork();
  const dir = await tempDir();
  const latest = net.latestLedger;
  const dataUntil = latest + (options.dataTtl ?? 100 * DAY);
  const codeUntil = latest + (options.codeTtl ?? 150 * DAY);

  const ids = {
    pool: contractIdFor("pool"),
    governance: contractIdFor("governance"),
    treasury: contractIdFor("treasury"),
    rewards: contractIdFor("rewards"),
    yield_adapter: contractIdFor("yield_adapter"),
    asset: contractIdFor("asset"),
    blend: contractIdFor("blend"),
  };
  const hashes = Object.fromEntries(NAMES.map((name) => [name, sha256(`raiz/ttl-test/wasm/${name}`).toString("hex")])) as Record<Name, string>;
  const admin = accountFor("admin");
  const operator = accountFor("operator");
  const sourceKeys = Keypair.fromRawEd25519Seed(sha256("raiz/ttl-test/source"));
  const source = sourceKeys.publicKey();
  const sourceSequence = 4_321n << 32n;
  const merchants: [string, string] = [accountFor("merchant-1"), accountFor("merchant-2")];
  const residents: [string, string] = [accountFor("resident-1"), accountFor("resident-2")];
  const territories: [string, string] = [
    sha256("raiz/territory/la-candelaria").toString("hex"),
    sha256("raiz/territory/el-centro").toString("hex"),
  ];
  const [t1, t2] = territories.map(bytes32) as [xdr.ScVal, xdr.ScVal];

  const key = (contract: Name | "asset", variant: string, ...args: xdr.ScVal[]): xdr.LedgerKey => dataKey(ids[contract], variantKey(variant, ...args));
  const put = (contract: Name | "asset", variant: string, args: xdr.ScVal[], val: xdr.ScVal): void => {
    net.put(key(contract, variant, ...args), dataEntry(ids[contract], variantKey(variant, ...args), val), dataUntil);
  };

  // Código e instancias.
  for (const [i, name] of NAMES.entries()) {
    net.put(
      codeKeyOf(hashes[name]),
      xdr.LedgerEntryData.contractCode(
        new xdr.ContractCodeEntry({ ext: xdr.ContractCodeEntryExt.v0(), hash: Buffer.from(hashes[name], "hex"), code: Buffer.alloc(2_000 + 100 * i, i + 1) }),
      ),
      codeUntil,
    );
  }
  const wasm = (name: Name): xdr.ContractExecutable => xdr.ContractExecutable.contractExecutableWasm(Buffer.from(hashes[name], "hex"));
  net.put(
    instanceKeyOf(ids.pool),
    instanceEntry(ids.pool, wasm("pool"), {
      Admin: addr(admin),
      Operator: addr(operator),
      Asset: addr(ids.asset),
      Treasury: addr(ids.treasury),
      Rewards: addr(ids.rewards),
      YieldAdapter: addr(ids.yield_adapter),
      CushionBps: u32(2_000),
    }),
    codeUntil,
  );
  net.put(
    instanceKeyOf(ids.governance),
    instanceEntry(ids.governance, wasm("governance"), { Admin: addr(admin), Operator: addr(operator), Treasury: addr(ids.treasury) }),
    codeUntil,
  );
  net.put(
    instanceKeyOf(ids.treasury),
    instanceEntry(ids.treasury, wasm("treasury"), { Admin: addr(admin), Pool: addr(ids.pool), Governance: addr(ids.governance) }),
    codeUntil,
  );
  net.put(
    instanceKeyOf(ids.rewards),
    instanceEntry(ids.rewards, wasm("rewards"), { Admin: addr(admin), Operator: addr(operator), Pool: addr(ids.pool) }),
    codeUntil,
  );
  net.put(
    instanceKeyOf(ids.yield_adapter),
    instanceEntry(ids.yield_adapter, wasm("yield_adapter"), {
      Admin: addr(admin),
      Pool: addr(ids.pool),
      BlendPool: addr(ids.blend),
      Asset: addr(ids.asset),
      TotalShares: xdr.ScVal.scvI128(new xdr.Int128Parts({ hi: 0n, lo: 5n })),
    }),
    codeUntil,
  );
  net.put(instanceKeyOf(ids.asset), instanceEntry(ids.asset, xdr.ContractExecutable.contractExecutableStellarAsset(), {}), codeUntil);

  // Pool: dos territorios; el primero con dos comercios, el segundo sin ninguno.
  put("pool", "AllTerritories", [], vec([t1, t2]));
  for (const t of [t1, t2]) put("pool", "Territory", [t], struct({ active: xdr.ScVal.scvBool(true) }));
  put("pool", "TerritoryMerchants", [t1], vec(merchants.map(addr)));
  put("pool", "TerritoryMerchants", [t2], vec([]));
  for (const m of merchants) put("pool", "Merchant", [addr(m)], struct({ territory_id: t1 }));

  // Governance: tres propuestas del primer territorio (ejecutada, activa y aprobada), dos
  // credenciales y su censo. El segundo territorio no tiene nada en Governance.
  put("governance", "ProposalCount", [], u64(3));
  for (const [n, status] of ["Executed", "Active", "Passed"].entries()) {
    put("governance", "Proposal", [u64(n)], struct({ id: u64(n), status: unit(status), territory_id: t1 }));
  }
  put("governance", "TerritoryProposals", [t1], vec([u64(0), u64(1), u64(2)]));
  for (const r of residents) put("governance", "Credential", [addr(r)], struct({ territory_id: t1 }));
  put("governance", "Census", [t1], u32(2));
  put("governance", "TerritoryAdmin", [t1], addr(admin));
  put("governance", "Vote", [u64(1), addr(residents[0])], xdr.ScVal.scvBool(true));

  // Treasury: una ejecución, del primer territorio.
  put("treasury", "TotalExecutions", [], u64(1));
  put("treasury", "Execution", [u64(0)], struct({ proposal_id: u64(0) }));
  put("treasury", "ExecutionCount", [t1], u32(1));
  put("treasury", "TerritoryExecutions", [t1], vec([u64(0)]));

  // Rewards: un premio del primer territorio, sin canjes.
  put("rewards", "RewardCount", [], u64(1));
  put("rewards", "RedemptionCount", [], u64(0));
  put("rewards", "Reward", [u64(0)], struct({ territory_id: t1 }));
  put("rewards", "TerritoryRewards", [t1], vec([u64(0)]));
  put("rewards", "Points", [addr(residents[0])], u64(10));

  // El adaptador: porciones del primer territorio.
  put("yield_adapter", "Shares", [t1], xdr.ScVal.scvI128(new xdr.Int128Parts({ hi: 0n, lo: 5n })));

  // El activo: el saldo del Pool. El adaptador no tiene saldo.
  put("asset", "Balance", [addr(ids.pool)], struct({ amount: xdr.ScVal.scvI128(new xdr.Int128Parts({ hi: 0n, lo: 10n })) }));

  // La cuenta que pagará el plan.
  net.put(
    accountKeyOf(source),
    xdr.LedgerEntryData.account(
      new xdr.AccountEntry({
        accountId: xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(source)),
        balance: 10_000n * 10_000_000n,
        seqNum: sourceSequence,
        numSubEntries: 0,
        inflationDest: null,
        flags: 0,
        homeDomain: "",
        thresholds: Buffer.from([1, 0, 0, 0]),
        signers: [],
        ext: xdr.AccountEntryExt.v0(),
      }),
    ),
  );

  // config() de cada contrato.
  net.configs.set(
    ids.pool,
    struct({
      admin: addr(admin),
      operator: addr(operator),
      asset: addr(ids.asset),
      treasury: addr(ids.treasury),
      rewards: addr(ids.rewards),
      yield_adapter: addr(ids.yield_adapter),
      contribution_bps: u32(200),
      cushion_bps: u32(2_000),
    }),
  );
  net.configs.set(ids.governance, struct({ admin: addr(admin), operator: addr(operator), treasury: addr(ids.treasury) }));
  net.configs.set(ids.treasury, struct({ admin: addr(admin), pool: addr(ids.pool), governance: addr(ids.governance) }));
  net.configs.set(ids.rewards, struct({ admin: addr(admin), operator: addr(operator), pool: addr(ids.pool) }));
  net.configs.set(ids.yield_adapter, struct({ admin: addr(admin), pool: addr(ids.pool), blend_pool: addr(ids.blend), asset: addr(ids.asset) }));

  // Los archivos.
  const manifestPath = join(dir, "ttl-manifest.json");
  const deploymentsPath = join(dir, "deployments.json");
  const listPath = join(dir, "credentials.json");
  const committed = JSON.parse(await readFile(MANIFEST_FILE, "utf8")) as Record<string, any>;
  for (const name of NAMES) {
    committed["contracts"][name]["id"] = ids[name];
    committed["contracts"][name]["wasmHash"] = hashes[name];
  }
  committed["foreign"]["asset"]["id"] = ids.asset;
  let manifest = committed;
  let deployments: Record<string, any> = {
    schema: "raiz-deployments/2",
    network: "testnet",
    networkPassphrase: TESTNET_PASSPHRASE,
    release: "v0.5.0-alpha.1",
    admin,
    operator,
    asset: { contract: ids.asset, code: "USDC", issuer: accountFor("issuer") },
    blendPool: ids.blend,
    contracts: Object.fromEntries(NAMES.map((name) => [name, { id: ids[name], wasmHash: hashes[name] }])),
  };
  let list: Record<string, any> = {
    schema: "raiz-ttl-list/1",
    list: "credentials",
    contract: ids.governance,
    variant: "Credential",
    items: residents.map((r) => [r]),
  };
  const json = (value: unknown): string => `${JSON.stringify(value, null, 2)}\n`;
  await writeFile(manifestPath, json(manifest), "utf8");
  await writeFile(deploymentsPath, json(deployments), "utf8");
  await writeFile(listPath, json(list), "utf8");

  return {
    net,
    dir,
    manifestPath,
    deploymentsPath,
    listPath,
    ids,
    hashes,
    admin,
    operator,
    source,
    sourceSecret: sourceKeys.secret(),
    sourceSequence,
    merchants,
    residents,
    territories,
    key,
    common: () => ["--manifest", manifestPath, "--deployments", deploymentsPath, "--list", `credentials=${listPath}`],
    async writeManifest(edit) {
      manifest = structuredClone(manifest);
      edit(manifest);
      await writeFile(manifestPath, json(manifest), "utf8");
    },
    async writeDeployments(edit) {
      deployments = structuredClone(deployments);
      edit(deployments);
      await writeFile(deploymentsPath, json(deployments), "utf8");
    },
    async writeList(edit) {
      list = structuredClone(list);
      edit(list);
      await writeFile(listPath, json(list), "utf8");
    },
  };
}

/** La salida de la línea de órdenes, para los tests. */
export function capture() {
  const out: string[] = [];
  const err: string[] = [];
  return { out, err, io: { out: (line: string) => out.push(line), err: (line: string) => err.push(line) } };
}

/**
 * `pocket` en la red falsa, con su manifiesto versionado (`pocket-manifest.json`) y su archivo de
 * despliegue, con los ID y el hash de este escenario: la instancia, el código, el contrato del
 * activo, el saldo de `pocket` en él y un bolsillo abierto con dos llaves, al que le quedan cinco
 * días. Las claves se codifican aquí a mano, como en scenario.ts.
 */
import { existsSync } from "node:fs";
import { readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { Keypair, StrKey, xdr } from "@stellar/stellar-sdk";
import { main } from "../../src/cli.ts";
import type { FootprintsReport } from "../../src/footprints.ts";
import { accountFor, accountKeyOf, contractIdFor, type FakeInvocation, type FakeInvokeResult, FakeNetwork, instanceKeyOf, sha256, TESTNET_PASSPHRASE } from "./fake-network.ts";
import { addr, bytes32, capture, codeKeyOf, dataEntry, dataKey, DAY, instanceEntry, POCKET_MANIFEST_FILE, REPO_DIR, struct, tempDir, u32, variantKey } from "./scenario.ts";
import { POCKET_FUNCTIONS, wasmWithSpec } from "./specs.ts";

export const POCKET_KEY_CLASSES = join(REPO_DIR, "contracts", "vectors", "pocket", "key-classes.json");

const i128 = (n: bigint): xdr.ScVal => xdr.ScVal.scvI128(new xdr.Int128Parts({ hi: 0n, lo: n }));

export async function pocketScene(options: { functions?: string[] } = {}) {
  const net = new FakeNetwork();
  const dir = await tempDir();
  const ids = { pocket: contractIdFor("pocket"), pool: contractIdFor("pool"), asset: contractIdFor("asset") };
  const wasmHash = sha256("raiz/ttl-test/wasm/pocket").toString("hex");
  const admin = accountFor("admin");
  const issuer = accountFor("issuer");
  const sourceKeys = Keypair.fromRawEd25519Seed(sha256("raiz/ttl-test/source"));
  const source = sourceKeys.publicKey();
  const pocketId = sha256("raiz/ttl-test/bolsillo").toString("hex");
  const until = (days: number): number => net.latestLedger + days * DAY;

  const code = new xdr.ContractCodeEntry({ ext: xdr.ContractCodeEntryExt.v0(), hash: Buffer.from(wasmHash, "hex"), code: wasmWithSpec(options.functions ?? POCKET_FUNCTIONS) });
  net.put(codeKeyOf(wasmHash), xdr.LedgerEntryData.contractCode(code), until(150));
  net.put(
    instanceKeyOf(ids.pocket),
    instanceEntry(ids.pocket, xdr.ContractExecutable.contractExecutableWasm(Buffer.from(wasmHash, "hex")), { Admin: addr(admin), Pool: addr(ids.pool), Asset: addr(ids.asset) }),
    until(150),
  );
  net.put(instanceKeyOf(ids.asset), instanceEntry(ids.asset, xdr.ContractExecutable.contractExecutableStellarAsset(), {}), until(7));
  // El contrato del activo deja un saldo vivo 30 días en cada transferencia.
  const balance = dataKey(ids.asset, variantKey("Balance", addr(ids.pocket)));
  net.put(balance, dataEntry(ids.asset, variantKey("Balance", addr(ids.pocket)), struct({ amount: i128(20_400_000n) })), until(29));
  const key = (variant: string, ...args: xdr.ScVal[]): xdr.LedgerKey => dataKey(ids.pocket, variantKey(variant, ...args));
  const put = (variant: string, ...args: xdr.ScVal[]): void => net.put(key(variant, ...args), dataEntry(ids.pocket, variantKey(variant, ...args), struct({})), until(5));
  put("Pocket", bytes32(pocketId));
  for (const index of [0, 1]) put("Key", bytes32(pocketId), u32(index));
  net.put(
    accountKeyOf(source),
    xdr.LedgerEntryData.account(
      new xdr.AccountEntry({
        accountId: xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(source)),
        balance: 10_000n * 10_000_000n,
        seqNum: 4_321n << 32n,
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
  net.configs.set(ids.pocket, struct({ admin: addr(admin), pool: addr(ids.pool), asset: addr(ids.asset), contribution_bps: u32(200) }));

  // Los archivos: el manifiesto versionado y el despliegue, con los valores de este escenario.
  const manifestPath = join(dir, "pocket-manifest.json");
  const deploymentsPath = join(dir, "deployments.pocket.json");
  const manifest = JSON.parse(await readFile(POCKET_MANIFEST_FILE, "utf8")) as Record<string, any>;
  Object.assign(manifest["contracts"]["pocket"], { id: ids.pocket, wasmHash });
  manifest["foreign"]["asset"]["id"] = ids.asset;
  const deployments: Record<string, any> = {
    schema: "raiz-pocket-deployment/1",
    network: "testnet",
    networkPassphrase: TESTNET_PASSPHRASE,
    release: "v0.0.0-ensayo.1",
    id: ids.pocket,
    wasmHash,
    pool: ids.pool,
    asset: { contract: ids.asset, code: "USDC", issuer },
  };
  const write = async (): Promise<void> => {
    await writeFile(manifestPath, `${JSON.stringify(manifest, null, 2)}\n`, "utf8");
    await writeFile(deploymentsPath, `${JSON.stringify(deployments, null, 2)}\n`, "utf8");
  };
  await write();

  // La huella de cada simulación: la instancia y el código, o la que ponga el test.
  const footprints = new Map<string, FakeInvokeResult>();
  const base = [instanceKeyOf(ids.pocket), codeKeyOf(wasmHash)];
  net.invoke = (call: FakeInvocation) => footprints.get(call.fn) ?? { readOnly: base };

  const common = ["--manifest", manifestPath, "--deployments", deploymentsPath, "--key-classes", POCKET_KEY_CLASSES];
  const run = async (command: string, ...extra: string[]) => {
    const c = capture();
    const code = await main([command, ...common, ...extra], c.io, { createNetwork: () => net });
    return { code, out: c.out.join("\n"), err: c.err.join("\n") };
  };
  /** `footprints` con --out: su código, su salida y el informe escrito. */
  const report = async () => {
    const out = join(await tempDir(), "footprints.json");
    const r = await run("footprints", "--source", source, "--out", out);
    return { ...r, report: (existsSync(out) ? JSON.parse(await readFile(out, "utf8")) : undefined) as FootprintsReport };
  };
  return { net, dir, ids, wasmHash, admin, issuer, source, sourceSecret: sourceKeys.secret(), pocketId, balance, key, manifest, deployments, write, manifestPath, deploymentsPath, footprints, base, run, report };
}

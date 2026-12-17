/**
 * El escenario de los tests de `footprints` y de la evidencia: el de siempre (scenario.ts), con el
 * Wasm de cada contrato declarando sus funciones (specs.ts), un premio con su artesano, un canje
 * sin reclamar, un territorio con fondo, un comercio con trustline del activo y una huella por
 * defecto para cada simulación, que cada test puede cambiar.
 */
import { existsSync } from "node:fs";
import { readFile } from "node:fs/promises";
import { join } from "node:path";
import { Address, StrKey, xdr } from "@stellar/stellar-sdk";
import { main } from "../../src/cli.ts";
import type { FootprintsReport } from "../../src/footprints.ts";
import { accountFor, type FakeInvocation, type FakeInvokeResult, instanceKeyOf, keyB64 } from "./fake-network.ts";
import { addr, bytes32, capture, codeKeyOf, NAMES, type Name, scenario, struct, tempDir, u32, u64, variantKey } from "./scenario.ts";
import { FUNCTIONS, wasmWithSpec } from "./specs.ts";

export type Footprint = FakeInvokeResult;

const publicKey = (g: string): xdr.PublicKey => xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(g));
const i128 = (n: bigint): xdr.ScVal => xdr.ScVal.scvI128(new xdr.Int128Parts({ hi: 0n, lo: n }));

/** El escenario de siempre, con el Wasm de cada contrato declarando sus funciones, un canje y una huella por defecto. */
export async function footprintScene(options: { functions?: Partial<Record<Name, string[] | undefined>> } = {}) {
  const s = await scenario();
  const nameOf = new Map<string, Name>(NAMES.map((name) => [s.ids[name], name]));
  for (const name of NAMES) {
    const key = codeKeyOf(s.hashes[name]);
    const until = s.net.entries.get(keyB64(key))?.liveUntil;
    const signatures = Object.hasOwn(options.functions ?? {}, name) ? options.functions?.[name] : FUNCTIONS[name];
    const code = new xdr.ContractCodeEntry({ ext: xdr.ContractCodeEntryExt.v0(), hash: Buffer.from(s.hashes[name], "hex"), code: wasmWithSpec(signatures) });
    s.net.put(key, xdr.LedgerEntryData.contractCode(code), until);
  }
  // Rewards: el premio con su artesano y su stock, y un canje sin reclamar.
  const artisan = accountFor("artisan");
  const [t1] = s.territories;
  const data = (contract: Name, variant: string, args: xdr.ScVal[], val: xdr.ScVal): void => {
    const key = s.key(contract, variant, ...args);
    const until = s.net.entries.get(keyB64(s.key("rewards", "RewardCount")))?.liveUntil;
    s.net.put(
      key,
      xdr.LedgerEntryData.contractData(
        new xdr.ContractDataEntry({ ext: xdr.ExtensionPoint.v0(), contract: new Address(s.ids[contract]).toScAddress(), key: variantKey(variant, ...args), durability: xdr.ContractDataDurability.persistent, val }),
      ),
      until,
    );
  };
  data("rewards", "Reward", [u64(0)], struct({ id: u64(0), territory_id: bytes32(t1), artisan: addr(artisan), points_cost: u64(5), stock: u32(3) }));
  // El fondo líquido del primer territorio; y el segundo comercio, el único con trustline del activo.
  data("pool", "Territory", [bytes32(t1)], struct({ id: bytes32(t1), pool_balance: i128(1_000n) }));
  const issuer = accountFor("issuer");
  const usdc = xdr.TrustLineAsset.assetTypeCreditAlphanum4(new xdr.AlphaNum4({ assetCode: Buffer.from("USDC"), issuer: publicKey(issuer) }));
  s.net.put(
    xdr.LedgerKey.trustline(new xdr.LedgerKeyTrustLine({ accountId: publicKey(s.merchants[1]), asset: usdc })),
    xdr.LedgerEntryData.trustline(new xdr.TrustLineEntry({ accountId: publicKey(s.merchants[1]), asset: usdc, balance: 0n, limit: 1_000_000_000n, flags: 1, ext: xdr.TrustLineEntryExt.v0() })),
  );
  data("rewards", "RedemptionCount", [], u64(1));
  data("rewards", "Redemption", [u64(0)], struct({ id: u64(0), payer: addr(s.residents[0]), reward_id: u64(0), claimed: xdr.ScVal.scvBool(false) }));

  const footprints = new Map<string, Footprint>();
  const base = (contract: string): xdr.LedgerKey[] => [instanceKeyOf(contract), codeKeyOf(s.hashes[nameOf.get(contract) as Name])];
  s.net.invoke = (call: FakeInvocation) => {
    const name = nameOf.get(call.contract);
    if (name === undefined) return undefined;
    return footprints.get(`${name}.${call.fn}`) ?? { readOnly: base(call.contract) };
  };
  const invoked = (label: string): FakeInvocation | undefined => s.net.invocations.find((c) => `${nameOf.get(c.contract)}.${c.fn}` === label);
  const run = async (...extra: string[]) => {
    const c = capture();
    const code = await main(["footprints", ...s.common(), "--source", s.source, ...extra], c.io, { createNetwork: () => s.net });
    return { code, out: c.out.join("\n"), err: c.err.join("\n") };
  };
  /** La orden con --out: su código, su salida y el informe escrito. */
  const report = async (...extra: string[]) => {
    const out = join(await tempDir(), "footprints.json");
    const r = await run("--out", out, ...extra);
    const written = existsSync(out) ? (JSON.parse(await readFile(out, "utf8")) as FootprintsReport) : undefined;
    return { ...r, report: written as FootprintsReport, path: out };
  };
  return { ...s, artisan, footprints, base, invoked, run, report };
}


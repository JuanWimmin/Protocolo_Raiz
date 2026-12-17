/**
 * `ttl footprints`: completitud por huellas (plan del SOW 2, 10.2, segundo nivel). Simula cada
 * función pública de los cinco contratos, con la lista de funciones que trae el Wasm de cada uno en
 * la cadena y argumentos del estado que enumera la CLI, y exige que toda clave de un contrato de
 * RAÍZ de sus huellas esté en lo que enumera, o tenga una razón para no estarlo.
 *
 * Todo contra la red falsa: el Wasm de cada contrato es un módulo mínimo con su especificación
 * (test/helpers/specs.ts) y la huella de cada simulación la decide cada test.
 */
import { existsSync } from "node:fs";
import { readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { Address, Keypair, StrKey, xdr } from "@stellar/stellar-sdk";
import { afterEach, describe, expect, it } from "vitest";
import { canonicalJson as canonical } from "../src/canonical.ts";
import { EXIT, main } from "../src/cli.ts";
import { CASES, type FootprintsReport } from "../src/footprints.ts";
import { accountFor, instanceKeyOf, sha256 } from "./helpers/fake-network.ts";
import { footprintScene } from "./helpers/footprint-scene.ts";
import { addr, bytes32, capture, dataKey, NAMES, removeTempDirs, tempDir, u64, variantKey } from "./helpers/scenario.ts";
import { FUNCTIONS } from "./helpers/specs.ts";

afterEach(removeTempDirs);

const fn = (report: FootprintsReport, label: string) => report.functions.find((f) => `${f.contract}.${f.function}` === label);
const kinds = (report: FootprintsReport, label: string): Record<string, string> =>
  Object.fromEntries((fn(report, label)?.keys ?? []).map((k) => [k.label, k.kind]));

describe("ttl footprints", () => {
  it("cada función de la especificación de la cadena se simula, con argumentos del estado que enumera la CLI, o tiene su razón; todo enumerado, sale con 0", async () => {
    const s = await footprintScene();
    const { code, report, out } = await s.report();
    expect(code).toBe(EXIT.OK);
    expect(report.outcome).toBe("complete");
    const total = NAMES.reduce((n, name) => n + FUNCTIONS[name].length, 0);
    expect(report.totals).toMatchObject({ functions: total, checked: total - 6, declared: 6, noCase: 0, unchecked: 0, findings: 0 });
    expect(report.findings).toEqual([]);
    for (const name of NAMES) expect(fn(report, `${name}.__constructor`)).toMatchObject({ status: "declared", reason: expect.stringContaining("al crear el contrato") });
    expect(fn(report, "yield_adapter.deposit")).toMatchObject({ status: "declared", reason: expect.stringContaining("pool.deposit_idle_to_vault") });
    expect(report.source).toBe(s.source);
    expect(out).toContain(`${total} funciones`);

    // Los argumentos salen del estado: el territorio con más comercios y el primero de su índice, la
    // primera credencial por dirección, la ejecución, el canje y el artesano de su premio…
    const arg = (label: string, i: number): xdr.ScVal => s.invoked(label)?.args[i] as xdr.ScVal;
    const text = (v: xdr.ScVal): string => (v.type === "scvAddress" ? Address.fromScAddress(v.address).toString() : v.type === "scvBytes" ? Buffer.from(v.bytes.value).toString("hex") : v.type === "scvU64" ? v.u64.toString() : v.type);
    expect(text(arg("pool.get_merchant", 0))).toBe(s.merchants[0]);
    expect(text(arg("pool.get_territory", 0))).toBe(s.territories[0]);
    expect([text(arg("governance.revoke_credential", 0)), text(arg("governance.revoke_credential", 1))]).toEqual([s.operator, [...s.residents].sort()[0]]);
    expect(text(arg("treasury.get_execution", 0))).toBe("0");
    expect([text(arg("rewards.claim_redemption", 0)), text(arg("rewards.claim_redemption", 1))]).toEqual([s.artisan, "0"]);
    expect(text(arg("pool.upgrade", 0))).toBe(s.hashes.pool);
    // La propuesta aprobada para ejecutar; el comercio que puede cobrar; el territorio con fondo, y
    // una décima parte de su saldo o de sus porciones; la cuenta de origen, la de --source.
    expect(text(arg("treasury.execute_proposal", 0))).toBe("2");
    expect(text(arg("pool.pay_merchant", 1))).toBe(s.merchants[1]);
    expect([1, 2].map((i) => text(arg("pool.withdraw_to", i)))).toEqual([s.ids.treasury, "scvI128"]);
    expect(fn(report, "pool.withdraw_to")?.args).toEqual([`territory_id=${s.territories[0]}`, `recipient=${s.ids.treasury}`, "amount=1"]);
    expect(fn(report, "pool.deposit_idle_to_vault")?.args).toEqual([`caller=${s.operator}`, `territory_id=${s.territories[0]}`, "amount=100"]);
    expect(fn(report, "pool.redeem_from_vault")?.args).toEqual([`caller=${s.operator}`, `territory_id=${s.territories[0]}`, "shares=1"]);
    expect(s.net.invocations.every((c) => c.source === s.source)).toBe(true);
    // Simular no envía nada.
    expect(s.net.calls.sendTransaction).toBe(0);
  });

  it("una regla de enumeración mal escrita se detecta: con Proposal contando con otro contador quedan fuera propuestas que existen, y la huella de list_active_proposals lo dice", async () => {
    const s = await footprintScene();
    const [t1] = s.territories;
    s.footprints.set("governance.list_active_proposals", {
      readOnly: [...s.base(s.ids.governance), s.key("governance", "TerritoryProposals", bytes32(t1)), ...[0, 1, 2].map((n) => s.key("governance", "Proposal", u64(n)))],
    });
    const good = await s.report();
    expect(good.code).toBe(EXIT.OK);

    await s.writeManifest((m) => {
      const proposal = (m["contracts"]["governance"]["classes"] as Array<Record<string, any>>).find((k) => k["variant"] === "Proposal");
      (proposal as Record<string, any>)["enumerate"] = { rule: "range", counter: { contract: "treasury", variant: "TotalExecutions" } };
    });
    const bad = await s.report();
    expect(bad.code).toBe(EXIT.BELOW_THRESHOLD);
    expect(bad.report.outcome).toBe("findings");
    expect(bad.report.findings.map((f) => [`${f.contract}.${f.function}`, f.label, f.kind])).toEqual([
      ["governance.list_active_proposals", "governance Proposal(1)", "not-enumerated"],
      ["governance.list_active_proposals", "governance Proposal(2)", "not-enumerated"],
    ]);
    expect(bad.err).toContain("governance.list_active_proposals → governance Proposal(1): existe y la CLI no la enumera");
  });

  it("una función nueva en la cadena sin caso ni razón falla, igual que un caso que no cuadra con su firma; una que la cadena ya no tiene no se simula", async () => {
    const pool = FUNCTIONS.pool.map((f) => (f.startsWith("set_cushion_bps(") ? "set_cushion_bps(new_bps: U32)" : f));
    const s = await footprintScene({
      functions: { pool: [...pool, "sweep(to: Address)"], yield_adapter: FUNCTIONS.yield_adapter.filter((f) => !f.startsWith("claim_blnd")) },
    });
    const { code, report, err } = await s.report();
    expect(code).toBe(EXIT.BELOW_THRESHOLD);
    expect(report.outcome).toBe("findings");
    expect(fn(report, "pool.sweep")).toMatchObject({ status: "no-case", reason: "sin caso ni razón" });
    expect(fn(report, "pool.set_cushion_bps")).toMatchObject({ status: "no-case", reason: expect.stringContaining("no cuadra con la especificación de la cadena") });
    expect(report.totals.noCase).toBe(2);
    expect(err).toContain("pool.sweep: sin caso ni razón");
    expect(s.invoked("pool.sweep")).toBeUndefined();
    expect(fn(report, "yield_adapter.claim_blnd")).toBeUndefined();
    expect(s.invoked("yield_adapter.claim_blnd")).toBeUndefined();
    // La tabla de casos sí tiene claim_blnd: manda la especificación de la cadena.
    expect(Object.hasOwn(CASES["yield_adapter"] ?? {}, "claim_blnd")).toBe(true);
  });

  it("una simulación que falla sale en el informe con su error, nunca como comprobada, y la orden sale con 3", async () => {
    const s = await footprintScene();
    s.footprints.set("rewards.redeem", { error: "HostError: Error(Contract, #8)\n\nEvent log (newest first):\n   0: [Diagnostic Event] ..." });
    const { code, report, err } = await s.report();
    expect(code).toBe(EXIT.ARCHIVED);
    expect(report.outcome).toBe("incomplete");
    expect(fn(report, "rewards.redeem")).toMatchObject({
      status: "unchecked",
      reason: "la simulación falló: HostError: Error(Contract, #8)",
      error: "HostError: Error(Contract, #8)",
      args: [`payer=${s.residents[0]}`, "reward_id=0"],
    });
    expect(fn(report, "rewards.redeem")?.keys).toBeUndefined();
    expect(report.totals).toMatchObject({ unchecked: 1, findings: 0 });
    expect(err).toContain("rewards.redeem: sin comprobar: la simulación falló: HostError: Error(Contract, #8)");
  });

  it("sin el estado que pide una función (aquí, sin credenciales en la lista), se simula con relleno y queda sin comprobar: el informe dice qué falta y el error", async () => {
    const s = await footprintScene();
    await s.writeList((l) => {
      l["items"] = [];
    });
    s.footprints.set("governance.revoke_credential", { error: "HostError: Error(Contract, #3)" });
    const { code, report } = await s.report();
    expect(code).toBe(EXIT.ARCHIVED);
    expect(fn(report, "governance.revoke_credential")).toMatchObject({
      status: "unchecked",
      reason: expect.stringMatching(/^falta estado: la lista de credenciales está vacía.*; con valores de relleno, la simulación falló: HostError: Error\(Contract, #3\)$/),
      error: "HostError: Error(Contract, #3)",
    });
    for (const label of ["governance.get_credential", "governance.create_proposal", "governance.vote"]) {
      expect(fn(report, label), label).toMatchObject({ status: "unchecked", reason: expect.stringContaining("lista de credenciales") });
      expect(fn(report, label)?.reason, label).toContain("la simulación no falla, pero no cuenta");
    }
    // El relleno es una dirección que no es de ningún residente.
    const resident = s.invoked("governance.get_credential")?.args[0];
    expect(resident?.type).toBe("scvAddress");
    expect(s.residents).not.toContain(resident?.type === "scvAddress" ? Address.fromScAddress(resident.address).toString() : "");
    // Lo demás, con su estado, sí se comprueba.
    expect(fn(report, "governance.issue_credential")?.status).toBe("checked");
  });

  it("caso 1, claves que la llamada crearía: valen si no existen y la llamada escribe el índice del que la CLI las sacará", async () => {
    const s = await footprintScene();
    const [t1] = s.territories;
    // register_merchant: un comercio nuevo y el índice de comercios de su territorio.
    s.footprints.set("pool.register_merchant", {
      readOnly: [...s.base(s.ids.pool), s.key("pool", "Territory", bytes32(t1))],
      readWrite: [s.key("pool", "Merchant", addr(accountFor("nuevo"))), s.key("pool", "TerritoryMerchants", bytes32(t1))],
    });
    // create_proposal: la propuesta siguiente y su contador.
    s.footprints.set("governance.create_proposal", {
      readOnly: [...s.base(s.ids.governance), s.key("governance", "Credential", addr(s.residents[0])), s.key("governance", "Census", bytes32(t1))],
      readWrite: [s.key("governance", "Proposal", u64(3)), s.key("governance", "ProposalCount"), s.key("governance", "TerritoryProposals", bytes32(t1))],
    });
    // issue_credential: una credencial nueva, que traerá la lista de quien opera.
    s.footprints.set("governance.issue_credential", {
      readOnly: s.base(s.ids.governance),
      readWrite: [s.key("governance", "Credential", addr(accountFor("residente-nuevo"))), s.key("governance", "Census", bytes32(t1))],
    });
    // get_merchant de una dirección que no es comercio: se lee y no existe.
    s.footprints.set("pool.get_merchant", { readOnly: [...s.base(s.ids.pool), s.key("pool", "Merchant", addr(accountFor("nadie")))] });
    const ok = await s.report();
    expect(ok.code).toBe(EXIT.OK);
    expect(kinds(ok.report, "pool.register_merchant")).toMatchObject({ [`pool Merchant(${accountFor("nuevo")})`]: "new", [`pool TerritoryMerchants(${t1})`]: "enumerated" });
    expect(kinds(ok.report, "governance.create_proposal")).toMatchObject({ "governance Proposal(3)": "new", "governance ProposalCount": "enumerated" });
    expect(kinds(ok.report, "governance.issue_credential")).toMatchObject({ [`governance Credential(${accountFor("residente-nuevo")})`]: "new" });
    expect(kinds(ok.report, "pool.get_merchant")).toMatchObject({ [`pool Merchant(${accountFor("nadie")})`]: "absent" });

    // register_reward crea el premio siguiente sin escribir su contador: la CLI no lo encontraría.
    s.footprints.set("rewards.register_reward", {
      readOnly: s.base(s.ids.rewards),
      readWrite: [s.key("rewards", "Reward", u64(1)), s.key("rewards", "TerritoryRewards", bytes32(t1))],
    });
    const bad = await s.report();
    expect(bad.code).toBe(EXIT.BELOW_THRESHOLD);
    expect(bad.report.findings).toEqual([
      expect.objectContaining({ contract: "rewards", function: "register_reward", label: "rewards Reward(1)", kind: "new-without-index", problem: expect.stringContaining("rewards.RewardCount") }),
    ]);
  });

  it("caso 2, clases sin enumerar (puede-archivarse): Vote, Points y Redemption no tienen que estar en la enumeración", async () => {
    const s = await footprintScene();
    s.footprints.set("governance.vote", {
      readOnly: [...s.base(s.ids.governance), s.key("governance", "Credential", addr(s.residents[0]))],
      readWrite: [s.key("governance", "Proposal", u64(1)), s.key("governance", "Vote", u64(1), addr(s.residents[0]))],
    });
    s.footprints.set("rewards.get_points", { readOnly: [...s.base(s.ids.rewards), s.key("rewards", "Points", addr(accountFor("turista")))] });
    s.footprints.set("rewards.claim_redemption", { readOnly: s.base(s.ids.rewards), readWrite: [s.key("rewards", "Redemption", u64(0))] });
    const { code, report } = await s.report();
    expect(code).toBe(EXIT.OK);
    expect(kinds(report, "governance.vote")).toMatchObject({ [`governance Vote(1, ${s.residents[0]})`]: "may-archive", "governance Proposal(1)": "enumerated" });
    expect(kinds(report, "rewards.get_points")).toMatchObject({ [`rewards Points(${accountFor("turista")})`]: "may-archive" });
    expect(kinds(report, "rewards.claim_redemption")).toMatchObject({ "rewards Redemption(0)": "may-archive" });
  });

  it("caso 3, entradas de otros contratos y de cuentas: se listan y no cuentan; los saldos que la CLI enumera en el activo salen como enumerados", async () => {
    const s = await footprintScene();
    const issuer = accountFor("issuer");
    const usdc = new xdr.AlphaNum4({ assetCode: Buffer.from("USDC"), issuer: xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(issuer)) });
    const trustline = xdr.LedgerKey.trustline(
      new xdr.LedgerKeyTrustLine({ accountId: xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(s.merchants[0])), asset: xdr.TrustLineAsset.assetTypeCreditAlphanum4(usdc) }),
    );
    const account = xdr.LedgerKey.account(new xdr.LedgerKeyAccount({ accountId: xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(issuer)) }));
    const blend = dataKey(s.ids.blend, variantKey("ResData", addr(s.ids.asset)));
    const nonce = (address: string): xdr.LedgerKey =>
      xdr.LedgerKey.contractData(
        new xdr.LedgerKeyContractData({ contract: new Address(address).toScAddress(), key: xdr.ScVal.scvLedgerKeyNonce(new xdr.ScNonceKey({ nonce: 7n })), durability: xdr.ContractDataDurability.temporary }),
      );
    s.footprints.set("pool.pay_merchant", {
      readOnly: [...s.base(s.ids.pool), instanceKeyOf(s.ids.asset), account, blend, s.key("pool", "Merchant", addr(s.merchants[0]))],
      readWrite: [s.key("asset", "Balance", addr(s.ids.pool)), s.key("asset", "Balance", addr(s.merchants[0])), trustline, nonce(issuer)],
    });
    s.footprints.set("governance.mark_executed", { readOnly: s.base(s.ids.governance), readWrite: [s.key("governance", "Proposal", u64(2)), nonce(s.ids.treasury)] });
    const { code, report } = await s.report();
    expect(code).toBe(EXIT.OK);
    expect(kinds(report, "pool.pay_merchant")).toMatchObject({
      [`asset Balance(${s.ids.pool})`]: "enumerated",
      [`asset Balance(${s.merchants[0]})`]: "foreign",
      "asset instance": "foreign",
      [`contrato ${s.ids.blend} ResData(${s.ids.asset})`]: "foreign",
      [`cuenta ${issuer}`]: "account",
      [`trustline de ${s.merchants[0]} (USDC:${issuer})`]: "account",
      [`nonce de ${issuer}`]: "auth",
    });
    expect(kinds(report, "governance.mark_executed")).toMatchObject({ [`nonce de ${s.ids.treasury}`]: "auth" });
  });

  it("una clave de RAÍZ de una clase que el manifiesto no declara, o temporal, es un hallazgo", async () => {
    const s = await footprintScene();
    const temporary = xdr.LedgerKey.contractData(
      new xdr.LedgerKeyContractData({ contract: new Address(s.ids.pool).toScAddress(), key: variantKey("Lock"), durability: xdr.ContractDataDurability.temporary }),
    );
    s.footprints.set("pool.set_cushion_bps", { readOnly: s.base(s.ids.pool), readWrite: [s.key("pool", "Paused"), temporary] });
    const { code, report } = await s.report();
    expect(code).toBe(EXIT.BELOW_THRESHOLD);
    expect(report.findings.map((f) => [f.label, f.kind])).toEqual([
      ["pool Paused", "unknown"],
      ["pool Lock (temporal)", "unknown"],
    ]);
  });

  it("--out escribe el informe entero o nada y no pisa un archivo que ya existe; la cuenta de origen tiene que existir", async () => {
    const s = await footprintScene();
    const dir = await tempDir();
    const out = join(dir, "footprints.json");
    await writeFile(out, "de antes", "utf8");
    const calls = s.net.calls.simulateTransaction;
    const taken = await s.run("--out", out);
    expect(taken.code).toBe(EXIT.FAILURE);
    expect(taken.err).toContain("error (OUTPUT)");
    expect(taken.err).toContain("ya existe");
    expect(await readFile(out, "utf8")).toBe("de antes");
    expect(s.net.calls.simulateTransaction).toBe(calls);

    const nobody = Keypair.fromRawEd25519Seed(sha256("raiz/ttl-test/nadie")).publicKey();
    const fresh = join(dir, "otro.json");
    const c = capture();
    expect(await main(["footprints", ...s.common(), "--source", nobody, "--out", fresh], c.io, { createNetwork: () => s.net })).toBe(EXIT.FAILURE);
    expect(c.err.join("\n")).toContain("error (SOURCE)");
    expect(existsSync(fresh)).toBe(false);

    // Una validación que falla (aquí, una credencial de la lista que no existe): no simula ni escribe nada.
    await s.writeList((l) => {
      l["items"] = [...l["items"], [accountFor("sin-credencial")]];
    });
    const failed = await s.report();
    expect(failed.code).toBe(EXIT.FAILURE);
    expect(failed.report).toBeUndefined();
  });

  it("un Wasm sin su especificación es un fallo: sin ella no hay lista de funciones", async () => {
    const s = await footprintScene({ functions: { treasury: undefined } });
    const { code, err, report } = await s.report();
    expect(code).toBe(EXIT.FAILURE);
    expect(err).toContain("error (CONTRACT)");
    expect(err).toContain("treasury");
    expect(report).toBeUndefined();
  });

  it("el informe es JSON canónico, con la huella de cada función y los mismos datos de entrada que el plan", async () => {
    const s = await footprintScene();
    const { report, path } = await s.report();
    const text = await readFile(path, "utf8");
    expect(text.endsWith("\n")).toBe(true);
    expect(report.schema).toBe("raiz-ttl-footprints/1");
    expect(report.network).toEqual({ name: "testnet", passphrase: "Test SDF Network ; September 2015" });
    expect(Object.keys(report.inputs).sort()).toEqual(["deployments", "lists", "manifest"]);
    const config = fn(report, "pool.config");
    expect(config).toMatchObject({ status: "checked", args: [] });
    expect(config?.keys?.map((k) => [k.label, k.access, k.kind, k.exists])).toEqual([
      ["pool instance", "readOnly", "enumerated", true],
      ["pool wasm", "readOnly", "enumerated", true],
    ]);
    expect(fn(report, "pool.list_merchants")?.args).toEqual([`territory_id=${s.territories[0]}`, "start=0", "limit=50"]);
    expect(canonical(report)).toBe(text);
  });
});

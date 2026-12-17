import { Address, xdr } from "@stellar/stellar-sdk";
import { afterEach, describe, expect, it } from "vitest";
import { TtlError } from "../src/errors.ts";
import { entryLabel, survey, type EntryState } from "../src/survey.ts";
import { addr, bytes32, DAY, removeTempDirs, scenario, type Scenario, u64, variantKey, vec } from "./helpers/scenario.ts";

afterEach(removeTempDirs);

const run = (s: Scenario, lists: Record<string, string> = { credentials: s.listPath }) =>
  survey({ manifestPath: s.manifestPath, deploymentsPath: s.deploymentsPath, lists, net: s.net });

async function failure(promise: Promise<unknown>): Promise<TtlError> {
  try {
    await promise;
  } catch (e) {
    expect(e).toBeInstanceOf(TtlError);
    return e as TtlError;
  }
  throw new Error("no falló");
}

function labels(entries: EntryState[], status?: EntryState["status"]): string[] {
  return entries
    .filter((e) => status === undefined || e.status === status)
    .map(entryLabel)
    .sort();
}

describe("la enumeración", () => {
  it("static, forEach (anidado y entre contratos), range y list: salen de la red y del archivo de quien opera", async () => {
    const s = await scenario();
    const [t1, t2] = s.territories;
    const [m1, m2] = s.merchants;
    const [r1, r2] = s.residents;
    const result = await run(s);
    expect(result.latestLedger).toBe(s.net.latestLedger);
    expect(labels(result.entries, "live")).toEqual(
      [
        ...["pool", "governance", "treasury", "rewards", "yield_adapter"].flatMap((c) => [`${c} instance`, `${c} wasm`]),
        // static
        "pool AllTerritories",
        "governance ProposalCount",
        "treasury TotalExecutions",
        "rewards RewardCount",
        "rewards RedemptionCount",
        // forEach AllTerritories, en el mismo contrato y en los demás
        `pool Territory(${t1})`,
        `pool Territory(${t2})`,
        `pool TerritoryMerchants(${t1})`,
        `pool TerritoryMerchants(${t2})`,
        `governance TerritoryAdmin(${t1})`,
        `governance Census(${t1})`,
        `governance TerritoryProposals(${t1})`,
        `treasury ExecutionCount(${t1})`,
        `treasury TerritoryExecutions(${t1})`,
        `rewards TerritoryRewards(${t1})`,
        `yield_adapter Shares(${t1})`,
        // forEach anidado: los comercios de cada TerritoryMerchants(id)
        `pool Merchant(${m1})`,
        `pool Merchant(${m2})`,
        // range
        "governance Proposal(0)",
        "governance Proposal(1)",
        "governance Proposal(2)",
        "treasury Execution(0)",
        "rewards Reward(0)",
        // list
        `governance Credential(${r1})`,
        `governance Credential(${r2})`,
        // static ajena
        `asset Balance(${s.ids.pool})`,
      ].sort(),
    );
    // optional: ausentes y legítimas
    expect(labels(result.entries, "absent")).toEqual(
      [
        `governance TerritoryAdmin(${t2})`,
        `governance Census(${t2})`,
        `governance TerritoryProposals(${t2})`,
        `treasury ExecutionCount(${t2})`,
        `treasury TerritoryExecutions(${t2})`,
        `rewards TerritoryRewards(${t2})`,
        `yield_adapter Shares(${t2})`,
        `asset Balance(${s.ids.yield_adapter})`,
      ].sort(),
    );
    expect(result.entries.filter((e) => e.status === "absent").every((e) => e.optional)).toBe(true);
    // Lo que puede archivarse no se enumera.
    expect(result.entries.some((e) => ["Vote", "Points", "Redemption"].includes(e.class))).toBe(false);
    // Todo lo enumerado debe vivir, y el activo es ajeno.
    expect(result.entries.every((e) => e.mustLive)).toBe(true);
    expect(labels(result.entries.filter((e) => e.foreign))).toEqual([`asset Balance(${s.ids.pool})`, `asset Balance(${s.ids.yield_adapter})`].sort());
  });

  it("cada entrada lleva su clave, su TTL y su tamaño", async () => {
    const s = await scenario();
    const result = await run(s);
    const merchant = result.entries.find((e) => entryLabel(e) === `pool Merchant(${s.merchants[0]})`) as EntryState;
    expect(merchant.key).toBe(s.key("pool", "Merchant", addr(s.merchants[0])).toXdr("base64"));
    expect(merchant.ttl).toBe(100 * 17_280);
    expect(merchant.liveUntilLedgerSeq).toBe(s.net.latestLedger + 100 * 17_280);
    expect(merchant.size).toBeGreaterThan(0);
  });

  it("when: solo debe vivir la propuesta activa o aprobada sin ejecutar", async () => {
    const s = await scenario();
    await s.writeManifest((m) => {
      const proposal = (m["contracts"]["governance"]["classes"] as Record<string, any>[]).find((c) => c["variant"] === "Proposal");
      (proposal as Record<string, any>)["when"] = { field: "status", in: ["Active", "Passed"] };
    });
    const result = await run(s);
    const proposals = result.entries.filter((e) => e.class === "Proposal");
    expect(proposals.map((e) => [entryLabel(e), e.when, e.mustLive])).toEqual([
      ["governance Proposal(0)", false, false],
      ["governance Proposal(1)", true, true],
      ["governance Proposal(2)", true, true],
    ]);
  });

  it("when: una entrada cuyo campo no existe no se puede evaluar, y lo dice", async () => {
    const s = await scenario();
    await s.writeManifest((m) => {
      const proposal = (m["contracts"]["governance"]["classes"] as Record<string, any>[]).find((c) => c["variant"] === "Proposal");
      (proposal as Record<string, any>)["when"] = { field: "estado", in: ["Active"] };
    });
    const e = await failure(run(s));
    expect(e.code).toBe("INDEX");
    expect(e.message).toContain("governance Proposal(0): when no se puede evaluar: el valor no tiene el campo estado");
  });

  it("optional: si la clase no lo es, una entrada que falta es un error que dice cuál", async () => {
    const s = await scenario();
    s.net.remove(s.key("pool", "Territory", bytes32(s.territories[1])));
    const e = await failure(run(s));
    expect(e.code).toBe("MISSING");
    expect(e.message).toContain(`pool Territory(${s.territories[1]}) no existe en la red y su clase no es optional`);
  });

  it("una clase de instancia se busca dentro de la instancia de su contrato", async () => {
    const s = await scenario();
    await s.writeManifest((m) => {
      (m["contracts"]["rewards"]["classes"] as Record<string, any>[]).push({
        variant: "Paused",
        args: [],
        durability: "instance",
        lifecycle: "debe-vivir",
        enumerate: { rule: "static" },
      });
    });
    const e = await failure(run(s));
    expect(e.code).toBe("MISSING");
    expect(e.message).toContain("la instancia de rewards no tiene la clave Paused, y su clase no es optional");
  });

  it("una entrada índice archivada, si la red aún da su valor, sigue enumerando a sus hijas, y se reporta archivada", async () => {
    const s = await scenario();
    const index = s.key("pool", "TerritoryMerchants", bytes32(s.territories[0]));
    s.net.setLiveUntil(index, 0, { evicted: true });
    const result = await run(s);
    const archived = result.entries.filter((e) => e.status === "archived").map(entryLabel);
    expect(archived).toEqual([`pool TerritoryMerchants(${s.territories[0]})`]);
    expect(result.entries.filter((e) => e.class === "Merchant" && e.status === "live")).toHaveLength(2);
  });

  it("un contador en 0 no enumera nada, y uno que no es entero es ilegible", async () => {
    const s = await scenario();
    const counter = s.key("rewards", "RewardCount");
    s.net.put(counter, entryWith(s, "rewards", "RewardCount", u64(0)), s.net.latestLedger + 100 * DAY);
    s.net.remove(s.key("rewards", "Reward", u64(0)));
    const zero = await run(s);
    expect(zero.entries.filter((e) => e.class === "Reward")).toHaveLength(0);

    s.net.put(counter, entryWith(s, "rewards", "RewardCount", vec([])), s.net.latestLedger + 100 * DAY);
    const e = await failure(run(s));
    expect(e.code).toBe("INDEX");
    expect(e.message).toContain("rewards RewardCount: es el contador de rewards.Reward y no es un u32 ni un u64 (es un vec)");
  });

  it("la lista de quien opera: tiene que ser de ese contrato y esa clase, y sin repetidos", async () => {
    const s = await scenario();
    await s.writeList((l) => (l["contract"] = s.ids.pool));
    expect((await failure(run(s))).message).toContain(`la lista credentials es del contrato ${s.ids.pool} y governance es ${s.ids.governance}`);

    const t = await scenario();
    await t.writeList((l) => (l["items"] = [[t.residents[0]], [t.residents[0]]]));
    const repeated = await failure(run(t));
    expect(repeated.code).toBe("LIST");
    expect(repeated.message).toContain(`items[1]: repite ${t.residents[0]}`);

    const u = await scenario();
    const missing = await failure(run(u, {}));
    expect(missing.code).toBe("USAGE");
    expect(missing.message).toContain("falta --list credentials=ARCHIVO: governance.Credential se enumera con esa lista");
  });
});

/** Una entrada de datos sin argumentos, con otro valor, para la red falsa. */
function entryWith(s: Scenario, contract: "rewards", variant: string, val: xdr.ScVal): xdr.LedgerEntryData {
  return xdr.LedgerEntryData.contractData(
    new xdr.ContractDataEntry({
      ext: xdr.ExtensionPoint.v0(),
      contract: new Address(s.ids[contract]).toScAddress(),
      key: variantKey(variant),
      durability: xdr.ContractDataDurability.persistent,
      val,
    }),
  );
}

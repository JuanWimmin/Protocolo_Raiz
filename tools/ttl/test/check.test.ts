import { readdir } from "node:fs/promises";
import { afterEach, describe, expect, it } from "vitest";
import { EXIT, main } from "../src/cli.ts";
import { addr, bytes32, capture, DAY, removeTempDirs, scenario, type Scenario, u64 } from "./helpers/scenario.ts";

afterEach(removeTempDirs);

async function check(s: Scenario, thresholdDays: number) {
  const before = (await readdir(s.dir)).sort();
  const t = capture();
  const code = await main(["check", ...s.common(), "--threshold-days", String(thresholdDays)], t.io, { createNetwork: () => s.net });
  // check solo lee: no escribe nada.
  expect((await readdir(s.dir)).sort()).toEqual(before);
  return { code, out: t.out.join("\n"), err: t.err.join("\n") };
}

describe("ttl check", () => {
  it("por encima del umbral: sale con 0 y resume por clase", async () => {
    const s = await scenario();
    const r = await check(s, 30);
    expect(r.code).toBe(EXIT.OK);
    expect(r.out).toContain("Todo lo que debe vivir está por encima del umbral de 30 días (518400 ledgers).");
    expect(r.out).toContain("pool Merchant: 2 entradas, la más baja con 1728000 ledgers (100 días)");
    expect(r.out).toContain("governance Census: 1 entrada, la más baja con 1728000 ledgers (100 días); 1 ausente (optional)");
  });

  it("en el borde: un TTL igual al umbral no está por debajo; uno menos, sí", async () => {
    const s = await scenario();
    const merchant = s.key("pool", "Merchant", addr(s.merchants[0]));
    s.net.setLiveUntil(merchant, s.net.latestLedger + 30 * DAY);
    expect((await check(s, 30)).code).toBe(EXIT.OK);
    s.net.setLiveUntil(merchant, s.net.latestLedger + 30 * DAY - 1);
    const r = await check(s, 30);
    expect(r.code).toBe(EXIT.BELOW_THRESHOLD);
    expect(r.err).toContain("Por debajo del umbral de 30 días (518400 ledgers): 1");
    expect(r.err).toContain(`  pool Merchant(${s.merchants[0]}): 518399 ledgers (30 días)`);
  });

  it("por debajo del umbral: sale con 1 y lista cada entrada, también las archivadas que deben vivir", async () => {
    const s = await scenario();
    s.net.setLiveUntil(s.key("governance", "Proposal", u64(1)), s.net.latestLedger + 10 * DAY);
    s.net.setLiveUntil(s.key("pool", "Territory", bytes32(s.territories[1])), 0, { evicted: true });
    const r = await check(s, 30);
    expect(r.code).toBe(EXIT.BELOW_THRESHOLD);
    expect(r.err).toContain("governance Proposal(1): 172800 ledgers (10 días)");
    expect(r.err).toContain("Archivadas que deben vivir: 1");
    expect(r.err).toMatch(new RegExp(`pool Territory\\(${s.territories[1]}\\): archivada, \\d+ B`));
  });

  it("lo que puede archivarse por su when no cuenta", async () => {
    const s = await scenario();
    await s.writeManifest((m) => {
      const proposal = (m["contracts"]["governance"]["classes"] as Record<string, any>[]).find((c) => c["variant"] === "Proposal");
      (proposal as Record<string, any>)["when"] = { field: "status", in: ["Active", "Passed"] };
    });
    // La propuesta 0 está ejecutada: puede archivarse.
    s.net.setLiveUntil(s.key("governance", "Proposal", u64(0)), 0, { evicted: true });
    const r = await check(s, 30);
    expect(r.code).toBe(EXIT.OK);
    expect(r.out).toContain("governance Proposal: 2 entradas, la más baja con 1728000 ledgers (100 días); 1 fuera de su when");
  });

  it("un fallo de validación sale con el código de fallo, no con 1", async () => {
    const s = await scenario();
    s.net.passphrase = "Public Global Stellar Network ; September 2015";
    const r = await check(s, 30);
    expect(r.code).toBe(EXIT.FAILURE);
    expect(r.err).toContain("error (NETWORK)");
  });

  it("sin --threshold-days es un error de uso", async () => {
    const s = await scenario();
    const t = capture();
    expect(await main(["check", ...s.common()], t.io, { createNetwork: () => s.net })).toBe(EXIT.USAGE);
    expect(t.err.join("\n")).toContain("falta --threshold-days");
  });
});

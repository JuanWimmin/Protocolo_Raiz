/**
 * Completitud, primer nivel (plan 10.2): el manifiesto tiene una clase por cada clase de
 * `contracts/key-classes.json`, ninguna más, y con los mismos argumentos, durabilidad y ciclo de
 * vida. `foreign` no cuenta.
 */
import { readdir, readFile } from "node:fs/promises";
import { join } from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { classProblems, readKeyClasses } from "../src/classes.ts";
import { EXIT, main } from "../src/cli.ts";
import { parseManifest } from "../src/manifest.ts";
import { capture, MANIFEST_FILE, removeTempDirs, REPO_DIR, scenario } from "./helpers/scenario.ts";

afterEach(removeTempDirs);

const KEY_CLASSES = join(REPO_DIR, "contracts", "key-classes.json");

async function committed(): Promise<Record<string, any>> {
  return JSON.parse(await readFile(MANIFEST_FILE, "utf8")) as Record<string, any>;
}

function classesOf(m: Record<string, any>, contract: string): Record<string, any>[] {
  return m["contracts"][contract]["classes"] as Record<string, any>[];
}

describe("completitud de clases", () => {
  it("el manifiesto versionado tiene exactamente las clases de contracts/key-classes.json", async () => {
    const manifest = parseManifest(await committed(), "ttl-manifest.json");
    expect(classProblems(manifest, await readKeyClasses(KEY_CLASSES))).toEqual([]);
  });

  it("detecta la que falta, la que sobra y la que difiere en argumentos, durabilidad o ciclo de vida; foreign no cuenta", async () => {
    const kc = await readKeyClasses(KEY_CLASSES);
    const m = await committed();
    m["contracts"]["governance"]["classes"] = classesOf(m, "governance").filter((c) => c["variant"] !== "Vote");
    classesOf(m, "pool").push({ variant: "Paused", args: [], durability: "instance", lifecycle: "debe-vivir", enumerate: { rule: "static" } });
    Object.assign(classesOf(m, "rewards").find((c) => c["variant"] === "Reward") as Record<string, any>, { lifecycle: "puede-archivarse", enumerate: null });
    (classesOf(m, "rewards").find((c) => c["variant"] === "Redemption") as Record<string, any>)["args"] = ["u32"];
    Object.assign(classesOf(m, "pool").find((c) => c["variant"] === "CushionBps") as Record<string, any>, { durability: "persistent" });
    m["foreign"]["asset"]["classes"].push({
      variant: "Allowance",
      args: ["Address"],
      durability: "persistent",
      lifecycle: "debe-vivir",
      enumerate: { rule: "static", keys: [[{ deployments: "contracts.pool.id" }]] },
      optional: true,
    });
    const problems = classProblems(parseManifest(m, "ttl-manifest.json"), kc);
    expect(problems).toEqual([
      'pool.CushionBps: durability "persistent" en el manifiesto y "instance" en key-classes.json',
      "pool.Paused: sobra en el manifiesto: no está en key-classes.json",
      "governance.Vote: falta en el manifiesto",
      'rewards.Reward: lifecycle "puede-archivarse" en el manifiesto y "debe-vivir" en key-classes.json',
      'rewards.Redemption: args ["u32"] en el manifiesto y ["u64"] en key-classes.json',
    ]);
  });

  it("un contrato que está en un archivo y no en el otro", async () => {
    const kc = await readKeyClasses(KEY_CLASSES);
    const manifest = parseManifest(await committed(), "ttl-manifest.json");
    const { pool: _pool, ...rest } = kc.contracts;
    expect(classProblems(manifest, { ...kc, contracts: { ...rest, savings_circle: { instance: kc.contracts["treasury"]?.instance, wasm: kc.contracts["treasury"]?.wasm, classes: [] } } as never })).toEqual([
      "savings_circle: está en key-classes.json y no en el manifiesto",
      "pool: está en el manifiesto y no en key-classes.json",
    ]);
  });

  it("check y plan con --key-classes: una clase que sobra o que falta es un fallo, con su código y sin archivos", async () => {
    const s = await scenario();
    // El escenario lleva el manifiesto versionado: con --key-classes, pasa.
    const ok = capture();
    expect(await main(["check", ...s.common(), "--key-classes", KEY_CLASSES, "--threshold-days", "30"], ok.io, { createNetwork: () => s.net })).toBe(EXIT.OK);

    await s.writeManifest((m) => {
      m["contracts"]["governance"]["classes"] = classesOf(m, "governance").filter((c) => c["variant"] !== "Vote");
    });
    const before = (await readdir(s.dir)).sort();
    const check = capture();
    expect(await main(["check", ...s.common(), "--key-classes", KEY_CLASSES, "--threshold-days", "30"], check.io, { createNetwork: () => s.net })).toBe(EXIT.FAILURE);
    expect(check.err.join("\n")).toContain("error (CLASSES): el manifiesto no tiene las clases de");
    expect(check.err.join("\n")).toContain("governance.Vote: falta en el manifiesto");

    await s.writeManifest((m) => {
      classesOf(m, "treasury").push({ variant: "Paused", args: [], durability: "instance", lifecycle: "debe-vivir", enumerate: { rule: "static" } });
    });
    const plan = capture();
    const code = await main(
      ["plan", ...s.common(), "--key-classes", KEY_CLASSES, "--source", s.source, "--target-days", "120", "--out", join(s.dir, "plan")],
      plan.io,
      { createNetwork: () => s.net },
    );
    expect(code).toBe(EXIT.FAILURE);
    expect(plan.err.join("\n")).toContain("treasury.Paused: sobra en el manifiesto: no está en key-classes.json");
    expect((await readdir(s.dir)).sort()).toEqual(before);
    // Se comprueba antes de tocar la red.
    expect(s.net.calls.getNetwork).toBe(1);
  });

  it("un key-classes.json de otro esquema no se usa", async () => {
    const s = await scenario();
    const t = capture();
    const code = await main(["check", ...s.common(), "--key-classes", s.deploymentsPath, "--threshold-days", "30"], t.io, { createNetwork: () => s.net });
    expect(code).toBe(EXIT.FAILURE);
    expect(t.err.join("\n")).toContain(`error (CLASSES): ${s.deploymentsPath}: no es del esquema raiz-key-classes/1`);
  });
});

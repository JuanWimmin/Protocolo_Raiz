/**
 * `npm run manifest:fill` (`ttl fill`): tras el despliegue de v2, el manifiesto lleva los ID y los
 * hashes de `deployments.json` en lugar del relleno, y nada más cambia. Y la guarda del
 * repositorio: los dos manifiestos versionados no pueden llevar relleno ni otros valores que los
 * de su archivo de despliegue, `deployments.json` y `deployments.pocket.json`, en la raíz.
 */
import { readdir, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { EXIT, main } from "../src/cli.ts";
import { type Deployments, readDeployments } from "../src/deployments.ts";
import { TtlError } from "../src/errors.ts";
import { fillManifest, manifestDrift } from "../src/fill.ts";
import { PENDING } from "../src/manifest.ts";
import { contractIdFor, sha256 } from "./helpers/fake-network.ts";
import { pocketScene } from "./helpers/pocket-scene.ts";
import { capture, MANIFEST_FILE, NAMES, POCKET_MANIFEST_FILE, REPO_DIR, removeTempDirs, scenario, TTL_DIR, tempDir, unfilledManifest } from "./helpers/scenario.ts";

afterEach(removeTempDirs);

async function deploymentsOf(path: string): Promise<Deployments> {
  return (await readDeployments(path)).deployments;
}

function thrown(run: () => unknown): TtlError {
  try {
    run();
  } catch (e) {
    if (e instanceof TtlError) return e;
    throw e;
  }
  throw new Error("no lanzó");
}

describe("fillManifest", () => {
  it("cambia solo los ID y los hashes, en el orden del manifiesto: el resto del texto queda igual, byte a byte", async () => {
    const s = await scenario();
    const text = await unfilledManifest();
    const filled = fillManifest(text, await deploymentsOf(s.deploymentsPath));

    const expected = [
      ...NAMES.flatMap((name) => [
        { field: `contracts.${name}.id`, from: PENDING, to: s.ids[name] },
        { field: `contracts.${name}.wasmHash`, from: PENDING, to: s.hashes[name] },
      ]),
      { field: "foreign.asset.id", from: PENDING, to: s.ids.asset },
    ];
    expect(filled.changes).toEqual(expected);
    // Con los valores de vuelta al relleno, el texto es el de antes: no cambió nada más.
    let back = filled.text;
    for (const change of expected) back = back.split(`"${change.to}"`).join(`"${PENDING}"`);
    expect(back).toBe(text);
    // Y lo que dice es el manifiesto con esos valores.
    const parsed = JSON.parse(filled.text) as Record<string, any>;
    for (const name of NAMES) expect(parsed["contracts"][name]).toMatchObject({ id: s.ids[name], wasmHash: s.hashes[name] });
    expect(parsed["foreign"]["asset"]["id"]).toBe(s.ids.asset);
    expect(parsed["notes"]).toEqual((JSON.parse(text) as Record<string, any>)["notes"]);
  });

  it("respeta los fines de línea del archivo", async () => {
    const s = await scenario();
    const crlf = (await unfilledManifest()).replace(/\r?\n/g, "\r\n");
    const filled = fillManifest(crlf, await deploymentsOf(s.deploymentsPath)).text;
    expect(filled.includes("\r\n")).toBe(true);
    expect(/[^\r]\n/.test(filled)).toBe(false);
  });

  it("otra vez no cambia nada; con otro despliegue, cambia lo que difiere y lo dice", async () => {
    const s = await scenario();
    const d = await deploymentsOf(s.deploymentsPath);
    const once = fillManifest(await unfilledManifest(), d).text;
    expect(fillManifest(once, d)).toEqual({ text: once, changes: [] });

    const pool = { id: contractIdFor("otro-pool"), wasmHash: sha256("otro-wasm").toString("hex") };
    const again = fillManifest(once, { ...d, contracts: { ...d.contracts, pool } });
    expect(again.changes).toEqual([
      { field: "contracts.pool.id", from: s.ids.pool, to: pool.id },
      { field: "contracts.pool.wasmHash", from: s.hashes.pool, to: pool.wasmHash },
    ]);
  });

  it("se niega si la red no es la del manifiesto, si a deployments.json le falta un contrato o si el manifiesto no es válido", async () => {
    const s = await scenario();
    const d = await deploymentsOf(s.deploymentsPath);
    const text = await unfilledManifest();
    expect(thrown(() => fillManifest(text, { ...d, networkPassphrase: "Public Global Stellar Network ; September 2015" }))).toMatchObject({
      code: "MISMATCH",
      message: expect.stringContaining("networkPassphrase"),
    });
    const { rewards: _, ...withoutRewards } = d.contracts;
    expect(thrown(() => fillManifest(text, { ...d, contracts: withoutRewards }))).toMatchObject({
      code: "MISMATCH",
      message: expect.stringContaining("contracts.rewards"),
    });
    expect(thrown(() => fillManifest("{}", d)).code).toBe("MANIFEST");
    expect(thrown(() => fillManifest("{ no es json", d)).code).toBe("MANIFEST");
  });
});

describe("manifestDrift", () => {
  it("dice qué campos llevan relleno o no coinciden con deployments.json, y nada si coinciden", async () => {
    const s = await scenario();
    const d = await deploymentsOf(s.deploymentsPath);
    const text = await unfilledManifest();
    const pending = manifestDrift(text, d);
    expect(pending).toHaveLength(11);
    expect(pending[0]).toBe(`contracts.pool.id: el manifiesto dice ${PENDING} y deployments.json dice ${s.ids.pool}`);

    const filled = fillManifest(text, d).text;
    expect(manifestDrift(filled, d)).toEqual([]);
    const other = contractIdFor("otro-governance");
    expect(manifestDrift(filled, { ...d, contracts: { ...d.contracts, governance: { id: other, wasmHash: s.hashes.governance } } })).toEqual([
      `contracts.governance.id: el manifiesto dice ${s.ids.governance} y deployments.json dice ${other}`,
    ]);
  });
});

describe("ttl fill (npm run manifest:fill)", () => {
  it("escribe el manifiesto en su sitio con los valores de deployments.json; sin nada que cambiar, no lo toca", async () => {
    const s = await scenario();
    const dir = await tempDir();
    const path = join(dir, "ttl-manifest.json");
    const text = await unfilledManifest();
    await writeFile(path, text, "utf8");

    const c = capture();
    expect(await main(["fill", "--manifest", path, "--deployments", s.deploymentsPath], c.io)).toBe(EXIT.OK);
    const filled = await readFile(path, "utf8");
    expect(filled).toBe(fillManifest(text, await deploymentsOf(s.deploymentsPath)).text);
    expect(c.out.join("\n")).toContain(`contracts.pool.id: ${PENDING} → ${s.ids.pool}`);
    expect(await readdir(dir)).toEqual(["ttl-manifest.json"]);

    const again = capture();
    expect(await main(["fill", "--manifest", path, "--deployments", s.deploymentsPath], again.io)).toBe(EXIT.OK);
    expect(again.out.join("\n")).toContain("ya lleva los ID y los hashes");
    expect(await readFile(path, "utf8")).toBe(filled);
  });

  it("con un deployments.json que no es de v2 falla y deja el manifiesto como estaba", async () => {
    const s = await scenario();
    const dir = await tempDir();
    const path = join(dir, "ttl-manifest.json");
    const text = await unfilledManifest();
    await writeFile(path, text, "utf8");
    await s.writeDeployments((d) => {
      d["schema"] = "raiz-deployments/1";
    });
    const c = capture();
    expect(await main(["fill", "--manifest", path, "--deployments", s.deploymentsPath], c.io)).toBe(EXIT.FAILURE);
    expect(c.err.join("\n")).toContain("error (DEPLOYMENTS)");
    expect(await readFile(path, "utf8")).toBe(text);
    expect(await main(["fill", "--manifest", path], capture().io)).toBe(EXIT.USAGE);
  });

  it("el de pocket se rellena igual, desde deployments.pocket.json", async () => {
    const s = await pocketScene();
    const text = await readFile(POCKET_MANIFEST_FILE, "utf8");
    const d = await deploymentsOf(s.deploymentsPath);
    const filled = fillManifest(text, d);
    expect(filled.changes.map((c) => [c.field, c.to])).toEqual([
      ["contracts.pocket.id", s.ids.pocket],
      ["contracts.pocket.wasmHash", s.wasmHash],
      ["foreign.asset.id", s.ids.asset],
    ]);
    expect(manifestDrift(filled.text, d)).toEqual([]);
    expect(manifestDrift(text, d)[0]).toMatch(/^contracts\.pocket\.id: el manifiesto dice C\w+ y deployments\.pocket\.json dice C\w+$/);
  });

  it("son las órdenes manifest:fill y manifest:fill:pocket de package.json, sobre cada manifiesto versionado y su archivo de la raíz", async () => {
    const pkg = JSON.parse(await readFile(join(TTL_DIR, "package.json"), "utf8")) as { scripts: Record<string, string> };
    expect(pkg.scripts["manifest:fill"]).toBe("node src/cli.ts fill --manifest ttl-manifest.json --deployments ../../deployments.json");
    expect(pkg.scripts["manifest:fill:pocket"]).toBe("node src/cli.ts fill --manifest pocket-manifest.json --deployments ../../deployments.pocket.json");
  });
});

// La guarda del repositorio: mandan los archivos de despliegue de la raíz.
describe("los manifiestos versionados y los archivos de despliegue de la raíz", () => {
  it.each([
    ["deployments.json", "manifest:fill", MANIFEST_FILE],
    ["deployments.pocket.json", "manifest:fill:pocket", POCKET_MANIFEST_FILE],
  ])("el de %s lleva los ID y los hashes del despliegue, sin relleno (si no: npm run %s)", async (deployments, _, manifest) => {
    const d = await deploymentsOf(join(REPO_DIR, deployments));
    expect(manifestDrift(await readFile(manifest, "utf8"), d)).toEqual([]);
  });
});

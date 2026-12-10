/**
 * La línea de órdenes: argumentos, variables de entorno y deployments.json, sin relayer de por
 * medio (ninguno de estos casos llega a la red).
 */
import { writeFile } from "node:fs/promises";
import { join } from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { cleanup, CONSENT, FIXTURE_PATH, runCli, tempDir, writeDeployments } from "./helpers/scenario.ts";

afterEach(cleanup);

const noNetwork = async (): Promise<Response> => {
  throw new Error("este test no debe tocar la red");
};

const ENV = {
  RAIZ_RELAYER_URL: "https://relayer.example",
  RAIZ_REGISTRY_KEY_ID: "op-registro-prueba",
  RAIZ_REGISTRY_SECRET: "",
};

describe("los argumentos", () => {
  it("--help sale con 0 y explica el uso, las variables y los códigos de salida", async () => {
    const r = await runCli(["--help"], { env: {}, fetch: noNetwork });
    expect(r.code).toBe(0);
    for (const text of ["--consent", "--dry-run", "RAIZ_RELAYER_URL", "RAIZ_REGISTRY_KEY_ID", "RAIZ_REGISTRY_SECRET", "3 "]) expect(r.out).toContain(text);
  });

  it("los que faltan, sobran o no valen salen con 2", async () => {
    const dir = await tempDir();
    const deployments = await writeDeployments(dir);
    const base = ["--fixture", FIXTURE_PATH, "--deployments", deployments, "--dry-run"];
    for (const argv of [
      base,
      [...base, "--consent", "xyz"],
      [...base, "--consent", "00".repeat(32)],
      [...base, "--consent", CONSENT, "suelto"],
      [...base, "--consent", CONSENT, "--otra"],
      [...base, "--consent", CONSENT, "--fixture", ""],
      [...base, "--consent", CONSENT, "--consent", CONSENT],
    ]) {
      const r = await runCli(argv, { env: {}, fetch: noNetwork });
      expect(r.code, argv.join(" ")).toBe(2);
      expect(r.err).toMatch(/^error \(USAGE\)/);
    }
  });

  it("el consentimiento se acepta en mayúsculas y se envía en minúsculas", async () => {
    const dir = await tempDir();
    const deployments = await writeDeployments(dir);
    const r = await runCli(["--fixture", FIXTURE_PATH, "--deployments", deployments, "--consent", CONSENT.toUpperCase(), "--dry-run"], { env: {}, fetch: noNetwork });
    expect(r.code).toBe(0);
    expect(r.out).toContain(`consentimiento: ${CONSENT}`);
  });
});

describe("deployments.json", () => {
  it("el de esquema 1 (el de v1) no sirve: error DEPLOYMENTS y sale con 1", async () => {
    const dir = await tempDir();
    const v1 = join(dir, "deployments.v1.json");
    await writeFile(v1, JSON.stringify({ network: "testnet", pool: "CD775D33" }), "utf8");
    const r = await runCli(["--fixture", FIXTURE_PATH, "--deployments", v1, "--consent", CONSENT, "--dry-run"], { env: {}, fetch: noNetwork });
    expect(r.code).toBe(1);
    expect(r.err).toContain("error (DEPLOYMENTS)");
    expect(r.err).toContain("raiz-deployments/2");
    // El de v1 no lleva el campo: se dice así, no "dice null".
    expect(r.err).toContain("no lleva el campo schema");
    expect(r.err).not.toContain("null");

    const otro = join(dir, "deployments.otro.json");
    await writeFile(otro, JSON.stringify({ schema: "raiz-deployments/1", network: "testnet" }), "utf8");
    const r2 = await runCli(["--fixture", FIXTURE_PATH, "--deployments", otro, "--consent", CONSENT, "--dry-run"], { env: {}, fetch: noNetwork });
    expect(r2.code).toBe(1);
    expect(r2.err).toContain('es del esquema "raiz-deployments/1"');

    // Lo que no parece un esquema no se repite.
    const raro = join(dir, "deployments.raro.json");
    await writeFile(raro, JSON.stringify({ schema: { algo: "x".repeat(80) } }), "utf8");
    const r3 = await runCli(["--fixture", FIXTURE_PATH, "--deployments", raro, "--consent", CONSENT, "--dry-run"], { env: {}, fetch: noNetwork });
    expect(r3.code).toBe(1);
    expect(r3.err).toContain("su campo schema no es el de un esquema");
    expect(r3.err).not.toContain("xxxx");
  });

  it("le falta el operador o el Pool, o es de otra red que el fixture: error DEPLOYMENTS", async () => {
    const dir = await tempDir();
    for (const [name, overrides] of [
      ["sin-operador.json", { operator: "no-es-una-cuenta" }],
      ["sin-pool.json", { contracts: { pool: { id: "no-es-un-contrato" } } }],
      ["sin-release.json", { release: "" }],
      ["otra-red.json", { network: "futurenet" }],
    ] as const) {
      const path = await writeDeployments(dir, overrides, name);
      const r = await runCli(["--fixture", FIXTURE_PATH, "--deployments", path, "--consent", CONSENT, "--dry-run"], { env: {}, fetch: noNetwork });
      expect(r.code, name).toBe(1);
      expect(r.err).toContain("error (DEPLOYMENTS)");
    }
  });

  it("un fixture que no pasa el lector: error FIXTURE y sale con 1", async () => {
    const dir = await tempDir();
    const deployments = await writeDeployments(dir);
    const broken = join(dir, "roto.json");
    await writeFile(broken, '{"schema": "raiz-territory-fixture/1", "merchants": [', "utf8");
    const r = await runCli(["--fixture", broken, "--deployments", deployments, "--consent", CONSENT, "--dry-run"], { env: {}, fetch: noNetwork });
    expect(r.code).toBe(1);
    expect(r.err).toContain("error (FIXTURE) roto.json: no es JSON válido");
  });
});

describe("las variables de entorno", () => {
  it("una URL del relayer que no es https (salvo en esta máquina) o que no es solo un origen: sale con 2", async () => {
    const dir = await tempDir();
    const deployments = await writeDeployments(dir);
    for (const url of ["http://relayer.example", "ftp://relayer.example", "https://relayer.example/v1", "https://relayer.example?x=1", "https://u:p@relayer.example", "no es una url"]) {
      const r = await runCli(["--fixture", FIXTURE_PATH, "--deployments", deployments, "--consent", CONSENT], {
        env: { ...ENV, RAIZ_RELAYER_URL: url },
        fetch: noNetwork,
      });
      expect(r.code, url).toBe(2);
      expect(r.err).toMatch(/^error \(USAGE\) RAIZ_RELAYER_URL/);
    }
  });

  it("sin variables, o con un id de llave que no es un id: sale con 2 antes de tocar la red", async () => {
    const dir = await tempDir();
    const deployments = await writeDeployments(dir);
    const argv = ["--fixture", FIXTURE_PATH, "--deployments", deployments, "--consent", CONSENT];
    const missing = await runCli(argv, { env: {}, fetch: noNetwork });
    expect(missing.code).toBe(2);
    expect(missing.err).toContain("RAIZ_RELAYER_URL");
    const badId = await runCli(argv, { env: { ...ENV, RAIZ_REGISTRY_KEY_ID: "con espacios" }, fetch: noNetwork });
    expect(badId.code).toBe(2);
    expect(badId.err).toMatch(/^error \(USAGE\) RAIZ_REGISTRY_KEY_ID/);
    const noSecret = await runCli(argv, { env: ENV, fetch: noNetwork });
    expect(noSecret.code).toBe(2);
    expect(noSecret.err).toMatch(/^error \(USAGE\) falta RAIZ_REGISTRY_SECRET/);
  });
});

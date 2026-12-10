import { mkdir, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { type CliDeps, formatRatio, main } from "../src/cli.ts";
import type { RelayerMetrics } from "../src/relayer.ts";
import { exampleRpc, OTHER_POOL, POOL, RANGE, removeTempDirs, tempDir, writeDeployments } from "./helpers/scenario.ts";

afterEach(removeTempDirs);

function io() {
  const out: string[] = [];
  const err: string[] = [];
  return { out, err, io: { out: (line: string) => out.push(line), err: (line: string) => err.push(line) } };
}

const relayer = (total: number, contributing: number, complete = true): RelayerMetrics => ({
  contribution: async (fromLedger, toLedger) => ({ fromLedger, toLedger, total, contributing, complete }),
});

describe("la línea de órdenes", () => {
  it("verify sin carpeta sale con 0 y dice que aún no hay métrica archivada", async () => {
    const dir = await tempDir();
    const t = io();
    expect(await main(["verify", "--dir", join(dir, "evidence", "e3", "metric")], t.io)).toBe(0);
    expect(t.out.join("\n")).toContain("Aún no hay métrica archivada");
  });

  it("verify con una carpeta que solo tiene .gitkeep sale con 0 y dice que aún no hay métrica archivada", async () => {
    const dir = join(await tempDir(), "evidence", "e3", "metric");
    await mkdir(dir, { recursive: true });
    await writeFile(join(dir, ".gitkeep"), "", "utf8");
    const t = io();
    expect(await main(["verify", "--dir", dir], t.io)).toBe(0);
    expect(t.out.join("\n")).toContain("Aún no hay métrica archivada");
  });

  it("verify y compare con --deployments exigen que el archivo sea del Pool y de la red de deployments.json", async () => {
    const dir = await tempDir();
    const out = join(dir, "evidence", "e3", "metric");
    const deployments = await writeDeployments(dir);
    const otherPool = await writeDeployments(dir, { contracts: { pool: { id: OTHER_POOL } } }, "otro-pool.json");
    const v1 = join(dir, "deployments.v1.json");
    await writeFile(v1, JSON.stringify({ network: "testnet", pool: POOL }), "utf8");
    const deps: CliDeps = { createRpc: () => exampleRpc(), createRelayer: () => relayer(6, 5) };
    const range = ["--from-ledger", String(RANGE.fromLedger), "--to-ledger", String(RANGE.toLedger)];
    expect(await main(["collect", "--rpc-url", "https://soroban-testnet.stellar.org", "--deployments", deployments, ...range, "--out", out], io().io, deps)).toBe(0);

    const verified = io();
    expect(await main(["verify", "--dir", out, "--deployments", deployments], verified.io)).toBe(0);
    expect(verified.out.join("\n")).toContain("coincide con el recálculo");
    expect(await main(["compare", "--relayer-url", "https://relayer.example", "--dir", out, "--deployments", deployments], io().io, deps)).toBe(0);

    const wrongVerify = io();
    expect(await main(["verify", "--dir", out, "--deployments", otherPool], wrongVerify.io)).toBe(1);
    expect(wrongVerify.err.join("\n")).toContain(`es del Pool ${POOL} y el de ${otherPool} es ${OTHER_POOL}`);
    const wrongCompare = io();
    expect(await main(["compare", "--relayer-url", "https://relayer.example", "--dir", out, "--deployments", otherPool], wrongCompare.io, deps)).toBe(1);
    expect(wrongCompare.err.join("\n")).toContain("no se compara con el relayer");

    // Con métrica archivada, un deployments.json de esquema 1 no sirve para atarla.
    const schema1 = io();
    expect(await main(["verify", "--dir", out, "--deployments", v1], schema1.io)).toBe(1);
    expect(schema1.err.join("\n")).toContain("error (DEPLOYMENTS)");
    // Sin métrica archivada sale con 0 aunque deployments.json siga siendo el de v1.
    const absent = io();
    expect(await main(["verify", "--dir", join(dir, "no-existe"), "--deployments", v1], absent.io)).toBe(0);
    expect(absent.out.join("\n")).toContain("Aún no hay métrica archivada");
  });

  it("argumentos que faltan, sobran o no son números salen con 2", async () => {
    for (const argv of [
      [],
      ["medir"],
      ["verify"],
      ["verify", "--dir", "x", "--otra", "y"],
      ["verify", "--dir", "x", "--deployments", ""],
      ["collect", "--rpc-url", "https://rpc.example", "--deployments", "d.json", "--from-ledger", "10", "--to-ledger", "diez", "--out", "o"],
      ["collect", "--rpc-url", "https://rpc.example", "--deployments", "d.json", "--from-ledger", "0", "--to-ledger", "10", "--out", "o"],
      ["collect", "--rpc-url", "ftp://rpc.example", "--deployments", "d.json", "--from-ledger", "1", "--to-ledger", "10", "--out", "o"],
      ["compare", "--dir", "x"],
    ]) {
      const t = io();
      expect(await main(argv, t.io), argv.join(" ")).toBe(2);
      expect(t.err.join("\n")).toContain("Uso:");
    }
  });

  it("collect, verify y compare de punta a punta con la red falsa", async () => {
    const dir = await tempDir();
    const out = join(dir, "evidence", "e3", "metric");
    const deps: CliDeps = { createRpc: () => exampleRpc(), createRelayer: () => relayer(6, 5) };
    const args = ["--deployments", await writeDeployments(dir), "--from-ledger", String(RANGE.fromLedger), "--to-ledger", String(RANGE.toLedger)];

    const collected = io();
    expect(await main(["collect", "--rpc-url", "https://soroban-testnet.stellar.org", ...args, "--out", out], collected.io, deps)).toBe(0);
    expect(collected.out.join("\n")).toContain("con el aporte encendido: 5");

    const verified = io();
    expect(await main(["verify", "--dir", out], verified.io)).toBe(0);
    expect(verified.out.join("\n")).toContain("coincide con el recálculo");

    const compared = io();
    expect(await main(["compare", "--relayer-url", "https://relayer.example", "--dir", out], compared.io, deps)).toBe(0);

    const differs = io();
    expect(await main(["compare", "--relayer-url", "https://relayer.example", "--dir", out], differs.io, { createRelayer: () => relayer(6, 5, false) })).toBe(1);
    expect(differs.err.join("\n")).toContain("complete: false");

    // Un evento cambiado: verify sale con 1.
    const metricPath = join(out, "metric.json");
    await writeFile(metricPath, (await readFile(metricPath, "utf8")).replace('"total": 6', '"total": 9'), "utf8");
    const broken = io();
    expect(await main(["verify", "--dir", out], broken.io)).toBe(1);
    expect(broken.err.join("\n")).toContain("total: metric.json dice 9 y el recálculo da 6");
  });

  it("collect sobre una carpeta ya archivada sale con 1 sin tocarla", async () => {
    const dir = await tempDir();
    const out = join(dir, "metric");
    const deps: CliDeps = { createRpc: () => exampleRpc() };
    const args = ["collect", "--rpc-url", "https://rpc.example", "--deployments", await writeDeployments(dir), "--from-ledger", "1010", "--to-ledger", "1090", "--out", out];
    expect(await main(args, io().io, deps)).toBe(0);
    const before = await readFile(join(out, "metric.json"), "utf8");
    const again = io();
    expect(await main(args, again.io, deps)).toBe(1);
    expect(again.err.join("\n")).toContain("no se sobrescribe");
    expect(await readFile(join(out, "metric.json"), "utf8")).toBe(before);
  });

  it("muestra el cociente con su porcentaje, o \"sin datos\"", () => {
    expect(formatRatio(5 / 6)).toBe("0.8333333333333334 (83,33 %)");
    expect(formatRatio("sin datos")).toBe("sin datos");
  });
});

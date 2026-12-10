import { spawnSync } from "node:child_process";
import { readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { afterAll, describe, expect, it } from "vitest";
import { Asset, Networks } from "@stellar/stellar-sdk";
import { parseArgs } from "../src/args.ts";
import { BLEND_TESTNET_PROVENANCE } from "../src/constants.ts";
import { main, redact } from "../src/main.ts";
import { NOTHING_TO_VERIFY } from "../src/verify.ts";
import { cleanTemps, copyOut, makeScenario, runScenario, tempDir } from "./support/scenario.ts";

afterAll(cleanTemps);

const TOOL_DIR = fileURLToPath(new URL("..", import.meta.url));

async function cli(argv: string[], root: string) {
  const out: string[] = [];
  const err: string[] = [];
  const code = await main(argv, {}, { out: (l) => out.push(l), err: (l) => err.push(l) }, { repoRoot: root });
  return { code, out, err };
}

describe("argumentos", () => {
  it("lee --opción valor, --opción=valor y banderas, y nombra los errores sin repetir valores", () => {
    const parsed = parseArgs(["--dir", "a", "--manifest=b.json", "--check", "--zzz", "secreto", "--dir", "c", "--deployments"], {
      values: ["dir", "manifest", "deployments"],
      flags: ["check"],
    });
    expect(parsed.values.get("dir")).toBe("a");
    expect(parsed.values.get("manifest")).toBe("b.json");
    expect(parsed.flags.has("check")).toBe(true);
    expect(parsed.errors).toEqual(["opción desconocida: --zzz", "--dir aparece más de una vez", "--deployments necesita un valor"]);
    expect(parsed.errors.join(" ")).not.toContain("secreto");
  });

  it("redact oculta cualquier cosa con forma de clave secreta", () => {
    expect(redact("a SBXX", null)).toBe("a SBXX");
    expect(redact(`x S${"A".repeat(55)} y`, null)).toBe("x [clave oculta] y");
    expect(redact("x otra-clave y", "otra-clave")).toBe("x [clave oculta] y");
  });
});

describe("verify desde la línea de órdenes", () => {
  it("sin despliegue: termina en 0 con el mensaje", async () => {
    const r = await cli(["verify"], tempDir());
    expect(r).toEqual({ code: 0, out: [NOTHING_TO_VERIFY], err: [] });
  });

  it("con evidencia buena: 0; alterada: 1 y cada problema con su archivo", async () => {
    const s = makeScenario();
    await runScenario(s);
    const ok = await cli(["verify", "--check", "--manifest", "salida/manifest.json", "--deployments", "salida/deployments.json", "--dir", "salida/evidence/e2"], s.root);
    expect(ok.code).toBe(0);
    expect(ok.out).toEqual(["verify: todo cuadra y salida/evidence/e2/REPORT.md está al día"]);
    const dir = copyOut(s.outDir);
    rmSync(join(dir, "evidence", "e2", "03-upload-treasury.json"));
    const bad = await cli(["verify", "--check"], dir);
    expect(bad.code).toBe(1);
    expect(bad.err[0]).toBe("evidence/e2/03-upload-treasury.json: falta el archivo de la transacción upload-treasury");
    expect(bad.err.at(-1)).toMatch(/^verify: \d+ problema\(s\)$/);
  });

  it("errores de uso: 2", async () => {
    expect((await cli([], tempDir())).code).toBe(2);
    expect((await cli(["publicar"], tempDir())).code).toBe(2);
    const r = await cli(["verify", "--chek"], tempDir());
    expect(r.code).toBe(2);
    expect(r.err[0]).toBe("opción desconocida: --chek");
  });

  it("como proceso, con Node 24 quitando los tipos: node src/cli.ts verify --check", () => {
    const root = tempDir();
    const run = spawnSync(
      process.execPath,
      [join("src", "cli.ts"), "verify", "--check", "--manifest", join(root, "manifest.json"), "--deployments", join(root, "deployments.json"), "--dir", join(root, "evidence", "e2")],
      { cwd: TOOL_DIR, encoding: "utf8", timeout: 60_000 },
    );
    expect(run.stderr).toBe("");
    expect(run.status).toBe(0);
    expect(run.stdout).toBe(`${NOTHING_TO_VERIFY}\n`);
  });
});

describe("hallazgo 9: verify no se rompe con valores imposibles", () => {
  it("createdAt = 10000000000000: termina en 1 con el archivo y el motivo, sin excepción", async () => {
    const s = makeScenario();
    await runScenario(s);
    const dir = copyOut(s.outDir);
    const path = join(dir, "evidence", "e2", "17-payment-a-contribute-on.json");
    const ev = JSON.parse(readFileSync(path, "utf8")) as Record<string, unknown>;
    ev["createdAt"] = 10_000_000_000_000;
    writeFileSync(path, `${JSON.stringify(ev, null, 2)}\n`);
    const r = await cli(["verify"], dir);
    expect(r.code).toBe(1);
    expect(r.err).toContain("evidence/e2/17-payment-a-contribute-on.json: createdAt: tiene que ser un entero entre 0 y 4294967295");
  });
});

describe("constantes", () => {
  it("el contrato del activo de Blend se deriva de USDC:<emisor> con la passphrase de testnet", () => {
    const b = BLEND_TESTNET_PROVENANCE;
    expect(new Asset(b.assetCode, b.assetIssuer).contractId(Networks.TESTNET)).toBe(b.assetContract);
    expect(b.url).toBe(`${b.repository}/blob/${b.commit}/${b.file}`);
  });
});

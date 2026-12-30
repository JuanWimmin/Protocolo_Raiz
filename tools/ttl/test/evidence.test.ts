/**
 * La evidencia de una corrida en testnet (evidence/e4/ttl/): el plan, el resultado de submit, el
 * informe de huellas y un REPORT.md corto. `report` escribe REPORT.md desde los tres; `verify` lo
 * comprueba todo sin red: el plan cuadra consigo mismo, el resultado es de ese plan, las huellas
 * son de las mismas entradas y REPORT.md sale de los tres.
 */
import { existsSync } from "node:fs";
import { mkdir, readFile, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { afterEach, describe, expect, it } from "vitest";
import { canonicalJson } from "../src/canonical.ts";
import { EXIT, main } from "../src/cli.ts";
import { footprintScene } from "./helpers/footprint-scene.ts";
import { capture, removeTempDirs, tempDir } from "./helpers/scenario.ts";

afterEach(removeTempDirs);

const SECRET_ENV = "RAIZ_TTL_SECRET";

/** Una red que no se puede usar: verify y report no tocan la red. */
const noNetwork = () => {
  throw new Error("esta orden no usa la red");
};

/** footprints, plan y submit contra la red falsa, en una carpeta como evidence/e4/ttl/. */
async function evidence(options: { submitted?: boolean; targetDays?: number } = {}) {
  const s = await footprintScene();
  s.net.limits.txMaxFootprintEntries = 10;
  const dir = join(await tempDir(), "ttl");
  await mkdir(dir);
  const step = async (argv: string[], env: Record<string, string> = {}) => {
    const c = capture();
    const code = await main(argv, c.io, { createNetwork: () => s.net, env, sleep: async () => {} });
    return { code, out: c.out.join("\n"), err: c.err.join("\n") };
  };
  const f = await step(["footprints", ...s.common(), "--source", s.source, "--out", join(dir, "footprints.json")]);
  expect(f.code, f.err).toBe(EXIT.OK);
  const p = await step(["plan", ...s.common(), "--source", s.source, "--target-days", String(options.targetDays ?? 120), "--out", join(dir, "plan")]);
  expect(p.code, p.err).toBe(EXIT.OK);
  if (options.submitted !== false) {
    const r = await step(["submit", "--plan", join(dir, "plan"), "--secret-env", SECRET_ENV, "--out", join(dir, "submit.json")], { [SECRET_ENV]: s.sourceSecret });
    expect(r.code, r.err).toBe(EXIT.OK);
  }
  /** Una orden sin red. */
  const offline = async (...argv: string[]) => {
    const c = capture();
    const code = await main(argv, c.io, { createNetwork: noNetwork });
    return { code, out: c.out.join("\n"), err: c.err.join("\n") };
  };
  const json = async (name: string) => JSON.parse(await readFile(join(dir, name), "utf8")) as Record<string, any>;
  const rewrite = async (name: string, edit: (v: Record<string, any>) => void) => {
    const v = await json(name);
    edit(v);
    await writeFile(join(dir, name), canonicalJson(v), "utf8");
  };
  return { s, dir, step, offline, json, rewrite };
}

describe("ttl report y ttl verify", () => {
  it("report escribe REPORT.md, con las transacciones, sus ledgers y comisiones cobradas y el TTL antes y después, y verify lo comprueba todo sin red", async () => {
    const e = await evidence();
    const calls = { ...e.s.net.calls };
    const r = await e.offline("report", "--dir", e.dir);
    expect(r.code, r.err).toBe(EXIT.OK);
    const report = await readFile(join(e.dir, "REPORT.md"), "utf8");
    const submit = await e.json("submit.json");
    const plan = await e.json("plan/plan.json");
    expect(submit["transactions"].length).toBeGreaterThan(1);
    for (const t of submit["transactions"]) {
      expect(report).toContain(`| ${t.hash} |`);
      expect(report).toContain(`| ${t.ledger} |`);
      expect(report).toContain(`| ${t.feeCharged} |`);
    }
    expect(report).toContain(`Plan \`${plan["planHash"]}\`, leído en el ledger ${plan["ledger"]}: 3 transacciones para 26 entradas`);
    expect(report).toContain("--deployments <deployments.json>`");
    expect(report).toContain(`\`deployments.json\` \`${plan["inputs"]["deployments"]}\``);
    expect(report).toContain("## TTL antes y después");
    expect(report).toMatch(/\| governance Proposal \| 3 \| \d+ \(\d+(,\d)? días\) \| \d+ \(\d+(,\d)? días\) \| 3 de 3 \|/);
    expect(report).toContain("## Huellas");
    expect(report.endsWith("\n")).toBe(true);
    expect(report).not.toContain("\r");

    const v = await e.offline("verify", "--dir", e.dir, "--deployments", e.s.deploymentsPath);
    expect(v.code, v.err).toBe(EXIT.OK);
    expect(v.out).toContain(plan["planHash"]);
    // Ni report ni verify tocaron la red.
    expect(e.s.net.calls).toEqual(calls);

    // REPORT.md no se pisa.
    const again = await e.offline("report", "--dir", e.dir);
    expect(again.code).toBe(EXIT.FAILURE);
    expect(again.err).toContain("error (OUTPUT)");
    expect(await readFile(join(e.dir, "REPORT.md"), "utf8")).toBe(report);
  });

  it("verify falla si el resultado no es de ese plan, si el plan se tocó, si las huellas son de otras entradas o no cuadran, o si REPORT.md no sale de los archivos", async () => {
    const cases: Array<[string, (e: Awaited<ReturnType<typeof evidence>>) => Promise<void>, string]> = [
      ["otro planHash en el resultado", (e) => e.rewrite("submit.json", (v) => void (v["planHash"] = "0".repeat(64))), "planHash"],
      ["otro hash de transacción", (e) => e.rewrite("submit.json", (v) => void (v["transactions"][0]["hash"] = "f".repeat(64))), "tx-001.xdr"],
      ["una entrada que el plan no extiende", (e) => e.rewrite("submit.json", (v) => void v["entries"].pop()), "entradas"],
      ["complete con una transacción fallida", (e) => e.rewrite("submit.json", (v) => void (v["transactions"][1]["status"] = "failed")), "complete"],
      ["el plan tocado", (e) => e.rewrite("plan/plan.json", (v) => void (v["ledger"] += 1)), "planHash"],
      ["huellas de otro manifiesto", (e) => e.rewrite("footprints.json", (v) => void (v["inputs"]["manifest"] = "0".repeat(64))), "footprints.json"],
      ["totales de huellas que no cuadran", (e) => e.rewrite("footprints.json", (v) => void (v["totals"]["checked"] -= 1)), "totals"],
      ["un desenlace de huellas que no es el de sus totales", (e) => e.rewrite("footprints.json", (v) => void (v["outcome"] = "findings")), "outcome"],
      ["REPORT.md tocado", async (e) => writeFile(join(e.dir, "REPORT.md"), `${await readFile(join(e.dir, "REPORT.md"), "utf8")}\nañadido\n`, "utf8"), "REPORT.md"],
      ["un archivo de más", (e) => writeFile(join(e.dir, "notas.txt"), "hola\n", "utf8"), "notas.txt"],
      ["sin el resultado de submit", (e) => rm(join(e.dir, "submit.json")), "submit.json"],
    ];
    for (const [name, tamper, says] of cases) {
      const e = await evidence();
      expect((await e.offline("report", "--dir", e.dir)).code, name).toBe(EXIT.OK);
      await tamper(e);
      const v = await e.offline("verify", "--dir", e.dir);
      expect(v.code, name).toBe(EXIT.FAILURE);
      expect(v.err, name).toMatch(/error \((EVIDENCE|PLAN)\)/);
      expect(v.err, name).toContain(says);
    }
  });

  it("verify con --deployments ata la evidencia al despliegue: otro deployments.json no vale", async () => {
    const e = await evidence();
    expect((await e.offline("report", "--dir", e.dir)).code).toBe(EXIT.OK);
    await e.s.writeDeployments((d) => {
      d["release"] = "v0.5.0-alpha.2";
    });
    const v = await e.offline("verify", "--dir", e.dir, "--deployments", e.s.deploymentsPath);
    expect(v.code).toBe(EXIT.FAILURE);
    expect(v.err).toContain("deployments");
  });

  it("report no escribe nada si la evidencia no cuadra o le falta un archivo", async () => {
    const e = await evidence({ submitted: false });
    const r = await e.offline("report", "--dir", e.dir);
    expect(r.code).toBe(EXIT.FAILURE);
    expect(r.err).toContain("submit.json");
    expect(existsSync(join(e.dir, "REPORT.md"))).toBe(false);
  });

  it("un plan sin transacciones (nada por debajo del objetivo) también es evidencia: report lo dice y verify pasa", async () => {
    const e = await evidence({ targetDays: 30 });
    expect((await e.json("plan/plan.json"))["transactions"]).toEqual([]);
    expect((await e.json("submit.json"))["outcome"]).toBe("complete");
    const r = await e.offline("report", "--dir", e.dir);
    expect(r.code, r.err).toBe(EXIT.OK);
    const report = await readFile(join(e.dir, "REPORT.md"), "utf8");
    expect(report).toContain("El plan no tiene transacciones: no había nada por debajo del objetivo.");
    expect(report).not.toContain("| # | Hash |");
    const v = await e.offline("verify", "--dir", e.dir, "--deployments", e.s.deploymentsPath);
    expect(v.code, v.err).toBe(EXIT.OK);
  });

  it("sin carpeta de evidencia, verify lo dice y pasa (como verify de tools/evidence y de tools/metric); report, no", async () => {
    const missing = join(await tempDir(), "no-existe");
    const c = capture();
    expect(await main(["verify", "--dir", missing], c.io, { createNetwork: noNetwork })).toBe(EXIT.OK);
    expect(c.out.join("\n")).toContain("no hay evidencia");
    const d = capture();
    expect(await main(["report", "--dir", missing], d.io, { createNetwork: noNetwork })).toBe(EXIT.FAILURE);
  });
});

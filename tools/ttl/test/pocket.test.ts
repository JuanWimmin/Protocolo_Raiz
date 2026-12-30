/**
 * `pocket`, el contrato del pago diferido, en la CLI de TTL: se despliega aparte y tiene su
 * manifiesto (`pocket-manifest.json`), su archivo de despliegue (`deployments.pocket.json`) y su
 * inventario de claves. La CLI mantiene su instancia, su código y su saldo en el contrato del
 * activo; el registro de un bolsillo y sus llaves los deja vivos `open` hasta su plazo.
 */
import { mkdir, readFile } from "node:fs/promises";
import { join } from "node:path";
import { Address, type xdr } from "@stellar/stellar-sdk";
import { afterEach, describe, expect, it } from "vitest";
import { EXIT, main } from "../src/cli.ts";
import { deploymentsValue, readDeployments } from "../src/deployments.ts";
import type { PlanDocument } from "../src/plan.ts";
import { contractIdFor } from "./helpers/fake-network.ts";
import { pocketScene } from "./helpers/pocket-scene.ts";
import { addr, bytes32, capture, DAY, removeTempDirs, REPO_DIR, struct, u32 } from "./helpers/scenario.ts";
import { POCKET_FUNCTIONS } from "./helpers/specs.ts";

afterEach(removeTempDirs);

describe("los plazos de pocket", () => {
  it("check mira la instancia, el código y el saldo; un bolsillo al que le quedan cinco días no es cosa suya", async () => {
    const s = await pocketScene();
    const ok = await s.run("check", "--threshold-days", "14");
    expect(ok).toMatchObject({ code: EXIT.OK, err: "" });
    expect(ok.out.split("\n")).toEqual([
      'Red "Test SDF Network ; September 2015", ledger 1000000: 3 entradas enumeradas.',
      "  pocket instance: 1 entrada, la más baja con 2592000 ledgers (150 días)",
      "  pocket wasm: 1 entrada, la más baja con 2592000 ledgers (150 días)",
      "  asset Balance: 1 entrada, la más baja con 501120 ledgers (29 días)",
      "Todo lo que debe vivir está por encima del umbral de 14 días (241920 ledgers).",
    ]);

    const low = await s.run("check", "--threshold-days", "30");
    expect(low.code).toBe(EXIT.BELOW_THRESHOLD);
    expect(low.err).toContain(`asset Balance(${s.ids.pocket}): 501120 ledgers (29 días)`);
    expect(low.err).not.toContain("pocket ");
  });

  it("plan alarga el saldo, y nada de los bolsillos", async () => {
    const s = await pocketScene();
    const out = join(s.dir, "plan");
    expect((await s.run("plan", "--source", s.source, "--target-days", "120", "--out", out)).code).toBe(EXIT.OK);
    const plan = JSON.parse(await readFile(join(out, "plan.json"), "utf8")) as PlanDocument;
    expect(plan.totals).toMatchObject({ extend: 1, covered: 2, archived: 0 });
    expect(s.net.extensions.map((e) => e.keys)).toEqual([[s.balance.toXdr("base64")]]);
    expect(s.net.extensions[0]?.extendTo).toBeGreaterThanOrEqual(120 * DAY);
  });

  it("sin ningún bolsillo abierto todavía no hay saldo, y no es un fallo", async () => {
    const s = await pocketScene();
    s.net.remove(s.balance);
    const { code, out } = await s.run("check", "--threshold-days", "14");
    expect(code).toBe(EXIT.OK);
    expect(out).toContain("asset Balance: 0 entradas; 1 ausente (optional)");
  });
});

describe("el despliegue de pocket", () => {
  it("se lee del archivo de la raíz: su contrato, el Pool por el que cobra y el activo", async () => {
    const { deployments: d } = await readDeployments(join(REPO_DIR, "deployments.pocket.json"));
    const { deployments: v2 } = await readDeployments(join(REPO_DIR, "deployments.json"));
    expect(Object.keys(d.contracts)).toEqual(["pocket"]);
    expect(deploymentsValue(d, "pool")).toBe(v2.contracts["pool"]?.id);
    expect(deploymentsValue(d, "asset.contract")).toBe(v2.asset.contract);
    // Lo que este archivo no trae no se inventa.
    expect([d.admin, d.operator, d.blendPool, v2.pool]).toEqual([undefined, undefined, undefined, undefined]);
  });

  it("si al archivo le falta algo, lo dice", async () => {
    const cases: [(d: Record<string, any>) => void, string][] = [
      [(d) => delete d["pool"], "pool no es un ID de contrato (C…)"],
      [(d) => (d["id"] = "CPOCKET"), "id no es un ID de contrato (C…)"],
      [(d) => (d["wasmHash"] = "ABC"), "wasmHash no es un hash de 64 cifras hexadecimales"],
      [(d) => (d["schema"] = "raiz-pocket-deployment/2"), "no es del esquema raiz-deployments/2, ni del de pocket, raiz-pocket-deployment/1"],
    ];
    for (const [change, message] of cases) {
      const s = await pocketScene();
      change(s.deployments);
      await s.write();
      const { code, err } = await s.run("check", "--threshold-days", "14");
      expect(code, message).toBe(EXIT.FAILURE);
      expect(err).toContain(`error (DEPLOYMENTS): ${s.deploymentsPath}: ${message}`);
    }
  });

  it("el manifiesto, el archivo y la red tienen que decir lo mismo, y el error nombra el archivo que es", async () => {
    const other = contractIdFor("otro");
    const moved = await pocketScene();
    moved.deployments["id"] = other;
    await moved.write();
    expect((await moved.run("check", "--threshold-days", "14")).err).toContain(
      `error (MISMATCH): contracts.pocket.id: el manifiesto dice ${moved.ids.pocket} y deployments.pocket.json dice ${other}`,
    );

    const s = await pocketScene();
    s.net.configs.set(s.ids.pocket, struct({ admin: addr(s.admin), pool: addr(other), asset: addr(s.ids.asset), contribution_bps: u32(200) }));
    const { code, err } = await s.run("check", "--threshold-days", "14");
    expect(code).toBe(EXIT.FAILURE);
    expect(err).toContain(`error (CONTRACT): pocket: config().pool es ${other} y deployments.pocket.json (pool) dice ${s.ids.pool}`);
  });

  it("si el manifiesto nombra un campo que solo trae el de los cinco contratos, lo dice", async () => {
    const s = await pocketScene();
    s.manifest["contracts"]["pocket"]["config"]["admin"] = "admin";
    await s.write();
    const { code, err } = await s.run("check", "--threshold-days", "14");
    expect(code).toBe(EXIT.FAILURE);
    expect(err).toBe("error (MISMATCH): contracts.pocket.config.admin: deployments.pocket.json no tiene admin");
  });

  it("el archivo de los cinco contratos no sirve para pocket", async () => {
    const s = await pocketScene();
    // La última opción repetida es la que vale.
    const { code, err } = await s.run("check", "--threshold-days", "14", "--deployments", join(REPO_DIR, "deployments.json"));
    expect(code).toBe(EXIT.FAILURE);
    expect(err).toContain("contracts.pocket: está en el manifiesto y no en deployments.json");
  });
});

describe("la evidencia de una corrida con pocket", () => {
  it("report nombra su archivo de despliegue, y verify lo comprueba con él", async () => {
    const s = await pocketScene();
    const dir = join(s.dir, "evidencia");
    await mkdir(dir);
    expect((await s.run("footprints", "--source", s.source, "--out", join(dir, "footprints.json"))).code).toBe(EXIT.OK);
    expect((await s.run("plan", "--source", s.source, "--target-days", "120", "--out", join(dir, "plan"))).code).toBe(EXIT.OK);
    /** Las órdenes que no leen el manifiesto. */
    const step = async (...argv: string[]) => {
      const c = capture();
      const code = await main(argv, c.io, { createNetwork: () => s.net, env: { CLAVE: s.sourceSecret }, sleep: async () => {} });
      return { code, err: c.err.join("\n") };
    };
    expect(await step("submit", "--plan", join(dir, "plan"), "--secret-env", "CLAVE", "--out", join(dir, "submit.json"))).toMatchObject({ code: EXIT.OK });
    expect(await step("report", "--dir", dir)).toEqual({ code: EXIT.OK, err: "" });

    const report = await readFile(join(dir, "REPORT.md"), "utf8");
    const { sha256 } = await readDeployments(s.deploymentsPath);
    expect(report).toContain(`\`deployments.pocket.json\` \`${sha256}\``);
    expect(report).toContain("--deployments <deployments.pocket.json>`");
    expect(report).not.toContain("deployments.json");

    expect(await step("verify", "--dir", dir, "--deployments", s.deploymentsPath)).toEqual({ code: EXIT.OK, err: "" });
    const other = await step("verify", "--dir", dir, "--deployments", join(REPO_DIR, "deployments.json"));
    expect(other.code).toBe(EXIT.FAILURE);
    expect(other.err).toContain("el plan se hizo con otro archivo de despliegue");
  });
});

describe("las huellas de pocket", () => {
  const fresh = (s: Awaited<ReturnType<typeof pocketScene>>): xdr.LedgerKey[] => {
    const args = s.net.invocations.find((c) => c.fn === "open")?.args ?? [];
    return [s.key("Pocket", args[1] as xdr.ScVal), s.key("Key", args[1] as xdr.ScVal, u32(0))];
  };

  it("cada función de su Wasm se simula o tiene su razón, y lo que escribe open es de sus clases", async () => {
    const s = await pocketScene();
    // Una vuelta para saber qué bolsillo abre, y otra con la huella que da la red.
    await s.report();
    s.footprints.set("open", { readOnly: [...s.base], readWrite: [...fresh(s), s.balance] });
    const { code, report } = await s.report();
    expect(code).toBe(EXIT.OK);
    expect(report.outcome).toBe("complete");
    expect(report.functions.map((f) => f.function).sort()).toEqual(POCKET_FUNCTIONS.map((f) => f.slice(0, f.indexOf("("))).sort());
    const of = (status: string): string[] => report.functions.filter((f) => f.status === status).map((f) => f.function);
    expect(of("checked")).toEqual(["config", "open", "upgrade", "version"]);
    expect(of("declared")).toEqual(["__constructor", "redeem", "refund", "status"]);
    const open = report.functions.find((f) => f.function === "open");
    expect(open?.keys?.map((k) => [k.label.replace(/[0-9a-f]{64}/, "…"), k.access, k.kind])).toEqual([
      ["pocket instance", "readOnly", "enumerated"],
      ["pocket wasm", "readOnly", "enumerated"],
      ["pocket Pocket(…)", "readWrite", "may-archive"],
      ["pocket Key(…, 0)", "readWrite", "may-archive"],
      [`asset Balance(${s.ids.pocket})`, "readWrite", "enumerated"],
    ]);
  });

  it("open se simula con lo que acepta el contrato: paga el emisor del activo, una llave P-256 y plazos que caben", async () => {
    const s = await pocketScene();
    const { report } = await s.report();
    const [payer, id, keys, cap, validUntil, redeemUntil] = s.net.invocations.find((c) => c.fn === "open")?.args ?? [];
    expect(payer?.type === "scvAddress" && Address.fromScAddress(payer.address).toString()).toBe(s.issuer);
    expect(id?.type === "scvBytes" && id.bytes.value.length).toBe(32);
    const key = keys?.type === "scvVec" ? (keys.vec ?? []) : [];
    expect(key).toHaveLength(1);
    expect(key[0]?.type === "scvBytes" && Buffer.from(key[0].bytes.value).toString("hex")).toMatch(/^04[0-9a-f]{128}$/);
    expect(cap?.type === "scvI128" && cap.i128.lo).toBe(10_000_000n);
    expect([validUntil?.type === "scvU32" && validUntil.u32, redeemUntil?.type === "scvU32" && redeemUntil.u32]).toEqual([s.net.latestLedger + DAY, s.net.latestLedger + 3 * DAY]);
    // En el informe, los bytes van en hexadecimal, también dentro de una lista.
    expect(report.functions.find((f) => f.function === "open")?.args?.[2]).toMatch(/^public_keys=\[04[0-9a-f]{128}\]$/);
  });

  it("una clave de una clase que el manifiesto no tiene es un hallazgo", async () => {
    const s = await pocketScene();
    s.footprints.set("open", { readOnly: s.base, readWrite: [s.key("Receipt", bytes32(s.pocketId))] });
    const { code, report } = await s.report();
    expect(code).toBe(EXIT.BELOW_THRESHOLD);
    expect(report.findings.map((f) => [`${f.contract}.${f.function}`, f.label, f.kind])).toEqual([["pocket.open", `pocket Receipt(${s.pocketId})`, "unknown"]]);
  });

  it("una función nueva de pocket sin caso ni razón falla", async () => {
    const s = await pocketScene({ functions: [...POCKET_FUNCTIONS, "extend(pocket_id: BytesN<32>)"] });
    const { code, report } = await s.report();
    expect(code).toBe(EXIT.BELOW_THRESHOLD);
    expect(report.functions.find((f) => f.function === "extend")).toMatchObject({ status: "no-case", reason: "sin caso ni razón" });
  });
});

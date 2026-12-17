import { createHash } from "node:crypto";
import { describe, expect, it } from "vitest";
import { checkClaims, checkRelease, checkRun, checkTransactions } from "../src/remote.ts";
import { fakeFetch, SHA } from "./helpers/index.ts";

const repo = "JuanWimmin/raiz-relayer";
const API = `https://api.github.com/repos/${repo}`;

describe("un run de GitHub Actions", () => {
  const run = { status: "completed", conclusion: "success", head_sha: SHA, path: ".github/workflows/ci.yml", html_url: "https://github.com/x" };
  const jobs = { jobs: [{ name: "typecheck + test", conclusion: "success" }, { name: "saltado", conclusion: "skipped" }] };
  const check = (answer: object, names: string[] = [], workflow = "ci.yml") =>
    checkRun({ repo, id: "7", workflow, commit: SHA, jobs: names }, fakeFetch({ [`${API}/actions/runs/7`]: answer, [`${API}/actions/runs/7/jobs?per_page=100`]: jobs }));

  it("vale si está en verde, es de ese workflow y de ese commit", async () => {
    expect(await check(run)).toContain("ci.yml en verde sobre aaaaaaa");
    expect(await check({ ...run, path: ".github/workflows/ci.yml@refs/heads/main" }, ["typecheck + test"])).toContain("typecheck + test");
  });

  it("no vale si falló, si sigue corriendo, si es de otro workflow o de otro commit", async () => {
    await expect(check({ ...run, conclusion: "failure" })).rejects.toThrow("no está en verde: failure");
    await expect(check({ ...run, status: "in_progress", conclusion: null })).rejects.toThrow("no está en verde: in_progress");
    await expect(check(run, [], "compose-boot.yml")).rejects.toThrow("es de .github/workflows/ci.yml, no de compose-boot.yml");
    await expect(check({ ...run, head_sha: "b".repeat(40) })).rejects.toThrow("es del commit b");
  });

  it("un trabajo saltado o que no existe no comprobó nada", async () => {
    await expect(check(run, ["saltado"])).rejects.toThrow('"saltado" terminó en skipped');
    await expect(check(run, ["a11y"])).rejects.toThrow('"a11y" no existe');
  });
});

describe("un Release", () => {
  const apk = Buffer.from("un apk");
  const sum = createHash("sha256").update(apk).digest("hex");
  const url = (name: string) => `https://github.com/${repo}/releases/download/v0.5.0/${name}`;
  const release = (change: object = {}, names = ["raiz.apk", "raiz.apk.sha256"]) => ({
    draft: false,
    immutable: true,
    assets: names.map((name) => ({ name, browser_download_url: url(name) })),
    ...change,
  });
  const check = (answer: object, list = `${sum}  raiz.apk\n`) =>
    checkRelease({ repo, tag: "v0.5.0" }, fakeFetch({ [`${API}/releases/tags/v0.5.0`]: answer, [url("raiz.apk")]: apk, [url("raiz.apk.sha256")]: list, [url("SHA256SUMS")]: list }));

  it("vale si es inmutable y cada adjunto tiene el SHA-256 que publica", async () => {
    expect(await check(release())).toContain("1 SHA-256 recalculados y coinciden");
    expect(await check(release({}, ["raiz.apk", "SHA256SUMS"]), `${sum} *raiz.apk\r\n`)).toContain("1 SHA-256");
  });

  it("no vale si es un borrador, si se puede cambiar, si no publica sumas o si una no es la del adjunto", async () => {
    await expect(check(release({ draft: true }))).rejects.toThrow("es un borrador");
    await expect(check(release({ immutable: false }))).rejects.toThrow("no es inmutable");
    await expect(check(release({}, ["raiz.apk"]))).rejects.toThrow("no publica ningún SHA-256");
    await expect(check(release(), `${"0".repeat(64)}  raiz.apk\n`)).rejects.toThrow("el SHA-256 de raiz.apk es");
    await expect(check(release(), `${sum}  otro.apk\n`)).rejects.toThrow("no tiene el adjunto otro.apk");
    await expect(check(release(), "hola\n")).rejects.toThrow("no es de sha256sum");
    await expect(check(release(), "\n")).rejects.toThrow("no nombran ningún adjunto");
  });

  it("un tag sin Release no vale", async () => {
    await expect(checkRelease({ repo, tag: "v9.9.9" }, fakeFetch({}))).rejects.toThrow("no existe (404)");
  });
});

describe("el informe de afirmaciones", () => {
  const asset = `https://github.com/${repo}/releases/download/v0.4.0/claims-report.json`;
  const passed = (id: string) => ({ id, status: "passed", tests: [{ name: `[${id}] un test`, status: "passed" }] });
  const check = (report: object) =>
    checkClaims(
      { repo, tag: "v0.4.0", commit: SHA },
      fakeFetch({
        [`${API}/releases/tags/v0.4.0`]: { draft: false, assets: [{ name: "claims-report.json", browser_download_url: asset }] },
        [asset]: JSON.stringify({ ok: true, commit: SHA, claims: [passed("TM-INV-01"), passed("TM-DUR-01")], ...report }),
        [`https://raw.githubusercontent.com/${repo}/${SHA}/docs/threat-model.claims.json`]: { claims: [{ id: "TM-INV-01" }, { id: "TM-DUR-01" }] },
      }),
    );

  it("vale si respalda cada afirmación del modelo de ese commit", async () => {
    expect(await check({})).toContain("2 afirmaciones");
  });

  it("no vale si falta una, si la respalda un test que no pasa o ninguno, o si es de otro commit", async () => {
    await expect(check({ claims: [passed("TM-INV-01")] })).rejects.toThrow("no trae la afirmación TM-DUR-01");
    await expect(check({ claims: [passed("TM-INV-01"), { ...passed("TM-DUR-01"), tests: [] }] })).rejects.toThrow("TM-DUR-01 no la respalda");
    await expect(check({ claims: [passed("TM-INV-01"), { ...passed("TM-DUR-01"), tests: [{ name: "x", status: "failed" }] }] })).rejects.toThrow("TM-DUR-01 no la respalda");
    await expect(check({ commit: "b".repeat(40) })).rejects.toThrow("es del commit b");
    await expect(check({ ok: false })).rejects.toThrow("no está en verde");
  });
});

describe("las transacciones", () => {
  const hash = "c".repeat(64);
  const url = `https://horizon-testnet.stellar.org/transactions/${hash}`;

  it("valen si se aplicaron", async () => {
    expect(await checkTransactions([hash], fakeFetch({ [url]: { hash, successful: true } }))).toBe("1 transacción aplicada en testnet");
    await expect(checkTransactions([hash], fakeFetch({ [url]: { hash, successful: false } }))).rejects.toThrow("no se aplicó");
    await expect(checkTransactions([hash], fakeFetch({}))).rejects.toThrow("no existe (404)");
  });

  it("el token de GitHub solo va a la API de GitHub", async () => {
    const network = fakeFetch({ [url]: { hash, successful: true }, [`${API}/actions/runs/7`]: 404 });
    await checkTransactions([hash], { ...network, token: "secreto" });
    await checkRun({ repo, id: "7", workflow: "ci.yml", commit: SHA, jobs: [] }, { ...network, token: "secreto" }).catch(() => {});
    expect(network.seen).toEqual([
      { url, authorization: null },
      { url: `${API}/actions/runs/7`, authorization: "Bearer secreto" },
    ]);
  });
});

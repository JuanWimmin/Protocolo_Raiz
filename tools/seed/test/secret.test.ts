/**
 * La clave secreta de la llave registry no sale de la memoria del proceso: ni en la salida, ni en
 * la evidencia, ni en lo que recibe el relayer. Tampoco cuando está mal escrita, cuando se pone
 * donde va el id de la llave o cuando llega como argumento suelto. Se busca entera, a trozos de
 * 10 caracteres y como semilla en bruto (hex y base64).
 *
 * Cada clave es de usar y tirar: `Keypair.random()`, en memoria.
 */
import { execFile } from "node:child_process";
import { readFile } from "node:fs/promises";
import { promisify } from "node:util";
import { Keypair } from "@stellar/stellar-sdk";
import { afterEach, describe, expect, it } from "vitest";
import { cleanup, evidenceFiles, scenario, SEED_DIR } from "./helpers/scenario.ts";

afterEach(cleanup);

const run = promisify(execFile);

function secretForms(keypair: Keypair): string[] {
  const secret = keypair.secret();
  const raw = Buffer.from(keypair.rawSecretKey());
  const forms = [secret, raw.toString("hex"), raw.toString("base64"), raw.toString("base64url")];
  for (let i = 0; i + 10 <= secret.length; i++) forms.push(secret.slice(i, i + 10));
  return forms;
}

function expectNoSecret(text: string, keypair: Keypair, where: string): void {
  for (const form of secretForms(keypair)) expect(text.includes(form), `${where} lleva un trozo de la clave secreta`).toBe(false);
}

describe("la clave secreta", () => {
  it("no sale en la salida, ni en la evidencia, ni en lo que recibe el relayer en una pasada entera", async () => {
    const s = await scenario();
    s.relayer.timeouts.set("GD6D5PP4SOOR3KXPJJVMV3SMCSQ75KE244NB6H3OCKAZ3LK3TK2X2RBH", 1);
    const r = await s.run();
    expect(r.code).toBe(0);
    expectNoSecret(r.all, s.keypair, "la salida");
    for (const file of await evidenceFiles(s.out)) expectNoSecret(await readFile(file, "utf8"), s.keypair, file);
    const received = s.relayer.requests.map((q) => `${q.method} ${q.path}\n${JSON.stringify(q.headers)}\n${q.body}`).join("\n");
    expectNoSecret(received, s.keypair, "lo que recibió el relayer");

    // Y tampoco en un --dry-run con la clave puesta.
    const dry = await s.run(["--dry-run"]);
    expect(dry.code).toBe(0);
    expectNoSecret(dry.all, s.keypair, "la salida de --dry-run");
  });

  it("mal escrita, puesta donde va el id de la llave o pasada como argumento suelto: sale con 2 y no la repite", async () => {
    const s = await scenario();
    const secret = s.keypair.secret();
    const mangled = `${secret.slice(0, 20)}${secret[20] === "A" ? "B" : "A"}${secret.slice(21)}`;
    const cases: { env?: Record<string, string>; extra?: string[] }[] = [
      { env: { RAIZ_REGISTRY_SECRET: mangled } },
      { env: { RAIZ_REGISTRY_SECRET: `${secret}x` } },
      { env: { RAIZ_REGISTRY_KEY_ID: secret } },
      { env: { RAIZ_REGISTRY_KEY_ID: ` ${secret}\n` } },
      { env: { RAIZ_RELAYER_URL: `${s.relayer.url}/${secret}` } },
      { env: { RAIZ_RELAYER_URL: `https://${secret}@relayer.example` } },
      { extra: [secret] },
      { extra: [`--${secret}`] },
      { extra: ["--consent", secret] },
    ];
    for (const c of cases) {
      const r = await s.run(c.extra ?? [], c.env ?? {});
      expect(r.code, JSON.stringify(Object.keys(c.env ?? {}))).toBe(2);
      expect(r.err).toMatch(/^error \(USAGE\)/);
      expectNoSecret(r.all, s.keypair, "un error de uso");
      if (c.env?.RAIZ_REGISTRY_SECRET === mangled) {
        for (let i = 0; i + 10 <= mangled.length; i++) expect(r.all.includes(mangled.slice(i, i + 10))).toBe(false);
      }
    }
    expect(s.relayer.requests).toHaveLength(0);
  });

  it("como proceso aparte (node src/cli.ts), con la clave en el entorno, tampoco sale", async () => {
    const s = await scenario();
    const env: Record<string, string> = {};
    for (const [k, v] of Object.entries(process.env)) if (v !== undefined && !k.startsWith("RAIZ_")) env[k] = v;
    Object.assign(env, s.env);
    const child = await run(process.execPath, ["src/cli.ts", ...s.args()], { cwd: SEED_DIR, env, timeout: 60_000 });
    expect(child.stdout).toContain("comercios: 9 registrados, 0 ya estaban, 0 faltan");
    expectNoSecret(`${child.stdout}\n${child.stderr}`, s.keypair, "la salida del proceso");
    for (const file of await evidenceFiles(s.out)) expectNoSecret(await readFile(file, "utf8"), s.keypair, file);

    // Con un error de uso, el proceso sale con 2 y tampoco la repite.
    const failed = await run(process.execPath, ["src/cli.ts", ...s.args([s.keypair.secret()])], { cwd: SEED_DIR, env, timeout: 60_000 }).then(
      () => ({ code: 0, stdout: "", stderr: "" }),
      (e: { code: number; stdout: string; stderr: string }) => e,
    );
    expect(failed.code).toBe(2);
    expectNoSecret(`${failed.stdout}\n${failed.stderr}`, s.keypair, "la salida del proceso con un error de uso");
  });
});

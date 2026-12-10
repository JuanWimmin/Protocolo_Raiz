// La clave del operador solo entra por OPERATOR_SECRET y no sale por ningún sitio: ni en los
// archivos escritos, ni en la salida estándar o de errores, ni entera ni a trozos, tampoco cuando
// el despliegue falla a mitad. Lo mismo para las claves de las cuentas de un solo uso.
import { spawnSync } from "node:child_process";
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { afterAll, describe, expect, it } from "vitest";
import { Keypair } from "@stellar/stellar-sdk";
import { main } from "../src/main.ts";
import { TEST_COMMAND, TEST_IMAGE, allFiles, cleanTemps, makeScenario, type Scenario } from "./support/scenario.ts";

afterAll(cleanTemps);

const OPERATOR = Keypair.fromRawEd25519Seed(createHash("sha256").update("raiz/test/operador").digest());
const SECRET = OPERATOR.secret();
const TOOL_DIR = fileURLToPath(new URL("..", import.meta.url));

/** Formas en que una clave podría filtrarse: entera, en trozos de 10 caracteres, o su semilla en hex o base64. */
function needles(kp: Keypair): string[] {
  const secret = kp.secret();
  const seed = Buffer.from(kp.rawSecretKey());
  const pieces: string[] = [];
  for (let i = 0; i + 10 <= secret.length; i++) pieces.push(secret.slice(i, i + 10));
  return [secret, ...pieces, seed.toString("hex"), seed.toString("base64")];
}

function findLeaks(where: string, text: string, kps: readonly Keypair[]): string[] {
  const found: string[] = [];
  for (const kp of kps) {
    for (const needle of needles(kp)) if (text.includes(needle)) found.push(`${where} contiene "${needle.slice(0, 4)}…" de una clave`);
  }
  return found;
}

function deployArgs(s: Scenario): string[] {
  return [
    "deploy",
    "--wasm-dir",
    s.wasmDir,
    "--admin",
    s.options.admin,
    "--release",
    s.options.release,
    "--commit",
    s.options.commit,
    "--build-image",
    TEST_IMAGE,
    "--cli-version",
    "30.0.1",
    "--build-command",
    TEST_COMMAND,
    "--out",
    s.outDir,
    "--key-classes",
    s.options.keyClassesPath,
  ];
}

async function runMain(s: Scenario, env: Record<string, string>, argv = deployArgs(s)) {
  const out: string[] = [];
  const err: string[] = [];
  const code = await main(argv, env, { out: (l) => out.push(l), err: (l) => err.push(l) }, {
    makeNetwork: () => s.fake,
    random: s.random,
    repoRoot: s.root,
  });
  return { code, out: out.join("\n"), err: err.join("\n") };
}

function scan(s: Scenario, outputs: Record<string, string>): string[] {
  const kps = [OPERATOR, ...s.created];
  const leaks: string[] = [];
  for (const file of allFiles(s.root)) leaks.push(...findLeaks(file, readFileSync(file).toString("latin1"), kps));
  for (const [where, text] of Object.entries(outputs)) leaks.push(...findLeaks(where, text, kps));
  leaks.push(...findLeaks("lo que vio la red", [...s.fake.log, ...s.fake.submittedEnvelopes, ...s.fake.faucetHandedOut].join("\n"), kps));
  return leaks;
}

describe("la clave del operador no se filtra", () => {
  it("en un despliegue completo: ni en los archivos, ni en la salida, ni en lo que recibe la red", async () => {
    const s = makeScenario({ operator: OPERATOR });
    const r = await runMain(s, { OPERATOR_SECRET: SECRET });
    expect(r.err).toBe("");
    expect(r.code).toBe(0);
    expect(r.out).toContain(`operador: ${OPERATOR.publicKey()}`);
    expect(s.created).toHaveLength(4);
    expect(allFiles(s.root).length).toBeGreaterThan(20);
    expect(scan(s, { stdout: r.out, stderr: r.err })).toEqual([]);
  });

  it("cuando el despliegue falla a mitad", async () => {
    const s = makeScenario({ operator: OPERATOR, fake: { failWhen: (call) => call.fn === "register_merchant" } });
    const r = await runMain(s, { OPERATOR_SECRET: SECRET });
    expect(r.code).toBe(1);
    expect(r.err).toContain('el despliegue se detuvo en "register-merchant-a"');
    expect(r.err).toContain(".deploy-parcial-");
    expect(scan(s, { stdout: r.out, stderr: r.err })).toEqual([]);
  });

  it("cuando la clave no es válida, el mensaje no la repite", async () => {
    const s = makeScenario();
    const bad = `${SECRET.slice(0, 40)}AAAAAAAAAAAAAAAA`;
    const r = await runMain(s, { OPERATOR_SECRET: bad });
    expect(r.code).toBe(2);
    expect(r.err).toBe("OPERATOR_SECRET no es una clave secreta de Stellar válida (S…)");
    expect(r.out + r.err).not.toContain(bad.slice(0, 10));
  });

  it("no se acepta por opción, y el mensaje no repite el valor", async () => {
    const s = makeScenario();
    const r = await runMain(s, {}, [...deployArgs(s), "--operator-secret", SECRET]);
    expect(r.code).toBe(2);
    expect(r.err).toContain("opción desconocida: --operator-secret");
    expect(r.err).toContain("falta OPERATOR_SECRET");
    expect(scan(s, { stdout: r.out, stderr: r.err })).toEqual([]);
    // Aunque se pegue en otra opción, ningún mensaje la repite.
    const pasted = await runMain(s, { OPERATOR_SECRET: SECRET }, deployArgs(s).map((a) => (a === s.options.admin ? SECRET : a)));
    expect(pasted.code).toBe(1);
    expect(pasted.err).toContain("--admin no es una dirección de cuenta (G…) válida");
    expect(scan(s, { stdout: pasted.out, stderr: pasted.err })).toEqual([]);
  });

  it("como proceso: node src/cli.ts deploy contra un RPC local cerrado falla sin escribir la clave", () => {
    const s = makeScenario({ operator: OPERATOR });
    const closed = "http://127.0.0.1:9";
    const run = spawnSync(
      process.execPath,
      [join("src", "cli.ts"), ...deployArgs(s), "--rpc-url", closed, "--friendbot-url", closed, "--blend-faucet-url", closed],
      { cwd: TOOL_DIR, env: { ...process.env, OPERATOR_SECRET: SECRET }, encoding: "utf8", timeout: 60_000 },
    );
    expect(run.status).toBe(1);
    expect(run.stderr).toContain('el despliegue se detuvo en "cuentas"');
    expect(scan(s, { stdout: run.stdout, stderr: run.stderr })).toEqual([]);
  });
});

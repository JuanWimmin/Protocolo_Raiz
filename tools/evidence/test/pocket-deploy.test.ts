import { createPublicKey, generateKeyPairSync, verify as verifySignature } from "node:crypto";
import { existsSync, mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { afterAll, describe, expect, it } from "vitest";
import { Keypair, xdr, type Transaction } from "@stellar/stellar-sdk";
import { main } from "../src/main.ts";
import { SubmitError, type Network, type TxOutcome } from "../src/network.ts";
import { POCKET_FUNCTIONS } from "../src/pocket/calls.ts";
import { checkPocketInputs, signEnvelope } from "../src/pocket/deploy.ts";
import { FreshNetwork, type Sleep } from "../src/pocket/fresh-network.ts";
import type { PocketManifest } from "../src/pocket/schema.ts";
import { verifyPocket } from "../src/pocket/verify.ts";
import { DeployStop } from "../src/session.ts";
import { editFile, type Wire } from "./support/edit.ts";
import { makePocketScenario, runPocketScenario, type PocketScenario } from "./support/pocket-scenario.ts";
import { TEST_COMMAND, TEST_IMAGE, allFiles, cleanTemps } from "./support/scenario.ts";
import { pocketWasm } from "./support/wasm.ts";

afterAll(cleanTemps);

async function stopped(run: Promise<PocketManifest>): Promise<DeployStop> {
  const error = await run.then(
    () => new Error("el despliegue no se detuvo"),
    (e: unknown) => e,
  );
  if (error instanceof DeployStop) return error;
  throw error;
}

/** El mismo escenario con otra red delante: cada test cambia el método que le interesa. */
const through = (s: PocketScenario, change: Partial<Network>): PocketScenario => {
  const network: Network = {
    simulate: (tx) => s.fake.simulate(tx),
    getLedgerEntries: (keys) => s.fake.getLedgerEntries(keys),
    submit: (tx) => s.fake.submit(tx),
    friendbot: (address) => s.fake.friendbot(address),
    faucet: (address) => s.fake.faucet(address),
    ...change,
  };
  return { ...s, deps: { ...s.deps, network } };
};

const submitted = (s: PocketScenario, from: number) => s.fake.log.slice(from).filter((l) => l.startsWith("submit ")).map((l) => l.slice("submit ".length));

const evidenceOf = (dir: string) => join(dir, "evidence", "s3", "d1");

describe("deploy-pocket contra la red falsa", () => {
  it("despliega, abre, cobra, espera al plazo, reembolsa y deja evidencia que verify-pocket da por buena", async () => {
    const s = await makePocketScenario();
    const before = s.fake.log.length;
    const m = await runPocketScenario(s);

    expect(submitted(s, before)).toEqual([
      "upload:pocket",
      "create:pocket",
      "classic:changeTrust,payment,changeTrust,payment",
      "invoke:pocket.open",
      "invoke:pocket.status",
      "invoke:pocket.redeem",
      "invoke:pocket.status",
      "invoke:pocket.refund",
      "invoke:pocket.status",
    ]);
    const files = readdirSync(evidenceOf(s.options.outDir)).sort();
    expect(files).toEqual([...m.transactions.map((t) => t.file), "REPORT.md", "manifest.json"]);
    expect(readdirSync(s.options.outDir).sort()).toEqual(["deployments.pocket.json", "evidence"]);

    // El Pool, el activo, el admin y el comercio son los de v2, y nada de v2 cambia.
    const v2 = JSON.parse(readFileSync(s.options.v2ManifestPath, "utf8"));
    expect([m.pool, m.rewards, m.admin, m.asset.contract, m.merchant.address]).toEqual([
      v2.contracts.pool.id,
      v2.contracts.rewards.id,
      v2.admin,
      v2.asset.contract,
      v2.seed.merchants[0].address,
    ]);
    // Quien cobra y pide el reembolso no es ni el pagador ni el comercio.
    expect([m.deployer, m.payer, m.collector]).toEqual(s.created.map((kp) => kp.publicKey()));
    expect(new Set([m.payer, m.collector, m.merchant.address]).size).toBe(3);

    expect(JSON.parse(readFileSync(join(s.options.outDir, "deployments.pocket.json"), "utf8"))).toEqual({
      schema: "raiz-pocket-deployment/1",
      network: "testnet",
      networkPassphrase: s.options.networkPassphrase,
      release: "v0.6.0-alpha.1",
      id: m.contract.id,
      wasmHash: m.contract.wasmSha256,
      pool: m.pool,
      asset: m.asset,
    });
    const verified = verifyPocket({
      evidenceDir: evidenceOf(s.options.outDir),
      deploymentPath: join(s.options.outDir, "deployments.pocket.json"),
      v2ManifestPath: s.options.v2ManifestPath,
      check: true,
    });
    expect(verified.status).toBe("ok");
  });

  it("no pide el reembolso hasta que el último ledger para cobrar ya pasó", async () => {
    const s = await makePocketScenario();
    const asked: number[] = [];
    const m = await runPocketScenario(
      through(s, {
        simulate: async (tx) => {
          if (s.fake.describe(tx).fn === "refund") asked.push(s.fake.ledger);
          return s.fake.simulate(tx);
        },
      }),
    );
    expect(asked[0]).toBe(m.pocket.redeemUntil + 1);
  });

  it("los montos son los de la especificación: tope con su aporte por llave, y vuelve lo que no se cobró", async () => {
    const s = await makePocketScenario();
    await runPocketScenario(s);
    const report = readFileSync(join(evidenceOf(s.options.outDir), "REPORT.md"), "utf8");
    // 2 × (20 + 0,4) = 40,8. Se cobran 12,3456789 y su aporte, 0,2469135.
    expect(report).toContain("| Pagador | 1 000,0000000 | 959,2000000 | −40,8000000 |");
    expect(report).toContain("| Contrato `pocket` | 40,8000000 | 28,2074076 | −12,5925924 |");
    expect(report).toContain("| Contrato `pocket` | 28,2074076 | 0,0000000 | −28,2074076 |");
    expect(report).toContain("| Pagador | 959,2000000 | 987,4074076 | +28,2074076 |");
  });
});

describe("deploy-pocket se detiene antes de enviar nada", () => {
  it("si las entradas no valen", async () => {
    const s = await makePocketScenario();
    rmSync(join(s.options.wasmDir, "pocket.wasm"));
    mkdirSync(evidenceOf(s.options.outDir), { recursive: true });
    const problems = checkPocketInputs({ ...s.options, network: "public", release: "0.6.0", commit: "abc" }).join("\n");
    for (const fragment of ["--network ", "--release ", "--commit ", "falta pocket.wasm", "ya existe evidence/s3/d1"]) expect(problems).toContain(fragment);
    const before = s.fake.log.length;
    expect((await stopped(runPocketScenario(s))).step).toBe("entradas");
    expect(s.fake.log).toHaveLength(before);
  });

  it("si la release es la del despliegue de v2: con las dos iguales, ninguna se podría etiquetar", async () => {
    const s = await makePocketScenario();
    const before = s.fake.log.length;
    const stop = await stopped(runPocketScenario({ ...s, options: { ...s.options, release: "v0.5.0-alpha.1" } }));
    expect(stop.step).toBe("entradas");
    expect(stop.reason).toBe("--release: v0.5.0-alpha.1 es la del despliegue de v2 (manifest.json), y cada despliegue lleva su propio tag");
    expect(s.fake.log).toHaveLength(before);
  });

  it("si el Wasm no tiene las funciones que va a llamar", async () => {
    const { signature: _, ...rest } = Object.fromEntries(POCKET_FUNCTIONS["redeem"]!.map((arg) => [arg.name, arg]));
    const s = await makePocketScenario({}, pocketWasm({ ...POCKET_FUNCTIONS, redeem: Object.values(rest) }));
    const stop = await stopped(runPocketScenario(s));
    expect(stop.step).toBe("interfaz");
    expect(stop.reason).toContain("redeem");
  });

  it("si el comercio de v2 ya no está en el Pool", async () => {
    const s = await makePocketScenario();
    editFile(s.options.v2ManifestPath, (m) => {
      (m["seed"] as { merchants: Array<{ address: string }> }).merchants[0]!.address = Keypair.random().publicKey();
    });
    const stop = await stopped(runPocketScenario(s));
    expect(stop.step).toBe("comercio de v2");
    expect(stop.reason).toContain("comercio no registrado");
    expect(s.fake.log.some((l) => l === "submit upload:pocket")).toBe(false);
  });

  it("si el comercio de v2 está ahora en otro territorio", async () => {
    const s = await makePocketScenario();
    const other = "0".repeat(64);
    editFile(s.options.v2ManifestPath, (m) => ((m["seed"] as { territory: { id: string } }).territory.id = other));
    const stop = await stopped(runPocketScenario(s));
    expect(stop.step).toBe("comercio de v2");
    expect(stop.reason).toContain(`y el manifiesto de v2 dice ${other}`);
  });
});

describe("deploy-pocket se detiene a mitad y no deja nada en su sitio", () => {
  async function stopsAt(s: PocketScenario, step: string, reason: string): Promise<void> {
    const stop = await stopped(runPocketScenario(s));
    expect([stop.step, stop.reason]).toEqual([step, expect.stringContaining(reason)]);
    expect(stop.partialDir).not.toBeNull();
    expect(existsSync(evidenceOf(s.options.outDir))).toBe(false);
    expect(existsSync(join(s.options.outDir, "deployments.pocket.json"))).toBe(false);
  }

  it("si config() no dice el admin, el Pool y el activo que tiene que decir", async () => {
    const s = await makePocketScenario({
      configOverride: (name, fields) => {
        if (name === "pocket") fields.set("contribution_bps", xdr.ScVal.scvU32(300));
      },
    });
    await stopsAt(s, "deploy-pocket", "config() devuelve");
  });

  it("si la simulación de una llamada no devuelve lo que dice la tabla: no llega a firmarla", async () => {
    const s = await makePocketScenario();
    const lying = through(s, {
      simulate: async (tx) => {
        const sim = await s.fake.simulate(tx);
        const isOpen = s.fake.describe(tx).fn === "open";
        return isOpen ? { ...sim, results: [{ ...sim.results![0]!, xdr: xdr.ScVal.scvU32(1).toXdr("base64") }] } : sim;
      },
    });
    await stopsAt(lying, "open-pocket", 'la simulación de open devuelve 1 y se espera "408000000"');
    expect(s.fake.log.some((l) => l === "submit invoke:pocket.open")).toBe(false);
  });

  it("si una transacción falla", async () => {
    const s = await makePocketScenario({ failWhen: (call) => call.contract === "pocket" && call.fn === "redeem" });
    await stopsAt(s, "redeem-envelope", "txFailed");
  });

  it("si la red no llega nunca al final del plazo", async () => {
    const s = await makePocketScenario();
    await stopsAt({ ...s, deps: { ...s.deps, sleep: async () => {} } }, "refund-pocket", "y el plazo termina en el");
  });

  it("si verify-pocket no da por buena la evidencia", async () => {
    const s = await makePocketScenario();
    const altered = through(s, {
      submit: async (tx) => {
        const outcome = await s.fake.submit(tx);
        if (s.fake.describe(tx).fn !== "redeem") return outcome;
        const meta = xdr.TransactionMeta.fromXdr(outcome.resultMetaXdr, "base64").toXdrObject() as Wire;
        meta.v4.sorobanMeta.returnValue = xdr.ScVal.scvVoid().toXdrObject();
        return { ...outcome, resultMetaXdr: xdr.TransactionMeta.fromXdrObject(meta).toXdr("base64") };
      },
    });
    await stopsAt(altered, "verificación", "redeem devolvió null y tiene que devolver");
  });

  it("si aparece deployments.pocket.json mientras corre: no lo pisa", async () => {
    const s: PocketScenario = await makePocketScenario({
      afterSubmit: (call) => {
        if (call.fn === "refund") writeFileSync(join(s.options.outDir, "deployments.pocket.json"), "{}\n");
      },
    });
    const stop = await stopped(runPocketScenario(s));
    expect(stop.reason).toContain("ya existe deployments.pocket.json");
    expect(readFileSync(join(s.options.outDir, "deployments.pocket.json"), "utf8")).toBe("{}\n");
    expect(existsSync(evidenceOf(s.options.outDir))).toBe(false);
  });
});

describe("un RPC con nodos atrasados y cortes", () => {
  /** Una red que contesta lo que dice la lista: el ledger en el que va o un fallo. Lo último se repite. */
  const at = (answers: Array<number | Error>) => {
    const slept: number[] = [];
    const sleep: Sleep = async (ms) => void slept.push(ms);
    const next = async () => {
      const answer = answers.length > 1 ? answers.shift()! : answers[0]!;
      if (answer instanceof Error) throw answer;
      return answer;
    };
    const inner = {
      getLedgerEntries: async () => ({ latestLedger: await next(), entries: [] }),
      submit: async () => ({ ledger: await next() }) as TxOutcome,
    } as unknown as Network;
    return { network: new FreshNetwork(inner, sleep), slept, left: answers };
  };
  const tx = null as unknown as Transaction;

  it("repite la lectura hasta que contesta uno al día", async () => {
    const { network, slept } = at([10, 9, 8, 10, 11]);
    expect((await network.getLedgerEntries([])).latestLedger).toBe(10);
    expect((await network.getLedgerEntries([])).latestLedger).toBe(10);
    expect(slept).toHaveLength(2);
    expect((await network.getLedgerEntries([])).latestLedger).toBe(11);
  });

  it("tras un envío, no lee en un nodo que no lo ha visto", async () => {
    const { network, slept } = at([10, 9, 10]);
    await network.submit(tx);
    expect((await network.getLedgerEntries([])).latestLedger).toBe(10);
    expect(slept).toHaveLength(1);
  });

  it("se rinde si ninguno lo está", async () => {
    const { network } = at([10, 9]);
    await network.getLedgerEntries([]);
    await expect(network.getLedgerEntries([])).rejects.toThrow("el RPC sigue en el ledger 9 y ya se vio el 10");
  });

  it("una lectura que falla se repite; si fallan todas, dice por qué", async () => {
    const once = at([new Error("503"), 10]);
    expect((await once.network.getLedgerEntries([])).latestLedger).toBe(10);
    expect(once.slept).toHaveLength(1);
    await expect(at([new Error("503")]).network.getLedgerEntries([])).rejects.toThrow("el RPC no contesta: 503");
  });

  it("si la simulación falla sin decir su ledger, da su motivo", async () => {
    const inner = { ...at([10]).network, getLedgerEntries: async () => ({ latestLedger: 10, entries: [] }), simulate: async () => ({ error: "no se entiende", latestLedger: 0 }) };
    const network = new FreshNetwork(inner as unknown as Network, async () => {});
    await network.getLedgerEntries([]);
    await expect(network.simulate(tx)).rejects.toThrow("la simulación falló: no se entiende");
  });

  it.each(["TRY_AGAIN_LATER", "txBadSeq", "txNoAccount"])("reenvía hasta cinco veces lo que la red no llegó a aceptar: %s", async (code) => {
    const refused = new SubmitError("rechazada", code, "");
    const fifth = at([refused, refused, refused, refused, 10]);
    expect((await fifth.network.submit(tx)).ledger).toBe(10);
    expect(fifth.slept).toHaveLength(4);
    await expect(at([refused, refused, refused, refused, refused, 10]).network.submit(tx)).rejects.toBe(refused);
  });

  it.each(["SIN_RESPUESTA", "SIN_CONFIRMAR", "txInsufficientBalance"])("no reenvía lo que pudo entrar ni lo que no tiene arreglo: %s", async (code) => {
    const { network, left } = at([new SubmitError("no", code, ""), 10]);
    await expect(network.submit(tx)).rejects.toThrow("no");
    expect(left).toEqual([10]);
  });

  it("un despliegue entero sale bien con lecturas atrasadas y con fallos, y si cada envío entra a la segunda", async () => {
    const s = await makePocketScenario();
    let [reads, sends, seen] = [0, 0, 0];
    const flaky = through(s, {
      getLedgerEntries: async (keys) => {
        reads++;
        if (reads % 3 === 0) throw new Error("503");
        if (reads % 3 === 1) return { latestLedger: seen - 1, entries: [] };
        const read = await s.fake.getLedgerEntries(keys);
        seen = read.latestLedger;
        return read;
      },
      submit: async (sent) => {
        if (sends++ % 2 === 0) throw new SubmitError("más tarde", "TRY_AGAIN_LATER", "");
        return s.fake.submit(sent);
      },
    });
    await expect(runPocketScenario(flaky)).resolves.toBeDefined();
  });

  it("friendbot espera a que el RPC vea la cuenta", async () => {
    const s = await makePocketScenario();
    let hidden = 3;
    const slow = through(s, {
      getLedgerEntries: async (keys) => {
        const read = await s.fake.getLedgerEntries(keys);
        return hidden-- > 0 ? { ...read, entries: [] } : read;
      },
    });
    const network = new FreshNetwork(slow.deps.network, async () => {});
    const account = Keypair.random().publicKey();
    await network.friendbot(account);
    expect(hidden).toBeLessThan(0);
  });
});

it("la firma del sobre vale y lleva siempre s en la mitad baja", () => {
  const { privateKey, publicKey } = generateKeyPairSync("ec", { namedCurve: "P-256" });
  const half = 0x7fffffff800000007fffffffffffffffde737d56d38bcf4279dce5617e3192a8n;
  for (let i = 0; i < 64; i++) {
    const message = Buffer.from(`sobre ${i}`);
    const signature = Buffer.from(signEnvelope(message, privateKey), "hex");
    expect(BigInt(`0x${signature.subarray(32).toString("hex")}`) <= half).toBe(true);
    expect(verifySignature("sha256", message, { key: createPublicKey(publicKey.export({ format: "pem", type: "spki" })), dsaEncoding: "ieee-p1363" }, signature)).toBe(true);
  }
});

describe("desde la línea de órdenes", () => {
  async function cli(s: PocketScenario, argv: readonly string[]) {
    const [out, err]: [string[], string[]] = [[], []];
    const code = await main(argv, {}, { out: (l) => out.push(l), err: (l) => err.push(l) }, {
      makeNetwork: () => s.fake,
      random: s.deps.random,
      sleep: s.deps.sleep,
      repoRoot: s.root,
    });
    return { code, out: out.join("\n"), err: err.join("\n") };
  }

  const args = (s: PocketScenario) => [
    "deploy-pocket",
    ...["--wasm-dir", s.options.wasmDir, "--release", s.options.release, "--commit", s.options.commit, "--build-image", TEST_IMAGE],
    ...["--cli-version", "30.0.1", "--build-command", TEST_COMMAND, "--out", s.options.outDir, "--v2-manifest", s.options.v2ManifestPath],
  ];

  it("no pide ninguna clave y no deja las de sus cuentas en ningún sitio", async () => {
    const s = await makePocketScenario();
    const r = await cli(s, args(s));
    expect([r.code, r.err]).toEqual([0, ""]);
    expect(s.created).toHaveLength(3);
    const seen = [r.out, ...allFiles(s.options.outDir).map((file) => readFileSync(file, "utf8")), ...s.fake.submittedEnvelopes].join("\n");
    for (const kp of s.created) for (const secret of [kp.secret(), Buffer.from(kp.rawSecretKey()).toString("hex")]) expect(seen).not.toContain(secret);
  });

  it("dice qué opciones faltan", async () => {
    const s = await makePocketScenario();
    const r = await cli(s, ["deploy-pocket", "--release", "v0.6.0-alpha.1", "--admin", "G"]);
    expect(r.code).toBe(2);
    expect(r.err).toContain("opción desconocida: --admin");
    for (const name of ["wasm-dir", "commit", "build-image", "cli-version", "build-command", "out"]) expect(r.err).toContain(`falta --${name}`);
  });

  it("si se detiene, dice dónde y deja lo escrito a un lado", async () => {
    const s = await makePocketScenario({ failWhen: (call) => call.contract === "pocket" && call.fn === "open" });
    const r = await cli(s, args(s));
    expect(r.code).toBe(1);
    expect(r.err).toContain('el despliegue se detuvo en "open-pocket"');
    expect(r.err).toContain("no es evidencia válida");
  });
});

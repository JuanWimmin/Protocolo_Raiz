import { createHash } from "node:crypto";
import { mkdir, readdir, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { type Operation, TransactionBuilder } from "@stellar/stellar-sdk";
import { afterEach, describe, expect, it } from "vitest";
import { canonicalJson } from "../src/canonical.ts";
import { EXIT, main } from "../src/cli.ts";
import { MAX_INCLUSION_FEE, plan } from "../src/plan.ts";
import { SIGNATURE_BYTES, TESTNET_PASSPHRASE } from "./helpers/fake-network.ts";
import { addr, bytes32, capture, DAY, removeTempDirs, scenario, type Scenario } from "./helpers/scenario.ts";

afterEach(removeTempDirs);

interface PlanEntry {
  contract: string;
  class: string;
  args: string[];
  key: string;
  status: string;
  action: string;
  size?: number;
  transaction?: number;
}
interface PlanTx {
  file: string;
  hash: string;
  sequence: string;
  entries: number;
  readBytes: number;
  signedBytes: number;
  fee: string;
  resourceFee: string;
}
interface PlanFile {
  schema: string;
  inclusionFee: number;
  planHash: string;
  ledger: number;
  validity: { maxLedger: number };
  target: { days: number; ledgers: number; simulatedExtendTo: number };
  entries: PlanEntry[];
  archived: PlanEntry[];
  transactions: PlanTx[];
  totals: Record<string, number | string>;
}

async function runPlan(s: Scenario, out: string, targetDays = 120, extra: string[] = []) {
  const t = capture();
  const code = await main(["plan", ...s.common(), "--source", s.source, "--target-days", String(targetDays), "--out", out, ...extra], t.io, {
    createNetwork: () => s.net,
  });
  return { code, out: t.out.join("\n"), err: t.err.join("\n") };
}

async function readPlan(dir: string): Promise<PlanFile> {
  return JSON.parse(await readFile(join(dir, "plan.json"), "utf8")) as PlanFile;
}

async function files(dir: string): Promise<Record<string, string>> {
  const names = (await readdir(dir)).sort();
  return Object.fromEntries(await Promise.all(names.map(async (name) => [name, await readFile(join(dir, name), "utf8")] as const)));
}

const extended = (p: PlanFile): PlanEntry[] => p.entries.filter((e) => e.action === "extend");

describe("ttl plan", () => {
  it("es determinista: dos pasadas sobre el mismo ledger dan los mismos bytes", async () => {
    const s = await scenario();
    const a = join(s.dir, "a");
    const b = join(s.dir, "b");
    expect((await runPlan(s, a)).code).toBe(EXIT.OK);
    expect((await runPlan(s, b)).code).toBe(EXIT.OK);
    const first = await files(a);
    expect(Object.keys(first)).toEqual(["instructions.md", "plan.json", "tx-001.xdr"]);
    expect(await files(b)).toEqual(first);
  });

  it("plan.json es JSON canónico y su planHash es el SHA-256 del plan sin ese campo", async () => {
    const s = await scenario();
    const out = join(s.dir, "plan");
    await runPlan(s, out);
    const text = await readFile(join(out, "plan.json"), "utf8");
    const parsed = JSON.parse(text) as Record<string, unknown>;
    expect(text).toBe(canonicalJson(parsed));
    const { planHash, ...rest } = parsed;
    expect(planHash).toBe(createHash("sha256").update(JSON.stringify(sortDeep(rest))).digest("hex"));
  });

  it("extiende lo que debe vivir y está por debajo del objetivo, en una transacción sin firmar, con los recursos de la simulación", async () => {
    const s = await scenario();
    const out = join(s.dir, "plan");
    const r = await runPlan(s, out, 120);
    expect(r.code).toBe(EXIT.OK);
    const p = await readPlan(out);
    expect(p.schema).toBe("raiz-ttl-plan/1");
    expect(p.ledger).toBe(s.net.latestLedger);
    expect(p.target).toEqual({ days: 120, ledgers: 120 * DAY, simulatedExtendTo: 120 * DAY + 720 });
    expect(p.validity).toEqual({ maxLedger: s.net.latestLedger + 721 });
    // Los datos (TTL de 100 días) se extienden; las instancias y los Wasm (150 días) ya cubren el objetivo.
    expect(extended(p)).toHaveLength(26);
    expect(extended(p).every((e) => !["instance", "wasm"].includes(e.class))).toBe(true);
    expect(p.entries.filter((e) => e.action === "covered").map((e) => e.class).sort()).toEqual([...Array(5).fill("instance"), ...Array(5).fill("wasm")]);
    expect(p.entries.filter((e) => e.action === "absent")).toHaveLength(8);
    expect(p.archived).toEqual([]);

    const [tx] = p.transactions as [PlanTx];
    const xdrText = (await readFile(join(out, tx.file), "utf8")).trim();
    const built = TransactionBuilder.fromXDR(xdrText, TESTNET_PASSPHRASE);
    if (!("operations" in built) || !("sequence" in built)) throw new Error("no es una transacción");
    expect(built.signatures).toHaveLength(0);
    expect(built.source).toBe(s.source);
    expect(built.sequence).toBe(String(s.sourceSequence + 1n));
    expect(built.operations).toHaveLength(1);
    const op = built.operations[0] as Operation.ExtendFootprintTTL;
    expect(op.type).toBe("extendFootprintTtl");
    expect(op.extendTo).toBe(120 * DAY);
    expect(built.ledgerBounds).toEqual({ minLedger: 0, maxLedger: s.net.latestLedger + 721 });
    expect(built.timeBounds).toEqual({ minTime: "0", maxTime: "0" });
    const envelope = built.toEnvelope();
    const ext = envelope.type === "envelopeTypeTx" ? envelope.v1.tx.ext : undefined;
    if (ext?.type !== "sorobanData") throw new Error("sin datos de Soroban");
    const footprint = ext.sorobanData.resources.footprint.readOnly.map((k) => k.toXdr("base64"));
    expect(footprint).toEqual(extended(p).map((e) => e.key));
    expect(ext.sorobanData.resources.footprint.readWrite).toHaveLength(0);
    // La comisión de recursos es la de simular la extensión hasta el objetivo más la validez del plan.
    const lastExtension = s.net.extensions.at(-1);
    expect(lastExtension?.extendTo).toBe(120 * DAY + 720);
    expect(built.fee).toBe(String(100n + BigInt(tx.resourceFee)));
    expect(ext.sorobanData.resourceFee.toString()).toBe(tx.resourceFee);
    expect(tx.hash).toBe(Buffer.from(built.hash()).toString("hex"));
    expect(tx.signedBytes).toBe(Buffer.from(xdrText, "base64").length + SIGNATURE_BYTES);

    const instructions = await readFile(join(out, "instructions.md"), "utf8");
    expect(instructions).toContain("# Plan de TTL");
    expect(instructions).toContain(`Cuenta que paga: ${s.source}`);
    expect(instructions).toContain("tx-001.xdr");
    expect(instructions).toContain(`antes del ledger ${s.net.latestLedger + 721}`);
  });

  it("trocea en el borde de cada tope de la red", async () => {
    const s = await scenario();
    const base = await readPlan(await planInto(s, "base"));
    const n = extended(base).length;
    const readBytes = extended(base).reduce((sum, e) => sum + (e.size ?? 0), 0);
    const [only] = base.transactions as [PlanTx];
    expect(only.entries).toBe(n);
    expect(only.readBytes).toBe(readBytes);

    const cases: [string, (limit: number) => void, number][] = [
      ["txMaxFootprintEntries", (v) => (s.net.limits.txMaxFootprintEntries = v), n],
      ["txMaxDiskReadEntries", (v) => (s.net.limits.txMaxDiskReadEntries = v), n],
      ["txMaxDiskReadBytes", (v) => (s.net.limits.txMaxDiskReadBytes = v), readBytes],
      ["txMaxSizeBytes", (v) => (s.net.limits.txMaxSizeBytes = v), only.signedBytes],
    ];
    for (const [limit, set, edge] of cases) {
      const saved = { ...s.net.limits };
      set(edge);
      const fits = await readPlan(await planInto(s, `${limit}-justo`));
      expect(fits.transactions.map((t) => t.entries), limit).toEqual([n]);
      set(edge - 1);
      const split = await readPlan(await planInto(s, `${limit}-menos-uno`));
      expect(split.transactions.length, limit).toBe(2);
      expect(split.transactions.reduce((sum, t) => sum + t.entries, 0), limit).toBe(n);
      expect(extended(split).map((e) => e.key), limit).toEqual(extended(fits).map((e) => e.key));
      s.net.limits = saved;
    }
  });

  it("parte una transacción cuya comisión no cabe en un u32", async () => {
    const s = await scenario();
    s.net.rentPerByteLedger = 10;
    const p = await readPlan(await planInto(s, "caro"));
    expect(p.transactions.length).toBeGreaterThan(1);
    for (const t of p.transactions) expect(BigInt(t.fee) <= 4_294_967_295n).toBe(true);
    expect(p.transactions.reduce((sum, t) => sum + t.entries, 0)).toBe(26);
    // Las secuencias van seguidas.
    expect(p.transactions.map((t) => BigInt(t.sequence))).toEqual(p.transactions.map((_, i) => s.sourceSequence + 1n + BigInt(i)));
  });

  it("lo archivado se reporta con su clase y su tamaño, no se extiende, el plan sale completo para el resto y la salida es 3", async () => {
    const s = await scenario();
    const merchant = s.key("pool", "Merchant", addr(s.merchants[1]));
    const territory = s.key("pool", "Territory", bytes32(s.territories[1]));
    s.net.setLiveUntil(merchant, s.net.latestLedger - 5);
    s.net.setLiveUntil(territory, 0, { evicted: true });
    const out = join(s.dir, "plan");
    const r = await runPlan(s, out);
    expect(r.code).toBe(EXIT.ARCHIVED);
    expect(r.err).toContain("2 entradas que deben vivir están archivadas: quedan fuera del plan, que no restaura");
    expect(r.err).toContain(`pool Merchant(${s.merchants[1]})`);
    const p = await readPlan(out);
    expect(p.archived.map((e) => [e.contract, e.class, e.args, typeof e.size])).toEqual([
      ["pool", "Territory", [s.territories[1]], "number"],
      ["pool", "Merchant", [s.merchants[1]], "number"],
    ]);
    const footprints = s.net.extensions.flatMap((x) => x.keys);
    expect(footprints).not.toContain(merchant.toXdr("base64"));
    expect(footprints).not.toContain(territory.toXdr("base64"));
    expect(extended(p)).toHaveLength(24);
    const instructions = await readFile(join(out, "instructions.md"), "utf8");
    expect(instructions).toContain("## Archivadas: quedan fuera");
    expect(instructions).toContain(`pool Merchant(${s.merchants[1]})`);
  });

  it("un fallo a mitad no deja ningún archivo", async () => {
    const s = await scenario();
    s.net.limits.txMaxFootprintEntries = 10;
    s.net.failWhen = (method, n) => (method === "simulateTransaction" && n === 5 + 2 ? { code: -32603, message: "caído a mitad" } : undefined);
    const before = (await readdir(s.dir)).sort();
    const r = await runPlan(s, join(s.dir, "plan"));
    expect(r.code).toBe(EXIT.FAILURE);
    expect(r.err).toContain("caído a mitad");
    expect((await readdir(s.dir)).sort()).toEqual(before);
  });

  it("un fallo al escribir tampoco deja nada", async () => {
    const s = await scenario();
    const before = (await readdir(s.dir)).sort();
    const failing = plan({
      manifestPath: s.manifestPath,
      deploymentsPath: s.deploymentsPath,
      lists: { credentials: s.listPath },
      source: s.source,
      targetDays: 120,
      out: join(s.dir, "deep", "plan"),
      net: s.net,
      hooks: {
        beforeRename: () => {
          throw new Error("disco lleno");
        },
      },
    });
    await expect(failing).rejects.toThrow("disco lleno");
    expect((await readdir(s.dir)).sort()).toEqual(before);
  });

  it("no sobrescribe una carpeta con contenido", async () => {
    const s = await scenario();
    const out = join(s.dir, "plan");
    await mkdir(out);
    await writeFile(join(out, "otro.txt"), "no tocar", "utf8");
    const r = await runPlan(s, out);
    expect(r.code).toBe(EXIT.FAILURE);
    expect(r.err).toContain("ya tiene contenido");
    expect(await readdir(out)).toEqual(["otro.txt"]);
  });

  it("--inclusion-fee: la comisión de inclusión, 100 por defecto, desde 100 y con tope", async () => {
    const s = await scenario();
    const out = join(s.dir, "caro");
    expect((await runPlan(s, out, 120, ["--inclusion-fee", "5000"])).code).toBe(EXIT.OK);
    const p = await readPlan(out);
    expect(p.inclusionFee).toBe(5000);
    const [tx] = p.transactions as [PlanTx];
    expect(tx.fee).toBe(String(5000n + BigInt(tx.resourceFee)));
    const built = TransactionBuilder.fromXDR((await readFile(join(out, tx.file), "utf8")).trim(), TESTNET_PASSPHRASE);
    expect(built.fee).toBe(tx.fee);
    expect(await readFile(join(out, "instructions.md"), "utf8")).toContain("Comisión de inclusión: 5000 stroops por transacción");
    for (const bad of ["99", String(MAX_INCLUSION_FEE + 1), "1e3", "100.5", "cien"]) {
      const r = await runPlan(s, join(s.dir, `mal-${bad}`), 120, ["--inclusion-fee", bad]);
      expect(r.code, bad).toBe(EXIT.USAGE);
      expect(r.err, bad).toContain(`--inclusion-fee va en stroops, de 100 a ${MAX_INCLUSION_FEE}`);
    }
  });

  it("un objetivo por encima del máximo de la red es un error de uso", async () => {
    const s = await scenario();
    const r = await runPlan(s, join(s.dir, "plan"), 180);
    expect(r.code).toBe(EXIT.USAGE);
    expect(r.err).toContain("--target-days 180 son 3110400 ledgers y, con los 720 de validez del plan, pasa del máximo de la red (maxEntryTtl − 1 = 3110399)");
  });

  it("sin la cuenta que paga no hay plan", async () => {
    const s = await scenario();
    const before = (await readdir(s.dir)).sort();
    const t = capture();
    const missing = "GAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAWHF";
    const code = await main(["plan", ...s.common(), "--source", missing, "--target-days", "30", "--out", join(s.dir, "plan")], t.io, {
      createNetwork: () => s.net,
    });
    expect(code).toBe(EXIT.FAILURE);
    expect(t.err.join("\n")).toContain(`la cuenta ${missing} (--source) no existe en la red`);
    expect((await readdir(s.dir)).sort()).toEqual(before);
  });
});

async function planInto(s: Scenario, name: string): Promise<string> {
  const out = join(s.dir, name);
  const r = await runPlan(s, out);
  expect(r.code, r.err).toBe(EXIT.OK);
  return out;
}

function sortDeep(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(sortDeep);
  if (typeof value === "object" && value !== null) {
    return Object.fromEntries(
      Object.keys(value)
        .sort()
        .map((k) => [k, sortDeep((value as Record<string, unknown>)[k])]),
    );
  }
  return value;
}


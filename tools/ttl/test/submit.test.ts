/**
 * `ttl submit`: comprueba el plan contra sí mismo y contra la red, firma los XDR tal cual, los
 * envía en orden, uno a uno, y relee. Cada fallo dice su código de salida; ninguno deja la
 * carpeta del plan distinta ni el secreto en una salida o un archivo.
 */
import { readdir, readFile, rm, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { Account, Keypair, Operation, SorobanDataBuilder, TimeoutInfinite, type Transaction, TransactionBuilder, xdr } from "@stellar/stellar-sdk";
import { afterEach, describe, expect, it } from "vitest";
import { canonicalJson, compactJson, sha256Hex } from "../src/canonical.ts";
import { EXIT, main } from "../src/cli.ts";
import { MAX_STALE_POLLS, MAX_TRY_AGAIN, SUBMIT_MARGIN_LEDGERS } from "../src/submit.ts";
import { TESTNET_PASSPHRASE } from "./helpers/fake-network.ts";
import { addr, capture, DAY, removeTempDirs, scenario, type Scenario } from "./helpers/scenario.ts";

afterEach(removeTempDirs);

interface PlanFile {
  planHash: string;
  ledger: number;
  validity: { maxLedger: number };
  target: { ledgers: number };
  inclusionFee: number;
  source: { account: string; sequence: string };
  entries: { key: string; action: string; transaction?: number; ttl?: number; contract: string; class: string; args: string[] }[];
  transactions: { file: string; hash: string; sequence: string; fee: string }[];
}

interface ResultFile {
  outcome: string;
  transactions: { file: string; hash: string; status: string; ledger?: number; feeCharged?: string; resultCode?: string }[];
  entries: { key: string; transaction: number; ttlBefore: number; liveUntilAfter?: number; ok?: boolean }[];
  problems: string[];
}

const SECRET_ENV = "RAIZ_TTL_SECRET";

/** Un plan de tres transacciones (troceado a 10 entradas) en `<escenario>/plan`. */
async function planned(s: Scenario, limit = 10): Promise<{ dir: string; plan: PlanFile }> {
  s.net.limits.txMaxFootprintEntries = limit;
  const dir = join(s.dir, "plan");
  const t = capture();
  const code = await main(["plan", ...s.common(), "--source", s.source, "--target-days", "120", "--out", dir], t.io, { createNetwork: () => s.net });
  expect(code, t.err.join("\n")).toBe(EXIT.OK);
  return { dir, plan: JSON.parse(await readFile(join(dir, "plan.json"), "utf8")) as PlanFile };
}

async function submit(s: Scenario, dir: string, extra: string[] = [], env: Record<string, string | undefined> = { [SECRET_ENV]: s.sourceSecret }) {
  const t = capture();
  const code = await main(["submit", "--plan", dir, "--secret-env", SECRET_ENV, ...extra], t.io, {
    createNetwork: () => s.net,
    env,
    sleep: async () => {},
  });
  return { code, out: t.out.join("\n"), err: t.err.join("\n") };
}

async function snapshot(dir: string): Promise<Record<string, string>> {
  const names = (await readdir(dir)).sort();
  return Object.fromEntries(await Promise.all(names.map(async (n) => [n, await readFile(join(dir, n), "utf8")] as const)));
}

/** Todo lo que hay bajo una carpeta, en texto. */
async function allText(dir: string): Promise<string> {
  const parts: string[] = [];
  for (const entry of await readdir(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    parts.push(entry.name, entry.isDirectory() ? await allText(path) : await readFile(path, "utf8"));
  }
  return parts.join("\n");
}

function parseTx(text: string): Transaction {
  const tx = TransactionBuilder.fromXDR(text.trim(), TESTNET_PASSPHRASE);
  if (!("operations" in tx) || !("sequence" in tx)) throw new Error("no es una transacción");
  return tx as Transaction;
}

/**
 * Rehace la transacción `index` del plan con un cambio y deja el plan coherente consigo mismo
 * (hash y planHash nuevos): lo que tiene que detectar es el cambio, no un hash viejo.
 */
async function forge(dir: string, index: number, change: { memo?: boolean; extendTo?: number; extraKey?: xdr.LedgerKey; fee?: number; timeout?: number }) {
  const plan = JSON.parse(await readFile(join(dir, "plan.json"), "utf8")) as Record<string, any>;
  const meta = plan["transactions"][index];
  const original = parseTx(await readFile(join(dir, meta.file), "utf8"));
  const envelope = original.toEnvelope();
  const ext = envelope.type === "envelopeTypeTx" ? envelope.v1.tx.ext : undefined;
  if (ext?.type !== "sorobanData") throw new Error("sin datos de Soroban");
  const builder = new SorobanDataBuilder(ext.sorobanData.toXdr("base64"));
  if (change.extraKey !== undefined) builder.setReadOnly([...ext.sorobanData.resources.footprint.readOnly, change.extraKey]);
  const b = new TransactionBuilder(new Account(original.source, (BigInt(original.sequence) - 1n).toString()), {
    fee: String(change.fee ?? plan["inclusionFee"]),
    networkPassphrase: TESTNET_PASSPHRASE,
  })
    .setSorobanData(builder.build())
    .addOperation(Operation.extendFootprintTtl({ extendTo: change.extendTo ?? plan["target"]["ledgers"] }))
    .setLedgerbounds(0, plan["validity"]["maxLedger"])
    .setTimeout(change.timeout ?? TimeoutInfinite);
  let tx = b.build();
  if (change.memo === true) {
    // El SDK no construye una transacción de Soroban con memo: se le pone a mano, en el XDR.
    const envelope = tx.toEnvelope();
    if (envelope.type !== "envelopeTypeTx") throw new Error("no es un sobre v1");
    const body = envelope.v1.tx;
    const withMemo = new xdr.Transaction({
      sourceAccount: body.sourceAccount,
      fee: body.fee,
      seqNum: body.seqNum,
      cond: body.cond,
      memo: xdr.Memo.memoText("hola"),
      operations: body.operations,
      ext: body.ext,
    });
    tx = parseTx(xdr.TransactionEnvelope.envelopeTypeTx(new xdr.TransactionV1Envelope({ tx: withMemo, signatures: [] })).toXdr("base64"));
  }
  await writeFile(join(dir, meta.file), `${tx.toEnvelope().toXdr("base64")}\n`, "utf8");
  meta.hash = Buffer.from(tx.hash()).toString("hex");
  meta.fee = tx.fee;
  delete plan["planHash"];
  plan["planHash"] = sha256Hex(compactJson(plan));
  await writeFile(join(dir, "plan.json"), canonicalJson(plan), "utf8");
}

describe("ttl submit", () => {
  it("firma tal cual, envía en orden y una a una, relee y sale con 0", async () => {
    const s = await scenario();
    const { dir, plan } = await planned(s);
    const before = await snapshot(dir);
    const out = join(s.dir, "resultado.json");
    const r = await submit(s, dir, ["--out", out]);
    expect(r.code, r.err).toBe(EXIT.OK);
    // En orden, una sola vez cada una y sin otra pendiente al mandar la siguiente.
    expect(s.net.sendLog.map((x) => x.hash)).toEqual(plan.transactions.map((t) => t.hash));
    expect(s.net.sendLog.every((x) => x.inFlight === 0)).toBe(true);
    // Firmadas tal cual: el sobre enviado es el del plan con una firma, de la cuenta que paga.
    for (const [i, sent] of s.net.sendLog.entries()) {
      const tx = parseTx(sent.envelope);
      const meta = plan.transactions[i] as PlanFile["transactions"][number];
      expect(Buffer.from(tx.hash()).toString("hex")).toBe(meta.hash);
      expect(tx.signatures).toHaveLength(1);
    }
    const result = JSON.parse(r.out) as ResultFile;
    expect(await readFile(out, "utf8")).toBe(canonicalJson(result));
    expect(result.outcome).toBe("complete");
    expect(result.transactions.map((t) => t.status)).toEqual(["applied", "applied", "applied"]);
    for (const [i, t] of result.transactions.entries()) {
      expect(t.ledger).toBeGreaterThan(plan.ledger);
      expect(BigInt(t.feeCharged ?? "x")).toBe(BigInt((plan.transactions[i] as PlanFile["transactions"][number]).fee) - 1_000n);
    }
    const extended = plan.entries.filter((e) => e.action === "extend");
    expect(result.entries.map((e) => e.key)).toEqual(extended.map((e) => e.key));
    for (const e of result.entries) {
      const ledger = result.transactions[e.transaction - 1]?.ledger ?? Number.NaN;
      expect(e.ok).toBe(true);
      expect(e.ttlBefore).toBe(100 * DAY);
      expect(e.liveUntilAfter).toBeGreaterThanOrEqual(ledger + plan.target.ledgers);
    }
    expect(await snapshot(dir)).toEqual(before);
    expect((await readdir(s.dir)).filter((n) => n.includes(".tmp-"))).toEqual([]);
  });

  it("el plan se comprueba entero contra sí mismo: si algo no cuadra, no se firma ni se envía nada", async () => {
    const cases: [string, (dir: string, s: Scenario) => Promise<void>, string][] = [
      [
        "planHash",
        async (dir) => {
          const text = await readFile(join(dir, "plan.json"), "utf8");
          await writeFile(join(dir, "plan.json"), text.replace('"days": 120', '"days": 121'), "utf8");
        },
        "planHash no cuadra",
      ],
      ["falta una transacción", async (dir) => rm(join(dir, "tx-002.xdr")), "falta tx-002.xdr"],
      ["sobra una transacción", async (dir) => writeFile(join(dir, "tx-004.xdr"), await readFile(join(dir, "tx-001.xdr"), "utf8")), "sobra tx-004.xdr"],
      [
        "XDR cambiado a mano",
        async (dir) => {
          await writeFile(join(dir, "tx-002.xdr"), await readFile(join(dir, "tx-003.xdr"), "utf8"));
        },
        "tx-002.xdr: el hash",
      ],
      [
        "XDR ya firmado",
        async (dir, s) => {
          const tx = parseTx(await readFile(join(dir, "tx-001.xdr"), "utf8"));
          tx.sign(Keypair.fromSecret(s.sourceSecret));
          await writeFile(join(dir, "tx-001.xdr"), `${tx.toEnvelope().toXdr("base64")}\n`);
        },
        "tx-001.xdr: ya lleva firmas",
      ],
      ["con memo", async (dir) => forge(dir, 0, { memo: true }), "tx-001.xdr: lleva memo"],
      ["con otro objetivo", async (dir) => forge(dir, 1, { extendTo: 1000 }), "tx-002.xdr: extiende hasta 1000 ledgers y el objetivo del plan es"],
      ["con otra huella", async (dir, s) => forge(dir, 2, { extraKey: s.key("rewards", "Points", addr(s.residents[0])) }), "tx-003.xdr: la huella de lectura no es la del plan"],
      ["con un plazo de tiempo", async (dir) => forge(dir, 0, { timeout: 600 }), "tx-001.xdr: no es el XDR que construye el plan"],
    ];
    for (const [name, damage, message] of cases) {
      const s = await scenario();
      const { dir } = await planned(s);
      await damage(dir, s);
      const out = join(s.dir, "resultado.json");
      const r = await submit(s, dir, ["--out", out]);
      expect(r.code, name).toBe(EXIT.FAILURE);
      expect(r.err, name).toContain("error (PLAN)");
      expect(r.err, name).toContain(message);
      expect(s.net.calls.sendTransaction, name).toBe(0);
      expect(await readdir(s.dir), name).not.toContain("resultado.json");
    }
  });

  it("el secreto sale solo de la variable de entorno, es de la cuenta que paga y no aparece en ninguna salida ni archivo", async () => {
    const s = await scenario();
    const { dir } = await planned(s);
    const other = Keypair.fromRawEd25519Seed(Buffer.alloc(32, 7)).secret();
    const texts: string[] = [];
    const run = async (name: string, extra: string[], env: Record<string, string | undefined>, expected: number, contains?: string) => {
      const r = await submit(s, dir, extra, env);
      texts.push(r.out, r.err);
      expect(r.code, name).toBe(expected);
      if (contains !== undefined) expect(r.err, name).toContain(contains);
    };
    await run("sin la variable", [], {}, EXIT.USAGE, `la variable de entorno ${SECRET_ENV} no está o está vacía`);
    await run("de otra cuenta", [], { [SECRET_ENV]: other }, EXIT.FAILURE, `la clave de ${SECRET_ENV} es de la cuenta ${Keypair.fromSecret(other).publicKey()} y el plan lo paga ${s.source}`);
    await run("mal formada", [], { [SECRET_ENV]: `${s.sourceSecret.slice(0, -1)}A` }, EXIT.FAILURE, `${SECRET_ENV} no tiene una clave secreta válida (S…)`);
    await run("como argumento", ["--secret", s.sourceSecret], { [SECRET_ENV]: s.sourceSecret }, EXIT.USAGE);
    await run("como argumento suelto", [s.sourceSecret], { [SECRET_ENV]: s.sourceSecret }, EXIT.USAGE);
    expect(s.net.calls.sendTransaction).toBe(0);
    // Un camino de error a mitad del envío, y uno bueno con el resultado en archivo.
    s.net.failWhen = (method, n) => (method === "getTransaction" && n === 3 ? { code: -32603, message: `caído; ${s.sourceSecret}` } : undefined);
    await run("RPC caído a mitad", ["--out", join(s.dir, "parcial.json")], { [SECRET_ENV]: s.sourceSecret }, EXIT.PARTIAL);
    s.net.failWhen = undefined;
    await run("bueno", ["--out", join(s.dir, "resultado.json")], { [SECRET_ENV]: s.sourceSecret }, EXIT.OK);
    const everything = [...texts, await allText(s.dir)].join("\n");
    for (const secret of [s.sourceSecret, other]) expect(everything.includes(secret)).toBe(false);
    expect(everything).toContain("[secreto oculto]");
  });

  it("plan caducado: no se envía nada", async () => {
    const s = await scenario();
    const { dir, plan } = await planned(s, 400);
    s.net.latestLedger = plan.validity.maxLedger;
    const r = await submit(s, dir, ["--out", join(s.dir, "resultado.json")]);
    expect(r.code).toBe(EXIT.FAILURE);
    expect(r.err).toContain(`error (EXPIRED): el plan caducó: vale antes del ledger ${plan.validity.maxLedger} y la red va por el ${plan.validity.maxLedger}; genera otro plan`);
    expect(s.net.calls.sendTransaction).toBe(0);
    expect(await readdir(s.dir)).not.toContain("resultado.json");
  });

  it(`sin margen: hacen falta ${SUBMIT_MARGIN_LEDGERS} ledgers por transacción que queda`, async () => {
    const s = await scenario();
    const { dir, plan } = await planned(s, 400);
    // Quedan SUBMIT_MARGIN_LEDGERS − 1 ledgers en los que la transacción aún podría entrar.
    s.net.latestLedger = plan.validity.maxLedger - SUBMIT_MARGIN_LEDGERS;
    const r = await submit(s, dir);
    expect(r.code).toBe(EXIT.FAILURE);
    expect(r.err).toContain(`error (EXPIRED): el plan caduca en ${SUBMIT_MARGIN_LEDGERS - 1} ledgers`);
    expect(s.net.calls.sendTransaction).toBe(0);
  });

  it("secuencia movida por otra transacción: no se envía nada", async () => {
    const s = await scenario();
    const { dir, plan } = await planned(s);
    s.net.setSequence(s.source, s.sourceSequence + 1n);
    const r = await submit(s, dir);
    expect(r.code).toBe(EXIT.FAILURE);
    expect(r.err).toContain(`error (SEQUENCE): la secuencia de ${s.source} es ${s.sourceSequence + 1n} y el plan espera ${plan.source.sequence}`);
    expect(s.net.calls.sendTransaction).toBe(0);
  });

  it("red del RPC distinta de la del plan: no se envía nada", async () => {
    const s = await scenario();
    const { dir } = await planned(s);
    s.net.passphrase = "Public Global Stellar Network ; September 2015";
    const r = await submit(s, dir);
    expect(r.code).toBe(EXIT.FAILURE);
    expect(r.err).toContain("error (NETWORK)");
    expect(s.net.calls.sendTransaction).toBe(0);
  });

  it("RPC caído a mitad del envío: sale con 5 y lo dice; otra pasada reconoce por su hash lo aplicado y termina", async () => {
    const s = await scenario();
    const { dir, plan } = await planned(s);
    const before = await snapshot(dir);
    // getTransaction: 1 comprueba si la primera ya estaba, 2 la confirma, 3 cae con la segunda en vuelo.
    s.net.failWhen = (method, n) => (method === "getTransaction" && n === 3 ? { code: -32603, message: "caído a mitad" } : undefined);
    const out = join(s.dir, "resultado.json");
    const first = await submit(s, dir, ["--out", out]);
    expect(first.code).toBe(EXIT.PARTIAL);
    expect(first.err).toContain("caído a mitad");
    expect(first.err).toContain("vuelve a correr submit con el mismo plan");
    const partial = JSON.parse(first.out) as ResultFile;
    expect(partial.outcome).toBe("partial");
    expect(partial.transactions.map((t) => t.status)).toEqual(["applied", "unknown", "not-sent"]);
    // El archivo sale entero, no a medias; la carpeta del plan no cambia y no queda ningún temporal.
    expect(await readFile(out, "utf8")).toBe(canonicalJson(partial));
    expect(await snapshot(dir)).toEqual(before);
    expect((await readdir(s.dir)).filter((n) => n.includes(".tmp-"))).toEqual([]);

    s.net.failWhen = undefined;
    const second = await submit(s, dir, ["--out", out]);
    expect(second.code, second.err).toBe(EXIT.OK);
    const result = JSON.parse(second.out) as ResultFile;
    expect(result.transactions.map((t) => t.status)).toEqual(["applied-before", "applied-before", "applied"]);
    // Cada una se mandó una vez, y con la misma forma.
    expect(s.net.sendLog.map((x) => x.hash)).toEqual(plan.transactions.map((t) => t.hash));
  });

  it("TRY_AGAIN_LATER y DUPLICATE: reenvía el mismo sobre firmado y sigue esperando", async () => {
    const s = await scenario();
    const { dir, plan } = await planned(s, 400);
    s.net.sendAs = (_hash, attempt) => (attempt === 1 ? "TRY_AGAIN_LATER" : attempt === 2 ? "DUPLICATE" : undefined);
    const r = await submit(s, dir);
    expect(r.code, r.err).toBe(EXIT.OK);
    expect(s.net.sendLog.map((x) => x.hash)).toEqual([plan.transactions[0]?.hash, plan.transactions[0]?.hash]);
    expect(new Set(s.net.sendLog.map((x) => x.envelope)).size).toBe(1);
  });

  it("ERROR al enviar: para ahí, con el código de la red; la primera rechazada es 4, una a mitad es 5", async () => {
    const s = await scenario();
    const { dir, plan } = await planned(s);
    const second = plan.transactions[1]?.hash;
    s.net.sendAs = (hash) => (hash === second ? "ERROR" : undefined);
    const r = await submit(s, dir);
    expect(r.code).toBe(EXIT.PARTIAL);
    const result = JSON.parse(r.out) as ResultFile;
    expect(result.transactions.map((t) => [t.status, t.resultCode])).toEqual([
      ["applied", "txSuccess"],
      ["rejected", "txInsufficientFee"],
      ["not-sent", undefined],
    ]);
    expect(s.net.sendLog).toHaveLength(2);

    const t = await scenario();
    const p = await planned(t);
    t.net.sendAs = () => "ERROR";
    const none = await submit(t, p.dir);
    expect(none.code).toBe(EXIT.FAILURE);
    expect((JSON.parse(none.out) as ResultFile).transactions.map((x) => x.status)).toEqual(["rejected", "not-sent", "not-sent"]);
  });

  it("FAILED en la red: cobra y no extiende; para ahí y sale con 5", async () => {
    const s = await scenario();
    const { dir, plan } = await planned(s);
    s.net.failing.add(plan.transactions[0]?.hash as string);
    const r = await submit(s, dir);
    expect(r.code).toBe(EXIT.PARTIAL);
    const result = JSON.parse(r.out) as ResultFile;
    expect(result.transactions.map((t) => [t.status, t.resultCode])).toEqual([
      ["failed", "txFailed"],
      ["not-sent", undefined],
      ["not-sent", undefined],
    ]);
    expect(result.transactions[0]?.feeCharged).toBeDefined();
    expect(s.net.sendLog).toHaveLength(1);
  });

  it(`TRY_AGAIN_LATER sin fin: tras ${MAX_TRY_AGAIN} intentos la da por rechazada y no entró nada`, async () => {
    const s = await scenario();
    const { dir } = await planned(s, 400);
    s.net.sendAs = () => "TRY_AGAIN_LATER";
    const r = await submit(s, dir);
    expect(r.code).toBe(EXIT.FAILURE);
    expect(r.err).toContain(`tx-001.xdr: la red pidió reintentar ${MAX_TRY_AGAIN} veces (TRY_AGAIN_LATER)`);
    expect(s.net.sendLog).toHaveLength(MAX_TRY_AGAIN);
    expect((JSON.parse(r.out) as ResultFile).transactions.map((t) => [t.status, t.resultCode])).toEqual([["rejected", "TRY_AGAIN_LATER"]]);
  });

  it("otra pasada tras una que falló en la red: la reconoce, no envía nada y sale con 5", async () => {
    const s = await scenario();
    const { dir, plan } = await planned(s);
    s.net.failing.add(plan.transactions[0]?.hash as string);
    expect((await submit(s, dir)).code).toBe(EXIT.PARTIAL);
    const again = await submit(s, dir);
    expect(again.code).toBe(EXIT.PARTIAL);
    expect(again.err).toContain("error (SUBMIT): tx-001.xdr: ya había entrado en el ledger");
    expect(again.err).toContain("el plan no se puede completar; genera otro");
    expect(s.net.sendLog).toHaveLength(1);
    expect((JSON.parse(again.out) as ResultFile).transactions.map((t) => t.status)).toEqual(["failed-before", "not-sent", "not-sent"]);
  });

  it(`un RPC que deja de avanzar con una en vuelo: tras ${MAX_STALE_POLLS} consultas no se sabe si entró, y sale con 5`, async () => {
    const s = await scenario();
    const { dir, plan } = await planned(s, 400);
    s.net.stalled.add(plan.transactions[0]?.hash as string);
    // El RPC responde, pero su último ledger no se mueve.
    s.net.closeLedger = () => {};
    const r = await submit(s, dir);
    expect(r.code).toBe(EXIT.PARTIAL);
    expect(r.err).toContain(`tx-001.xdr: el RPC lleva ${MAX_STALE_POLLS} consultas sin pasar del ledger ${s.net.latestLedger}; no se sabe si entró`);
    expect((JSON.parse(r.out) as ResultFile).transactions.map((t) => t.status)).toEqual(["unknown"]);
  });

  it("una que no aparece se da por perdida solo cuando el último ledger llega a su maxLedger", async () => {
    const s = await scenario();
    const { dir, plan } = await planned(s, 400);
    s.net.latestLedger = plan.validity.maxLedger - 1 - SUBMIT_MARGIN_LEDGERS;
    s.net.stalled.add(plan.transactions[0]?.hash as string);
    const r = await submit(s, dir);
    expect(r.code).toBe(EXIT.FAILURE);
    expect(s.net.latestLedger).toBe(plan.validity.maxLedger);
    expect(r.err).toContain(`tx-001.xdr: no apareció en ningún ledger antes del ${plan.validity.maxLedger}: perdida`);
    expect((JSON.parse(r.out) as ResultFile).transactions.map((t) => t.status)).toEqual(["lost"]);
  });

  it("relectura que no cuadra: lo dice y sale con 6", async () => {
    const s = await scenario();
    const merchant = s.key("pool", "Merchant", addr(s.merchants[0]));
    const { dir } = await planned(s);
    // Se archiva entre el plan y el envío: la extensión no la alcanza.
    s.net.setLiveUntil(merchant, 0, { evicted: true });
    const r = await submit(s, dir);
    expect(r.code).toBe(EXIT.REREAD);
    expect(r.err).toContain(`pool Merchant(${s.merchants[0]}): vive hasta el ledger 0`);
    const result = JSON.parse(r.out) as ResultFile;
    expect(result.outcome).toBe("reread-mismatch");
    expect(result.entries.filter((e) => e.ok === false).map((e) => e.key)).toEqual([merchant.toXdr("base64")]);
  });

  it("con todo aplicado antes, no envía nada y relee", async () => {
    const s = await scenario();
    const { dir } = await planned(s);
    expect((await submit(s, dir)).code).toBe(EXIT.OK);
    const sends = s.net.sendLog.length;
    const again = await submit(s, dir);
    expect(again.code, again.err).toBe(EXIT.OK);
    expect(s.net.sendLog).toHaveLength(sends);
    expect((JSON.parse(again.out) as ResultFile).transactions.map((t) => t.status)).toEqual(["applied-before", "applied-before", "applied-before"]);
  });

  it("si no se puede escribir --out, el resultado sale igual por la salida", async () => {
    const s = await scenario();
    const { dir } = await planned(s, 400);
    const blocker = join(s.dir, "no-es-carpeta");
    await writeFile(blocker, "x", "utf8");
    const r = await submit(s, dir, ["--out", join(blocker, "resultado.json")]);
    expect(r.code).toBe(EXIT.OK);
    expect(r.err).toContain("no se pudo escribir el resultado");
    expect((JSON.parse(r.out) as ResultFile).outcome).toBe("complete");
  });

  it("sin --plan o sin --secret-env es un error de uso", async () => {
    const s = await scenario();
    const t = capture();
    expect(await main(["submit", "--secret-env", SECRET_ENV], t.io, { createNetwork: () => s.net, env: {} })).toBe(EXIT.USAGE);
    expect(await main(["submit", "--plan", s.dir], t.io, { createNetwork: () => s.net, env: {} })).toBe(EXIT.USAGE);
    expect(t.err.join("\n")).toContain("falta --plan");
    expect(t.err.join("\n")).toContain("falta --secret-env");
  });
});

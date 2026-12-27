import { readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { Address, Asset, Keypair, StrKey, TransactionBuilder, nativeToScVal, xdr, type Transaction } from "@stellar/stellar-sdk";
import { main } from "../src/main.ts";
import { P256_ORDER } from "../src/pocket/calls.ts";
import { NO_POCKET_YET, verifyPocket } from "../src/pocket/verify.ts";
import type { PocketManifest } from "../src/pocket/schema.ts";
import type { VerifyResult } from "../src/verify.ts";
import { editFile, editMetaFile, eventWire, readJsonFile, text, type Json, type Wire } from "./support/edit.ts";
import { makePocketScenario, runPocketScenario, type PocketScenario } from "./support/pocket-scenario.ts";
import { cleanTemps, copyOut, tempDir } from "./support/scenario.ts";

afterAll(cleanTemps);

let scenario: PocketScenario;
let m: PocketManifest;

beforeAll(async () => {
  scenario = await makePocketScenario();
  m = await runPocketScenario(scenario);
});

const DIR = "evidence/s3/d1";
const UPLOAD = "01-upload-pocket.json";
const DEPLOY = "02-deploy-pocket.json";
const FAUCET = "03-faucet-payer.json";
const OPEN = "04-open-pocket.json";
const STATUS_OPEN = "05-status-open.json";
const REDEEM = "06-redeem-envelope.json";
const STATUS_REDEEMED = "07-status-redeemed.json";
const REFUND = "08-refund-pocket.json";

/** Una copia de la evidencia buena, con el `manifest.json` de v2 al lado. */
function copy(): string {
  const dir = copyOut(scenario.options.outDir);
  writeFileSync(join(dir, "manifest.json"), readFileSync(scenario.options.v2ManifestPath));
  return dir;
}

const run = (dir: string, check = false): VerifyResult =>
  verifyPocket({
    evidenceDir: join(dir, DIR),
    deploymentPath: join(dir, "deployments.pocket.json"),
    v2ManifestPath: join(dir, "manifest.json"),
    check,
    displayRoot: dir,
  });

const problemsOf = (result: VerifyResult): string[] => (result.status === "failed" ? result.problems.map((p) => `${p.file}: ${p.message}`) : []);

function expectProblem(dir: string, ...fragments: string[]): void {
  const all = problemsOf(run(dir));
  for (const fragment of fragments) expect(all.some((x) => x.includes(fragment)), `ningún problema contiene "${fragment}":\n${all.join("\n")}`).toBe(true);
}

const editTx = (dir: string, file: string, edit: (ev: Json) => void) => editFile(join(dir, DIR, file), edit);
const editMeta = (dir: string, file: string, edit: (meta: Wire) => void) => editMetaFile(join(dir, DIR, file), edit);
const editManifest = (dir: string, edit: (manifest: Json) => void) => editFile(join(dir, DIR, "manifest.json"), edit);

/** Cambia lo que guarda en XDR un campo de una transacción, en su forma "wire". */
function editXdr(dir: string, file: string, field: "envelopeXdr" | "resultXdr", edit: (wire: Wire) => void): void {
  const type: Wire = field === "envelopeXdr" ? xdr.TransactionEnvelope : xdr.TransactionResult;
  editTx(dir, file, (ev) => {
    const wire = type.fromXdr(ev[field], "base64").toXdrObject();
    edit(wire);
    ev[field] = type.fromXdrObject(wire).toXdr("base64");
  });
}

/** Cambia el sobre de una transacción, lo firma `signer` y pone su hash nuevo donde estuviera el viejo. */
function rewrite(dir: string, file: string, signer: Keypair, edit: (env: Wire) => void): void {
  const path = join(dir, DIR, file);
  const ev = readJsonFile(path);
  const wire = xdr.TransactionEnvelope.fromXdr(ev["envelopeXdr"] as string, "base64").toXdrObject() as Wire;
  edit(wire);
  wire.v1.signatures = [];
  const tx = TransactionBuilder.fromXdr(xdr.TransactionEnvelope.fromXdrObject(wire).toXdr("base64"), m.networkPassphrase) as Transaction;
  tx.sign(signer);
  const hash = Buffer.from(tx.hash()).toString("hex");
  editFile(path, (value) => Object.assign(value, { envelopeXdr: tx.toXDR(), hash }));
  const manifest = join(dir, DIR, "manifest.json");
  writeFileSync(manifest, readFileSync(manifest, "utf8").replace(ev["hash"] as string, hash));
}

const invocation = (env: Wire): Wire => env.v1.tx.operations[0].body.invokeHostFunctionOp;

/** Los nombres de los campos de un manifiesto, hasta el último nivel: `contract.id`, `readings.0.pool`. */
function leaves(value: unknown, path: readonly string[] = []): string[][] {
  if (typeof value !== "object" || value === null) return [[...path]];
  return Object.entries(value).flatMap(([key, inner]) => leaves(inner, [...path, key]));
}

/** Otro valor con la misma forma: así lo que falla es lo que dice, no cómo está escrito. */
function another(value: unknown): unknown {
  if (typeof value === "number") return value + 1;
  if (typeof value === "boolean") return !value;
  const written = value as string;
  if (/^G[A-Z2-7]{55}$/.test(written)) return Keypair.random().publicKey();
  if (/^C[A-Z2-7]{55}$/.test(written)) return StrKey.encodeContract(Keypair.random().rawPublicKey());
  const last = written.at(-1)!;
  return written.slice(0, -1) + (/[0-9a-f]/.test(last) ? (last === "1" ? "2" : "1") : "Z");
}

/** Los campos del archivo que se pueden cambiar sin que la verificación diga nada. */
function unnoticed(file: string): string[] {
  const original = readJsonFile(join(copy(), file));
  const loose = leaves(original).filter((path) => {
    const dir = copy();
    editFile(join(dir, file), (value) => {
      const owner = path.slice(0, -1).reduce<Record<string, unknown>>((at, key) => at[key] as Record<string, unknown>, value);
      owner[path.at(-1)!] = another(owner[path.at(-1)!]);
    });
    return run(dir).status === "ok";
  });
  return loose.map((path) => path.join("."));
}

describe("verify-pocket sobre evidencia buena", () => {
  it("pasa, y el informe es siempre el mismo", () => {
    const dir = copy();
    const report = join(dir, DIR, "REPORT.md");
    const written = readFileSync(report, "utf8");
    rmSync(report);
    expect(run(dir).status).toBe("ok");
    expect(readFileSync(report, "utf8")).toBe(written);
    expect(run(dir, true).status).toBe("ok");
  });

  it("el informe tiene el enlace de cada paso, los cuatro saldos, los eventos y el estado", () => {
    const report = readFileSync(join(copy(), DIR, "REPORT.md"), "utf8");
    for (const name of ["open-pocket", "redeem-envelope", "refund-pocket"]) {
      expect(report).toContain(`https://stellar.expert/explorer/testnet/tx/${m.transactions.find((t) => t.name === name)!.hash}`);
    }
    for (const who of ["Pagador", "Comercio", "Fondo (Pool)", "Contrato `pocket`"]) expect(report.split(`| ${who} | `)).toHaveLength(who === "Pagador" ? 5 : 4);
    for (const event of ["pocket_opened", "pocket_redeemed", "pocket_refunded", "payment_v2"]) expect(report.split(`"${event}"`)).toHaveLength(2);
    for (const state of ['"state": "Open"', '"state": "Refunded"', '"Redeemed"']) expect(report).toContain(state);
  });

  it("el informe no promete lo que no puede saber", () => {
    const report = readFileSync(join(copy(), DIR, "REPORT.md"), "utf8");
    expect(report).toContain("una evidencia inventada entera también cuadraría");
    expect(report).toContain("mientras ese archivo siga siendo el de la `v0.5.0-alpha.1`");
    expect(report).toContain(
      `el pagador recibió 1 000 USDC del faucet de prueba, desde la cuenta \`${scenario.fake.distributor.publicKey()}\`, y otros activos de prueba que aquí no se usan: BLND.`,
    );
    expect(report).toContain("En cada llamada cambian solo esos saldos y los datos de los contratos que usa.");
    expect(report).toContain("- La hora de cada transacción, que también se ve en su enlace.");
  });

  it("sigue valiendo si después se despliega otra v2, y avisa de que ya no se compara con ella", () => {
    const dir = copy();
    editFile(join(dir, "manifest.json"), (v2) => {
      v2["release"] = "v0.7.0-alpha.1";
      (v2["contracts"] as { pool: { id: string } }).pool.id = another(m.pool) as string;
    });
    expect(run(dir, true)).toMatchObject({ status: "ok", note: "el manifiesto de v2 es de la v0.7.0-alpha.1 y pocket se desplegó contra la v0.5.0-alpha.1: no se compara con él" });
    expect(run(copy())).not.toHaveProperty("note");
  });

  it("sin evidencia ni deployments.pocket.json no hay nada que verificar; con uno solo, falla", () => {
    expect(run(tempDir())).toEqual({ status: "none", message: NO_POCKET_YET });
    const [noDir, noFile] = [copy(), copy()];
    rmSync(join(noDir, DIR), { recursive: true });
    expectProblem(noDir, "evidence/s3/d1: no existe y sí existe deployments.pocket.json");
    rmSync(join(noFile, "deployments.pocket.json"));
    expectProblem(noFile, "deployments.pocket.json: no existe");
  });
});

describe("cada dato está atado a algo", () => {
  // El informe dice de estos que no los comprueba esta orden. Con otra `poolRelease`, además, avisa.
  it("cambiar cualquiera del manifiesto se nota, menos los que solo comprueba el CI y los leídos aparte", () => {
    expect(unnoticed(`${DIR}/manifest.json`)).toEqual([
      "commit",
      "build.image",
      "build.cliVersion",
      "build.command",
      "poolRelease",
      "readings.0.ledger",
      "readings.0.merchant",
      "readings.0.pool",
      "readings.1.ledger",
      "readings.1.merchant",
      "readings.1.pool",
    ]);
  });

  it("cambiar cualquiera de deployments.pocket.json se nota", () => {
    expect(unnoticed("deployments.pocket.json")).toEqual([]);
  });

  it("cambiar cualquiera de cada transacción se nota, menos la hora si sigue en orden", () => {
    for (const { file } of m.transactions) expect(unnoticed(`${DIR}/${file}`), file).toEqual(["createdAt"]);
  });

  // Con varios archivos cambiados a la vez, cada comprobación tiene que decir lo suyo.
  const OTHER = StrKey.encodeContract(Keypair.random().rawPublicKey());
  it.each<[string, (dir: string) => void, string]>([
    [
      "otra red en los dos archivos",
      (dir) => [`${DIR}/manifest.json`, "deployments.pocket.json"].forEach((file) => editFile(join(dir, file), (x) => (x["network"] = "futurenet"))),
      'la red es futurenet ("Test SDF Network ; September 2015") y pocket solo se despliega en testnet',
    ],
    ["un activo con el contrato de otro", (dir) => editManifest(dir, (x) => ((x["asset"] as Json)["contract"] = OTHER)), `asset.contract es ${OTHER} y el de USDC:`],
    ["un salt que no es el de la release", (dir) => editManifest(dir, (x) => ((x["contract"] as Json)["salt"] = "0".repeat(64))), "y el de la release v0.6.0-alpha.1 es"],
    ["una atestación que no se explica", (dir) => editManifest(dir, (x) => ((x["pocket"] as Json)["attestationHash"] = "0".repeat(64))), "pocket.attestationHash es 0000"],
    ["una firma de otro sobre", (dir) => editManifest(dir, (x) => ((x["envelope"] as Json)["amount"] = "1")), "envelope.signature no es de la llave 0 del bolsillo sobre ese sobre"],
    ["una transacción de menos", (dir) => editManifest(dir, (x) => (x["transactions"] as Json[]).pop()), "transactions no tiene las transacciones del despliegue en su orden"],
    ["una lectura de menos", (dir) => editManifest(dir, (x) => (x["readings"] as Json[]).pop()), "readings tiene las lecturas de [open-pocket] y tienen que ser las de [open-pocket, refund-pocket]"],
    ["una lectura de antes de su transacción", (dir) => editManifest(dir, (x) => ((x["readings"] as Json[])[0]!["ledger"] = 1)), "la lectura de después de open-pocket es del ledger 1 y tiene que estar entre el"],
    ["una lectura de después de la siguiente", (dir) => editManifest(dir, (x) => ((x["readings"] as Json[])[0]!["ledger"] = 9_000_000)), "la lectura de después de open-pocket es del ledger 9000000 y tiene que estar entre el"],
    [
      "un comercio que no es de la siembra de v2",
      (dir) => editFile(join(dir, "manifest.json"), (v2) => (((v2["seed"] as Json)["merchants"] as Json[])[0]!["address"] = Keypair.random().publicKey())),
      "no es un comercio del manifiesto de v2 (v0.5.0-alpha.1)",
    ],
  ])("%s: dice qué no cuadra", (_, tamper, problem) => {
    const dir = copy();
    tamper(dir);
    expectProblem(dir, problem);
  });

  it.each<[string, string, (v2: Wire, other: string) => void]>([
    ["admin", Keypair.random().publicKey(), (v2, other) => (v2.admin = other)],
    ["asset.contract", OTHER, (v2, other) => (v2.asset.contract = other)],
    ["pool", OTHER, (v2, other) => (v2.contracts.pool.id = other)],
    ["rewards", OTHER, (v2, other) => (v2.contracts.rewards.id = other)],
    ["merchant.territory", "0".repeat(64), (v2, other) => (v2.seed.territory.id = other)],
  ])("el manifiesto de v2 con otro %s", (name, other, tamper) => {
    const dir = copy();
    editFile(join(dir, "manifest.json"), (v2) => tamper(v2, other));
    const problem = new RegExp(`${name} es \\w+ y el manifiesto de v2 \\(v0\\.5\\.0-alpha\\.1\\) dice ${other}$`);
    expect(problemsOf(run(dir))).toContainEqual(expect.stringMatching(problem));
  });

  it("con --check, los demás también se notan si salen en el informe", () => {
    const dir = copy();
    editManifest(dir, (manifest) => {
      (manifest["readings"] as Json[])[0]!["pool"] = "1";
    });
    expect(problemsOf(run(dir, true))).toEqual([expect.stringContaining("no es el que genera verify-pocket con estos archivos")]);
  });
});

describe("verify-pocket detecta otra historia, aunque sus archivos cuadren entre sí", () => {
  const collector = () => scenario.created[2]!;

  it("un argumento cambiado y vuelto a firmar", () => {
    const dir = copy();
    rewrite(dir, REDEEM, collector(), (env) => {
      invocation(env).hostFunction.invokeContract.args[3].i128.lo = 1n;
    });
    expectProblem(dir, `${REDEEM}: el argumento amount de redeem es "1" y tiene que ser "123456789"`);
  });

  it("un argumento de más", () => {
    const dir = copy();
    rewrite(dir, REFUND, collector(), (env) => void invocation(env).hostFunction.invokeContract.args.push(xdr.ScVal.scvVoid().toXdrObject()));
    expectProblem(dir, `${REFUND}: refund recibe 2 argumentos y tienen que ser 1`);
  });

  it("una llamada a otra función o a otro contrato", () => {
    const [fn, contract] = [copy(), copy()];
    rewrite(fn, REFUND, collector(), (env) => {
      invocation(env).hostFunction.invokeContract.functionName = "status";
    });
    expectProblem(fn, `${REFUND}: no es una llamada a refund de pocket`);
    rewrite(contract, REFUND, collector(), (env) => {
      invocation(env).hostFunction.invokeContract.contractAddress = new Address(m.pool).toScAddress().toXdrObject();
    });
    expectProblem(contract, `${REFUND}: no es una llamada a refund de pocket`);
  });

  it("un cobro que alguien más autoriza, o una apertura sin autorizar", () => {
    const [extra, none] = [copy(), copy()];
    const open = xdr.TransactionEnvelope.fromXdr(readJsonFile(join(extra, DIR, OPEN))["envelopeXdr"] as string, "base64").toXdrObject() as Wire;
    rewrite(extra, REDEEM, collector(), (env) => {
      invocation(env).auth = invocation(open).auth;
    });
    expectProblem(extra, `${REDEEM}: la llamada lleva 1 autorizaciones (sorobanCredentialsSourceAccount) y redeem no pide ninguna`);
    rewrite(none, OPEN, scenario.created[1]!, (env) => {
      invocation(env).auth = [];
    });
    expectProblem(none, `${OPEN}: la llamada lleva 0 autorizaciones () y tiene que llevar una`);
  });

  it("una apertura que autoriza una firma aparte, y no la de la transacción", () => {
    const dir = copy();
    const credentials = new xdr.SorobanAddressCredentials({ address: new Address(m.payer).toScAddress(), nonce: 1n, signatureExpirationLedger: 1, signature: xdr.ScVal.scvVoid() });
    rewrite(dir, OPEN, scenario.created[1]!, (env) => {
      invocation(env).auth[0].credentials = xdr.SorobanCredentials.sorobanCredentialsAddress(credentials).toXdrObject();
    });
    expectProblem(dir, `${OPEN}: la llamada lleva 1 autorizaciones (sorobanCredentialsAddress) y tiene que llevar una, la de la cuenta que firma la transacción`);
  });

  it("un cobro que hace el propio pagador", () => {
    const dir = copy();
    const payer = scenario.created[1]!;
    rewrite(dir, REDEEM, payer, (env) => {
      env.v1.tx.sourceAccount.ed25519 = payer.rawPublicKey();
    });
    expectProblem(dir, `${REDEEM}: la cuenta origen es ${m.payer} y tiene que ser quien cobra el sobre (${m.collector})`);
  });

  it("otro valor devuelto, también el de status", () => {
    const dir = copy();
    const set = (file: string, value: xdr.ScVal) =>
      editMeta(dir, file, (meta) => {
        meta.v4.sorobanMeta.returnValue = value.toXdrObject();
      });
    set(REDEEM, nativeToScVal(0n, { type: "i128" }));
    set(STATUS_OPEN, xdr.ScVal.scvVoid());
    expectProblem(dir, `${REDEEM}: redeem devolvió "0" y tiene que devolver "2469135"`, `${STATUS_OPEN}: status devolvió`);
  });

  const nothing = xdr.ScVal.scvVoid().toXdrObject();
  it.each<[string, (event: Wire) => void]>([
    ["otro dato", (e) => (e.body.v0.data.map.find((x: Wire) => text(x.key.sym) === "contribution").val.i128.lo = 1n)],
    ["otro tema", (e) => (e.body.v0.topics[2] = nothing)],
    ["un tema de más", (e) => e.body.v0.topics.push(nothing)],
    ["otro tipo", (e) => (e.type = 0)],
    ["otro contrato", (e) => (e.contractId = eventWire(m.pool, [], xdr.ScVal.scvVoid()).contractId)],
  ])("un evento con %s", (_, change) => {
    const dir = copy();
    editMeta(dir, REDEEM, (meta) => change((meta.v4.operations[0].events as Wire[]).find((e) => text(e.body.v0.topics[0].sym) === "pocket_redeemed")));
    expectProblem(dir, `${REDEEM}: el evento 3 de la operación`);
  });

  it("un evento de menos o de más", () => {
    const [missing, extra] = [copy(), copy()];
    editMeta(missing, REFUND, (meta) => void meta.v4.operations[0].events.pop());
    expectProblem(missing, `${REFUND}: la operación emite 1 eventos y tienen que ser 2`);
    editMeta(extra, STATUS_OPEN, (meta) => void meta.v4.operations[0].events.push(eventWire(m.contract.id, [xdr.ScVal.scvSymbol("otro")], xdr.ScVal.scvVoid())));
    expectProblem(extra, `${STATUS_OPEN}: la operación emite 1 eventos y tienen que ser 0`);
  });

  it("la dirección del pagador en un evento de pocket", () => {
    const dir = copy();
    editMeta(dir, REDEEM, (meta) => void meta.v4.operations[0].events.push(eventWire(m.contract.id, [xdr.ScVal.scvSymbol("payer"), new Address(m.payer).toScVal()], xdr.ScVal.scvVoid())));
    expectProblem(dir, "la dirección del pagador aparece en un evento del contrato pocket");
  });

  it("un saldo que cambia en otra cantidad", () => {
    const dir = copy();
    editMeta(dir, REDEEM, (meta) => {
      const line = (meta.v4.operations[0].changes as Wire[]).find((c) => c.type === 1 && c.updated.data.type === 1);
      line.updated.data.trustLine.balance += 1n;
    });
    expectProblem(dir, `${REDEEM}: el saldo del comercio cambia en +123456790 y tiene que cambiar en +123456789`);
  });

  it("un comercio cuya línea de confianza nace en el cobro", () => {
    const dir = copy();
    editMeta(dir, REDEEM, (meta) => {
      const operation = meta.v4.operations[0];
      const { data, ...entry } = operation.changes.find((c: Wire) => c.updated?.data.type === 1).updated;
      const born = { ...entry, data: { ...data, trustLine: { ...data.trustLine, balance: 123_456_789n } } };
      operation.changes = [...operation.changes.filter((c: Wire) => (c.state ?? c.updated)?.data.type !== 1), { type: 0, created: born }];
    });
    expectProblem(dir, `${REDEEM}: los metadatos no dicen el saldo del comercio antes de la llamada`);
  });

  it("un saldo que cambia fuera de la operación", () => {
    const dir = copy();
    editMeta(dir, REDEEM, (meta) => {
      const operation = meta.v4.operations[0];
      const isLine = (c: Wire) => (c.state ?? c.updated)?.data.type === 1;
      meta.v4.txChangesAfter.push(...(operation.changes as Wire[]).filter(isLine));
      operation.changes = (operation.changes as Wire[]).filter((c) => !isLine(c));
    });
    expectProblem(dir, `${REDEEM}: el saldo del comercio no aparece en los metadatos`, `${REDEEM}: fuera de la operación cambia la línea de confianza`);
  });

  it("una lectura que cambia algo", () => {
    const dir = copy();
    const touched = xdr.TransactionMeta.fromXdr(readJsonFile(join(dir, DIR, OPEN))["resultMetaXdr"] as string, "base64").toXdrObject() as Wire;
    editMeta(dir, STATUS_OPEN, (meta) => {
      meta.v4.operations[0].changes = (touched.v4.operations[0].changes as Wire[]).filter((c) => c.type === 0 && c.created.data.type === 6).slice(0, 1);
    });
    expectProblem(dir, `${STATUS_OPEN}: `, "status solo lee: no puede cambiar nada más que entradas TTL");
  });

  it("un cobro fuera de plazo o un reembolso antes de tiempo", () => {
    const [late, early] = [copy(), copy()];
    editTx(late, REDEEM, (ev) => {
      ev["ledger"] = m.pocket.redeemUntil + 1;
    });
    expectProblem(late, `${REDEEM}: el cobro está en el ledger ${m.pocket.redeemUntil + 1} y el plazo termina en el ${m.pocket.redeemUntil}`);
    editTx(early, REFUND, (ev) => {
      ev["ledger"] = m.pocket.redeemUntil;
    });
    expectProblem(early, `${REFUND}: el reembolso está en el ledger ${m.pocket.redeemUntil} y el plazo termina en el ${m.pocket.redeemUntil}: solo se puede después`);
  });

  it("un ledger que no es el que dejan escrito los metadatos", () => {
    const dir = copy();
    const { ledger } = readJsonFile(join(dir, DIR, REFUND)) as { ledger: number };
    editTx(dir, REFUND, (ev) => (ev["ledger"] = ledger + 1));
    expectProblem(dir, `${REFUND}: el archivo dice que es del ledger ${ledger + 1} y los metadatos, que del ${ledger}`);
  });

  it("un resultado que no es el de esos metadatos", () => {
    const [hash, failed, fee] = [copy(), copy(), copy()];
    editXdr(hash, REDEEM, "resultXdr", (result) => (result.result.results[0].tr.invokeHostFunctionResult.success[0] ^= 1));
    expectProblem(hash, `${REDEEM}: el resultado no lleva el hash de lo que devolvió la llamada y de sus eventos`);
    editXdr(failed, REDEEM, "resultXdr", (result) => {
      result.result.results[0].tr.invokeHostFunctionResult = xdr.InvokeHostFunctionResult.invokeHostFunctionTrapped().toXdrObject();
    });
    expectProblem(failed, `${REDEEM}: la transacción no se aplicó: txSuccess (operación 0: invokeHostFunctionTrapped)`);
    const native = Asset.native().contractId(m.networkPassphrase);
    editMeta(fee, REDEEM, (meta) => {
      const topics = [xdr.ScVal.scvSymbol("fee"), new Address(m.collector).toScVal()];
      meta.v4.events.push({ stage: 0, event: eventWire(native, topics, nativeToScVal(5n, { type: "i128" })) });
    });
    expectProblem(fee, `${REDEEM}: los eventos de comisión suman 5 stroops y el resultado cobró `);
  });

  it("otro Wasm: la huella que se firmó no es la de estos contratos", () => {
    const [open, redeem] = [copy(), copy()];
    const empty = (env: Wire) => void (env.v1.tx.ext.sorobanData.resources.footprint.readOnly = []);
    rewrite(open, OPEN, scenario.created[1]!, empty);
    expectProblem(open, `${OPEN}: la huella firmada no trae el código del contrato pocket (${m.contract.wasmSha256})`);
    rewrite(redeem, REDEEM, collector(), empty);
    expectProblem(redeem, ...["contrato pocket", "Pool", "contrato rewards"].map((name) => `${REDEEM}: la huella firmada no trae el código del ${name} (`));
  });

  // Lo que comprueba cada una se prueba en verify.test.ts; aquí, que se aplican a estas transacciones.
  const changesOf = (meta: Wire): Wire[] => meta.v4.operations[0].changes;
  const own = (meta: Wire) => (meta.v4.txChangesBefore as Wire[]).findLast((c) => c.updated?.data.type === 0)!.updated.data.account;
  const stray = eventWire(StrKey.encodeContract(Keypair.random().rawPublicKey()), [xdr.ScVal.scvSymbol("otro")], xdr.ScVal.scvVoid());
  it.each<[string, (dir: string) => void, string]>([
    ["un saldo que aparece dos veces", (dir) => editMeta(dir, REDEEM, (meta) => changesOf(meta).push(...changesOf(meta).slice(0, 2))), `${REDEEM}: en la operación, `],
    ["una secuencia que no es la de los metadatos", (dir) => editMeta(dir, REFUND, (meta) => (own(meta).seqNum += 1n)), `${REFUND}: los metadatos dejan la secuencia de `],
    ["una comisión mayor que la máxima", (dir) => editXdr(dir, OPEN, "resultXdr", (result) => (result.feeCharged = 10n ** 12n)), `${OPEN}: el resultado cobró 1000000000000 stroops (feeCharged)`],
    ["un evento suelto en la transacción", (dir) => editMeta(dir, REDEEM, (meta) => meta.v4.events.push({ stage: 0, event: stray })), "no es de comisión del contrato del XLM"],
    [
      "un diagnóstico que no es de ningún evento",
      (dir) => editMeta(dir, REDEEM, (meta) => meta.v4.diagnosticEvents.push({ inSuccessfulContractCall: true, event: stray })),
      "que no está entre los de la operación ni los de la transacción",
    ],
    [
      "una secuencia que no crece",
      (dir) => rewrite(dir, STATUS_REDEEMED, collector(), (env) => (env.v1.tx.seqNum -= 1n)),
      `no es mayor que la de ${REDEEM}`,
    ],
    [
      "un saldo que no parte de donde lo dejó la anterior",
      (dir) =>
        editMeta(dir, REFUND, (meta) => {
          for (const c of changesOf(meta)) if ((c.state ?? c.updated)?.data.type === 1) (c.state ?? c.updated).data.trustLine.balance += 1n;
        }),
      `y la última transacción anterior que lo tocó (${OPEN}) lo dejó en `,
    ],
    [
      "una subida que mueve un saldo fuera de la operación",
      (dir) =>
        editMeta(dir, UPLOAD, (meta) => {
          const { v4 } = xdr.TransactionMeta.fromXdr(readJsonFile(join(dir, DIR, REDEEM))["resultMetaXdr"] as string, "base64").toXdrObject() as Wire;
          meta.v4.txChangesAfter.push(...(v4.operations[0].changes as Wire[]).filter((c) => (c.state ?? c.updated)?.data.type === 1));
        }),
      `${UPLOAD}: fuera de la operación cambia la línea de confianza`,
    ],
    [
      "un despliegue con otro constructor",
      (dir) => rewrite(dir, DEPLOY, scenario.created[0]!, (env) => invocation(env).hostFunction.createContractV2.constructorArgs.pop()),
      `${DEPLOY}: el constructor recibe 1 argumentos y el manifiesto dice 2`,
    ],
  ])("%s", (_, tamper, problem) => {
    const dir = copy();
    tamper(dir);
    expectProblem(dir, problem);
  });

  it("una subida, un despliegue o un faucet que hacen algo más", () => {
    const [upload, deploy, faucet] = [copy(), copy(), copy()];
    const poolData = (dir: string) => {
      const { v4 } = xdr.TransactionMeta.fromXdr(readJsonFile(join(dir, DIR, REDEEM))["resultMetaXdr"] as string, "base64").toXdrObject() as Wire;
      return (v4.operations[0].changes as Wire[]).filter((c) => (c.state ?? c.updated)?.data.contractData?.durability === 1).slice(0, 2);
    };
    const poolEvent = eventWire(m.pool, [xdr.ScVal.scvSymbol("otro")], xdr.ScVal.scvVoid());
    for (const dir of [upload, deploy, faucet]) {
      const file = dir === upload ? UPLOAD : dir === deploy ? DEPLOY : FAUCET;
      editMeta(dir, file, (meta) => {
        meta.v4.operations[0].changes.push(...poolData(dir));
        meta.v4.operations[0].events.push(poolEvent);
      });
    }
    expectProblem(upload, "subir un Wasm solo guarda su código y entradas TTL", `${UPLOAD}: la operación emite 1 eventos y no tiene que emitir ninguno`);
    expectProblem(deploy, "desplegar solo escribe los datos del contrato nuevo y entradas TTL", `${DEPLOY}: la operación emite 1 eventos y no tiene que emitir ninguno`);
    expectProblem(faucet, "el faucet solo cambia las cuentas y las líneas de confianza del pagador y las suyas", `${FAUCET}: el faucet emite un evento del contrato pool`);
  });

  // Los cambios de una transacción, puestos en otra.
  const changesIn = (dir: string, file: string, type: number): Wire[] => {
    const { v4 } = xdr.TransactionMeta.fromXdr(readJsonFile(join(dir, DIR, file))["resultMetaXdr"] as string, "base64").toXdrObject() as Wire;
    return (v4.operations[0].changes as Wire[]).filter((c) => (c.created ?? c.state ?? c.updated)?.data.type === type);
  };
  const [LINE, DATA, CODE] = [1, 3, 7];
  it.each<[string, string, (dir: string) => Wire[], string]>([
    ["un cobro que cambia el saldo de otra cuenta", REDEEM, (dir) => changesIn(dir, OPEN, LINE), "redeem solo puede cambiar los saldos de"],
    [
      "un cobro que cambia otro activo del comercio",
      REDEEM,
      (dir) => changesIn(dir, REDEEM, LINE).map((c) => ((c.state ?? c.updated).data.trustLine.asset.alphaNum4.assetCode.set(Buffer.from("EURC")), c)),
      "redeem solo puede cambiar los saldos de",
    ],
    ["una subida que guarda otro código", UPLOAD, (dir) => changesIn(dir, UPLOAD, CODE).map((c) => ((c.created.data.contractCode.hash[0] ^= 1), c)), "subir un Wasm solo guarda su código y entradas TTL"],
    ["un faucet que cambia el saldo de otra cuenta", FAUCET, (dir) => changesIn(dir, REDEEM, LINE), "el faucet solo cambia las cuentas y las líneas de confianza del pagador y las suyas"],
    [
      "un faucet que le pone otra cosa al pagador",
      FAUCET,
      (dir) => {
        const [line] = changesIn(dir, FAUCET, LINE);
        const { accountId } = line.created.data.trustLine;
        return [{ type: 0, created: { ...line.created, data: { type: DATA, data: { accountId, dataName: "nota", dataValue: Buffer.from("x"), ext: { v: 0 } } } } }];
      },
      "el faucet solo cambia las cuentas y las líneas de confianza del pagador y las suyas",
    ],
  ])("%s", (_, file, extra, problem) => {
    const dir = copy();
    editMeta(dir, file, (meta) => void meta.v4.operations[0].changes.push(...extra(dir)));
    expectProblem(dir, `; ${problem}`);
  });

  it("una firma del faucet que no es suya, o una de más", () => {
    const [forged, extra] = [copy(), copy()];
    const stranger = Keypair.random().signDecorated(Buffer.alloc(32)).toXdrObject();
    editXdr(forged, FAUCET, "envelopeXdr", (env) => (env.v1.signatures[0] = stranger));
    expectProblem(forged, `${FAUCET}: el sobre no lleva una firma válida de su origen (${scenario.fake.distributor.publicKey()})`);
    editXdr(extra, FAUCET, "envelopeXdr", (env) => env.v1.signatures.push(stranger));
    expectProblem(extra, `${FAUCET}: el sobre lleva 3 firma(s) y tiene que llevar dos, la del faucet y la del pagador`);
  });

  it("la dirección del pagador en un evento de otro contrato de v2", () => {
    const dir = copy();
    const governance = (readJsonFile(join(dir, "manifest.json")) as Wire).contracts.governance.id;
    editMeta(dir, FAUCET, (meta) => void meta.v4.operations[0].events.push(eventWire(governance, [xdr.ScVal.scvSymbol("payer"), new Address(m.payer).toScVal()], xdr.ScVal.scvVoid())));
    expectProblem(dir, "la dirección del pagador aparece en un evento del contrato governance");
  });

  const opened = () => readJsonFile(join(scenario.options.outDir, DIR, OPEN))["ledger"] as number;
  const high = (signature: string) => signature.slice(0, 64) + (P256_ORDER - BigInt(`0x${signature.slice(64)}`)).toString(16).padStart(64, "0");
  it.each<[string, (manifest: Wire) => void, string]>([
    ["un bolsillo sin llaves", (x) => (x.pocket.publicKeys = []), "el bolsillo tiene 0 llaves y caben de 1 a 16"],
    ["un bolsillo de 17 llaves", (x) => (x.pocket.publicKeys = Array(17).fill(x.pocket.publicKeys[0])), "el bolsillo tiene 17 llaves y caben de 1 a 16"],
    ["un sobre por encima del tope", (x) => (x.envelope.amount = "200000001"), "el sobre es de 200000001 y puede ser de 1 a 200000000"],
    ["un sobre de cero", (x) => (x.envelope.amount = "0"), "el sobre es de 0 y puede ser de 1 a 200000000"],
    ["un plazo para pagar que ya había vencido al abrir", (x) => (x.pocket.validUntil = opened()), "el plazo para pagar es de 0 ledgers y puede ser de 1 a 120960"],
    ["un plazo de más de 7 días", (x) => (x.pocket.validUntil = opened() + 120_961), "el plazo para pagar es de 120961 ledgers y puede ser de 1 a 120960"],
    ["un plazo para cobrar que termina antes de empezar", (x) => (x.pocket.redeemUntil = x.pocket.validUntil), "el plazo para cobrar es de 0 ledgers y puede ser de 1 a 120960"],
    ["la otra forma de la firma", (x) => (x.envelope.signature = high(x.envelope.signature)), "envelope.signature no es de la llave 0 del bolsillo sobre ese sobre"],
  ])("%s: el contrato no lo habría aceptado", (_, tamper, problem) => {
    const dir = copy();
    editManifest(dir, tamper);
    expectProblem(dir, problem);
  });

  it("los dos plazos pueden ser de 7 días", () => {
    const dir = copy();
    editManifest(dir, (manifest) => {
      const pocket = manifest["pocket"] as Json;
      pocket["validUntil"] = opened() + 120_960;
      pocket["redeemUntil"] = opened() + 2 * 120_960;
    });
    expect(problemsOf(run(dir)).filter((x) => x.includes("el plazo para "))).toEqual([]);
  });

  it("un sobre sin aporte: esta evidencia tiene que enseñar uno", () => {
    const dir = copy();
    editManifest(dir, (manifest) => ((manifest["envelope"] as Json)["contribute"] = false));
    expectProblem(dir, "el sobre no da aporte y esta evidencia tiene que enseñar uno");
  });

  it("dos papeles en la misma cuenta", () => {
    const dir = copy();
    editManifest(dir, (manifest) => {
      manifest["collector"] = m.payer;
    });
    expectProblem(dir, `collector y payer son la misma cuenta (${m.payer})`);
  });

  it("un archivo que falta o uno que sobra", () => {
    const [missing, extra] = [copy(), copy()];
    rmSync(join(missing, DIR, REFUND));
    expectProblem(missing, `${REFUND}: falta el archivo de la transacción refund-pocket`);
    writeFileSync(join(extra, DIR, "notas.txt"), "hola\n");
    expectProblem(extra, "notas.txt");
  });
});

it("desde la línea de órdenes: sin despliegue, bien y alterado", async () => {
  const cli = async (root: string) => {
    const [out, err]: [string[], string[]] = [[], []];
    const code = await main(["verify-pocket", "--check"], {}, { out: (l) => out.push(l), err: (l) => err.push(l) }, { repoRoot: root });
    return { code, out, err };
  };
  expect(await cli(tempDir())).toEqual({ code: 0, out: [NO_POCKET_YET], err: [] });
  const dir = copy();
  expect(await cli(dir)).toEqual({ code: 0, out: [`verify-pocket: todo cuadra y ${DIR}/REPORT.md está al día`], err: [] });
  editFile(join(dir, "manifest.json"), (v2) => (v2["release"] = "v0.7.0-alpha.1"));
  expect((await cli(dir)).out.at(-1)).toContain("no se compara con él");
  writeFileSync(join(dir, DIR, "REPORT.md"), "otro\n");
  const bad = await cli(dir);
  expect(bad.code).toBe(1);
  expect(bad.err.at(-1)).toBe("verify-pocket: 1 problema(s)");
});

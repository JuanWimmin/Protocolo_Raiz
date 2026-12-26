import { readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import { Address, Keypair, StrKey, TransactionBuilder, nativeToScVal, xdr, type Transaction } from "@stellar/stellar-sdk";
import { main } from "../src/main.ts";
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
const OPEN = "04-open-pocket.json";
const STATUS_OPEN = "05-status-open.json";
const REDEEM = "06-redeem-envelope.json";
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

  it("sigue valiendo si después se despliega otra v2", () => {
    const dir = copy();
    editFile(join(dir, "manifest.json"), (v2) => {
      v2["release"] = "v0.7.0-alpha.1";
      (v2["contracts"] as { pool: { id: string } }).pool.id = another(m.pool) as string;
    });
    expect(run(dir).status).toBe("ok");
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
  // El informe dice de estos que no están comprobados.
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

  it("cambiar cualquiera de cada transacción se nota, menos el ledger y la hora si siguen en orden", () => {
    for (const { file } of m.transactions) {
      const loose = unnoticed(`${DIR}/${file}`).filter((field) => field !== "ledger" && field !== "createdAt");
      expect(loose, file).toEqual([]);
    }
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
    ["otro Pool en el manifiesto de v2", (dir) => editFile(join(dir, "manifest.json"), (v2) => (((v2["contracts"] as Json)["pool"] as Json)["id"] = OTHER)), `y el manifiesto de v2 (v0.5.0-alpha.1) dice ${OTHER}`],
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

  it("un cobro que hace el propio pagador", () => {
    const dir = copy();
    const payer = scenario.created[1]!;
    rewrite(dir, REDEEM, payer, (env) => {
      env.v1.tx.sourceAccount.ed25519 = payer.rawPublicKey();
    });
    expectProblem(dir, `${REDEEM}: `, m.payer);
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

  it("un evento cambiado, de menos o de más", () => {
    const [changed, missing, extra] = [copy(), copy(), copy()];
    editMeta(changed, REDEEM, (meta) => {
      const own = (meta.v4.operations[0].events as Wire[]).find((e) => text(e.body.v0.topics[0].sym) === "pocket_redeemed");
      own.body.v0.data.map.find((e: Wire) => text(e.key.sym) === "contribution").val.i128.lo = 1n;
    });
    expectProblem(changed, `${REDEEM}: el evento 3 de la operación`);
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
  writeFileSync(join(dir, DIR, "REPORT.md"), "otro\n");
  const bad = await cli(dir);
  expect(bad.code).toBe(1);
  expect(bad.err.at(-1)).toBe("verify-pocket: 1 problema(s)");
});

import { createHash } from "node:crypto";
import { appendFileSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { afterAll, beforeAll, describe, expect, it } from "vitest";
import {
  Account,
  Address,
  Asset,
  Keypair,
  MuxedAccount,
  Networks,
  Operation,
  StrKey,
  TransactionBuilder,
  nativeToScVal,
  xdr,
  type Transaction,
} from "@stellar/stellar-sdk";
import { chargedText, ttlSimulationText } from "../src/fees.ts";
import { writeCanonicalJson } from "../src/jsonfile.ts";
import type { Manifest } from "../src/schema.ts";
import { NOTHING_TO_VERIFY, verify, type VerifyResult } from "../src/verify.ts";
import { paymentV2Event } from "./support/fake-network.ts";
import { cleanTemps, copyOut, makeScenario, runScenario, tempDir, type Scenario } from "./support/scenario.ts";

afterAll(cleanTemps);

let fixture: string;
let manifest: Manifest;
let scenario: Scenario;

beforeAll(async () => {
  // Evidencia sintética completa: un despliegue contra la red falsa, con metadatos v4 como los de hoy.
  const s = makeScenario();
  const result = await runScenario(s);
  fixture = s.outDir;
  manifest = result.manifest;
  scenario = s;
});

const UPLOAD_POOL = "01-upload-pool.json";
const UPLOAD_GOVERNANCE = "02-upload-governance.json";
const DEPLOY_POOL = "06-deploy-pool.json";
const TRUSTLINE_A = "12-trustline-merchant-a.json";
const FAUCET = "16-faucet-payer.json";
const PAY_ON = "17-payment-a-contribute-on.json";
const PAY_OFF = "18-payment-b-contribute-off.json";

// Las cuentas de un solo uso del despliegue, en el orden en que las crea: desplegador, comercio A,
// comercio B y pagador. Los tests las usan para firmar sobres alterados.
const deployerKey = (): Keypair => scenario.created[0]!;
const payerKey = (): Keypair => scenario.created[3]!;

const muxedOf = (g: string, id = "7"): string => new MuxedAccount(new Account(g, "0"), id).accountId();

function run(dir: string, check = false): VerifyResult {
  return verify({
    manifestPath: join(dir, "manifest.json"),
    deploymentsPath: join(dir, "deployments.json"),
    evidenceDir: join(dir, "evidence", "e2"),
    check,
    displayRoot: dir,
  });
}

function messages(result: VerifyResult): string[] {
  expect(result.status).toBe("failed");
  return result.status === "failed" ? result.problems.map((p) => `${p.file}: ${p.message}`) : [];
}

function expectProblem(result: VerifyResult, fragment: string): void {
  const all = messages(result);
  expect(all.some((m) => m.includes(fragment)), `ningún problema contiene "${fragment}":\n${all.join("\n")}`).toBe(true);
}

type Json = Record<string, unknown>;

function evidencePath(dir: string, file: string): string {
  return join(dir, "evidence", "e2", file);
}

function readEvidence(dir: string, file: string): Json {
  return JSON.parse(readFileSync(evidencePath(dir, file), "utf8")) as Json;
}

function editEvidence(dir: string, file: string, edit: (ev: Json) => void): void {
  const path = evidencePath(dir, file);
  const ev = JSON.parse(readFileSync(path, "utf8")) as Json;
  edit(ev);
  writeCanonicalJson(path, ev);
}

// Los objetos "wire" del SDK: uniones como { type, <brazo> } o { v, <brazo> }.
// eslint-disable-next-line @typescript-eslint/no-explicit-any
type Wire = any;

function editMeta(dir: string, file: string, edit: (meta: Wire) => void): void {
  editEvidence(dir, file, (ev) => {
    const wire = xdr.TransactionMeta.fromXdr(ev["resultMetaXdr"] as string, "base64").toXdrObject() as Wire;
    edit(wire);
    ev["resultMetaXdr"] = xdr.TransactionMeta.fromXdrObject(wire).toXdr("base64");
  });
}

function loadTx(dir: string, file: string): Transaction {
  return TransactionBuilder.fromXdr(readEvidence(dir, file)["envelopeXdr"] as string, manifest.networkPassphrase) as Transaction;
}

function editEnvelope(dir: string, file: string, edit: (tx: Transaction) => Transaction): void {
  editEvidence(dir, file, (ev) => {
    const tx = TransactionBuilder.fromXdr(ev["envelopeXdr"] as string, manifest.networkPassphrase) as Transaction;
    ev["envelopeXdr"] = edit(tx).toXDR();
  });
}

/**
 * Pone otro sobre en un archivo de evidencia, con su hash nuevo en el archivo y en todo el
 * manifiesto donde estuviera el viejo: lo que haría quien falsifica la evidencia con las claves.
 */
function replaceEnvelope(dir: string, file: string, tx: Transaction): string {
  const path = evidencePath(dir, file);
  const ev = JSON.parse(readFileSync(path, "utf8")) as Json;
  const old = ev["hash"] as string;
  const hash = Buffer.from(tx.hash()).toString("hex");
  ev["envelopeXdr"] = tx.toXDR();
  ev["hash"] = hash;
  writeCanonicalJson(path, ev);
  const manifestPath = join(dir, "manifest.json");
  writeFileSync(manifestPath, readFileSync(manifestPath, "utf8").split(old).join(hash));
  return hash;
}

/** Cambia el sobre en su forma "wire", lo firma de nuevo con `signers` y lo pone con su hash nuevo. */
function rewriteEnvelope(dir: string, file: string, edit: (env: Wire) => void, signers: readonly Keypair[]): Transaction {
  const wire = xdr.TransactionEnvelope.fromXdr(readEvidence(dir, file)["envelopeXdr"] as string, "base64").toXdrObject() as Wire;
  edit(wire);
  wire.v1.signatures = [];
  const tx = TransactionBuilder.fromXdr(xdr.TransactionEnvelope.fromXdrObject(wire).toXdr("base64"), manifest.networkPassphrase) as Transaction;
  for (const kp of signers) tx.sign(kp);
  replaceEnvelope(dir, file, tx);
  return tx;
}

function editManifest(dir: string, edit: (m: Json) => void): void {
  const path = join(dir, "manifest.json");
  const m = JSON.parse(readFileSync(path, "utf8")) as Json;
  edit(m);
  writeCanonicalJson(path, m);
}

function editJson(path: string, edit: (value: Json) => Json): void {
  writeCanonicalJson(path, edit(JSON.parse(readFileSync(path, "utf8")) as Json));
}

/** Un texto XDR decodificado llega como XdrString (o bytes) en los objetos "wire". */
const text = (x: unknown): string => (x instanceof Uint8Array ? Buffer.from(x).toString("utf8") : String(x));

function paymentEvent(meta: Wire): Wire {
  const events = meta.v4.operations[0].events as Wire[];
  const found = events.find((e) => text(e.body.v0.topics[0].sym) === "payment_v2");
  if (found === undefined) throw new Error("no hay evento payment_v2 en los metadatos");
  return found;
}

/** Un evento de contrato en forma "wire". */
function eventWire(contract: string, topics: xdr.ScVal[], data: xdr.ScVal, type = xdr.ContractEventType.contract): Wire {
  const sc = new Address(contract).toScAddress();
  if (sc.type !== "scAddressTypeContract") throw new Error(`${contract} no es un contrato`);
  return new xdr.ContractEvent({
    ext: xdr.ExtensionPoint.v0(),
    contractId: sc.contractId,
    type,
    body: xdr.ContractEventBody.v0(new xdr.ContractEventV0({ topics, data })),
  }).toXdrObject();
}

/** La misma transacción con otra operación; conserva las firmas del original (que ya no valen). */
function withOperation(tx: Transaction, op: xdr.Operation): Transaction {
  const rebuilt = TransactionBuilder.cloneFrom(tx, { fee: tx.fee, networkPassphrase: manifest.networkPassphrase }).clearOperations().addOperation(op).build();
  for (const sig of tx.signatures) rebuilt.signatures.push(sig);
  return rebuilt;
}

/** La misma transacción con una operación más al final, sin firmas. */
function withExtraOperation(tx: Transaction, op: xdr.Operation): Transaction {
  const perOperation = String(Math.floor(Number(tx.fee) / tx.operations.length));
  return TransactionBuilder.cloneFrom(tx, { fee: perOperation, networkPassphrase: manifest.networkPassphrase }).addOperation(op).build();
}

function resigned(tx: Transaction, ...signers: Keypair[]): Transaction {
  tx.signatures.splice(0, tx.signatures.length);
  for (const kp of signers) tx.sign(kp);
  return tx;
}

const publicKeyOf = (g: string): xdr.PublicKey => xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(g));

function accountEntry(g: string, balance: bigint, seq: bigint): xdr.LedgerEntry {
  return new xdr.LedgerEntry({
    lastModifiedLedgerSeq: 1,
    data: xdr.LedgerEntryData.account(
      new xdr.AccountEntry({
        accountId: publicKeyOf(g),
        balance,
        seqNum: seq,
        numSubEntries: 0,
        inflationDest: null,
        flags: 0,
        homeDomain: "",
        thresholds: new Uint8Array([1, 0, 0, 0]),
        signers: [],
        ext: xdr.AccountEntryExt.v0(),
      }),
    ),
    ext: xdr.LedgerEntryExt.v0(),
  });
}

function trustlineEntry(g: string, asset: Asset, balance: bigint): xdr.LedgerEntry {
  return new xdr.LedgerEntry({
    lastModifiedLedgerSeq: 1,
    data: xdr.LedgerEntryData.trustline(
      new xdr.TrustLineEntry({
        accountId: publicKeyOf(g),
        asset: asset.toTrustLineXDRObject(),
        balance,
        limit: 1n << 62n,
        flags: 1,
        ext: xdr.TrustLineEntryExt.v0(),
      }),
    ),
    ext: xdr.LedgerEntryExt.v0(),
  });
}

/** Un cambio de saldo (estado anterior y actualizado) en forma "wire". */
function changePair(before: xdr.LedgerEntry, after: xdr.LedgerEntry): Wire[] {
  return [xdr.LedgerEntryChange.ledgerEntryState(before).toXdrObject(), xdr.LedgerEntryChange.ledgerEntryUpdated(after).toXdrObject()];
}

/** 123456789 → "123 456 789", como el REPORT. */
const grouped = (value: bigint | string): string => BigInt(value).toString().replace(/\B(?=(\d{3})+(?!\d))/g, " ");

describe("verify sobre evidencia sintética completa", () => {
  it("pasa, escribe REPORT.md y el informe no cambia entre ejecuciones", () => {
    const dir = copyOut(fixture);
    rmSync(evidencePath(dir, "REPORT.md"));
    const first = run(dir);
    expect(first.status).toBe("ok");
    const report = readFileSync(evidencePath(dir, "REPORT.md"), "utf8");
    expect(run(dir).status).toBe("ok");
    expect(readFileSync(evidencePath(dir, "REPORT.md"), "utf8")).toBe(report);
    expect(run(dir, true).status).toBe("ok");
    const on = manifest.payments[0]!;
    expect(report).toContain(`https://stellar.expert/explorer/testnet/tx/${on.tx}`);
    expect(report).toContain("datos: asset `CAQCFVLOBK5GIULPNZRGATJJMIZL5BSP7X5YJVMGCPTUEPFM4AVSRCJU`, price `123456789`, contribution `2469135`, contribute `true`");
    expect(report).toContain("| Pool | `" + manifest.contracts.pool.id + "` | 0 (la entrada no existía) | 2 469 135 (0,2469135 USDC) | +2 469 135 |");
    expect(report).toContain("c = floor(123 456 789 × 200 / 10 000) = 2 469 135");
    expect(report).not.toMatch(/generado el|generated/i);
  });

  it("sin manifiesto ni evidencia no hay nada que verificar", () => {
    const dir = tempDir();
    expect(run(dir)).toEqual({ status: "none", message: NOTHING_TO_VERIFY });
    expect(run(dir, true)).toEqual({ status: "none", message: NOTHING_TO_VERIFY });
  });

  it("un manifiesto sin evidencia, o evidencia sin manifiesto, falla", () => {
    const a = copyOut(fixture);
    rmSync(join(a, "evidence"), { recursive: true });
    expectProblem(run(a), "evidence/e2: no existe y sí existe manifest.json");
    const b = copyOut(fixture);
    rmSync(join(b, "manifest.json"));
    expectProblem(run(b), "manifest.json: no existe y sí existe evidence/e2");
    const c = copyOut(fixture);
    rmSync(join(c, "deployments.json"));
    expectProblem(run(c), "deployments.json: no existe");
  });
});

describe("verify detecta cada alteración", () => {
  it("un saldo cambiado", () => {
    const dir = copyOut(fixture);
    const merchant = StrKey.decodeEd25519PublicKey(manifest.seed.merchants[0]!.address);
    editMeta(dir, PAY_ON, (meta) => {
      for (const change of meta.v4.operations[0].changes as Wire[]) {
        if (change.type === 1 && change.updated.data.type === 1 && Buffer.from(change.updated.data.trustLine.accountId.ed25519).equals(Buffer.from(merchant))) {
          change.updated.data.trustLine.balance += 1n;
        }
      }
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: el saldo del comercio cambia en 123456790 y tiene que cambiar en 123456789`);
  });

  it("el aporte cambiado en el evento", () => {
    const dir = copyOut(fixture);
    editMeta(dir, PAY_ON, (meta) => {
      const entry = (paymentEvent(meta).body.v0.data.map as Wire[]).find((e) => text(e.key.sym) === "contribution");
      entry.val.i128.lo = 2_469_136n;
    });
    expectProblem(run(dir), "contribution del evento es 2469136 y tiene que ser 2469135");
  });

  it("un tema del evento que falta", () => {
    const dir = copyOut(fixture);
    editMeta(dir, PAY_OFF, (meta) => {
      paymentEvent(meta).body.v0.topics.pop();
    });
    expectProblem(run(dir), "el evento payment_v2 tiene 2 temas y la sección 4 pide 3 (payment_v2, territory, merchant)");
  });

  it("la dirección del pagador en el evento", () => {
    const dir = copyOut(fixture);
    editMeta(dir, PAY_OFF, (meta) => {
      paymentEvent(meta).body.v0.data.map.push({ key: { type: 15, sym: "payer" }, val: new Address(manifest.payer.address).toScVal().toXdrObject() });
    });
    expectProblem(run(dir), "la dirección del pagador aparece en un evento del contrato pool");
  });

  it("la dirección del pagador en un evento de otro contrato de RAÍZ (Rewards)", () => {
    const dir = copyOut(fixture);
    const event = eventWire(manifest.contracts.rewards.id, [xdr.ScVal.scvSymbol("points"), new Address(manifest.payer.address).toScVal()], xdr.ScVal.scvU32(24));
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].events.push(event);
    });
    expectProblem(run(dir), "la dirección del pagador aparece en un evento del contrato rewards");
  });

  it("una transferencia de más a un tercero", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const asset = new Asset(manifest.asset.code, manifest.asset.issuer);
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].changes.push(...changePair(trustlineEntry(third, asset, 0n), trustlineEntry(third, asset, 1_000n)));
    });
    // C7b: la lista cerrada de un pago dice qué puede cambiar (antes: "solo cambian los saldos de USDC…").
    expectProblem(
      run(dir),
      `la operación cambia la línea de confianza ${manifest.asset.code}:${manifest.asset.issuer} de ${third} en +1000; en un pago solo pueden cambiar las líneas de confianza de USDC del pagador y del comercio`,
    );
  });

  it("un hash de transacción cambiado en el manifiesto", () => {
    const dir = copyOut(fixture);
    editManifest(dir, (m) => {
      (m["payments"] as Json[])[0]!["tx"] = "0".repeat(64);
    });
    expectProblem(run(dir), `payments[0].tx es ${"0".repeat(64)} y la transacción payment-a-contribute-on de transactions es ${manifest.payments[0]!.tx}`);
  });

  it("el SHA-256 de un Wasm cambiado en el manifiesto", () => {
    const dir = copyOut(fixture);
    const other = "ab".repeat(32);
    editManifest(dir, (m) => {
      ((m["contracts"] as Json)["pool"] as Json)["wasmSha256"] = other;
    });
    const result = run(dir);
    expectProblem(result, `el Wasm del sobre tiene SHA-256 ${manifest.contracts.pool.wasmSha256} y el manifiesto dice ${other}`);
    expectProblem(result, `deployments.json: contracts.pool.wasmHash es ${manifest.contracts.pool.wasmSha256} y el manifiesto dice ${other}`);
  });

  it("otro Wasm en el sobre de la subida", () => {
    const dir = copyOut(fixture);
    const other = new Uint8Array([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
    editEnvelope(dir, UPLOAD_POOL, (tx) => withOperation(tx, Operation.uploadContractWasm({ wasm: other })));
    const result = run(dir);
    expectProblem(result, "evidence/e2/01-upload-pool.json: el Wasm del sobre tiene SHA-256 ");
    expectProblem(result, "el hash recalculado del sobre con la passphrase es ");
  });

  it("un argumento del constructor cambiado en el sobre", () => {
    const dir = copyOut(fixture);
    const intruder = StrKey.encodeContract(Keypair.random().rawPublicKey());
    editEnvelope(dir, DEPLOY_POOL, (tx) => {
      const op = tx.operations[0]!;
      if (op.type !== "invokeHostFunction" || op.func.type !== "hostFunctionTypeCreateContractV2") throw new Error("se esperaba un despliegue");
      const args = op.func.createContractV2;
      if (args.contractIdPreimage.type !== "contractIdPreimageFromAddress" || args.executable.type !== "contractExecutableWasm") throw new Error("despliegue inesperado");
      const ctor = [...args.constructorArgs];
      ctor[3] = new Address(intruder).toScVal();
      return withOperation(
        tx,
        Operation.createCustomContract({
          address: Address.fromScAddress(args.contractIdPreimage.fromAddress.address),
          wasmHash: args.executable.wasmHash.value,
          salt: args.contractIdPreimage.fromAddress.salt.value,
          constructorArgs: ctor,
        }),
      );
    });
    expectProblem(run(dir), `el argumento treasury del constructor es ${intruder} y el manifiesto dice ${manifest.contracts.treasury.id}`);
  });

  it("un argumento del constructor cambiado en el manifiesto", () => {
    const dir = copyOut(fixture);
    editManifest(dir, (m) => {
      const args = ((m["contracts"] as Json)["rewards"] as Json)["constructorArgs"] as Json[];
      args[2]!["value"] = manifest.contracts.treasury.id;
    });
    expectProblem(run(dir), "contracts.rewards.constructorArgs no enlaza los contratos como pide la sección 4");
  });

  it("la firma del pagador sacada de otro sobre", () => {
    const dir = copyOut(fixture);
    const otherTx = loadTx(dir, PAY_OFF);
    editEnvelope(dir, PAY_ON, (tx) => {
      tx.signatures.splice(0, tx.signatures.length, ...otherTx.signatures);
      return tx;
    });
    const all = messages(run(dir));
    expect(all).toEqual([`evidence/e2/${PAY_ON}: el sobre no lleva una firma válida del pagador sobre el hash de esta transacción`]);
  });

  it("los dos pagos con la misma bandera", () => {
    const dir = copyOut(fixture);
    editManifest(dir, (m) => {
      const p = (m["payments"] as Json[])[1]!;
      p["contribute"] = true;
      p["contribution"] = "2469135";
    });
    expectProblem(run(dir), "tiene que haber exactamente un pago con el aporte encendido y uno apagado; hay 2 encendido(s) y 0 apagado(s)");
  });

  it("un archivo nombrado que falta", () => {
    const dir = copyOut(fixture);
    rmSync(evidencePath(dir, "13-register-merchant-a.json"));
    expectProblem(run(dir), "evidence/e2/13-register-merchant-a.json: falta el archivo de la transacción register-merchant-a");
  });

  it("un archivo de más en la carpeta de evidencia", () => {
    const dir = copyOut(fixture);
    writeFileSync(evidencePath(dir, "19-extra.json"), "{}\n");
    expectProblem(run(dir), "evidence/e2/19-extra.json: el manifiesto no nombra este archivo");
  });

  it("REPORT.md desactualizado con --check (y sin escribir nada)", () => {
    const dir = copyOut(fixture);
    appendFileSync(evidencePath(dir, "REPORT.md"), "\nUna línea añadida a mano.\n");
    const before = readFileSync(evidencePath(dir, "REPORT.md"), "utf8");
    expectProblem(run(dir, true), "evidence/e2/REPORT.md: no es el que genera verify con estos archivos");
    expect(readFileSync(evidencePath(dir, "REPORT.md"), "utf8")).toBe(before);
    rmSync(evidencePath(dir, "REPORT.md"));
    expectProblem(run(dir, true), "evidence/e2/REPORT.md: no existe");
  });

  it("un JSON que no está en la forma canónica", () => {
    const dir = copyOut(fixture);
    const path = join(dir, "deployments.json");
    writeFileSync(path, readFileSync(path, "utf8").replace(/\n/g, "\r\n"));
    expectProblem(run(dir), "deployments.json: no está en la forma canónica");
  });
});

describe("hallazgo 1: el control del faucet con la dirección muxed (M…) del pagador", () => {
  it("una operación del faucet con origen en la M… del pagador que no es changeTrust", () => {
    const dir = copyOut(fixture);
    const muxed = muxedOf(payerKey().publicKey());
    const drain = Operation.payment({ source: muxed, destination: scenario.fake.distributor.publicKey(), asset: Asset.native(), amount: "9000" });
    replaceEnvelope(dir, FAUCET, resigned(withExtraOperation(loadTx(dir, FAUCET), drain), scenario.fake.distributor, payerKey()));
    expectProblem(run(dir), `evidence/e2/${FAUCET}: la operación 4 tiene como origen al pagador (${muxed}) y es payment, no changeTrust`);
  });

  it("una transacción del faucet cuyo origen es el pagador, como M… o como G…", () => {
    for (const source of [muxedOf(payerKey().publicKey()), payerKey().publicKey()]) {
      const dir = copyOut(fixture);
      const original = loadTx(dir, FAUCET);
      const account = source.startsWith("M") ? new MuxedAccount(new Account(payerKey().publicKey(), "1"), "7") : new Account(source, "1");
      const builder = new TransactionBuilder(account, { fee: "1000", networkPassphrase: manifest.networkPassphrase });
      for (const op of original.operations) {
        if (op.type === "payment") builder.addOperation(Operation.payment({ source: op.source ?? original.source, destination: op.destination, asset: op.asset, amount: op.amount }));
        else if (op.type === "changeTrust" && op.line instanceof Asset) builder.addOperation(Operation.changeTrust({ asset: op.line }));
      }
      const tx = builder.setTimeout(300).build();
      tx.sign(scenario.fake.distributor, payerKey());
      replaceEnvelope(dir, FAUCET, tx);
      expectProblem(run(dir), `evidence/e2/${FAUCET}: el origen de la transacción es el pagador (${source})`);
    }
  });
});

describe("hallazgo 2: fees, contra la evidencia y con frases que salen de los números", () => {
  const charged = (m: Json, i: number): Json => (((m["fees"] as Json)["charged"] as Json)["transactions"] as Json[])[i]!;
  const simulation = (m: Json, i: number): Json => (((m["fees"] as Json)["ttlExtension"] as Json)["simulations"] as Json[])[i]!;
  const after = (m: Json): Json => (m["fees"] as Json)["ttlAfterDeploy"] as Json;

  it("una comisión cobrada o un alquiler que no son los del resultado y los metadatos", () => {
    const dir = copyOut(fixture);
    const real = manifest.fees.charged.transactions[0]!;
    editManifest(dir, (m) => {
      charged(m, 0)["feeCharged"] = "1";
      charged(m, 0)["rentFeeCharged"] = "7";
    });
    const result = run(dir);
    expectProblem(result, `manifest.json: fees.charged.transactions[0].feeCharged es 1 y el resultado de upload-pool cobró ${real.feeCharged}`);
    expectProblem(result, `manifest.json: fees.charged.transactions[0].rentFeeCharged es 7 y los metadatos de upload-pool dicen ${real.rentFeeCharged}`);
  });

  it("un hash que no es el de la transacción que nombra", () => {
    const dir = copyOut(fixture);
    editManifest(dir, (m) => {
      charged(m, 3)["hash"] = "0".repeat(64);
    });
    expectProblem(run(dir), `fees.charged.transactions[3].hash es ${"0".repeat(64)} y la transacción upload-rewards es ${manifest.contracts.rewards.uploadTx}`);
  });

  it("las transacciones cobradas en otro orden", () => {
    const dir = copyOut(fixture);
    editManifest(dir, (m) => {
      const list = ((m["fees"] as Json)["charged"] as Json)["transactions"] as Json[];
      list.reverse();
    });
    expectProblem(run(dir), "fees.charged.transactions tiene que traer las subidas y los despliegues en su orden");
  });

  it("una frase que no sale de sus números", () => {
    const dir = copyOut(fixture);
    editManifest(dir, (m) => {
      charged(m, 0)["text"] = "La transacción upload-pool cobró 1 stroop en total. Lo certificó un auditor externo.";
      (after(m)["contracts"] as Json[])[0]!["text"] = "La instancia del Pool vive para siempre.";
    });
    const result = run(dir);
    expectProblem(result, "fees.charged.transactions[0].text no es la frase que sale de sus números");
    expectProblem(result, "fees.ttlAfterDeploy.contracts[0].text no es la frase que sale de sus números");
  });

  it("REPORT.md escribe las comisiones de la evidencia y rotula el TTL como medido por deploy, no verificado", () => {
    const dir = copyOut(fixture);
    rmSync(evidencePath(dir, "REPORT.md"));
    expect(run(dir).status).toBe("ok");
    const report = readFileSync(evidencePath(dir, "REPORT.md"), "utf8");
    const ev = readEvidence(dir, UPLOAD_POOL);
    const fee = xdr.TransactionResult.fromXdr(ev["resultXdr"] as string, "base64").feeCharged;
    expect(report).toContain("## Comisiones cobradas (comprobadas contra la evidencia)");
    expect(report).toContain(`La transacción upload-pool cobró ${grouped(fee)} stroops en total`);
    expect(report).toContain("## TTL (medido por deploy, no verificado)");
  });

  it("una simulación de TTL incoherente: vencimiento no posterior al ledger leído, o leída antes de la subida", () => {
    const dir = copyOut(fixture);
    const upload = readEvidence(dir, UPLOAD_GOVERNANCE)["ledger"] as number;
    editManifest(dir, (m) => {
      const s0 = simulation(m, 0);
      s0["liveUntilLedgerSeq"] = s0["latestLedger"];
      simulation(m, 2)["latestLedger"] = upload - 1;
    });
    const result = run(dir);
    expectProblem(result, "fees.ttlExtension.simulations[0].liveUntilLedgerSeq");
    expectProblem(result, "tiene que ser mayor que el ledger leído");
    expectProblem(result, `fees.ttlExtension.simulations[2] se leyó en el ledger ${upload - 1}, antes de la subida de governance (ledger ${upload})`);
  });

  it("el TTL tras el despliegue con otro ID, o leído antes del último despliegue", () => {
    const dir = copyOut(fixture);
    const other = StrKey.encodeContract(Keypair.random().rawPublicKey());
    const lastDeploy = readEvidence(dir, "10-deploy-yield_adapter.json")["ledger"] as number;
    editManifest(dir, (m) => {
      (after(m)["contracts"] as Json[])[1]!["id"] = other;
      after(m)["readAtLedger"] = lastDeploy - 1;
    });
    const result = run(dir);
    expectProblem(result, `fees.ttlAfterDeploy.contracts[1].id es ${other} y el manifiesto dice ${manifest.contracts.governance.id}`);
    expectProblem(result, `fees.ttlAfterDeploy.readAtLedger (${lastDeploy - 1}) es anterior al último despliegue (deploy-yield_adapter, ledger ${lastDeploy})`);
  });
});

describe("hallazgo 3: D-21 ve al pagador en cualquiera de sus formas", () => {
  // Un evento más del Pool, con el pagador escondido en sus datos: así el único problema es ese.
  const variants: ReadonlyArray<[string, () => xdr.ScVal]> = [
    ["como ScAddress muxed (la misma ed25519)", () => new Address(muxedOf(payerKey().publicKey())).toScVal()],
    ["como G… dentro de un texto", () => xdr.ScVal.scvString(`pagador ${payerKey().publicKey()}`)],
    ["como G… en minúsculas dentro de un texto", () => xdr.ScVal.scvString(payerKey().publicKey().toLowerCase())],
    ["como M… dentro de un texto", () => xdr.ScVal.scvString(`ref:${muxedOf(payerKey().publicKey())}`)],
    ["como el hexadecimal de su clave dentro de un texto", () => xdr.ScVal.scvString(Buffer.from(payerKey().rawPublicKey()).toString("hex"))],
    ["como el hexadecimal en mayúsculas dentro de un texto", () => xdr.ScVal.scvString(Buffer.from(payerKey().rawPublicKey()).toString("hex").toUpperCase())],
    ["como los bytes de su clave", () => xdr.ScVal.scvBytes(Buffer.from(payerKey().rawPublicKey()))],
  ];
  for (const [label, value] of variants) {
    it(label, () => {
      const dir = copyOut(fixture);
      const event = eventWire(manifest.contracts.pool.id, [xdr.ScVal.scvSymbol("audit")], xdr.ScVal.scvVec([xdr.ScVal.scvU32(1), value()]));
      editMeta(dir, PAY_ON, (meta) => {
        meta.v4.operations[0].events.push(event);
      });
      const all = messages(run(dir));
      expect(all.filter((m) => m.includes("la dirección del pagador aparece en un evento del contrato pool")), all.join("\n")).toHaveLength(1);
    });
  }

  it("el REPORT dice qué formas del pagador se buscaron", () => {
    const report = readFileSync(join(fixture, "evidence", "e2", "REPORT.md"), "utf8");
    expect(report).toContain("ningún evento de tipo contract de los contratos de RAÍZ lleva al pagador");
    expect(report).toContain(
      "ni su dirección G…, ni una dirección muxed (M…) con su clave, ni su G… o una M… suya dentro de un texto, un símbolo o unos bytes (en mayúsculas o en minúsculas), ni su clave en hexadecimal",
    );
  });
});

describe("hallazgo 4: solo testnet", () => {
  it("un nombre de red que no es testnet", () => {
    const dir = copyOut(fixture);
    for (const file of ["manifest.json", "deployments.json"]) editJson(join(dir, file), (v) => ({ ...v, network: "futurenet" }));
    expectProblem(run(dir), "manifest.json: network es futurenet y esta herramienta solo verifica despliegues en testnet");
  });

  it("una passphrase que no es la de testnet, aunque el nombre diga testnet", () => {
    const dir = copyOut(fixture);
    editJson(join(dir, "deployments.json"), (v) => ({ ...v, networkPassphrase: Networks.STANDALONE }));
    editManifest(dir, (m) => {
      m["networkPassphrase"] = Networks.STANDALONE;
      (m["asset"] as Json)["networkPassphrase"] = Networks.STANDALONE;
    });
    expectProblem(run(dir), `manifest.json: networkPassphrase es "${Networks.STANDALONE}" y la de testnet es "${Networks.TESTNET}"`);
  });
});

describe("hallazgo 6: en un pago no cambia ningún otro saldo", () => {
  const payer = (): string => manifest.payer.address;

  it("XLM del pagador hacia un tercero dentro de la operación", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].changes.push(
        ...changePair(accountEntry(payer(), 90_000_000_000n, 1n), accountEntry(payer(), 10_000_000_000n, 1n)),
        ...changePair(accountEntry(third, 0n, 1n), accountEntry(third, 80_000_000_000n, 1n)),
      );
    });
    const result = run(dir);
    expectProblem(result, `la operación cambia el saldo de XLM de ${payer()} (el pagador) en -80000000000`);
    expectProblem(result, `la operación cambia el saldo de XLM de ${third} en +80000000000`);
  });

  it("otro activo (BLND) del pagador hacia un tercero dentro de la operación", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const blnd = scenario.fake.otherAsset;
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].changes.push(
        ...changePair(trustlineEntry(payer(), blnd, 100_000_000n), trustlineEntry(payer(), blnd, 0n)),
        ...changePair(trustlineEntry(third, blnd, 0n), trustlineEntry(third, blnd, 100_000_000n)),
      );
    });
    expectProblem(run(dir), `la operación cambia la línea de confianza BLND:${blnd.getIssuer()} de ${payer()} (el pagador) en -100000000`);
  });

  it("XLM de un tercero fuera de la operación, o más XLM del pagador que la comisión máxima del sobre", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const fee = BigInt(loadTx(dir, PAY_ON).fee);
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.txChangesBefore.push(...changePair(accountEntry(third, 0n, 1n), accountEntry(third, 5n, 1n)));
      meta.v4.txChangesAfter.push(...changePair(accountEntry(payer(), 10n ** 10n, 1n), accountEntry(payer(), 10n ** 10n - fee - 1n, 1n)));
    });
    const result = run(dir);
    expectProblem(result, `fuera de la operación cambia el saldo de XLM de ${third} en +5; ahí solo puede cambiar el XLM de la cuenta origen, por la comisión`);
    expectProblem(result, `fuera de la operación el XLM de la cuenta origen (${payer()}) cambia en`);
  });
});

describe("hallazgo 7: firmas de todos los sobres", () => {
  it("una subida firmada por otra clave", () => {
    const dir = copyOut(fixture);
    editEnvelope(dir, UPLOAD_POOL, (tx) => resigned(tx, Keypair.random()));
    expectProblem(run(dir), `evidence/e2/${UPLOAD_POOL}: el sobre no lleva una firma válida del desplegador sobre el hash de esta transacción`);
  });

  it("un despliegue sin ninguna firma", () => {
    const dir = copyOut(fixture);
    editEnvelope(dir, DEPLOY_POOL, (tx) => resigned(tx));
    expectProblem(run(dir), `evidence/e2/${DEPLOY_POOL}: el sobre no lleva ninguna firma`);
  });

  it("la línea de confianza del comercio A firmada por otra clave", () => {
    const dir = copyOut(fixture);
    editEnvelope(dir, TRUSTLINE_A, (tx) => resigned(tx, Keypair.random()));
    expectProblem(run(dir), `evidence/e2/${TRUSTLINE_A}: el sobre no lleva una firma válida del comercio A sobre el hash de esta transacción`);
  });

  it("un pago con una firma de más (en cadena sería txBadAuthExtra)", () => {
    const dir = copyOut(fixture);
    editEnvelope(dir, PAY_OFF, (tx) => {
      tx.sign(Keypair.random());
      return tx;
    });
    expectProblem(run(dir), `evidence/e2/${PAY_OFF}: el sobre lleva 2 firmas y tiene que llevar solo la del pagador`);
  });

  it("el faucet con la firma del distribuidor cambiada (misma pista, firma que no vale)", () => {
    const dir = copyOut(fixture);
    const distributor = scenario.fake.distributor.publicKey();
    editEnvelope(dir, FAUCET, (tx) => {
      const index = tx.signatures.findIndex((s) => Buffer.from(s.hint.value).equals(Buffer.from(scenario.fake.distributor.signatureHint())));
      const original = tx.signatures[index]!;
      const altered = Buffer.from(original.signature.value);
      altered[0] = altered[0]! ^ 1;
      tx.signatures.splice(index, 1, new xdr.DecoratedSignature({ hint: original.hint, signature: altered }));
      return tx;
    });
    expectProblem(run(dir), `evidence/e2/${FAUCET}: la firma 0 del sobre lleva la pista de la clave de ${distributor} y no es válida para esta transacción`);
  });
});

describe("hallazgo 8: la secuencia del sobre, atada a los metadatos", () => {
  it("los metadatos dejan la secuencia de la cuenta origen en otro número", () => {
    const dir = copyOut(fixture);
    const seq = BigInt(loadTx(dir, PAY_ON).sequence);
    editMeta(dir, PAY_ON, (meta) => {
      for (const change of meta.v4.txChangesBefore as Wire[]) {
        if (change.type === 1 && change.updated.data.type === 0) change.updated.data.account.seqNum += 1n;
      }
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: los metadatos dejan la secuencia de ${manifest.payer.address} en ${seq + 1n} y el sobre lleva ${seq}`);
  });

  it("dos pagos con la misma secuencia, firmados de nuevo por el pagador", () => {
    const dir = copyOut(fixture);
    const seqOff = BigInt(loadTx(dir, PAY_OFF).sequence);
    rewriteEnvelope(
      dir,
      PAY_ON,
      (env) => {
        env.v1.tx.seqNum = seqOff;
      },
      [payerKey()],
    );
    const result = run(dir);
    expectProblem(result, `evidence/e2/${PAY_ON}: los metadatos dejan la secuencia de ${manifest.payer.address} en ${seqOff - 1n} y el sobre lleva ${seqOff}`);
    expectProblem(result, `evidence/e2/${PAY_OFF}: la secuencia ${seqOff} de ${manifest.payer.address} no es mayor que la de ${PAY_ON} (${seqOff})`);
  });

  it("una subida con la secuencia + 1000, firmada de nuevo por el desplegador", () => {
    const dir = copyOut(fixture);
    const seq = BigInt(loadTx(dir, UPLOAD_POOL).sequence);
    rewriteEnvelope(
      dir,
      UPLOAD_POOL,
      (env) => {
        env.v1.tx.seqNum += 1000n;
      },
      [deployerKey()],
    );
    expectProblem(run(dir), `evidence/e2/${UPLOAD_POOL}: los metadatos dejan la secuencia de ${manifest.deployer} en ${seq} y el sobre lleva ${seq + 1000n}`);
  });
});

describe("hallazgo 9: valores imposibles, como problemas con archivo y motivo", () => {
  it("un saldo negativo del pagador que conserva la diferencia", () => {
    const dir = copyOut(fixture);
    const payer = StrKey.decodeEd25519PublicKey(manifest.payer.address);
    editMeta(dir, PAY_ON, (meta) => {
      for (const change of meta.v4.operations[0].changes as Wire[]) {
        const entry = change.type === 3 ? change.state : change.type === 1 ? change.updated : null;
        if (entry !== null && entry.data.type === 1 && Buffer.from(entry.data.trustLine.accountId.ed25519).equals(Buffer.from(payer))) {
          entry.data.trustLine.balance -= 10n ** 13n;
        }
      }
    });
    expectProblem(run(dir), `de ${manifest.payer.address} (el pagador) vale -`);
  });

  it("una fecha de cierre imposible (createdAt = 10000000000000)", () => {
    const dir = copyOut(fixture);
    editEvidence(dir, PAY_ON, (ev) => {
      ev["createdAt"] = 10_000_000_000_000;
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: createdAt: tiene que ser un entero entre 0 y 4294967295`);
  });

  it("una entrada Balance del contrato del activo sin amount es un problema del archivo, no una excepción", () => {
    const dir = copyOut(fixture);
    editMeta(dir, PAY_ON, (meta) => {
      for (const change of meta.v4.operations[0].changes as Wire[]) {
        if (change.type === 0 && change.created.data.type === 6) {
          const key = xdr.ScVal.fromXdrObject(change.created.data.contractData.key);
          if (key.type === "scvVec" && key.vec?.[0]?.type === "scvSymbol" && key.vec[0].sym.toString() === "Balance") {
            change.created.data.contractData.val = xdr.ScVal.scvVoid().toXdrObject();
          }
        }
      }
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: una entrada Balance del contrato ${manifest.asset.contract}`);
  });
});

describe("hallazgo 10: claves en el orden fijo del esquema", () => {
  it("un manifiesto, un deployments.json o un archivo de evidencia con las claves en otro orden", () => {
    const dir = copyOut(fixture);
    const last = (v: Json, key: string): Json => {
      const { [key]: moved, ...rest } = v;
      return { ...rest, [key]: moved };
    };
    editJson(join(dir, "manifest.json"), (v) => last(v, "schema"));
    editJson(join(dir, "deployments.json"), (v) => last(v, "schema"));
    editJson(evidencePath(dir, PAY_ON), (v) => last(v, "name"));
    const result = run(dir);
    expectProblem(result, "manifest.json: no está en la forma canónica");
    expectProblem(result, "deployments.json: no está en la forma canónica");
    expectProblem(result, `evidence/e2/${PAY_ON}: no está en la forma canónica`);
  });
});

describe("hallazgo 11: eventos de un pago", () => {
  it("un payment_v2 de un contrato ajeno", () => {
    const dir = copyOut(fixture);
    const foreign = StrKey.encodeContract(Keypair.random().rawPublicKey());
    const event = paymentV2Event(foreign, manifest.seed.territory.id, manifest.payments[0]!.merchant, manifest.asset.contract, 1n, 999_999_999n, true).toXdrObject();
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].events.push(event);
    });
    expectProblem(run(dir), `es del contrato ${foreign}, que no es de RAÍZ ni el contrato del activo`);
  });

  it("el payment_v2 del Pool con tipo system o diagnostic", () => {
    for (const type of [0, 2]) {
      const dir = copyOut(fixture);
      editMeta(dir, PAY_ON, (meta) => {
        paymentEvent(meta).type = type;
      });
      expectProblem(run(dir), `es de tipo ${type === 0 ? "system" : "diagnostic"} y en una operación solo hay eventos de contrato`);
    }
  });

  it("los datos del payment_v2 con las claves en otro orden", () => {
    const dir = copyOut(fixture);
    editMeta(dir, PAY_ON, (meta) => {
      paymentEvent(meta).body.v0.data.map.reverse();
    });
    expectProblem(run(dir), "los datos del evento tienen que ser el mapa {asset, contribute, contribution, price}, con las claves en ese orden");
  });
});

// ── Segunda verificación (C7b): cada sonda del verificador, como test ─────────

const USDC = (): Asset => new Asset(manifest.asset.code, manifest.asset.issuer);
const assetName = (): string => `${manifest.asset.code}:${manifest.asset.issuer}`;
const TERRITORY = "11-register-territory.json";
const TRUSTLINE_B = "14-trustline-merchant-b.json";

function editResult(dir: string, file: string, edit: (result: Wire) => void): void {
  editEvidence(dir, file, (ev) => {
    const wire = xdr.TransactionResult.fromXdr(ev["resultXdr"] as string, "base64").toXdrObject() as Wire;
    edit(wire);
    ev["resultXdr"] = xdr.TransactionResult.fromXdrObject(wire).toXdr("base64");
  });
}

function contractDataEntry(contract: string, key: xdr.ScVal, val: xdr.ScVal, durability: xdr.ContractDataDurability): xdr.LedgerEntry {
  return new xdr.LedgerEntry({
    lastModifiedLedgerSeq: 1,
    data: xdr.LedgerEntryData.contractData(new xdr.ContractDataEntry({ ext: xdr.ExtensionPoint.v0(), contract: new Address(contract).toScAddress(), key, durability, val })),
    ext: xdr.LedgerEntryExt.v0(),
  });
}

/** Una transferencia del contrato del activo en forma "wire", como las del SAC: [transfer, from, to, "<código>:<emisor>"], i128. */
function transferWire(from: string, to: string, amount: bigint): Wire {
  const topics = [xdr.ScVal.scvSymbol("transfer"), new Address(from).toScVal(), new Address(to).toScVal(), xdr.ScVal.scvString(assetName())];
  return eventWire(manifest.asset.contract, topics, nativeToScVal(amount, { type: "i128" }));
}

/** Un diagnóstico de tipo diagnostic (traza del nodo), sin contrato o del contrato que llama. */
function traceWire(contract: string | null, topics: xdr.ScVal[], data: xdr.ScVal): Wire {
  if (contract !== null) return eventWire(contract, topics, data, xdr.ContractEventType.diagnostic);
  return new xdr.ContractEvent({
    ext: xdr.ExtensionPoint.v0(),
    contractId: null,
    type: xdr.ContractEventType.diagnostic,
    body: xdr.ContractEventBody.v0(new xdr.ContractEventV0({ topics, data })),
  }).toXdrObject();
}

/** Cambia el saldo de la línea de confianza del activo de `account` en todas las entradas de la operación. */
function shiftTrustline(meta: Wire, account: string, by: bigint): void {
  const raw = Buffer.from(StrKey.decodeEd25519PublicKey(account));
  for (const change of meta.v4.operations[0].changes as Wire[]) {
    const entry = change.type === 3 ? change.state : change.type === 1 ? change.updated : change.type === 0 ? change.created : null;
    if (entry !== null && entry.data.type === 1 && Buffer.from(entry.data.trustLine.accountId.ed25519).equals(raw)) entry.data.trustLine.balance += by;
  }
}

describe("C7b hallazgo 1 (bloqueante): D-21 en todos los sitios donde puede ir un evento", () => {
  const payerEvent = (): Wire => eventWire(manifest.contracts.pool.id, [xdr.ScVal.scvSymbol("audit")], new Address(manifest.payer.address).toScVal());

  it("V1: un evento del Pool con la G… del pagador en los eventos de la transacción", () => {
    const dir = copyOut(fixture);
    const event = payerEvent();
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.events.push({ stage: 1, event });
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: la dirección del pagador aparece en un evento del contrato pool (su dirección G…), en los eventos de la transacción`);
  });

  it("V2: el mismo evento en los diagnósticos", () => {
    const dir = copyOut(fixture);
    const event = payerEvent();
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.diagnosticEvents.push({ inSuccessfulContractCall: true, event });
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: la dirección del pagador aparece en un evento del contrato pool (su dirección G…), en los diagnósticos`);
  });

  it("V3: la clave del pagador como número de 256 bits (U256 e I256) en los datos de un evento", () => {
    const raw = BigInt(`0x${Buffer.from(payerKey().rawPublicKey()).toString("hex")}`);
    for (const type of ["u256", "i256"] as const) {
      const dir = copyOut(fixture);
      const value = type === "i256" && raw >= 1n << 255n ? raw - (1n << 256n) : raw;
      const event = eventWire(manifest.contracts.pool.id, [xdr.ScVal.scvSymbol("audit")], nativeToScVal(value, { type }));
      editMeta(dir, PAY_ON, (meta) => {
        meta.v4.operations[0].events.push(event);
      });
      expectProblem(run(dir), `evidence/e2/${PAY_ON}: la dirección del pagador aparece en un evento del contrato pool (los 32 bytes de su clave dentro de un valor scv${type === "u256" ? "U256" : "I256"}), en la operación`);
    }
  });

  it("control: los diagnósticos de tipo diagnostic quedan fuera de D-21 (fn_call lleva los argumentos de pay_merchant)", () => {
    const dir = copyOut(fixture);
    const pool = manifest.contracts.pool.id;
    const p = manifest.payments[0]!;
    const args = [new Address(manifest.payer.address).toScVal(), new Address(p.merchant).toScVal(), nativeToScVal(BigInt(p.price), { type: "i128" }), xdr.ScVal.scvBool(true)];
    const top = traceWire(null, [xdr.ScVal.scvSymbol("fn_call"), xdr.ScVal.scvBytes(StrKey.decodeContract(pool)), xdr.ScVal.scvSymbol("pay_merchant")], xdr.ScVal.scvVec(args));
    const sub = traceWire(pool, [xdr.ScVal.scvSymbol("fn_call"), xdr.ScVal.scvBytes(StrKey.decodeContract(manifest.asset.contract)), xdr.ScVal.scvSymbol("transfer")], xdr.ScVal.scvVec(args.slice(0, 3)));
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.diagnosticEvents.push({ inSuccessfulContractCall: true, event: top }, { inSuccessfulContractCall: true, event: sub });
    });
    expect(run(dir).status).toBe("ok");
  });

  it("un diagnóstico que no es de tipo diagnostic tiene que ser copia de un evento de la operación o de la transacción", () => {
    const ok = copyOut(fixture);
    editMeta(ok, PAY_ON, (meta) => {
      meta.v4.diagnosticEvents.push({ inSuccessfulContractCall: true, event: paymentEvent(meta) });
    });
    expect(run(ok).status).toBe("ok");
    const dir = copyOut(fixture);
    editMeta(dir, PAY_ON, (meta) => {
      // Una copia independiente (con las clases del SDK) del payment_v2, con otro precio.
      const copy = xdr.ContractEvent.fromXdr(xdr.ContractEvent.fromXdrObject(paymentEvent(meta)).toXdr()).toXdrObject() as Wire;
      (copy.body.v0.data.map as Wire[]).find((e) => text(e.key.sym) === "price").val.i128.lo = 1n;
      meta.v4.diagnosticEvents.push({ inSuccessfulContractCall: true, event: copy });
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: el diagnóstico 0 es un evento de tipo contract del contrato pool (payment_v2) que no está entre los de la operación ni los de la transacción`);
  });

  it("en los eventos de la transacción solo los de comisión del contrato del XLM", () => {
    const native = Asset.native().contractId(manifest.networkPassphrase);
    const fee = (who: string, amount: bigint): Wire => eventWire(native, [xdr.ScVal.scvSymbol("fee"), new Address(who).toScVal()], nativeToScVal(amount, { type: "i128" }));
    const ok = copyOut(fixture);
    editMeta(ok, PAY_ON, (meta) => {
      meta.v4.events.push({ stage: 0, event: fee(manifest.payer.address, 100_500n) }, { stage: 2, event: fee(manifest.payer.address, -400n) });
    });
    expect(run(ok).status).toBe("ok");
    const dir = copyOut(fixture);
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.events.push({ stage: 1, event: fee(Keypair.random().publicKey(), 100n) }, { stage: 1, event: transferWire(manifest.payer.address, manifest.contracts.pool.id, 1n) });
    });
    const result = run(dir);
    expectProblem(result, `evidence/e2/${PAY_ON}: el evento 0 de la transacción (de tipo contract, del contrato ${native}, fee) no es de comisión del contrato del XLM`);
    expectProblem(result, `evidence/e2/${PAY_ON}: el evento 1 de la transacción (de tipo contract, del contrato ${manifest.asset.contract}, transfer) no es de comisión del contrato del XLM`);
  });

  it("fuera de la lista de diagnósticos, un evento de tipo diagnostic de RAÍZ también pasa por D-21 (en register-territory)", () => {
    const dir = copyOut(fixture);
    const event = eventWire(manifest.contracts.pool.id, [xdr.ScVal.scvSymbol("audit")], new Address(manifest.payer.address).toScVal(), xdr.ContractEventType.diagnostic);
    editMeta(dir, TERRITORY, (meta) => {
      meta.v4.operations[0].events.push(event);
    });
    expectProblem(run(dir), `evidence/e2/${TERRITORY}: la dirección del pagador aparece en un evento del contrato pool (su dirección G…), en la operación`);
  });

  it("el REPORT dice dónde se busca al pagador y que los diagnósticos de tipo diagnostic quedan fuera", () => {
    const report = readFileSync(join(fixture, "evidence", "e2", "REPORT.md"), "utf8");
    expect(report).toContain("ningún evento de tipo contract de los contratos de RAÍZ lleva al pagador, esté en la operación, en los eventos de la transacción o en los diagnósticos");
    expect(report).toContain("ni los 32 bytes de su clave seguidos dentro de cualquier valor");
    expect(report).toContain("Los diagnósticos de tipo diagnostic (la traza de llamadas del nodo: fn_call, fn_return…) quedan fuera de D-21");
  });
});

describe("C7b hallazgo 2 (bloqueante): en un pago, solo una lista cerrada de cambios en el ledger", () => {
  const ALLOWED = "en un pago solo pueden cambiar las líneas de confianza de USDC del pagador y del comercio, el Balance persistente del Pool en el contrato del activo, los datos y la instancia de los contratos de RAÍZ y entradas TTL";

  it("V4: un claimable balance de USDC creado en la operación", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const entry = new xdr.LedgerEntry({
      lastModifiedLedgerSeq: 1,
      data: xdr.LedgerEntryData.claimableBalance(
        new xdr.ClaimableBalanceEntry({
          balanceId: xdr.ClaimableBalanceId.claimableBalanceIdTypeV0(Buffer.alloc(32, 7)),
          claimants: [xdr.Claimant.claimantTypeV0(new xdr.ClaimantV0({ destination: publicKeyOf(third), predicate: xdr.ClaimPredicate.claimPredicateUnconditional() }))],
          asset: USDC().toXDRObject(),
          amount: 5_000_000n,
          ext: xdr.ClaimableBalanceEntryExt.v0(),
        }),
      ),
      ext: xdr.LedgerEntryExt.v0(),
    });
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].changes.push(xdr.LedgerEntryChange.ledgerEntryCreated(entry).toXdrObject());
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: la operación cambia un claimable balance de 5000000 ${assetName()}; ${ALLOWED}`);
  });

  it("V5: la reserva de USDC de un pool de liquidez cambia en la operación", () => {
    const dir = copyOut(fixture);
    const id = Buffer.alloc(32, 9);
    // La reserva B es la de USDC (el activo nativo va primero en un pool de liquidez).
    const lp = (reserveB: bigint): xdr.LedgerEntry =>
      new xdr.LedgerEntry({
        lastModifiedLedgerSeq: 1,
        data: xdr.LedgerEntryData.liquidityPool(
          new xdr.LiquidityPoolEntry({
            liquidityPoolId: xdr.PoolId.fromXdrObject(id),
            body: xdr.LiquidityPoolEntryBody.liquidityPoolConstantProduct(
              new xdr.LiquidityPoolEntryConstantProduct({
                params: new xdr.LiquidityPoolConstantProductParameters({ assetA: Asset.native().toXDRObject(), assetB: USDC().toXDRObject(), fee: 30 }),
                reserveA: 1_000_000_000n,
                reserveB,
                totalPoolShares: 1_000_000_000n,
                poolSharesTrustLineCount: 1n,
              }),
            ),
          }),
        ),
        ext: xdr.LedgerEntryExt.v0(),
      });
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].changes.push(...changePair(lp(1_000_000_000n), lp(1_900_000_000n)));
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: la operación cambia el pool de liquidez ${id.toString("hex")}; ${ALLOWED}`);
  });

  it("V6: una entrada Balance temporal en el contrato del activo, o una clave Bal persistente en un token ajeno", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const foreign = StrKey.encodeContract(Keypair.random().rawPublicKey());
    const amount = xdr.ScVal.scvMap([new xdr.ScMapEntry({ key: xdr.ScVal.scvSymbol("amount"), val: nativeToScVal(10n ** 12n, { type: "i128" }) })]);
    const temporary = contractDataEntry(manifest.asset.contract, xdr.ScVal.scvVec([xdr.ScVal.scvSymbol("Balance"), new Address(third).toScVal()]), amount, xdr.ContractDataDurability.temporary);
    const bal = contractDataEntry(foreign, xdr.ScVal.scvVec([xdr.ScVal.scvSymbol("Bal"), new Address(third).toScVal()]), amount, xdr.ContractDataDurability.persistent);
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].changes.push(xdr.LedgerEntryChange.ledgerEntryCreated(temporary).toXdrObject(), xdr.LedgerEntryChange.ledgerEntryCreated(bal).toXdrObject());
    });
    const result = run(dir);
    expectProblem(result, `evidence/e2/${PAY_ON}: la operación cambia una entrada temporary del contrato ${manifest.asset.contract} (el contrato del activo) con clave Balance(${third}); ${ALLOWED}`);
    expectProblem(result, `evidence/e2/${PAY_ON}: la operación cambia una entrada persistent del contrato ${foreign} con clave Bal(${third}); ${ALLOWED}`);
  });

  it("la cuenta origen fuera de la operación solo cambia en su XLM y su secuencia", () => {
    const dir = copyOut(fixture);
    editMeta(dir, PAY_ON, (meta) => {
      for (const change of meta.v4.txChangesBefore as Wire[]) {
        if (change.type === 1 && change.updated.data.type === 0) change.updated.data.account.flags = 2;
      }
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: fuera de la operación la cuenta origen (${manifest.payer.address}) cambia en algo más que su XLM y su secuencia`);
  });

  it("control: la cuenta origen con seqLedger y seqTime nuevos (extensión v3) pasa", () => {
    const dir = copyOut(fixture);
    const ext = xdr.AccountEntryExt.v1(
      new xdr.AccountEntryExtensionV1({
        liabilities: new xdr.Liabilities({ buying: 0n, selling: 0n }),
        ext: xdr.AccountEntryExtensionV1Ext.v2(
          new xdr.AccountEntryExtensionV2({
            numSponsored: 0,
            numSponsoring: 0,
            signerSponsoringIDs: [],
            ext: xdr.AccountEntryExtensionV2Ext.v3(new xdr.AccountEntryExtensionV3({ ext: xdr.ExtensionPoint.v0(), seqLedger: 5_000_123, seqTime: 1_796_800_100n })),
          }),
        ),
      }),
    ).toXdrObject();
    editMeta(dir, PAY_ON, (meta) => {
      for (const change of meta.v4.txChangesBefore as Wire[]) {
        if (change.type === 1 && change.updated.data.type === 0) change.updated.data.account.ext = ext;
      }
    });
    expect(run(dir).status).toBe("ok");
  });

  it("control: entradas TTL y datos de Rewards en la operación pasan", () => {
    const dir = copyOut(fixture);
    const ttl = (live: number): xdr.LedgerEntry =>
      new xdr.LedgerEntry({ lastModifiedLedgerSeq: 1, data: xdr.LedgerEntryData.ttl(new xdr.TtlEntry({ keyHash: Buffer.alloc(32, 3), liveUntilLedgerSeq: live })), ext: xdr.LedgerEntryExt.v0() });
    const data = contractDataEntry(manifest.contracts.rewards.id, xdr.ScVal.scvVec([xdr.ScVal.scvSymbol("Total")]), xdr.ScVal.scvU64(7n), xdr.ContractDataDurability.persistent);
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].changes.push(...changePair(ttl(100), ttl(200)), xdr.LedgerEntryChange.ledgerEntryCreated(data).toXdrObject());
    });
    expect(run(dir).status).toBe("ok");
  });

  it("control: una entrada que aparece sin cambiar fuera de la operación (state y updated iguales) no cuenta, en un pago y en register-territory", () => {
    const dir = copyOut(fixture);
    const line = trustlineEntry(Keypair.random().publicKey(), USDC(), 5n);
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.txChangesBefore.push(...changePair(line, line));
    });
    editMeta(dir, TERRITORY, (meta) => {
      meta.v4.txChangesAfter.push(...changePair(line, line));
    });
    expect(run(dir).status).toBe("ok");
  });
});

describe("C7b hallazgo 3 (importante): cotas de las comisiones", () => {
  const charged = (m: Json, i: number): Json => (((m["fees"] as Json)["charged"] as Json)["transactions"] as Json[])[i]!;

  it("V12: feeCharged negativo en un pago", () => {
    const dir = copyOut(fixture);
    editResult(dir, PAY_ON, (r) => {
      r.feeCharged = -5n;
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: el resultado cobró -5 stroops (feeCharged) y tiene que ser mayor que 0 y no mayor que la comisión máxima del sobre`);
  });

  it("V11: feeCharged mayor que la comisión máxima del sobre, con el manifiesto y la frase de acuerdo", () => {
    const dir = copyOut(fixture);
    const max = BigInt(loadTx(dir, UPLOAD_POOL).fee);
    const fee = max + 1_000_000_000n;
    const rent = manifest.fees.charged.transactions[0]!.rentFeeCharged;
    editResult(dir, UPLOAD_POOL, (r) => {
      r.feeCharged = fee;
    });
    editManifest(dir, (m) => {
      charged(m, 0)["feeCharged"] = fee.toString();
      charged(m, 0)["text"] = chargedText("upload-pool", fee.toString(), rent);
    });
    expect(messages(run(dir))).toEqual([
      `evidence/e2/${UPLOAD_POOL}: el resultado cobró ${fee} stroops (feeCharged) y tiene que ser mayor que 0 y no mayor que la comisión máxima del sobre (${max}): no hay fee bump`,
    ]);
  });

  it("V13: alquiler mayor que lo cobrado, con el manifiesto y la frase de acuerdo", () => {
    const dir = copyOut(fixture);
    const fee = manifest.fees.charged.transactions[0]!.feeCharged;
    const rent = (BigInt(fee) * 10n).toString();
    editMeta(dir, UPLOAD_POOL, (meta) => {
      meta.v4.sorobanMeta.ext.v1.rentFeeCharged = BigInt(rent);
    });
    editManifest(dir, (m) => {
      charged(m, 0)["rentFeeCharged"] = rent;
      charged(m, 0)["text"] = chargedText("upload-pool", fee, rent);
    });
    expect(messages(run(dir))).toEqual([`evidence/e2/${UPLOAD_POOL}: los metadatos dicen que el alquiler (rentFeeCharged) fue ${rent} y tiene que estar entre 0 y lo cobrado (feeCharged, ${fee})`]);
  });

  it("el REPORT dice qué cotas se exigen", () => {
    const report = readFileSync(join(fixture, "evidence", "e2", "REPORT.md"), "utf8");
    expect(report).toContain("En todas las transacciones de la evidencia exige además 0 < feeCharged ≤ la comisión máxima del sobre y 0 ≤ rentFeeCharged ≤ feeCharged.");
  });
});

describe("C7b hallazgo 4 (importante): el vencimiento del código, contra todas las simulaciones", () => {
  it("V20: la simulación de siete días vio un vencimiento posterior al leído tras el despliegue", () => {
    const dir = copyOut(fixture);
    const code = manifest.fees.ttlAfterDeploy.contracts[0]!.codeLiveUntilLedgerSeq;
    editManifest(dir, (m) => {
      const s = (((m["fees"] as Json)["ttlExtension"] as Json)["simulations"] as Json[])[1]!;
      s["liveUntilLedgerSeq"] = code + 1000;
      s["extendTo"] = (s["liveUntilLedgerSeq"] as number) - (s["latestLedger"] as number) + (s["ledgersAboveCurrent"] as number);
      s["text"] = ttlSimulationText(s as unknown as Parameters<typeof ttlSimulationText>[0]);
    });
    expect(messages(run(dir))).toEqual([
      `manifest.json: fees.ttlAfterDeploy.contracts[0].codeLiveUntilLedgerSeq (${code}) es menor que el que leyó la simulación 7d de pool (${code + 1000}): un TTL no baja`,
    ]);
  });

  it("el REPORT dice que se compara con todas las simulaciones", () => {
    const report = readFileSync(join(fixture, "evidence", "e2", "REPORT.md"), "utf8");
    expect(report).toContain("y el del código no es menor que el que vio ninguna simulación de ese contrato.");
  });
});

describe("C7b hallazgo 5 (menor): saldos fuera de los pagos y saldos que encadenan", () => {
  it("V16: la línea de USDC de un tercero en register-territory y el XLM de un tercero en deploy-pool", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const other = Keypair.random().publicKey();
    editMeta(dir, TERRITORY, (meta) => {
      meta.v4.operations[0].changes.push(...changePair(trustlineEntry(third, USDC(), 0n), trustlineEntry(third, USDC(), 50_000_000_000n)));
    });
    editMeta(dir, DEPLOY_POOL, (meta) => {
      meta.v4.operations[0].changes.push(...changePair(accountEntry(other, 0n, 1n), accountEntry(other, 7_000_000_000n, 1n)));
    });
    const result = run(dir);
    expectProblem(result, `evidence/e2/${TERRITORY}: la operación cambia la línea de confianza ${assetName()} de ${third} en +50000000000; fuera de los pagos y del faucet ningún saldo cambia`);
    expectProblem(result, `evidence/e2/${DEPLOY_POOL}: la operación cambia el saldo de XLM de ${other} en +7000000000; fuera de los pagos y del faucet ningún saldo cambia`);
  });

  it("V22: la línea de confianza del comercio A nace con saldo", () => {
    const dir = copyOut(fixture);
    editMeta(dir, TRUSTLINE_A, (meta) => {
      for (const change of meta.v4.operations[0].changes as Wire[]) {
        if (change.type === 0 && change.created.data.type === 1) change.created.data.trustLine.balance = 1_000_000_000n;
      }
    });
    expectProblem(run(dir), `evidence/e2/${TRUSTLINE_A}: la línea de confianza ${assetName()} del comercio A nace con 1000000000 y tiene que nacer a 0`);
  });

  it("V17: el saldo del pagador al empezar el pago A no es el que le dejó el faucet, ni el del comercio B el que dejó su línea de confianza", () => {
    const dir = copyOut(fixture);
    const merchantB = manifest.seed.merchants[1]!.address;
    editMeta(dir, PAY_ON, (meta) => shiftTrustline(meta, manifest.payer.address, 10n ** 12n));
    editMeta(dir, PAY_OFF, (meta) => shiftTrustline(meta, merchantB, 7n));
    const result = run(dir);
    expectProblem(result, `evidence/e2/${PAY_ON}: el saldo de ${assetName()} de ${manifest.payer.address} (el pagador) empieza en 1010000000000 y la última transacción anterior que lo tocó (${FAUCET}) lo dejó en 10000000000`);
    expectProblem(result, `evidence/e2/${PAY_OFF}: el saldo de ${assetName()} de ${merchantB} (el comercio B) empieza en 7 y la última transacción anterior que lo tocó (${TRUSTLINE_B}) lo dejó en 0`);
  });

  it("el saldo del Pool en el contrato del activo no puede existir antes del primer pago", () => {
    const dir = copyOut(fixture);
    editMeta(dir, PAY_ON, (meta) => {
      // La entrada Balance(Pool) que crea el pago pasa a existir antes, con 0.
      const changes = meta.v4.operations[0].changes as Wire[];
      const i = changes.findIndex((c) => {
        const change = xdr.LedgerEntryChange.fromXdrObject(c);
        if (change.type !== "ledgerEntryCreated" || change.created.data.type !== "contractData") return false;
        return Address.fromScAddress(change.created.data.contractData.contract).toString() === manifest.asset.contract;
      });
      const created = xdr.LedgerEntry.fromXdrObject(changes[i].created);
      const data = created.data;
      if (data.type !== "contractData") throw new Error("se esperaba el Balance del Pool");
      const zero = xdr.ScVal.scvMap([new xdr.ScMapEntry({ key: xdr.ScVal.scvSymbol("amount"), val: nativeToScVal(0n, { type: "i128" }) })]);
      changes.splice(i, 1, ...changePair(contractDataEntry(manifest.asset.contract, data.contractData.key, zero, xdr.ContractDataDurability.persistent), created));
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: el saldo de ${manifest.contracts.pool.id} (el Pool) en el contrato del activo empieza en 0 y ninguna transacción anterior de la evidencia lo tocó`);
  });
});

describe("C7b hallazgo 6 (menor): en un pago, solo una lista cerrada de eventos", () => {
  it("V18: un execution_v2 del Treasury y un vault_deposit del Pool en la operación", () => {
    const dir = copyOut(fixture);
    const territory = xdr.ScVal.scvBytes(Buffer.from(manifest.seed.territory.id, "hex"));
    const execution = eventWire(manifest.contracts.treasury.id, [xdr.ScVal.scvSymbol("execution_v2"), territory], nativeToScVal(10n ** 12n, { type: "i128" }));
    const vault = eventWire(manifest.contracts.pool.id, [xdr.ScVal.scvSymbol("vault_deposit"), territory], nativeToScVal(10n ** 12n, { type: "i128" }));
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].events.push(execution, vault);
    });
    const result = run(dir);
    expectProblem(result, "(execution_v2) es del contrato treasury; en un pago la operación solo emite el payment_v2 del Pool y las transferencias del contrato del activo");
    expectProblem(result, "(vault_deposit) es del contrato pool; en un pago la operación solo emite el payment_v2 del Pool y las transferencias del contrato del activo");
  });

  it("V19: una transferencia del activo a un tercero sin saldo que la respalde", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const p = manifest.payments[0]!;
    const total = BigInt(p.price) + BigInt(p.contribution);
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].events.push(transferWire(manifest.payer.address, third, 10n ** 12n));
    });
    const result = run(dir);
    expectProblem(result, `va de ${manifest.payer.address} a ${third}; en un pago solo hay transferencias entre el pagador, el comercio y el Pool`);
    expectProblem(result, `evidence/e2/${PAY_ON}: las transferencias del contrato del activo dan -${total + 10n ** 12n} al pagador y su saldo de USDC cambia en -${total}`);
  });

  it("una transferencia negativa que compensa otra de más no cuadra con nada", () => {
    const dir = copyOut(fixture);
    const pool = manifest.contracts.pool.id;
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].events.push(transferWire(manifest.payer.address, pool, 10n ** 12n), transferWire(manifest.payer.address, pool, -(10n ** 12n)));
    });
    expectProblem(run(dir), `es de -${10n ** 12n}: una transferencia no es negativa`);
  });

  it("un evento del contrato del activo que no es una transferencia", () => {
    const dir = copyOut(fixture);
    const approve = eventWire(manifest.asset.contract, [xdr.ScVal.scvSymbol("approve"), new Address(manifest.payer.address).toScVal()], nativeToScVal(1n, { type: "i128" }));
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.operations[0].events.push(approve);
    });
    expectProblem(run(dir), `(approve) es del contrato del activo y no es una transferencia (temas [transfer, from, to, "${assetName()}"] y datos i128)`);
  });
});

describe("C7b hallazgo 7 (menor): la subida y el despliegue tienen que devolver su valor", () => {
  it("V21: sin valor devuelto en upload-pool y en deploy-pool", () => {
    const dir = copyOut(fixture);
    for (const file of [UPLOAD_POOL, DEPLOY_POOL]) {
      editMeta(dir, file, (meta) => {
        meta.v4.sorobanMeta.returnValue = null;
      });
    }
    const result = run(dir);
    expectProblem(result, `evidence/e2/${UPLOAD_POOL}: la subida no devolvió nada y tiene que devolver los bytes del hash del Wasm (${manifest.contracts.pool.wasmSha256})`);
    expectProblem(result, `evidence/e2/${DEPLOY_POOL}: el despliegue no devolvió nada y tiene que devolver la dirección del contrato (${manifest.contracts.pool.id})`);
  });
});

describe("C7b hallazgo 9 (menor): el REPORT rotula lo que verify no puede comprobar", () => {
  it("la procedencia del faucet va como no verificada, con la cuenta que originó la transacción", () => {
    const report = readFileSync(join(fixture, "evidence", "e2", "REPORT.md"), "utf8");
    expect(report).toContain(`en la transacción \`faucet-payer\`, que origina y paga la cuenta \`${scenario.fake.distributor.publicKey()}\`, no el pagador`);
    expect(report).toContain("Que esa cuenta sea la del faucet de Blend no se puede comprobar sin red (no verificado).");
    expect(report).not.toContain("Recibe el activo del faucet de Blend");
  });

  it("lo que comprueba la CI y no verify, y lo que no se comprueba sin red", () => {
    const report = readFileSync(join(fixture, "evidence", "e2", "REPORT.md"), "utf8");
    expect(report).toContain("| Campo | Valor | Comprobación |");
    expect(report).toContain("no verificado por verify: evidence.yml compila ese commit y compara los Wasm con los del manifiesto");
    expect(report).toContain("que sea el pool de Blend no se puede comprobar sin red (no verificado)");
    expect(report).toContain("Ledger y cierre: los que devolvió getTransaction");
  });
});

// ── Tercera verificación (C7c): cada cambio, con el valor del que parte delante ──

const updatedOnly = (entry: xdr.LedgerEntry): Wire => xdr.LedgerEntryChange.ledgerEntryUpdated(entry).toXdrObject();
const stateOnly = (entry: xdr.LedgerEntry): Wire => xdr.LedgerEntryChange.ledgerEntryState(entry).toXdrObject();
const restoredOnly = (entry: xdr.LedgerEntry): Wire => xdr.LedgerEntryChange.ledgerEntryRestored(entry).toXdrObject();
const removedOnly = (key: xdr.LedgerKey): Wire => xdr.LedgerEntryChange.ledgerEntryRemoved(key).toXdrObject();
const accountKey = (g: string): xdr.LedgerKey => xdr.LedgerKey.account(new xdr.LedgerKeyAccount({ accountId: publicKeyOf(g) }));
const sha256Of = (bytes: Uint8Array): Buffer => createHash("sha256").update(bytes).digest();

const ttlEntry = (keyHash: Buffer, liveUntil: number): xdr.LedgerEntry =>
  new xdr.LedgerEntry({ lastModifiedLedgerSeq: 1, data: xdr.LedgerEntryData.ttl(new xdr.TtlEntry({ keyHash, liveUntilLedgerSeq: liveUntil })), ext: xdr.LedgerEntryExt.v0() });

/** Un pool de liquidez XLM/USDC con la reserva de USDC dada. */
function liquidityPoolEntry(id: Buffer, reserveB: bigint): xdr.LedgerEntry {
  return new xdr.LedgerEntry({
    lastModifiedLedgerSeq: 1,
    data: xdr.LedgerEntryData.liquidityPool(
      new xdr.LiquidityPoolEntry({
        liquidityPoolId: xdr.PoolId.fromXdrObject(id),
        body: xdr.LiquidityPoolEntryBody.liquidityPoolConstantProduct(
          new xdr.LiquidityPoolEntryConstantProduct({
            params: new xdr.LiquidityPoolConstantProductParameters({ assetA: Asset.native().toXDRObject(), assetB: USDC().toXDRObject(), fee: 30 }),
            reserveA: 1_000_000_000n,
            reserveB,
            totalPoolShares: 1_000_000_000n,
            poolSharesTrustLineCount: 1n,
          }),
        ),
      }),
    ),
    ext: xdr.LedgerEntryExt.v0(),
  });
}

/** Una oferta de `seller` que vende `amount` de USDC por XLM. */
function offerEntry(seller: string, amount: bigint): xdr.LedgerEntry {
  return new xdr.LedgerEntry({
    lastModifiedLedgerSeq: 1,
    data: xdr.LedgerEntryData.offer(
      new xdr.OfferEntry({
        sellerId: publicKeyOf(seller),
        offerId: 77n,
        selling: USDC().toXDRObject(),
        buying: Asset.native().toXDRObject(),
        amount,
        price: new xdr.Price({ n: 1, d: 1 }),
        flags: 0,
        ext: xdr.OfferEntryExt.v0(),
      }),
    ),
    ext: xdr.LedgerEntryExt.v0(),
  });
}

/** «de la línea de confianza <activo> de G…», con «(el pagador)» si es suya, como la nombra verify. */
function describeTrustline(entry: xdr.LedgerEntry): string {
  const data = entry.data;
  if (data.type !== "trustline") throw new Error(`se esperaba una línea de confianza y es ${data.type}`);
  const g = StrKey.encodeEd25519PublicKey(data.trustLine.accountId.ed25519.value);
  const asset = Asset.fromOperation(xdr.Asset.fromXdr(data.trustLine.asset.toXdr()));
  return `de la línea de confianza ${asset.getCode()}:${asset.getIssuer()} de ${g}${g === manifest.payer.address ? " (el pagador)" : ""}`;
}

/** Añade cambios al final de la (única) lista de cambios de la operación de `file`; devuelve el índice del primero. */
function pushToOperation(dir: string, file: string, ...changes: Wire[]): number {
  let index = -1;
  editMeta(dir, file, (meta) => {
    const list = meta.v4.operations[0].changes as Wire[];
    index = list.length;
    list.push(...changes);
  });
  return index;
}

/** El principio del problema de un updated o un removed que no lleva delante el valor del que parte. */
const unpaired = (where: string, index: number, kind: "updated" | "removed", what: string): string =>
  `${where}, el cambio ${index} es un ${kind} ${what} sin el state ni el restored de esa misma entrada justo delante`;

const PAYMENT_ALLOWED =
  "en un pago solo pueden cambiar las líneas de confianza de USDC del pagador y del comercio, el Balance persistente del Pool en el contrato del activo, los datos y la instancia de los contratos de RAÍZ y entradas TTL";
const ONLY_SOURCE_OUTSIDE = "ahí solo puede cambiar el XLM de la cuenta origen, por la comisión, y su secuencia";
const NO_BALANCE_OUTSIDE_PAYMENTS = "fuera de los pagos y del faucet ningún saldo cambia";

describe("C7c hallazgo 1 (bloqueante): un updated va justo detrás del state o del restored de su entrada", () => {
  it("F1: un updated solo de la línea de USDC de un tercero, dentro de la operación del pago A", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const i = pushToOperation(dir, PAY_ON, updatedOnly(trustlineEntry(third, USDC(), 10n ** 12n)));
    const result = run(dir);
    expectProblem(result, `evidence/e2/${PAY_ON}: ${unpaired("en la operación", i, "updated", `de la línea de confianza ${assetName()} de ${third}`)}`);
    expectProblem(result, `evidence/e2/${PAY_ON}: la operación cambia la línea de confianza ${assetName()} de ${third} en +1000000000000; ${PAYMENT_ALLOWED}`);
  });

  it("un updated solo de la cuenta (el XLM) de un tercero, dentro de la operación del pago A", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const i = pushToOperation(dir, PAY_ON, updatedOnly(accountEntry(third, 10n ** 12n, 1n)));
    const result = run(dir);
    expectProblem(result, `evidence/e2/${PAY_ON}: ${unpaired("en la operación", i, "updated", `de la cuenta ${third}`)}`);
    expectProblem(result, `evidence/e2/${PAY_ON}: la operación cambia el saldo de XLM de ${third} en +1000000000000; ${PAYMENT_ALLOWED}`);
  });

  it("F2: un updated solo de una cuenta ajena antes de la operación del pago A, y otro después", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const other = Keypair.random().publicKey();
    let before = -1;
    editMeta(dir, PAY_ON, (meta) => {
      before = meta.v4.txChangesBefore.length;
      meta.v4.txChangesBefore.push(updatedOnly(accountEntry(third, 10n ** 12n, 1n)));
      meta.v4.txChangesAfter.push(updatedOnly(accountEntry(other, 10n ** 12n, 1n)));
    });
    const result = run(dir);
    expectProblem(
      result,
      `evidence/e2/${PAY_ON}: ${unpaired("antes de las operaciones", before, "updated", `de la cuenta ${third}`)} (delante va un updated de la cuenta ${manifest.payer.address} (el pagador)): no se sabe de qué valor parte`,
    );
    expectProblem(result, `evidence/e2/${PAY_ON}: ${unpaired("después de las operaciones", 0, "updated", `de la cuenta ${other}`)} (es el primero de la lista)`);
    expectProblem(result, `evidence/e2/${PAY_ON}: fuera de la operación cambia el saldo de XLM de ${third} en +1000000000000; ${ONLY_SOURCE_OUTSIDE}`);
    expectProblem(result, `evidence/e2/${PAY_ON}: fuera de la operación cambia el saldo de XLM de ${other} en +1000000000000; ${ONLY_SOURCE_OUTSIDE}`);
  });

  it("un updated solo de un pool de liquidez y otro de una oferta, fuera de los pagos (register-territory)", () => {
    const dir = copyOut(fixture);
    const id = Buffer.alloc(32, 9);
    const seller = Keypair.random().publicKey();
    const i = pushToOperation(dir, TERRITORY, updatedOnly(liquidityPoolEntry(id, 1_900_000_000n)), updatedOnly(offerEntry(seller, 10n ** 12n)));
    const result = run(dir);
    expectProblem(result, `evidence/e2/${TERRITORY}: ${unpaired("en la operación", i, "updated", `del pool de liquidez ${id.toString("hex")}`)}`);
    expectProblem(result, `evidence/e2/${TERRITORY}: la operación cambia el pool de liquidez ${id.toString("hex")}; ${NO_BALANCE_OUTSIDE_PAYMENTS}`);
    expectProblem(result, `evidence/e2/${TERRITORY}: ${unpaired("en la operación", i + 1, "updated", `de una oferta de ${seller}`)}`);
    expectProblem(result, `evidence/e2/${TERRITORY}: la operación cambia una oferta de ${seller}; ${NO_BALANCE_OUTSIDE_PAYMENTS}`);
  });

  it("un updated detrás del state de otra entrada", () => {
    const dir = copyOut(fixture);
    const a = Keypair.random().publicKey();
    const b = Keypair.random().publicKey();
    const i = pushToOperation(dir, PAY_ON, stateOnly(trustlineEntry(a, USDC(), 10n ** 12n)), updatedOnly(trustlineEntry(b, USDC(), 10n ** 12n)));
    const result = run(dir);
    expectProblem(
      result,
      `evidence/e2/${PAY_ON}: ${unpaired("en la operación", i + 1, "updated", `de la línea de confianza ${assetName()} de ${b}`)} (delante va un state de la línea de confianza ${assetName()} de ${a})`,
    );
    expectProblem(result, `evidence/e2/${PAY_ON}: la operación cambia la línea de confianza ${assetName()} de ${b} en +1000000000000; ${PAYMENT_ALLOWED}`);
  });

  it("cada operación es su propia lista: un updated al principio de la operación 1 no parte del state del final de la 0", () => {
    const dir = copyOut(fixture);
    let moved = "";
    editMeta(dir, FAUCET, (meta) => {
      // El state de la línea del distribuidor pasa del principio de la operación 1 al final de la 0.
      const ops = meta.v4.operations as Wire[];
      const first = (ops[1].changes as Wire[]).shift();
      if (first?.type !== 3) throw new Error("la operación 1 del faucet no empieza con un state");
      (ops[0].changes as Wire[]).push(first);
      moved = describeTrustline(xdr.LedgerEntry.fromXdrObject(first.state));
    });
    const result = run(dir);
    expectProblem(result, `evidence/e2/${FAUCET}: en la operación 1, el cambio 0 es un updated ${moved} sin el state ni el restored de esa misma entrada justo delante (es el primero de la lista)`);
    expectProblem(result, `evidence/e2/${FAUCET}: en la operación 0, el cambio 3 es un state ${moved} sin el updated ni el removed de esa misma entrada justo detrás (es el último de la lista)`);
  });

  it("control: state y updated idénticos, en la operación de un pago y fuera de los pagos", () => {
    const dir = copyOut(fixture);
    const line = trustlineEntry(Keypair.random().publicKey(), USDC(), 5n);
    const lp = liquidityPoolEntry(Buffer.alloc(32, 4), 1_000_000_000n);
    const offer = offerEntry(Keypair.random().publicKey(), 5n);
    pushToOperation(dir, PAY_ON, ...changePair(line, line));
    pushToOperation(dir, TERRITORY, ...changePair(lp, lp), ...changePair(offer, offer));
    expect(run(dir).status).toBe("ok");
  });

  it("N2 (control): una entrada que vuelve del archivo y cambia en el pago (restored seguido de updated) pasa, con su TTL restaurado", () => {
    const dir = copyOut(fixture);
    editMeta(dir, PAY_ON, (meta) => {
      const changes = meta.v4.operations[0].changes as Wire[];
      // El TerritoryData del Pool: en lugar de state + updated, restored (el valor que vuelve) + updated.
      const isTerritory = (wire: Wire): boolean => {
        const data = xdr.LedgerEntry.fromXdrObject(wire).data;
        if (data.type !== "contractData") return false;
        const key = data.contractData.key;
        return key.type === "scvVec" && key.vec?.[0]?.type === "scvSymbol" && key.vec[0].sym.toString() === "Territory";
      };
      const i = changes.findIndex((c, k) => c.type === 3 && changes[k + 1]?.type === 1 && isTerritory(c.state));
      if (i < 0) throw new Error("no está el state + updated del TerritoryData");
      const restored = xdr.LedgerEntry.fromXdrObject(changes[i].state);
      const data = restored.data;
      if (data.type !== "contractData") throw new Error("se esperaba un dato de contrato");
      const key = xdr.LedgerKey.contractData(new xdr.LedgerKeyContractData({ contract: data.contractData.contract, key: data.contractData.key, durability: data.contractData.durability }));
      changes.splice(i, 1, restoredOnly(restored));
      changes.splice(i + 2, 0, restoredOnly(ttlEntry(sha256Of(key.toXdr()), 5_200_000)));
    });
    expect(run(dir).status).toBe("ok");
  });
});

describe("C7c: un removed también va justo detrás del state o del restored de su entrada", () => {
  it("un removed solo de la cuenta del pagador en el faucet (sin su valor no se puede decir que ningún saldo suyo baje)", () => {
    const dir = copyOut(fixture);
    const payer = manifest.payer.address;
    const i = pushToOperation(dir, FAUCET, removedOnly(accountKey(payer)));
    expectProblem(run(dir), `evidence/e2/${FAUCET}: ${unpaired("en la operación 0", i, "removed", `de la cuenta ${payer} (el pagador)`)}`);
  });

  it("un removed solo de la cuenta de un tercero fuera de los pagos (register-territory)", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const i = pushToOperation(dir, TERRITORY, removedOnly(accountKey(third)));
    expectProblem(run(dir), `evidence/e2/${TERRITORY}: ${unpaired("en la operación", i, "removed", `de la cuenta ${third}`)}`);
  });

  it("control: state seguido de removed (un dato temporal del Pool y su TTL) en el pago A pasa", () => {
    const dir = copyOut(fixture);
    const pool = manifest.contracts.pool.id;
    const key = xdr.ScVal.scvVec([xdr.ScVal.scvSymbol("Nonce"), xdr.ScVal.scvU64(1n)]);
    const entry = contractDataEntry(pool, key, xdr.ScVal.scvU32(1), xdr.ContractDataDurability.temporary);
    const ledgerKey = xdr.LedgerKey.contractData(new xdr.LedgerKeyContractData({ contract: new Address(pool).toScAddress(), key, durability: xdr.ContractDataDurability.temporary }));
    const hash = sha256Of(ledgerKey.toXdr());
    const ttlKey = xdr.LedgerKey.ttl(new xdr.LedgerKeyTtl({ keyHash: hash }));
    pushToOperation(dir, PAY_ON, stateOnly(entry), removedOnly(ledgerKey), stateOnly(ttlEntry(hash, 5_100_000)), removedOnly(ttlKey));
    expect(run(dir).status).toBe("ok");
  });
});

describe("C7c hallazgo 2 (menor): el saldo final del pagador en el faucet sale de su línea de confianza", () => {
  const balanceKey = (holder: string): xdr.ScVal => xdr.ScVal.scvVec([xdr.ScVal.scvSymbol("Balance"), new Address(holder).toScVal()]);
  const amount = (value: bigint): xdr.ScVal => xdr.ScVal.scvMap([new xdr.ScMapEntry({ key: xdr.ScVal.scvSymbol("amount"), val: nativeToScVal(value, { type: "i128" }) })]);

  it("una entrada Balance del pagador en el contrato del activo, creada en el faucet delante de su línea de confianza", () => {
    const dir = copyOut(fixture);
    const payer = manifest.payer.address;
    const entry = contractDataEntry(manifest.asset.contract, balanceKey(payer), amount(10n ** 12n), xdr.ContractDataDurability.persistent);
    editMeta(dir, FAUCET, (meta) => {
      meta.v4.operations[0].changes.unshift(xdr.LedgerEntryChange.ledgerEntryCreated(entry).toXdrObject());
    });
    expectProblem(run(dir), `evidence/e2/${FAUCET}: la transacción del faucet toca una entrada persistent del contrato del activo con clave Balance del pagador (${payer}; created)`);
  });

  it("también si solo aparece leída (state), temporal o con una M… del pagador", () => {
    const dir = copyOut(fixture);
    const muxed = muxedOf(manifest.payer.address);
    const entry = contractDataEntry(manifest.asset.contract, balanceKey(muxed), amount(5n), xdr.ContractDataDurability.temporary);
    pushToOperation(dir, FAUCET, stateOnly(entry));
    expectProblem(run(dir), `evidence/e2/${FAUCET}: la transacción del faucet toca una entrada temporary del contrato del activo con clave Balance del pagador (${muxed}; state)`);
  });
});

describe("C7c: el REPORT dice contra qué se mide lo que cambia", () => {
  it("la forma de los metadatos: cada entrada una vez por lista, un state con su updated o su removed detrás, y cada lista parte de la anterior", () => {
    const report = readFileSync(join(fixture, "evidence", "e2", "REPORT.md"), "utf8");
    expect(report).toContain("los metadatos tienen la forma que da stellar-core: una lista de cambios antes de las operaciones, una por cada operación del sobre y una después;");
    expect(report).toContain(
      "en cada lista, cada entrada aparece una sola vez, como un `created`, un `state` seguido justo detrás de su `updated` o su `removed`, o un `restored` (solo datos persistentes o código de un contrato y sus entradas TTL) solo o seguido de su `updated` o su `removed`;",
    );
    expect(report).toContain(
      "y el `state` o el `restored` de una entrada es el valor en que la dejó la última lista anterior que la tocó, y un `created` no sigue a una lista que la dejó existiendo. Lo que cambia se mide contra ese valor de partida.",
    );
    expect(report).not.toContain("justo detrás del `state` o del `restored` de esa misma entrada, y lo que cambia se mide contra ese valor anterior");
  });
});

// ── Quinta verificación (C7e): la forma de los metadatos que da stellar-core ──
//
// stellar-core v30.0.0 da una lista de cambios antes de las operaciones, una por operación del sobre
// y una después. En cada lista, cada entrada una sola vez: un created; un state con su updated o su
// removed detrás; o un restored (solo de lo que vuelve del archivo) solo o con su updated o su
// removed. Y cada lista parte del valor en que la dejó la anterior. Las manipulaciones M… son las
// sondas de la cuarta verificación que el código de C7d aceptaba (M8a la rechazaba por otro
// motivo); los controles N…, formas que da la red.

/** El valor ("wire") que trae un cambio; null en un removed. */
function entryOfWire(change: Wire): Wire | null {
  if (change.type === 3) return change.state;
  if (change.type === 1) return change.updated;
  if (change.type === 0) return change.created;
  if (change.type === 4) return change.restored;
  return null;
}

/** Una copia de una entrada "wire" con lo que cambie `edit`. */
function editedEntry(entryWire: Wire, edit: (copy: Wire) => void): xdr.LedgerEntry {
  const copy = xdr.LedgerEntry.fromXdr(xdr.LedgerEntry.fromXdrObject(entryWire).toXdr()).toXdrObject() as Wire;
  edit(copy);
  return xdr.LedgerEntry.fromXdrObject(copy);
}

/** La misma cuenta o línea de confianza con otro saldo. */
const withBalance = (entryWire: Wire, balance: bigint): xdr.LedgerEntry =>
  editedEntry(entryWire, (copy) => {
    if (copy.data.type === 1) copy.data.trustLine.balance = balance;
    else if (copy.data.type === 0) copy.data.account.balance = balance;
    else throw new Error("se esperaba una cuenta o una línea de confianza");
  });

/** La misma cuenta con otro número de subentradas. */
const withSubentries = (entryWire: Wire, n: number): xdr.LedgerEntry =>
  editedEntry(entryWire, (copy) => {
    if (copy.data.type !== 0) throw new Error("se esperaba una cuenta");
    copy.data.account.numSubEntries = n;
  });

/** Dónde empieza, en una lista "wire", el state (seguido de su updated) de la línea de confianza de `g`. */
function trustPairIndex(list: Wire[], g: string): number {
  const raw = Buffer.from(StrKey.decodeEd25519PublicKey(g));
  const isLine = (c: Wire | undefined): boolean => {
    const e = c === undefined ? null : entryOfWire(c);
    return e !== null && e.data.type === 1 && Buffer.from(e.data.trustLine.accountId.ed25519).equals(raw);
  };
  const i = list.findIndex((c, k) => c.type === 3 && isLine(c) && list[k + 1]?.type === 1 && isLine(list[k + 1]));
  if (i < 0) throw new Error(`no hay state + updated de la línea de confianza de ${g}`);
  return i;
}

/** Una cuenta como la nombra verify: con su papel, si lo tiene. */
function named(g: string): string {
  if (g === manifest.payer.address) return `${g} (el pagador)`;
  const merchant = manifest.seed.merchants.find((x) => x.address === g);
  return merchant === undefined ? g : `${g} (el comercio ${merchant.label})`;
}

/** Los metadatos de un archivo de evidencia, en forma "wire". */
function metaOf(dir: string, file: string): Wire {
  return xdr.TransactionMeta.fromXdr(readEvidence(dir, file)["resultMetaXdr"] as string, "base64").toXdrObject() as Wire;
}

/** La forma de una lista "wire": "state:account", "created:trustline"… */
const shapeOf = (list: Wire[]): string[] =>
  list.map((c) => {
    const kind = ["created", "updated", "removed", "state", "restored"][c.type as number];
    const e = entryOfWire(c);
    return `${kind}:${e === null ? xdr.LedgerKey.fromXdrObject(c.removed).type : xdr.LedgerEntry.fromXdrObject(e).data.type}`;
  });

const REPEATED = "la red da cada entrada una sola vez en cada lista";
const CHAINED = "cada lista parte del valor en que la dejó la anterior";

describe("C7e punto 1 (importante): cada entrada, una vez en cada lista", () => {
  it("M3: la línea del comercio A dos veces en la operación del pago A (sube 1e12 y vuelve, en cadena)", () => {
    const dir = copyOut(fixture);
    const merchant = manifest.payments[0]!.merchant;
    let i = -1;
    editMeta(dir, PAY_ON, (meta) => {
      const list = meta.v4.operations[0].changes as Wire[];
      i = trustPairIndex(list, merchant);
      const m0 = BigInt(list[i].state.data.trustLine.balance);
      const m1 = BigInt(list[i + 1].updated.data.trustLine.balance);
      const high = m0 + 10n ** 12n;
      const [state, updated] = [list[i].state, list[i + 1].updated];
      list.splice(i, 2, ...changePair(withBalance(state, m0), withBalance(updated, high)), ...changePair(withBalance(state, high), withBalance(updated, m1)));
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: en la operación, la línea de confianza ${assetName()} de ${named(merchant)} aparece 2 veces (en los cambios ${i} y ${i + 2}): ${REPEATED}`);
  });

  it("M4: un segundo state de la línea del pagador, con otro valor, entre su state y su updated (pago A)", () => {
    const dir = copyOut(fixture);
    const payer = manifest.payer.address;
    let i = -1;
    editMeta(dir, PAY_ON, (meta) => {
      const list = meta.v4.operations[0].changes as Wire[];
      i = trustPairIndex(list, payer);
      const p0 = BigInt(list[i].state.data.trustLine.balance);
      list.splice(i + 1, 0, stateOnly(withBalance(list[i].state, p0 + 10n ** 12n)));
    });
    const result = run(dir);
    const line = `la línea de confianza ${assetName()} de ${named(payer)}`;
    expectProblem(result, `evidence/e2/${PAY_ON}: en la operación, el cambio ${i} es un state de ${line} sin el updated ni el removed de esa misma entrada justo detrás (detrás va un state de ${line}): la red no da un state solo`);
    expectProblem(result, `evidence/e2/${PAY_ON}: en la operación, ${line} aparece 2 veces (en los cambios ${i} y ${i + 1}): ${REPEATED}`);
  });

  it("M9: la cuenta de un tercero dos veces en la operación de register-territory (su XLM sube 1e12 y vuelve)", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const up = 5n + 10n ** 12n;
    const i = pushToOperation(dir, TERRITORY, ...changePair(accountEntry(third, 5n, 1n), accountEntry(third, up, 1n)), ...changePair(accountEntry(third, up, 1n), accountEntry(third, 5n, 1n)));
    expectProblem(run(dir), `evidence/e2/${TERRITORY}: en la operación, la cuenta ${third} aparece 2 veces (en los cambios ${i} y ${i + 2}): ${REPEATED}`);
  });

  it("M10a: la cuenta origen del pago A tres veces antes de las operaciones (su XLM baja 5e8 y vuelve)", () => {
    const dir = copyOut(fixture);
    let first = -1;
    editMeta(dir, PAY_ON, (meta) => {
      const list = meta.v4.txChangesBefore as Wire[];
      const last = list[list.length - 1];
      if (last.type !== 1 || last.updated.data.type !== 0 || list[list.length - 2]?.type !== 3) throw new Error("txChangesBefore no termina en el state y el updated de la cuenta origen");
      first = list.length - 2;
      const a1 = BigInt(last.updated.data.account.balance);
      list.push(...changePair(withBalance(last.updated, a1), withBalance(last.updated, a1 - 500_000_000n)), ...changePair(withBalance(last.updated, a1 - 500_000_000n), withBalance(last.updated, a1)));
    });
    expectProblem(
      run(dir),
      `evidence/e2/${PAY_ON}: antes de las operaciones, la cuenta ${named(manifest.payer.address)} aparece 3 veces (en los cambios ${first}, ${first + 2} y ${first + 4}): ${REPEATED}`,
    );
  });

  it("M10a, en cadena: la cuenta origen del pago A baja la comisión y 5e8 antes de las operaciones y recupera los 5e8 después", () => {
    const dir = copyOut(fixture);
    const payer = manifest.payer.address;
    const maxFee = BigInt(loadTx(dir, PAY_ON).fee);
    let fee = 0n;
    editMeta(dir, PAY_ON, (meta) => {
      const before = meta.v4.txChangesBefore as Wire[];
      const k = before.length - 1;
      const last = before[k];
      if (last.type !== 1 || last.updated.data.type !== 0 || before[k - 1]?.type !== 3) throw new Error("txChangesBefore no termina en el state y el updated de la cuenta origen");
      const a1 = BigInt(last.updated.data.account.balance);
      fee = BigInt(before[k - 1].state.data.account.balance) - a1;
      const low = withBalance(last.updated, a1 - 500_000_000n);
      before[k] = updatedOnly(low);
      (meta.v4.txChangesAfter as Wire[]).push(...changePair(low, withBalance(last.updated, a1)));
    });
    expect(messages(run(dir))).toEqual([
      `evidence/e2/${PAY_ON}: antes de las operaciones, el XLM de la cuenta origen (${payer}) cambia en ${-(fee + 500_000_000n)} y la comisión máxima del sobre es ${maxFee}`,
      `evidence/e2/${PAY_ON}: después de las operaciones, el XLM de la cuenta origen (${payer}) cambia en +500000000 y la comisión máxima del sobre es ${maxFee}`,
    ]);
  });

  it("M10b: un state solo de la línea del pagador antes de las operaciones del pago A, con otro valor que el que lee la operación", () => {
    const dir = copyOut(fixture);
    const payer = manifest.payer.address;
    let k = -1;
    let i = -1;
    let p0 = 0n;
    editMeta(dir, PAY_ON, (meta) => {
      const before = meta.v4.txChangesBefore as Wire[];
      k = before.length;
      before.push(stateOnly(trustlineEntry(payer, USDC(), 10n ** 12n)));
      const list = meta.v4.operations[0].changes as Wire[];
      i = trustPairIndex(list, payer);
      p0 = BigInt(list[i].state.data.trustLine.balance);
    });
    const result = run(dir);
    const line = `la línea de confianza ${assetName()} de ${named(payer)}`;
    expectProblem(result, `evidence/e2/${PAY_ON}: antes de las operaciones, el cambio ${k} es un state de ${line} sin el updated ni el removed de esa misma entrada justo detrás (es el último de la lista): la red no da un state solo`);
    expectProblem(result, `evidence/e2/${PAY_ON}: en la operación, el cambio ${i} es un state de ${line} con saldo ${p0} y la lista de antes de las operaciones (cambio ${k}) dejó esa entrada en 1000000000000: ${CHAINED}`);
  });

  it("un created de una entrada que una lista anterior dejó existiendo: la línea BLND del pagador nace en la operación 2 del faucet y otra vez en la 3", () => {
    const dir = copyOut(fixture);
    const other = scenario.fake.otherAsset;
    editMeta(dir, FAUCET, (meta) => {
      const ops = meta.v4.operations as Wire[];
      const [state, updated] = ops[3].changes as Wire[];
      if (state?.type !== 3 || updated?.type !== 1) throw new Error("la operación 3 del faucet no es el state y el updated de una entrada");
      ops[3].changes = [xdr.LedgerEntryChange.ledgerEntryCreated(xdr.LedgerEntry.fromXdrObject(updated.updated)).toXdrObject()];
    });
    expect(messages(run(dir))).toEqual([
      `evidence/e2/${FAUCET}: en la operación 3, el cambio 0 es un created de la línea de confianza ${other.getCode()}:${other.getIssuer()} de ${named(manifest.payer.address)} y la operación 2 (cambio 2) ya había dejado esa entrada existiendo: la red no crea una entrada que existe`,
    ]);
  });

  it("el REPORT dice lo que se comprueba: en ninguna operación baja un saldo del pagador; la comisión, antes, después y en total", () => {
    const report = readFileSync(join(fixture, "evidence", "e2", "REPORT.md"), "utf8");
    expect(report).toContain("en ella las únicas operaciones del pagador son sus líneas de confianza, en ninguna operación baja un saldo suyo y el sobre lleva su firma.");
    expect(report).toContain(
      "Antes y después de la operación solo cambia la cuenta origen, y solo en su XLM (antes, después y en total, como mucho en la comisión máxima del sobre) y su secuencia.",
    );
    expect(report).toContain(
      "fuera de la operación solo cambia la cuenta origen, y solo en su XLM (antes, después y en total, como mucho en la comisión máxima del sobre) y su secuencia; y fuera de los pagos y del faucet ningún saldo cambia en la operación: solo nace, a 0, la línea de confianza de cada comercio.",
    );
    expect(report).not.toContain("ningún saldo suyo baja");
  });
});

describe("C7e punto 2 (menor): solo vuelve del archivo lo que se archiva", () => {
  const notRestorable = (where: string, index: number, what: string): string =>
    `${where}, el cambio ${index} es un restored ${what}: solo vuelven del archivo los datos persistentes y el código de un contrato y sus entradas TTL (CAP-66)`;

  it("M5b: un restored solo de la línea de USDC de un tercero en la operación de register-territory", () => {
    const dir = copyOut(fixture);
    const other = Keypair.random().publicKey();
    const i = pushToOperation(dir, TERRITORY, restoredOnly(trustlineEntry(other, USDC(), 10n ** 12n)));
    expectProblem(run(dir), `evidence/e2/${TERRITORY}: ${notRestorable("en la operación", i, `de la línea de confianza ${assetName()} de ${other}`)}`);
  });

  it("M5c: la línea del pagador en el pago A como restored + updated (una línea de confianza no se archiva)", () => {
    const dir = copyOut(fixture);
    const payer = manifest.payer.address;
    let i = -1;
    editMeta(dir, PAY_ON, (meta) => {
      const list = meta.v4.operations[0].changes as Wire[];
      i = trustPairIndex(list, payer);
      list.splice(i, 1, restoredOnly(xdr.LedgerEntry.fromXdrObject(list[i].state)));
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: ${notRestorable("en la operación", i, `de la línea de confianza ${assetName()} de ${named(payer)}`)}`);
  });

  it("en todas las listas: una cuenta antes de las operaciones de register-territory y un dato temporal del Pool después de las del pago A", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    const pool = manifest.contracts.pool.id;
    const temporary = contractDataEntry(pool, xdr.ScVal.scvVec([xdr.ScVal.scvSymbol("Nonce"), xdr.ScVal.scvU32(2)]), xdr.ScVal.scvU32(1), xdr.ContractDataDurability.temporary);
    let k = -1;
    editMeta(dir, TERRITORY, (meta) => {
      k = meta.v4.txChangesBefore.length;
      meta.v4.txChangesBefore.push(restoredOnly(accountEntry(third, 5n, 1n)));
    });
    editMeta(dir, PAY_ON, (meta) => {
      meta.v4.txChangesAfter.push(restoredOnly(temporary));
    });
    const result = run(dir);
    expectProblem(result, `evidence/e2/${TERRITORY}: ${notRestorable("antes de las operaciones", k, `de la cuenta ${third}`)}`);
    expectProblem(result, `evidence/e2/${PAY_ON}: ${notRestorable("después de las operaciones", 0, `de una entrada temporary del contrato ${pool} (el Pool) con clave Nonce(2)`)}`);
  });
});

describe("C7e punto 3 (menor): un OperationMeta por operación del sobre", () => {
  const count = (metas: number, ops: number): string =>
    `los metadatos traen ${metas} ${metas === 1 ? "lista" : "listas"} de cambios de operación (OperationMeta) y el sobre tiene ${ops} ${ops === 1 ? "operación" : "operaciones"}: la red da una por operación`;

  it("M8a: un segundo OperationMeta en el pago A, con la línea de un tercero de 0 a 1e12 (el sobre tiene una operación)", () => {
    const dir = copyOut(fixture);
    const third = Keypair.random().publicKey();
    editMeta(dir, PAY_ON, (meta) => {
      const ops = meta.v4.operations as Wire[];
      ops.push({ ...ops[0], changes: changePair(trustlineEntry(third, USDC(), 0n), trustlineEntry(third, USDC(), 10n ** 12n)), events: [] });
    });
    expectProblem(run(dir), `evidence/e2/${PAY_ON}: ${count(2, 1)}`);
  });

  it("M8a, sin nada más: un OperationMeta de más, vacío, en register-territory", () => {
    const dir = copyOut(fixture);
    editMeta(dir, TERRITORY, (meta) => {
      const ops = meta.v4.operations as Wire[];
      ops.push({ ...ops[0], changes: [], events: [] });
    });
    expect(messages(run(dir))).toEqual([`evidence/e2/${TERRITORY}: ${count(2, 1)}`]);
  });

  it("M8b: el faucet con una lista de más que vuelve a leer el XLM del pagador en su valor de antes de bajarlo 1e9 en la operación 0", () => {
    const dir = copyOut(fixture);
    const payer = manifest.payer.address;
    let x = 0n;
    editMeta(dir, FAUCET, (meta) => {
      const ops = meta.v4.operations as Wire[];
      const s0 = ops[0].changes[0];
      if (s0?.type !== 3 || s0.state.data.type !== 0) throw new Error("la operación 0 del faucet no empieza con la cuenta del pagador");
      x = BigInt(s0.state.data.account.balance);
      (ops[0].changes as Wire[]).push(...changePair(accountEntry(payer, x, 5n), accountEntry(payer, x - 1_000_000_000n, 5n)));
      ops.push({ ...ops[0], changes: changePair(accountEntry(payer, x, 5n), accountEntry(payer, x, 5n)), events: [] });
    });
    const result = run(dir);
    const account = `la cuenta ${named(payer)}`;
    expectProblem(result, `evidence/e2/${FAUCET}: ${count(5, 4)}`);
    expectProblem(result, `evidence/e2/${FAUCET}: la transacción del faucet baja el saldo de XLM de ${named(payer)} en -1000000000, en la operación 0`);
    expectProblem(result, `evidence/e2/${FAUCET}: en la operación 0, ${account} aparece 2 veces (en los cambios 0 y 3): ${REPEATED}`);
    expectProblem(result, `evidence/e2/${FAUCET}: en la operación 2, el cambio 0 es un state de ${account} con saldo ${x} y la operación 0 (cambio 4) dejó esa entrada en ${x - 1_000_000_000n}: ${CHAINED}`);
    expectProblem(result, `evidence/e2/${FAUCET}: en la operación 4, el cambio 0 es un state de ${account} que no es el valor en que dejó esa entrada la operación 2 (cambio 1): ${CHAINED}`);
  });

  it("M8b, en cadena: en el faucet el XLM del pagador baja 1e9 en la operación 0 y lo recupera en la 2", () => {
    const dir = copyOut(fixture);
    editMeta(dir, FAUCET, (meta) => {
      const ops = meta.v4.operations as Wire[];
      const [s0, u0] = ops[0].changes as Wire[];
      const [s2] = ops[2].changes as Wire[];
      if (s0?.type !== 3 || u0?.type !== 1 || u0.updated.data.type !== 0 || s2?.type !== 3 || s2.state.data.type !== 0) {
        throw new Error("las operaciones 0 y 2 del faucet no empiezan con la cuenta del pagador");
      }
      const low = BigInt(u0.updated.data.account.balance) - 1_000_000_000n;
      ops[0].changes[1] = updatedOnly(withBalance(u0.updated, low));
      ops[2].changes[0] = stateOnly(withBalance(s2.state, low));
    });
    expect(messages(run(dir))).toEqual([`evidence/e2/${FAUCET}: la transacción del faucet baja el saldo de XLM de ${named(manifest.payer.address)} en -1000000000, en la operación 0`]);
  });

  it("las cuatro operaciones del faucet en una sola lista, como las daba la red falsa antes de C7e", () => {
    const dir = copyOut(fixture);
    const payer = manifest.payer.address;
    editMeta(dir, FAUCET, (meta) => {
      const ops = meta.v4.operations as Wire[];
      meta.v4.operations = [{ ...ops[0], changes: ops.flatMap((o) => o.changes as Wire[]), events: ops.flatMap((o) => o.events as Wire[]) }];
    });
    const result = run(dir);
    expectProblem(result, `evidence/e2/${FAUCET}: ${count(1, 4)}`);
    expectProblem(result, `evidence/e2/${FAUCET}: en la operación, la cuenta ${named(payer)} aparece 2 veces (en los cambios 0 y 7): ${REPEATED}`);
    expectProblem(result, `evidence/e2/${FAUCET}: en la operación, la línea de confianza ${assetName()} de ${named(payer)} aparece 2 veces (en los cambios 2 y 5): ${REPEATED}`);
  });
});

describe("C7e: formas que da la red (controles)", () => {
  it("N1: el faucet trae un OperationMeta por operación, y la cuenta del pagador sube sus subentradas en cada changeTrust", () => {
    const dir = copyOut(fixture);
    const ops = metaOf(dir, FAUCET).v4.operations as Wire[];
    expect(ops).toHaveLength(loadTx(dir, FAUCET).operations.length);
    expect(ops.map((o) => shapeOf(o.changes))).toEqual([
      ["state:account", "updated:account", "created:trustline"],
      ["state:trustline", "updated:trustline", "state:trustline", "updated:trustline"],
      ["state:account", "updated:account", "created:trustline"],
      ["state:trustline", "updated:trustline"],
    ]);
    const subentries = (c: Wire): number => entryOfWire(c).data.account.numSubEntries;
    expect([ops[0].changes[0], ops[0].changes[1], ops[2].changes[0], ops[2].changes[1]].map(subentries)).toEqual([0, 1, 1, 2]);
    // Hecho a mano como la sonda N1 de la cuarta verificación: la cuenta, desde la que lee el pago A.
    const payerAccount = metaOf(dir, PAY_ON).v4.txChangesBefore[0].state;
    editMeta(dir, FAUCET, (meta) => {
      const rest = (meta.v4.operations as Wire[]).flatMap((o) => o.changes as Wire[]).filter((c) => entryOfWire(c)?.data.type !== 0);
      expect(shapeOf(rest)).toEqual([
        "created:trustline",
        "state:trustline",
        "updated:trustline",
        "state:trustline",
        "updated:trustline",
        "created:trustline",
        "state:trustline",
        "updated:trustline",
      ]);
      const account = (n: number): xdr.LedgerEntry => withSubentries(payerAccount, n);
      const op = (changes: Wire[]): Wire => ({ ...meta.v4.operations[0], changes, events: [] });
      meta.v4.operations = [
        op([stateOnly(account(0)), updatedOnly(account(1)), rest[0]]),
        op([rest[1], rest[2], rest[3], rest[4]]),
        op([rest[5], stateOnly(account(1)), updatedOnly(account(2))]),
        op([rest[6], rest[7]]),
      ];
    });
    expect(run(dir).status).toBe("ok");
  });

  it("N3: el pago A con el TTL de cada entrada persistente que nace (created)", () => {
    const dir = copyOut(fixture);
    let born = 0;
    editMeta(dir, PAY_ON, (meta) => {
      const list = meta.v4.operations[0].changes as Wire[];
      for (const c of list.filter((x) => x.type === 0 && x.created.data.type === 6)) {
        const data = xdr.LedgerEntry.fromXdrObject(c.created).data;
        if (data.type !== "contractData" || data.contractData.durability.name !== "persistent") continue;
        const key = xdr.LedgerKey.contractData(new xdr.LedgerKeyContractData({ contract: data.contractData.contract, key: data.contractData.key, durability: data.contractData.durability }));
        list.push(xdr.LedgerEntryChange.ledgerEntryCreated(ttlEntry(sha256Of(key.toXdr()), 4_000_000)).toXdrObject());
        born += 1;
      }
    });
    expect(born).toBeGreaterThan(0);
    expect(run(dir).status).toBe("ok");
  });

  it("N4: en la operación de la línea de confianza del comercio A, su cuenta con una subentrada más y el mismo XLM", () => {
    const dir = copyOut(fixture);
    const changes = metaOf(dir, TRUSTLINE_A).v4.operations[0].changes as Wire[];
    expect(shapeOf(changes)).toEqual(["state:account", "updated:account", "created:trustline"]);
    const [state, updated] = changes.slice(0, 2).map((c) => entryOfWire(c).data.account);
    expect([state.numSubEntries, updated.numSubEntries]).toEqual([0, 1]);
    expect(BigInt(updated.balance)).toBe(BigInt(state.balance));
    // Hecha a mano como la sonda N4: la cuenta, desde el valor en que la deja la lista de antes de las operaciones.
    editMeta(dir, TRUSTLINE_A, (meta) => {
      const before = meta.v4.txChangesBefore as Wire[];
      const last = before[before.length - 1];
      if (last.type !== 1 || last.updated.data.type !== 0) throw new Error("txChangesBefore no termina en el updated de la cuenta origen");
      const list = (meta.v4.operations[0].changes as Wire[]).filter((c) => entryOfWire(c)?.data.type !== 0);
      const n = last.updated.data.account.numSubEntries as number;
      list.unshift(stateOnly(xdr.LedgerEntry.fromXdrObject(last.updated)), updatedOnly(withSubentries(last.updated, n + 1)));
      meta.v4.operations[0].changes = list;
    });
    expect(run(dir).status).toBe("ok");
  });
});

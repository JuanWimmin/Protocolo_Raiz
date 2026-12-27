import { spawnSync } from "node:child_process";
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { afterAll, describe, expect, it } from "vitest";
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
  xdr,
  type Transaction,
} from "@stellar/stellar-sdk";
import { CONTRACT_NAMES, PAYMENT_PRICE } from "../src/constants.ts";
import { DeployStop, checkInputs, parseFaucetResponse } from "../src/deploy.ts";
import { verify } from "../src/verify.ts";
import { MAX_ENTRY_TTL, MIN_PERSISTENT_TTL } from "./support/fake-network.ts";
import { TEST_COMMAND, TEST_IMAGE, cleanTemps, makeScenario, runScenario, type Scenario } from "./support/scenario.ts";

import { POOL_SPEC_85F6688, section4Wasms, wasmWithSpec } from "./support/wasm.ts";

afterAll(cleanTemps);

async function stopped(s: Scenario): Promise<DeployStop> {
  try {
    await runScenario(s);
  } catch (error) {
    if (error instanceof DeployStop) return error;
    throw error;
  }
  throw new Error("el despliegue no se detuvo");
}

function submits(s: Scenario): string[] {
  return s.fake.log.filter((l) => l.startsWith("submit ")).map((l) => l.slice("submit ".length));
}

const otherContract = () => StrKey.encodeContract(Keypair.random().rawPublicKey());

const muxedOf = (g: string, id = "7"): string => new MuxedAccount(new Account(g, "0"), id).accountId();

/** Cuántas firmas lleva el sobre que entregó el faucet. */
const signaturesOf = (envelope: string, passphrase: string): number => TransactionBuilder.fromXdr(envelope, passphrase).signatures.length;

describe("deploy contra la red falsa", () => {
  it("sube, despliega, comprueba, siembra y paga en el orden de 7.3, y la evidencia pasa verify", async () => {
    const s = makeScenario();
    const result = await runScenario(s);

    expect(submits(s)).toEqual([
      ...CONTRACT_NAMES.map((n) => `upload:${n}`),
      ...CONTRACT_NAMES.map((n) => `create:${n}`),
      "invoke:pool.register_territory",
      "classic:changeTrust",
      "invoke:pool.register_merchant",
      "classic:changeTrust",
      "invoke:pool.register_merchant",
      "classic:changeTrust,payment,changeTrust,payment",
      "invoke:pool.pay_merchant",
      "invoke:pool.pay_merchant",
    ]);
    // El desplegador se fondea antes de nada; la medida del TTL va entre la subida y el despliegue.
    expect(s.fake.log[0]).toMatch(/^friendbot G/);
    const lastUpload = s.fake.log.lastIndexOf("submit upload:yield_adapter");
    const firstCreate = s.fake.log.indexOf("submit create:pool");
    const extends_ = s.fake.log.flatMap((l, i) => (l === "simulate extend" ? [i] : []));
    expect(extends_).toHaveLength(10);
    expect(extends_.every((i) => i > lastUpload && i < firstCreate)).toBe(true);

    const files = readdirSync(result.evidenceDir).sort();
    expect(files).toHaveLength(19);
    expect(files[0]).toBe("01-upload-pool.json");
    expect(files[17]).toBe("18-payment-b-contribute-off.json");
    expect(files[18]).toBe("REPORT.md");
    expect(readdirSync(s.outDir).filter((f) => f.startsWith(".deploy-parcial"))).toEqual([]);

    const v = verify({ manifestPath: result.manifestPath, deploymentsPath: result.deploymentsPath, evidenceDir: result.evidenceDir, check: true });
    expect(v.status).toBe("ok");

    const m = result.manifest;
    const ids = Object.fromEntries(CONTRACT_NAMES.map((n) => [n, m.contracts[n].id]));
    expect(m.contracts.pool.constructorArgs).toEqual([
      { name: "admin", value: s.options.admin },
      { name: "operator", value: s.operator.publicKey() },
      { name: "asset", value: s.options.asset.contract },
      { name: "treasury", value: ids["treasury"] },
      { name: "rewards", value: ids["rewards"] },
      { name: "yield_adapter", value: ids["yield_adapter"] },
    ]);
    expect(m.contracts.governance.constructorArgs.map((a) => a.value)).toEqual([s.options.admin, s.operator.publicKey(), ids["treasury"]]);
    expect(m.contracts.treasury.constructorArgs.map((a) => a.value)).toEqual([s.options.admin, ids["pool"], ids["governance"]]);
    expect(m.contracts.rewards.constructorArgs.map((a) => a.value)).toEqual([s.options.admin, s.operator.publicKey(), ids["pool"]]);
    expect(m.contracts.yield_adapter.constructorArgs.map((a) => a.value)).toEqual([s.options.admin, ids["pool"], s.options.blendPool, s.options.asset.contract]);

    // El Pool se despliega primero y su constructor ya lleva el ID del Treasury, que aún no existe:
    // los IDs se calcularon antes de desplegar.
    const poolEnvelope = TransactionBuilder.fromXdr(s.fake.submittedEnvelopes[5]!, s.options.networkPassphrase);
    const op = "operations" in poolEnvelope ? poolEnvelope.operations[0] : undefined;
    expect(op?.type).toBe("invokeHostFunction");
    if (op?.type === "invokeHostFunction" && op.func.type === "hostFunctionTypeCreateContractV2") {
      const args = op.func.createContractV2.constructorArgs.map((v) => (v.type === "scvAddress" ? Address.fromScAddress(v.address).toString() : v.type));
      expect(args[3]).toBe(ids["treasury"]);
    }

    expect(m.payments.map((p) => [p.contribute, p.contribution, p.price])).toEqual([
      [true, "2469135", PAYMENT_PRICE.toString()],
      [false, "0", PAYMENT_PRICE.toString()],
    ]);
    expect(m.fees.ttlExtension.simulations).toHaveLength(10);
    expect(m.fees.ttlExtension.simulations.every((x) => x.minResourceFee !== null && x.text.length > 0)).toBe(true);
    expect(m.fees.charged.transactions.map((t) => t.name)).toEqual([
      ...CONTRACT_NAMES.map((n) => `upload-${n}`),
      ...CONTRACT_NAMES.map((n) => `deploy-${n}`),
    ]);
    expect(m.fees.charged.transactions.every((t) => t.rentFeeCharged !== null)).toBe(true);
    const after = m.fees.ttlAfterDeploy.contracts[0]!;
    expect(after.instanceLiveUntilLedgerSeq).toBeLessThan(m.fees.ttlAfterDeploy.readAtLedger + MIN_PERSISTENT_TTL);
  });

  it("con el constructor de C5, que deja el TTL en el máximo, también termina y lo mide", async () => {
    const s = makeScenario({ fake: { constructorExtendsTtlToMax: true } });
    const result = await runScenario(s);
    const ttl = result.manifest.fees.ttlAfterDeploy;
    for (const c of ttl.contracts) {
      expect(c.instanceLiveUntilLedgerSeq).toBeGreaterThan(ttl.readAtLedger + MAX_ENTRY_TTL - 100);
      expect(c.codeLiveUntilLedgerSeq).toBeGreaterThan(ttl.readAtLedger + MAX_ENTRY_TTL - 100);
    }
  });

  it("con el Pool de 85f6688 se detiene en la interfaz, antes de tocar la red, y dice qué difiere", async () => {
    const wasms = { ...section4Wasms(), pool: wasmWithSpec(POOL_SPEC_85F6688, "pool-85f6688") };
    const s = makeScenario({ wasms });
    const stop = await stopped(s);
    expect(stop.step).toBe("interfaz");
    expect(stop.reason).toContain("pool.pay_merchant");
    expect(stop.reason).toContain("pool.register_merchant");
    expect(s.fake.log).toEqual([]);
    expect(existsSync(s.outDir)).toBe(false);
  });

  it("se detiene si config() no devuelve las direcciones esperadas", async () => {
    const wrong = otherContract();
    const s = makeScenario({
      fake: { configOverride: (name, fields) => (name === "rewards" ? void fields.set("pool", new Address(wrong).toScVal()) : undefined) },
    });
    const stop = await stopped(s);
    expect(stop.step).toBe("comprobación en cadena");
    expect(stop.reason).toContain(`rewards.config().pool es ${wrong}`);
    expect(existsSync(join(s.outDir, "manifest.json"))).toBe(false);
    expect(submits(s).some((x) => x.startsWith("invoke:pool.register"))).toBe(false);
  });

  it("se detiene si una instancia no ejecuta el Wasm local", async () => {
    const s = makeScenario({ fake: { wrongExecutableFor: "treasury" } });
    const stop = await stopped(s);
    expect(stop.step).toBe("comprobación en cadena");
    expect(stop.reason).toMatch(/^treasury: la instancia ejecuta el Wasm [0-9a-f]{64} y el local es [0-9a-f]{64}$/);
  });

  it("se detiene si una transacción falla, con el paso y el código, y deja lo escrito aparte", async () => {
    const s = makeScenario({ fake: { failWhen: (call) => call.fn === "register_merchant" } });
    const stop = await stopped(s);
    expect(stop.step).toBe("register-merchant-a");
    expect(stop.reason).toMatch(/^la transacción [0-9a-f]{64} falló en el ledger \d+: txFailed \(operación 0: invokeHostFunctionTrapped\)$/);
    expect(stop.partialDir).not.toBeNull();
    expect(readdirSync(join(stop.partialDir!, "evidence", "e2"))).toHaveLength(12);
    expect(existsSync(join(s.outDir, "manifest.json"))).toBe(false);
    expect(existsSync(join(s.outDir, "evidence"))).toBe(false);
    expect(submits(s).filter((x) => x === "invoke:pool.register_merchant")).toHaveLength(1);
  });

  it("si la red pide reintentar, se detiene sin reintentar", async () => {
    const s = makeScenario({ fake: { rejectWhen: (call) => (call.kind === "create" && call.contract === "governance" ? "TRY_AGAIN_LATER" : null) } });
    const stop = await stopped(s);
    expect(stop.step).toBe("deploy-governance");
    expect(stop.reason).toContain("TRY_AGAIN_LATER");
    expect(submits(s).filter((x) => x === "create:governance")).toHaveLength(1);
  });

  it("si el faucet no devuelve un sobre, se detiene sin firmar nada", async () => {
    const s = makeScenario({ fake: { faucetResponse: () => "<html><body>502 Bad Gateway</body></html>" } });
    const stop = await stopped(s);
    expect(stop.step).toBe("faucet-payer");
    expect(stop.reason).toContain("el faucet no devolvió un sobre de transacción");
    expect(submits(s).some((x) => x.includes("payment"))).toBe(false);
  });

  it("si el sobre del faucet tiene una operación del pagador que no es changeTrust, se detiene sin firmar", async () => {
    let handed = "";
    const s = makeScenario({
      fake: {
        faucetResponse: (payer, fake) => {
          const drain = Operation.payment({ source: payer, destination: fake.distributor.publicKey(), asset: Asset.native(), amount: "9000" });
          handed = fake.faucetTx(payer, [drain]).toXDR();
          return `"${handed}"`;
        },
      },
    });
    const stop = await stopped(s);
    expect(stop.step).toBe("faucet-payer");
    expect(stop.reason).toContain("la operación 4 de la transacción del faucet (payment) tiene como origen al pagador");
    expect(submits(s).some((x) => x.includes("payment"))).toBe(false);
    // Lo que el faucet entregó sigue firmado solo por el faucet.
    const tx = TransactionBuilder.fromXdr(handed, s.options.networkPassphrase);
    expect(tx.signatures).toHaveLength(1);
  });

  it("si una llamada pide la autorización de otra cuenta, se detiene", async () => {
    const s = makeScenario({ fake: { merchantMustAuthorize: true } });
    const stop = await stopped(s);
    expect(stop.step).toBe("register-merchant-a");
    expect(stop.reason).toContain("pide la autorización de G");
  });
});

describe("entradas de deploy", () => {
  it("acepta las de un escenario normal", () => {
    const s = makeScenario();
    expect(checkInputs(s.options, s.operator.publicKey())).toEqual([]);
  });

  it("rechaza admin igual al operador, Wasm que falta, inventario que falta y salida que ya existe", () => {
    const s = makeScenario();
    writeFileSync(join(s.wasmDir, "rewards.wasm"), "no soy wasm");
    const options = {
      ...s.options,
      admin: s.operator.publicKey(),
      keyClassesPath: join(s.root, "no-existe.json"),
      wasmDir: s.wasmDir,
    };
    mkdirSync(join(s.outDir, "evidence", "e2"), { recursive: true });
    writeFileSync(join(s.outDir, "manifest.json"), "{}\n");
    const problems = checkInputs(options, s.operator.publicKey());
    expect(problems).toContain("--admin es la misma cuenta que el operador (OPERATOR_SECRET); tienen que ser distintas");
    expect(problems).toContain("--wasm-dir: rewards.wasm no es un módulo Wasm");
    expect(problems.some((p) => p.startsWith("--key-classes: no existe"))).toBe(true);
    expect(problems.some((p) => p.startsWith("--out: ya existe manifest.json"))).toBe(true);
    expect(problems.some((p) => p.startsWith("--out: ya existe evidence/e2"))).toBe(true);
  });

  it("en testnet exige el activo y el pool de Blend de la procedencia, y que el contrato derive del código y el emisor", () => {
    const s = makeScenario();
    const issuer = Keypair.random().publicKey();
    const asset = new Asset("USDC", issuer);
    const problems = checkInputs(
      { ...s.options, asset: { contract: asset.contractId(s.options.networkPassphrase), code: "USDC", issuer }, blendPool: otherContract() },
      s.operator.publicKey(),
    );
    expect(problems.some((p) => p.startsWith("en testnet el activo tiene que ser el USDC de Blend"))).toBe(true);
    expect(problems.some((p) => p.startsWith("en testnet --blend-pool"))).toBe(true);
    const mismatch = checkInputs({ ...s.options, asset: { ...s.options.asset, contract: otherContract() } }, s.operator.publicKey());
    expect(mismatch.some((p) => p.includes("con esta passphrase da"))).toBe(true);
  });

  it("exige imagen fijada por digest y que el comando la use", () => {
    const s = makeScenario();
    const problems = checkInputs(
      { ...s.options, build: { image: "docker.io/stellar/stellar-cli:latest", cliVersion: "30", command: "stellar contract build" } },
      s.operator.publicKey(),
    );
    expect(problems).toContain("--build-image tiene que estar fijada por digest (<imagen>@sha256:<64 hex>)");
    expect(problems).toContain("--cli-version tiene que ser X.Y.Z");
    expect(problems).toContain("--build-command tiene que compilar con la imagen de --build-image (… --image <imagen> …)");
  });

  it("acepta la imagen, la versión y la orden que imprime contracts/scripts/build-wasm.sh (lo que le pasa el workflow)", () => {
    const script = fileURLToPath(new URL("../../../contracts/scripts/build-wasm.sh", import.meta.url));
    const print = (flag: string): string => {
      const run = spawnSync("bash", [script, flag], { encoding: "utf8", timeout: 30_000 });
      expect(run.status, run.stderr).toBe(0);
      return run.stdout.trim();
    };
    const build = { image: print("--print-image"), cliVersion: print("--print-cli-version"), command: print("--print-command") };
    expect(build).toEqual({ image: TEST_IMAGE, cliVersion: "30.0.1", command: TEST_COMMAND });
    const s = makeScenario();
    expect(checkInputs({ ...s.options, build }, s.operator.publicKey())).toEqual([]);
  });
});

describe("respuesta del faucet", () => {
  it("acepta el XDR entre comillas y rechaza un fee bump o una transacción sin operaciones del faucet", () => {
    const s = makeScenario();
    const payer = Keypair.random().publicKey();
    s.fake.fundDirectly(payer);
    const tx = s.fake.faucetTx(payer);
    expect(parseFaucetResponse(`"${tx.toXDR()}"\n`, payer, s.options.networkPassphrase).hash()).toEqual(tx.hash());
    const bump = TransactionBuilder.buildFeeBumpTransaction(s.fake.distributor, "2000", tx, s.options.networkPassphrase);
    bump.sign(s.fake.distributor);
    expect(() => parseFaucetResponse(bump.toXDR(), payer, s.options.networkPassphrase)).toThrow(/fee bump/);
    expect(() => parseFaucetResponse("", payer, s.options.networkPassphrase)).toThrow(/no devolvió un sobre/);
  });

  it("solo la acepta con una firma, la de su origen", () => {
    const s = makeScenario();
    const [payer, stranger] = [Keypair.random().publicKey(), Keypair.random()];
    s.fake.fundDirectly(payer);
    const parse = (sign: (tx: Transaction) => void) => () => {
      const tx = s.fake.faucetTx(payer);
      sign(tx);
      return parseFaucetResponse(tx.toXDR(), payer, s.options.networkPassphrase);
    };
    const problem = `faucet-payer: la transacción del faucet no lleva una sola firma, la de su origen (${s.fake.distributor.publicKey()}); no se firma nada`;
    expect(parse((tx) => tx.signatures.splice(0))).toThrow(problem);
    expect(parse((tx) => tx.signatures.splice(0, 1, stranger.signDecorated(tx.hash())))).toThrow(problem);
    expect(parse((tx) => tx.sign(stranger))).toThrow(problem);
  });

  it("reconoce al pagador en su dirección muxed (M…), como origen de una operación o de la transacción", () => {
    const s = makeScenario();
    const passphrase = s.options.networkPassphrase;
    const payer = Keypair.random().publicKey();
    s.fake.fundDirectly(payer);
    const drain = Operation.payment({ source: muxedOf(payer, "42"), destination: s.fake.distributor.publicKey(), asset: Asset.native(), amount: "1" });
    expect(() => parseFaucetResponse(s.fake.faucetTx(payer, [drain]).toXDR(), payer, passphrase)).toThrow(
      /^faucet-payer: la operación 4 de la transacción del faucet \(payment\) tiene como origen al pagador/,
    );
    for (const source of [new Account(payer, "1"), new MuxedAccount(new Account(payer, "1"), "42")]) {
      const tx = new TransactionBuilder(source, { fee: "100", networkPassphrase: passphrase })
        .addOperation(Operation.changeTrust({ asset: s.fake.asset() }))
        .setTimeout(300)
        .build();
      expect(() => parseFaucetResponse(tx.toXDR(), payer, passphrase)).toThrow(/^faucet-payer: el origen de la transacción del faucet es el pagador/);
    }
  });
});

describe("hallazgo 1: el faucet con la dirección muxed (M…) del pagador, en el despliegue entero", () => {
  it("una operación con origen en la M… del pagador que no es changeTrust: se detiene sin firmar", async () => {
    let handed = "";
    const s = makeScenario({
      fake: {
        faucetResponse: (payer, fake) => {
          const drain = Operation.payment({ source: muxedOf(payer), destination: fake.distributor.publicKey(), asset: Asset.native(), amount: "9000" });
          handed = fake.faucetTx(payer, [drain]).toXDR();
          return `"${handed}"`;
        },
      },
    });
    const stop = await stopped(s);
    expect(stop.step).toBe("faucet-payer");
    expect(stop.reason).toContain("la operación 4 de la transacción del faucet (payment) tiene como origen al pagador");
    expect(submits(s).some((x) => x.includes("payment"))).toBe(false);
    expect(signaturesOf(handed, s.options.networkPassphrase)).toBe(1);
  });

  it("una transacción del faucet cuyo origen es el pagador (G… o M…): se detiene sin firmar", async () => {
    for (const muxed of [false, true]) {
      let handed = "";
      const s = makeScenario({
        fake: {
          faucetResponse: (payer, fake) => {
            const source = muxed ? new MuxedAccount(new Account(payer, "1"), "7") : new Account(payer, "1");
            // La comisión la pagaría el origen: 10 XLM por operación.
            const tx = new TransactionBuilder(source, { fee: "100000000", networkPassphrase: fake.passphrase })
              .addOperation(Operation.changeTrust({ asset: fake.asset() }))
              .addOperation(Operation.payment({ source: fake.distributor.publicKey(), destination: payer, asset: fake.asset(), amount: "1000" }))
              .setTimeout(300)
              .build();
            tx.sign(fake.distributor);
            handed = tx.toXDR();
            return `"${handed}"`;
          },
        },
      });
      const stop = await stopped(s);
      expect(stop.step).toBe("faucet-payer");
      expect(stop.reason).toContain("el origen de la transacción del faucet es el pagador");
      expect(submits(s).some((x) => x.startsWith("classic:changeTrust,payment"))).toBe(false);
      expect(signaturesOf(handed, s.options.networkPassphrase)).toBe(1);
    }
  });
});

describe("hallazgo 4: solo testnet", () => {
  it("rechaza otro nombre de red y otra passphrase, aunque el nombre diga testnet", () => {
    const s = makeScenario();
    const operator = s.operator.publicKey();
    const futurenet = checkInputs({ ...s.options, network: "futurenet", networkPassphrase: Networks.FUTURENET }, operator);
    expect(futurenet).toContain("--network es futurenet y esta herramienta solo despliega en testnet");
    expect(futurenet).toContain(`--network-passphrase es "${Networks.FUTURENET}" y la de testnet es "${Networks.TESTNET}"`);
    const standalone = checkInputs({ ...s.options, networkPassphrase: Networks.STANDALONE }, operator);
    expect(standalone).toContain(`--network-passphrase es "${Networks.STANDALONE}" y la de testnet es "${Networks.TESTNET}"`);
  });

  it("exige el activo y el pool de Blend de la procedencia sea cual sea la passphrase", () => {
    const s = makeScenario();
    const problems = checkInputs({ ...s.options, networkPassphrase: Networks.STANDALONE, blendPool: otherContract() }, s.operator.publicKey());
    expect(problems.some((p) => p.startsWith("en testnet --blend-pool tiene que ser ids.TestnetV2"))).toBe(true);
  });
});

describe("hallazgo 6: quién paga la comisión en XLM", () => {
  it("cada pago lo origina el pagador, sin fee bump: la comisión sale de su XLM y de nadie más", async () => {
    const s = makeScenario();
    const result = await runScenario(s);
    const payer = s.created[3]!.publicKey();
    expect(result.manifest.payer.address).toBe(payer);
    const files = result.manifest.transactions.filter((t) => t.name.startsWith("payment-")).map((t) => t.file);
    expect(files).toHaveLength(2);
    for (const file of files) {
      const ev = JSON.parse(readFileSync(join(result.evidenceDir, file), "utf8")) as Record<string, string>;
      expect(xdr.TransactionEnvelope.fromXdr(ev["envelopeXdr"]!, "base64").type).toBe("envelopeTypeTx");
      const tx = TransactionBuilder.fromXdr(ev["envelopeXdr"]!, s.options.networkPassphrase) as Transaction;
      expect(tx.source).toBe(payer);
      expect(tx.operations.every((op) => op.source === undefined || op.source === payer)).toBe(true);
      const fee = BigInt(xdr.TransactionResult.fromXdr(ev["resultXdr"]!, "base64").feeCharged.toString());
      const meta = xdr.TransactionMeta.fromXdr(ev["resultMetaXdr"]!, "base64");
      if (meta.type !== "v4") throw new Error("se esperaban metadatos v4");
      // En la red falsa la comisión se descuenta en txChangesBefore; en la operación no cambia ningún XLM.
      const xlm = meta.v4.txChangesBefore.flatMap((c) =>
        c.type === "ledgerEntryState" && c.state.data.type === "account"
          ? [{ who: StrKey.encodeEd25519PublicKey(c.state.data.account.accountId.ed25519.value), balance: c.state.data.account.balance, at: "antes" }]
          : c.type === "ledgerEntryUpdated" && c.updated.data.type === "account"
            ? [{ who: StrKey.encodeEd25519PublicKey(c.updated.data.account.accountId.ed25519.value), balance: c.updated.data.account.balance, at: "después" }]
            : [],
      );
      expect(xlm.map((x) => x.who)).toEqual([payer, payer]);
      expect(xlm[0]!.balance - xlm[1]!.balance).toBe(fee);
      const opAccounts = meta.v4.operations.flatMap((op) => op.changes).filter((c) => (c.type === "ledgerEntryUpdated" ? c.updated.data.type === "account" : false));
      expect(opAccounts).toEqual([]);
    }
    // La transacción del faucet la origina (y la paga) el distribuidor, no el pagador.
    const faucet = JSON.parse(readFileSync(join(result.evidenceDir, "16-faucet-payer.json"), "utf8")) as Record<string, string>;
    expect((TransactionBuilder.fromXdr(faucet["envelopeXdr"]!, s.options.networkPassphrase) as Transaction).source).toBe(s.fake.distributor.publicKey());
  });
});

describe("hallazgo 12: el movimiento final no deja la salida a medias", () => {
  it("si aparece manifest.json en --out durante el despliegue, se detiene sin sobrescribirlo ni mover nada", async () => {
    let pays = 0;
    const s: Scenario = makeScenario({
      fake: {
        afterSubmit: (call) => {
          if (call.fn === "pay_merchant" && ++pays === 2) writeFileSync(join(s.outDir, "manifest.json"), "{}\n");
        },
      },
    });
    const stop = await stopped(s);
    expect(stop.step).toBe("escritura");
    expect(stop.reason).toContain("ya existe manifest.json");
    expect(readFileSync(join(s.outDir, "manifest.json"), "utf8")).toBe("{}\n");
    expect(existsSync(join(s.outDir, "deployments.json"))).toBe(false);
    expect(existsSync(join(s.outDir, "evidence"))).toBe(false);
    expect(stop.partialDir).not.toBeNull();
    expect(existsSync(join(stop.partialDir!, "manifest.json"))).toBe(true);
    expect(readdirSync(join(stop.partialDir!, "evidence", "e2"))).toHaveLength(19);
  });

  it("si aparece evidence/e2 en --out durante el despliegue, se detiene y no deja manifest.json ni deployments.json", async () => {
    let pays = 0;
    const s: Scenario = makeScenario({
      fake: {
        afterSubmit: (call) => {
          if (call.fn === "pay_merchant" && ++pays === 2) {
            mkdirSync(join(s.outDir, "evidence", "e2"), { recursive: true });
            writeFileSync(join(s.outDir, "evidence", "e2", "x.json"), "{}\n");
          }
        },
      },
    });
    const stop = await stopped(s);
    expect(stop.step).toBe("escritura");
    expect(stop.reason).toContain("ya existe evidence/e2");
    expect(existsSync(join(s.outDir, "manifest.json"))).toBe(false);
    expect(existsSync(join(s.outDir, "deployments.json"))).toBe(false);
    expect(readdirSync(join(s.outDir, "evidence", "e2"))).toEqual(["x.json"]);
    expect(readdirSync(join(stop.partialDir!, "evidence", "e2"))).toHaveLength(19);
  });
});

describe("hallazgo 13: send() compara el hash firmado con el que devuelve la red", () => {
  it("si la red contesta con otra transacción (la línea de confianza B con el resultado de la A), se detiene en ese paso", async () => {
    let trustlines = 0;
    const s = makeScenario({
      fake: {
        outcomeOverride: (call, _outcome, previous) => {
          if (call.kind === "classic" && call.classicOps?.join(",") === "changeTrust" && ++trustlines === 2) return previous.at(-2);
          return undefined;
        },
      },
    });
    const stop = await stopped(s);
    expect(stop.step).toBe("trustline-merchant-b");
    expect(stop.reason).toMatch(/^la red devolvió la transacción [0-9a-f]{64} y la que se firmó es [0-9a-f]{64}/);
    expect(readdirSync(join(stop.partialDir!, "evidence", "e2"))).toHaveLength(13);
  });
});

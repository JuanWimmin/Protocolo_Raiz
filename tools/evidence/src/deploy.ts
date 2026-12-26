// `deploy`: pasos 2 a 8 del plan 7.3 contra una red real (o la falsa de los tests). Comprueba las
// entradas y la interfaz de los Wasm antes de tocar la red; sube los cinco Wasm, calcula los cinco
// IDs antes de desplegar, despliega cada contrato con su constructor, comprueba la cadena, mide
// comisiones y TTL, siembra un territorio y dos comercios de prueba, fondea un pagador de un solo
// uso y hace los dos pagos. Escribe la evidencia en una carpeta temporal y solo la mueve a su sitio
// cuando `verify` la da por buena. Ninguna clave privada se escribe: ni la del operador (llega como
// Keypair) ni las de las cuentas de un solo uso (viven en memoria).
import { existsSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";
import { Address, Asset, Operation, SorobanDataBuilder, TransactionBuilder, nativeToScVal, xdr, type Keypair } from "@stellar/stellar-sdk";
import { addressOf, i128Of, symbolMap } from "./chain.ts";
import {
  BLEND_TESTNET_PROVENANCE,
  CONTRACT_NAMES,
  DEPLOYMENTS_SCHEMA,
  MANIFEST_SCHEMA,
  PAYMENT_PRICE,
  SEED_CONSENT_TEXT,
  SEED_LAT_E3,
  SEED_LNG_E3,
  SEED_MERCHANTS,
  SEED_MERCHANT_CATEGORY,
  SEED_TERRITORY,
  TTL_MEASUREMENT_STEPS,
  TX_NAMES,
  expectedContribution,
  type ContractName,
} from "./constants.ts";
import { CHARGED_DESCRIPTION, TTL_AFTER_DESCRIPTION, TTL_EXTENSION_DESCRIPTION, chargedText, ttlAfterDeployText, ttlSimulationText } from "./fees.ts";
import { consentHash, contractSalt, deriveContractId, sha256, territoryId, toHex } from "./ids.ts";
import { checkInterface } from "./interface.ts";
import { writeCanonicalJson } from "./jsonfile.ts";
import { constructorArgs } from "./links.ts";
import { snippet, type Network } from "./network.ts";
import {
  ASSET_CODE_PATTERN,
  isAccount,
  isContract,
  type ChargedFee,
  type ConstructorArg,
  type Deployments,
  type Fees,
  type Manifest,
  type MerchantRecord,
  type PaymentRecord,
  type TtlAfterDeploy,
  type TtlSimulation,
} from "./schema.ts";
import {
  DeployStop,
  INCLUSION_FEE,
  Session,
  TX_TIMEOUT_SECONDS,
  codeKey,
  contractDataKey,
  moveIntoPlace,
  networkProblems,
  releaseProblems,
  takenProblems,
  wasmProblems,
  type BuiltRelease,
  type DeployIo,
  type Sent,
} from "./session.ts";
import { verify } from "./verify.ts";

export { DeployStop, parseFaucetResponse, type DeployIo } from "./session.ts";

export interface DeployOptions extends BuiltRelease {
  readonly network: string;
  readonly networkPassphrase: string;
  readonly wasmDir: string;
  readonly keyClassesPath: string;
  readonly outDir: string;
  readonly admin: string;
  readonly asset: { readonly contract: string; readonly code: string; readonly issuer: string };
  readonly blendPool: string;
}

export interface DeployResult {
  readonly manifestPath: string;
  readonly deploymentsPath: string;
  readonly evidenceDir: string;
  readonly manifest: Manifest;
}

/** Dónde queda la evidencia, dentro de `outDir`. */
const EVIDENCE = "evidence/e2";

/** Comprueba las entradas sin tocar la red. Devuelve una frase por problema (sin repetir valores dudosos). */
export function checkInputs(o: DeployOptions, operator: string): string[] {
  const p: string[] = [];
  // Solo testnet (plan 7.3): el nombre, que elige los enlaces del explorador, y la passphrase, que
  // elige la red de verdad. Un valor solo se repite si tiene la forma de un nombre de red o es una
  // passphrase conocida.
  p.push(...networkProblems(o.network, o.networkPassphrase));
  if (!isAccount(o.admin)) p.push("--admin no es una dirección de cuenta (G…) válida");
  else if (o.admin === operator) p.push("--admin es la misma cuenta que el operador (OPERATOR_SECRET); tienen que ser distintas");
  p.push(...releaseProblems(o));
  const contractOk = isContract(o.asset.contract);
  const codeOk = ASSET_CODE_PATTERN.test(o.asset.code);
  const issuerOk = isAccount(o.asset.issuer);
  if (!contractOk) p.push("--asset-contract no es una dirección de contrato (C…) válida");
  if (!codeOk) p.push("--asset-code no es un código de activo (1 a 12 letras o números)");
  if (!issuerOk) p.push("--asset-issuer no es una dirección de cuenta (G…) válida");
  if (contractOk && codeOk && issuerOk) {
    const derived = new Asset(o.asset.code, o.asset.issuer).contractId(o.networkPassphrase);
    if (derived !== o.asset.contract) {
      p.push(`--asset-contract es ${o.asset.contract}, pero ${o.asset.code}:${o.asset.issuer} con esta passphrase da ${derived}`);
    }
  }
  if (!isContract(o.blendPool)) p.push("--blend-pool no es una dirección de contrato (C…) válida");
  // El activo y el pool de Blend son siempre los de la procedencia: solo se despliega en testnet.
  const b = BLEND_TESTNET_PROVENANCE;
  if (o.asset.contract !== b.assetContract || o.asset.code !== b.assetCode || o.asset.issuer !== b.assetIssuer) {
    p.push(`en testnet el activo tiene que ser el USDC de Blend de ${b.url} (ids.USDC ${b.assetContract}); si Blend volvió a desplegar, se actualiza la procedencia en src/constants.ts`);
  }
  if (o.blendPool !== b.blendPool) {
    p.push(`en testnet --blend-pool tiene que ser ids.TestnetV2 de ${b.url} (${b.blendPool})`);
  }
  if (!existsSync(o.keyClassesPath) || !statSync(o.keyClassesPath).isFile()) {
    p.push(`--key-classes: no existe ${o.keyClassesPath} (el inventario de claves de C5)`);
  }
  if (!existsSync(o.wasmDir) || !statSync(o.wasmDir).isDirectory()) {
    p.push(`--wasm-dir: no existe el directorio ${o.wasmDir}`);
  } else {
    p.push(...wasmProblems(o.wasmDir, CONTRACT_NAMES));
  }
  p.push(...takenProblems(o.outDir, ["manifest.json", "deployments.json", EVIDENCE]));
  return p;
}

// Argumentos de las tres funciones del Pool que llama el despliegue, con los tipos de la sección 4
// (test/vectors.test.ts los compara con contracts/vectors y con SECTION4_POOL_FUNCTIONS).

/** `register_territory(id: BytesN<32>, name: String)`. */
export function registerTerritoryArgs(id: Uint8Array, name: string): xdr.ScVal[] {
  return [xdr.ScVal.scvBytes(Buffer.from(id)), xdr.ScVal.scvString(name)];
}

/** `register_merchant(merchant, territory_id, name, category, lat_e3, lng_e3, consent)`. */
export function registerMerchantArgs(
  merchant: string,
  territory: Uint8Array,
  name: string,
  category: string,
  latE3: number,
  lngE3: number,
  consent: Uint8Array,
): xdr.ScVal[] {
  return [
    new Address(merchant).toScVal(),
    xdr.ScVal.scvBytes(Buffer.from(territory)),
    xdr.ScVal.scvString(name),
    xdr.ScVal.scvSymbol(category),
    xdr.ScVal.scvI32(latE3),
    xdr.ScVal.scvI32(lngE3),
    xdr.ScVal.scvBytes(Buffer.from(consent)),
  ];
}

/** `pay_merchant(payer, merchant, price: i128, contribute: bool)`. */
export function payMerchantArgs(payer: string, merchant: string, price: bigint, contribute: boolean): xdr.ScVal[] {
  return [new Address(payer).toScVal(), new Address(merchant).toScVal(), nativeToScVal(price, { type: "i128" }), xdr.ScVal.scvBool(contribute)];
}

const addr = (a: string): xdr.ScVal => new Address(a).toScVal();

class Deployment extends Session {
  private readonly o: DeployOptions;
  private readonly operator: Keypair;

  constructor(o: DeployOptions, operator: Keypair, network: Network, io: DeployIo, random: () => Keypair) {
    super(network, o.networkPassphrase, io, random);
    this.o = o;
    this.operator = operator;
  }

  async run(): Promise<DeployResult> {
    const o = this.o;
    const operator = this.operator.publicKey();

    // Paso 1: entradas e interfaz, sin red.
    const problems = checkInputs(o, operator);
    if (problems.length > 0) throw new DeployStop("entradas", problems.join("; "));
    const wasms = {} as Record<ContractName, Uint8Array>;
    const wasmHashes = {} as Record<ContractName, string>;
    for (const name of CONTRACT_NAMES) {
      wasms[name] = new Uint8Array(readFileSync(join(o.wasmDir, `${name}.wasm`)));
      wasmHashes[name] = toHex(sha256(wasms[name]));
    }
    const interfaceProblems = CONTRACT_NAMES.flatMap((name) => checkInterface(name, wasms[name]));
    if (interfaceProblems.length > 0) {
      throw new DeployStop("interfaz", `los Wasm no tienen la interfaz de la sección 4: ${interfaceProblems.join("; ")}`);
    }
    const keyClassesSha256 = toHex(sha256(readFileSync(o.keyClassesPath)));
    this.io.out(`entradas e interfaz de la sección 4: bien (release ${o.release}, commit ${o.commit})`);

    return this.inPartialDir(o.outDir, EVIDENCE, (partial, evidenceDir) => this.steps(wasms, wasmHashes, keyClassesSha256, partial, evidenceDir));
  }

  private async steps(
    wasms: Record<ContractName, Uint8Array>,
    wasmHashes: Record<ContractName, string>,
    keyClassesSha256: string,
    partial: string,
    evidenceDir: string,
  ): Promise<DeployResult> {
    const o = this.o;
    const operator = this.operator.publicKey();
    const passphrase = o.networkPassphrase;

    // Paso 2: cuentas. El desplegador es de un solo uso: su clave vive en memoria.
    const deployer = this.random();
    await this.phase("cuentas", async () => {
      this.io.out(`desplegador de un solo uso: ${deployer.publicKey()}`);
      await this.network.friendbot(deployer.publicKey());
      if (!(await this.accountExists(operator))) {
        this.io.out(`la cuenta del operador ${operator} no existe: se crea con friendbot`);
        await this.network.friendbot(operator);
      }
    });

    // IDs antes de desplegar: así cada constructor recibe las direcciones de los otros cuatro.
    const salts = {} as Record<ContractName, Uint8Array>;
    const ids = {} as Record<ContractName, string>;
    for (const name of CONTRACT_NAMES) {
      salts[name] = contractSalt(name, o.release);
      ids[name] = deriveContractId(deployer.publicKey(), salts[name], passphrase);
      this.io.out(`  ${name.padEnd(13)} ${ids[name]}`);
    }
    const ctorArgs: Record<ContractName, ConstructorArg[]> = constructorArgs(ids, {
      admin: o.admin,
      operator,
      asset: o.asset.contract,
      blendPool: o.blendPool,
    });

    // Paso 3: subir los cinco Wasm.
    const uploadTx = {} as Record<ContractName, string>;
    const charged: ChargedFee[] = [];
    // Lo cobrado sale del resultado y de los metadatos; la frase, de esos números (fees.ts).
    const chargedOf = (name: string, sent: Sent): ChargedFee => {
      const fee = sent.decoded.result.feeCharged.toString();
      const rent = sent.parts.rentFeeCharged === null ? null : sent.parts.rentFeeCharged.toString();
      return { name, hash: sent.hash, feeCharged: fee, rentFeeCharged: rent, text: chargedText(name, fee, rent) };
    };
    for (const name of CONTRACT_NAMES) {
      const step = TX_NAMES.upload(name);
      await this.phase(step, async () => {
        const sent = await this.upload(step, deployer, wasms[name], wasmHashes[name]);
        uploadTx[name] = sent.hash;
        charged.push(chargedOf(step, sent));
      });
    }

    // Medida (a): coste de extender el TTL de cada código, entre la subida y el despliegue.
    const simulations: TtlSimulation[] = [];
    await this.phase("medida de TTL", async () => {
      for (const name of CONTRACT_NAMES) {
        const key = codeKey(wasmHashes[name]);
        const { latestLedger, values } = await this.liveUntil([key], "medida de TTL");
        const liveUntil = values[0]!;
        for (const s of TTL_MEASUREMENT_STEPS) {
          const extendTo = liveUntil - latestLedger + s.ledgers;
          const account = await this.loadAccount(deployer.publicKey(), "medida de TTL");
          const tx = new TransactionBuilder(account, { fee: INCLUSION_FEE, networkPassphrase: passphrase })
            .addOperation(Operation.extendFootprintTtl({ extendTo }))
            .setSorobanData(new SorobanDataBuilder().setReadOnly([key]).build())
            .setTimeout(TX_TIMEOUT_SECONDS)
            .build();
          const sim = await this.network.simulate(tx);
          const fee = sim.error === undefined ? (sim.minResourceFee ?? null) : null;
          const error = sim.error !== undefined ? snippet(sim.error, 300) : fee === null ? "la simulación no devolvió minResourceFee" : null;
          const numbers = {
            contract: name,
            wasmSha256: wasmHashes[name],
            step: s.label,
            ledgersAboveCurrent: s.ledgers,
            extendTo,
            liveUntilLedgerSeq: liveUntil,
            latestLedger,
            minResourceFee: fee,
            error,
          };
          simulations.push({ ...numbers, text: ttlSimulationText(numbers) });
        }
      }
    });

    // Paso 4: desplegar cada contrato con su constructor.
    const deployTx = {} as Record<ContractName, string>;
    for (const name of CONTRACT_NAMES) {
      const step = TX_NAMES.deploy(name);
      await this.phase(step, async () => {
        const args = ctorArgs[name].map((a) => addr(a.value));
        const sent = await this.create(step, deployer, wasmHashes[name], salts[name], args, ids[name]);
        deployTx[name] = sent.hash;
        charged.push(chargedOf(step, sent));
      });
    }

    // Paso 5: comprobar la cadena. Cada instancia ejecuta el Wasm local y config() enlaza lo esperado.
    await this.phase("comprobación en cadena", async () => {
      const step = "comprobación en cadena";
      const keys = CONTRACT_NAMES.map((name) => contractDataKey(ids[name]));
      const read = await this.network.getLedgerEntries(keys);
      for (const name of CONTRACT_NAMES) {
        const key = contractDataKey(ids[name]).toXdr("base64");
        const entry = read.entries.find((e) => e.key.toXdr("base64") === key);
        if (entry === undefined || entry.data.type !== "contractData" || entry.data.contractData.val.type !== "scvContractInstance") {
          throw new DeployStop(step, `${name}: no se encuentra la instancia de ${ids[name]}`);
        }
        const exe = entry.data.contractData.val.instance.executable;
        const running = exe.type === "contractExecutableWasm" ? toHex(exe.wasmHash.value) : exe.type;
        if (running !== wasmHashes[name]) {
          throw new DeployStop(step, `${name}: la instancia ejecuta el Wasm ${running} y el local es ${wasmHashes[name]}`);
        }
      }
      for (const name of CONTRACT_NAMES) {
        const config = symbolMap(await this.simulateRead(step, operator, ids[name], "config"));
        if (config === null) throw new DeployStop(step, `${name}.config() no devuelve un mapa`);
        for (const arg of ctorArgs[name]) {
          const field = config.find(([k]) => k === arg.name);
          const got = field === undefined ? null : addressOf(field[1]);
          if (got !== arg.value) {
            throw new DeployStop(step, `${name}.config().${arg.name} es ${got ?? "(no está)"} y debería ser ${arg.value}`);
          }
        }
      }
      this.io.out("comprobación en cadena: las cinco instancias ejecutan el Wasm local y config() enlaza lo esperado");
    });

    // Medida (c): TTL de instancia y código justo después del despliegue.
    const ttlAfter = await this.phase("TTL tras el despliegue", async () => {
      const keys = CONTRACT_NAMES.flatMap((name) => [contractDataKey(ids[name]), codeKey(wasmHashes[name])]);
      const { latestLedger, values } = await this.liveUntil(keys, "TTL tras el despliegue");
      const contracts: TtlAfterDeploy[] = CONTRACT_NAMES.map((name, i) => {
        const numbers = {
          contract: name,
          id: ids[name],
          wasmSha256: wasmHashes[name],
          instanceLiveUntilLedgerSeq: values[2 * i]!,
          codeLiveUntilLedgerSeq: values[2 * i + 1]!,
        };
        return { ...numbers, text: ttlAfterDeployText(numbers, latestLedger) };
      });
      return { readAtLedger: latestLedger, contracts };
    });

    // Paso 6: siembra, firmada por el operador.
    const tid = territoryId(SEED_TERRITORY.slug);
    const territoryTx = await this.phase(TX_NAMES.territory, async () => {
      const op = Operation.invokeContractFunction({
        contract: ids.pool,
        function: "register_territory",
        args: registerTerritoryArgs(tid, SEED_TERRITORY.name),
      });
      const { tx } = await this.prepare(TX_NAMES.territory, operator, op);
      tx.sign(this.operator);
      return (await this.send(TX_NAMES.territory, tx)).hash;
    });
    const asset = new Asset(o.asset.code, o.asset.issuer);
    const consent = consentHash();
    const merchants: MerchantRecord[] = [];
    for (const m of SEED_MERCHANTS) {
      const kp = this.random();
      const trustStep = TX_NAMES.trustline(m.label);
      const trustlineTx = await this.phase(trustStep, async () => {
        await this.network.friendbot(kp.publicKey());
        const account = await this.loadAccount(kp.publicKey(), trustStep);
        const tx = new TransactionBuilder(account, { fee: INCLUSION_FEE, networkPassphrase: passphrase })
          .addOperation(Operation.changeTrust({ asset }))
          .setTimeout(TX_TIMEOUT_SECONDS)
          .build();
        tx.sign(kp);
        return (await this.send(trustStep, tx)).hash;
      });
      const regStep = TX_NAMES.merchant(m.label);
      const registerTx = await this.phase(regStep, async () => {
        const op = Operation.invokeContractFunction({
          contract: ids.pool,
          function: "register_merchant",
          args: registerMerchantArgs(kp.publicKey(), tid, m.name, SEED_MERCHANT_CATEGORY, SEED_LAT_E3, SEED_LNG_E3, consent),
        });
        const { tx } = await this.prepare(regStep, operator, op);
        tx.sign(this.operator);
        return (await this.send(regStep, tx)).hash;
      });
      merchants.push({
        label: m.label,
        address: kp.publicKey(),
        name: m.name,
        category: SEED_MERCHANT_CATEGORY,
        latE3: SEED_LAT_E3,
        lngE3: SEED_LNG_E3,
        consent: toHex(consent),
        trustlineTx,
        registerTx,
      });
    }
    this.io.out(`siembra: territorio ${SEED_TERRITORY.slug} y comercios A y B ("${SEED_CONSENT_TEXT}")`);

    // Paso 7: pagador de un solo uso, fondeado con friendbot y el faucet de Blend.
    const payer = this.random();
    const onContribution = expectedContribution(PAYMENT_PRICE, true);
    const needed = 2n * PAYMENT_PRICE + onContribution;
    const faucetTx = await this.phase(TX_NAMES.faucet, () => this.fundPayer(payer, asset, needed));

    // Paso 8: los dos pagos. Primero el comercio A con el aporte encendido; luego el B, apagado.
    const payments: PaymentRecord[] = [];
    for (const [i, contribute] of [true, false].entries()) {
      const merchant = merchants[i]!;
      const step = TX_NAMES.payment(merchant.label, contribute);
      const c = expectedContribution(PAYMENT_PRICE, contribute);
      const tx = await this.phase(step, async () => {
        // La comisión en XLM la paga el pagador: es la cuenta origen y no hay fee bump.
        const op = Operation.invokeContractFunction({
          contract: ids.pool,
          function: "pay_merchant",
          args: payMerchantArgs(payer.publicKey(), merchant.address, PAYMENT_PRICE, contribute),
        });
        const prepared = await this.prepare(step, payer.publicKey(), op);
        const raw = prepared.sim.results?.[0]?.xdr;
        const simulated = raw === undefined ? null : i128Of(xdr.ScVal.fromXdr(raw, "base64"));
        if (simulated !== c) throw new DeployStop(step, `la simulación devuelve un aporte de ${simulated ?? "nada"} y la sección 7.1 da ${c}`);
        prepared.tx.sign(payer);
        const sent = await this.send(step, prepared.tx);
        const ret = sent.parts.returnValue === null ? null : i128Of(sent.parts.returnValue);
        if (ret !== c) throw new DeployStop(step, `pay_merchant devolvió ${ret ?? "nada"} y el aporte esperado es ${c}`);
        return sent.hash;
      });
      payments.push({ tx, merchant: merchant.address, price: PAYMENT_PRICE.toString(), contribute, contribution: c.toString() });
    }

    // Escritura, verificación y movimiento a su sitio.
    return this.phase("escritura", async () => {
      const contracts = {} as Manifest["contracts"];
      for (const name of CONTRACT_NAMES) {
        (contracts as Record<ContractName, Manifest["contracts"][ContractName]>)[name] = {
          salt: toHex(salts[name]),
          wasmSha256: wasmHashes[name],
          wasmSize: wasms[name].length,
          id: ids[name],
          uploadTx: uploadTx[name],
          deployTx: deployTx[name],
          constructorArgs: ctorArgs[name],
        };
      }
      const fees: Fees = {
        ttlExtension: { description: TTL_EXTENSION_DESCRIPTION, simulations },
        charged: { description: CHARGED_DESCRIPTION, transactions: charged },
        ttlAfterDeploy: { description: TTL_AFTER_DESCRIPTION, readAtLedger: ttlAfter.readAtLedger, contracts: ttlAfter.contracts },
      };
      const provenance = {
        repository: BLEND_TESTNET_PROVENANCE.repository,
        file: BLEND_TESTNET_PROVENANCE.file,
        commit: BLEND_TESTNET_PROVENANCE.commit,
        url: BLEND_TESTNET_PROVENANCE.url,
      };
      const manifest: Manifest = {
        schema: MANIFEST_SCHEMA,
        network: o.network,
        networkPassphrase: passphrase,
        release: o.release,
        commit: o.commit,
        build: { image: o.build.image, cliVersion: o.build.cliVersion, command: o.build.command },
        deployer: deployer.publicKey(),
        admin: o.admin,
        operator,
        asset: { contract: o.asset.contract, code: o.asset.code, issuer: o.asset.issuer, networkPassphrase: passphrase, provenance },
        blendPool: o.blendPool,
        contracts,
        seed: {
          territory: { slug: SEED_TERRITORY.slug, id: toHex(tid), name: SEED_TERRITORY.name, tx: territoryTx },
          merchants,
        },
        payer: { address: payer.publicKey(), faucetTx },
        payments,
        transactions: this.records,
        fees,
        keyClassesSha256,
      };
      const deploymentsContracts = {} as Record<ContractName, { id: string; wasmHash: string }>;
      for (const name of CONTRACT_NAMES) deploymentsContracts[name] = { id: ids[name], wasmHash: wasmHashes[name] };
      const deployments: Deployments = {
        schema: DEPLOYMENTS_SCHEMA,
        network: o.network,
        networkPassphrase: passphrase,
        release: o.release,
        admin: o.admin,
        operator,
        asset: { contract: o.asset.contract, code: o.asset.code, issuer: o.asset.issuer },
        blendPool: o.blendPool,
        contracts: deploymentsContracts,
      };
      writeCanonicalJson(join(partial, "manifest.json"), manifest);
      writeCanonicalJson(join(partial, "deployments.json"), deployments);
      const result = verify({
        manifestPath: join(partial, "manifest.json"),
        deploymentsPath: join(partial, "deployments.json"),
        evidenceDir,
        check: false,
        displayRoot: partial,
      });
      if (result.status !== "ok") {
        const why = result.status === "failed" ? result.problems.map((p) => `${p.file}: ${p.message}`).join("; ") : result.message;
        throw new DeployStop("verificación", `verify no da por buena la evidencia: ${why}`);
      }
      moveIntoPlace(partial, o.outDir, EVIDENCE, ["deployments.json", "manifest.json"]);
      this.io.out(`evidencia verificada y escrita en ${o.outDir}`);
      return {
        manifestPath: join(o.outDir, "manifest.json"),
        deploymentsPath: join(o.outDir, "deployments.json"),
        evidenceDir: join(o.outDir, ...EVIDENCE.split("/")),
        manifest,
      };
    });
  }
}

/**
 * Despliega con `operator` (que llega como Keypair: la clave nunca pasa por un texto aquí).
 * `random` crea las cuentas de un solo uso (desplegador, comercios y pagador).
 */
export async function deploy(
  options: DeployOptions,
  operator: Keypair,
  network: Network,
  io: DeployIo,
  random: () => Keypair,
): Promise<DeployResult> {
  return new Deployment(options, operator, network, io, random).run();
}

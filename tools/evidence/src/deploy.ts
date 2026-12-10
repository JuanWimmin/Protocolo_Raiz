// `deploy`: pasos 2 a 8 del plan 7.3 contra una red real (o la falsa de los tests). Comprueba las
// entradas y la interfaz de los Wasm antes de tocar la red; sube los cinco Wasm, calcula los cinco
// IDs antes de desplegar, despliega cada contrato con su constructor, comprueba la cadena, mide
// comisiones y TTL, siembra un territorio y dos comercios de prueba, fondea un pagador de un solo
// uso y hace los dos pagos. Escribe la evidencia en una carpeta temporal y solo la mueve a su sitio
// cuando `verify` la da por buena. Ninguna clave privada se escribe: ni la del operador (llega como
// Keypair) ni las de las cuentas de un solo uso (viven en memoria).
import { randomBytes } from "node:crypto";
import { constants as fsConstants, copyFileSync, existsSync, mkdirSync, readFileSync, renameSync, rmSync, rmdirSync, statSync } from "node:fs";
import { join } from "node:path";
import {
  Account,
  Address,
  Asset,
  FeeBumpTransaction,
  Networks,
  Operation,
  SorobanDataBuilder,
  StrKey,
  TransactionBuilder,
  nativeToScVal,
  rpc,
  xdr,
  type Keypair,
  type Transaction,
} from "@stellar/stellar-sdk";
import {
  addressOf,
  applied,
  baseAccount,
  bytesOf,
  decodeTx,
  i128Of,
  metaParts,
  resultCode,
  symbolMap,
  type DecodedTx,
  type MetaParts,
} from "./chain.ts";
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
  TESTNET_DEFAULTS,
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
import { SubmitError, snippet, type Network, type RawSimulation, type TxOutcome } from "./network.ts";
import {
  ASSET_CODE_PATTERN,
  CLI_VERSION_PATTERN,
  COMMIT_PATTERN,
  NETWORK_NAME_PATTERN,
  PINNED_IMAGE_PATTERN,
  RELEASE_PATTERN,
  isAccount,
  isContract,
  type BuildRecord,
  type ChargedFee,
  type ConstructorArg,
  type Deployments,
  type EvidenceFile,
  type Fees,
  type Manifest,
  type MerchantRecord,
  type PaymentRecord,
  type TransactionRecord,
  type TtlAfterDeploy,
  type TtlSimulation,
} from "./schema.ts";
import { verify } from "./verify.ts";

/** Comisión de inclusión por operación (stroops); la de recursos sale de la simulación. */
const INCLUSION_FEE = "10000";
/** Las transacciones caducan a los 120 s: una que no entra no puede entrar más tarde. */
const TX_TIMEOUT_SECONDS = 120;

export interface DeployOptions {
  readonly network: string;
  readonly networkPassphrase: string;
  readonly wasmDir: string;
  readonly keyClassesPath: string;
  readonly outDir: string;
  readonly admin: string;
  readonly release: string;
  readonly commit: string;
  readonly build: BuildRecord;
  readonly asset: { readonly contract: string; readonly code: string; readonly issuer: string };
  readonly blendPool: string;
}

export interface DeployIo {
  readonly out: (line: string) => void;
}

/** El despliegue se detuvo en un paso, por un motivo. */
export class DeployStop extends Error {
  readonly step: string;
  readonly reason: string;
  /** Carpeta con lo escrito hasta el fallo (no es evidencia válida). */
  partialDir: string | null = null;

  constructor(step: string, reason: string) {
    super(`${step}: ${reason}`);
    this.name = "DeployStop";
    this.step = step;
    this.reason = reason;
  }
}

export interface DeployResult {
  readonly manifestPath: string;
  readonly deploymentsPath: string;
  readonly evidenceDir: string;
  readonly manifest: Manifest;
}

const WASM_MAGIC = Buffer.from([0x00, 0x61, 0x73, 0x6d]);

/** Comprueba las entradas sin tocar la red. Devuelve una frase por problema (sin repetir valores dudosos). */
export function checkInputs(o: DeployOptions, operator: string): string[] {
  const p: string[] = [];
  // Solo testnet (plan 7.3): el nombre, que elige los enlaces del explorador, y la passphrase, que
  // elige la red de verdad. Un valor solo se repite si tiene la forma de un nombre de red o es una
  // passphrase conocida.
  if (o.network !== TESTNET_DEFAULTS.network) {
    p.push(
      NETWORK_NAME_PATTERN.test(o.network)
        ? `--network es ${o.network} y esta herramienta solo despliega en testnet`
        : "--network no es testnet y esta herramienta solo despliega en testnet",
    );
  }
  if (o.networkPassphrase !== Networks.TESTNET) {
    p.push(
      (Object.values(Networks) as string[]).includes(o.networkPassphrase)
        ? `--network-passphrase es "${o.networkPassphrase}" y la de testnet es "${Networks.TESTNET}"`
        : `--network-passphrase no es la de testnet ("${Networks.TESTNET}")`,
    );
  }
  if (!isAccount(o.admin)) p.push("--admin no es una dirección de cuenta (G…) válida");
  else if (o.admin === operator) p.push("--admin es la misma cuenta que el operador (OPERATOR_SECRET); tienen que ser distintas");
  if (!RELEASE_PATTERN.test(o.release)) p.push("--release tiene que ser vX.Y.Z, con sufijo opcional (v0.5.0-alpha.1)");
  if (!COMMIT_PATTERN.test(o.commit)) p.push("--commit tiene que ser un commit completo (40 caracteres hexadecimales en minúsculas)");
  if (!PINNED_IMAGE_PATTERN.test(o.build.image)) p.push("--build-image tiene que estar fijada por digest (<imagen>@sha256:<64 hex>)");
  if (!CLI_VERSION_PATTERN.test(o.build.cliVersion)) p.push("--cli-version tiene que ser X.Y.Z");
  if (!o.build.command.split(/\s+/).join(" ").includes(`--image ${o.build.image}`)) {
    p.push("--build-command tiene que compilar con la imagen de --build-image (… --image <imagen> …)");
  }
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
    for (const name of CONTRACT_NAMES) {
      const path = join(o.wasmDir, `${name}.wasm`);
      if (!existsSync(path)) {
        p.push(`--wasm-dir: falta ${name}.wasm`);
        continue;
      }
      const head = readFileSync(path).subarray(0, 4);
      if (!head.equals(WASM_MAGIC)) p.push(`--wasm-dir: ${name}.wasm no es un módulo Wasm`);
    }
  }
  for (const target of ["manifest.json", "deployments.json", join("evidence", "e2")]) {
    if (existsSync(join(o.outDir, target))) p.push(`--out: ya existe ${target.split("\\").join("/")} en ${o.outDir}; no se sobrescribe`);
  }
  return p;
}

/**
 * Lee la respuesta del faucet de Blend antes de firmarla: tiene que ser un sobre de transacción
 * (no un fee bump) para esta passphrase, su origen no puede ser el pagador (pagaría la comisión y
 * gastaría su secuencia) y toda operación cuyo origen sea el pagador tiene que ser un `changeTrust`.
 * Una dirección M… (muxed) del pagador es el pagador. Si no, se detiene sin firmar nada.
 */
export function parseFaucetResponse(text: string, payer: string, networkPassphrase: string): Transaction {
  const step = TX_NAMES.faucet;
  const raw = text.trim().replace(/^"([\s\S]*)"$/, "$1").trim();
  let parsed: Transaction | FeeBumpTransaction;
  try {
    parsed = TransactionBuilder.fromXdr(raw, networkPassphrase);
  } catch {
    throw new DeployStop(step, `el faucet no devolvió un sobre de transacción ("${snippet(raw, 60)}"); no se firma nada`);
  }
  if (parsed instanceof FeeBumpTransaction) throw new DeployStop(step, "el faucet devolvió un fee bump; no se firma nada");
  const tx = parsed;
  if (tx.operations.length === 0) throw new DeployStop(step, "el faucet devolvió una transacción sin operaciones; no se firma nada");
  if (baseAccount(tx.source) === payer) {
    throw new DeployStop(step, `el origen de la transacción del faucet es el pagador (${tx.source}): pagaría la comisión y gastaría su secuencia; no se firma nada`);
  }
  tx.operations.forEach((op, i) => {
    const source = op.source ?? tx.source;
    if (baseAccount(source) === payer && op.type !== "changeTrust") {
      throw new DeployStop(step, `la operación ${i} de la transacción del faucet (${op.type}) tiene como origen al pagador (${source}) y solo se aceptan changeTrust; no se firma nada`);
    }
  });
  return tx;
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

interface Sent {
  readonly hash: string;
  readonly outcome: TxOutcome;
  readonly decoded: DecodedTx;
  readonly parts: MetaParts;
  readonly record: TransactionRecord;
}

class Recorder {
  readonly records: TransactionRecord[] = [];
  private readonly dir: string;

  constructor(dir: string) {
    this.dir = dir;
  }

  write(name: string, outcome: TxOutcome): TransactionRecord {
    const file = `${String(this.records.length + 1).padStart(2, "0")}-${name}.json`;
    const evidence: EvidenceFile = {
      name,
      hash: outcome.hash,
      ledger: outcome.ledger,
      createdAt: outcome.createdAt,
      envelopeXdr: outcome.envelopeXdr,
      resultXdr: outcome.resultXdr,
      resultMetaXdr: outcome.resultMetaXdr,
    };
    writeCanonicalJson(join(this.dir, file), evidence);
    const record = { file, name, hash: outcome.hash };
    this.records.push(record);
    return record;
  }
}

const accountKey = (g: string): xdr.LedgerKey =>
  xdr.LedgerKey.account(new xdr.LedgerKeyAccount({ accountId: xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(g)) }));

const codeKey = (hashHex: string): xdr.LedgerKey =>
  xdr.LedgerKey.contractCode(new xdr.LedgerKeyContractCode({ hash: Buffer.from(hashHex, "hex") }));

const instanceKey = (id: string): xdr.LedgerKey =>
  xdr.LedgerKey.contractData(
    new xdr.LedgerKeyContractData({
      contract: new Address(id).toScAddress(),
      key: xdr.ScVal.scvLedgerKeyContractInstance(),
      durability: xdr.ContractDataDurability.persistent,
    }),
  );

const addr = (a: string): xdr.ScVal => new Address(a).toScVal();

class Deployment {
  private readonly o: DeployOptions;
  private readonly operator: Keypair;
  private readonly network: Network;
  private readonly io: DeployIo;
  private recorder: Recorder | null = null;
  private random: () => Keypair;

  constructor(o: DeployOptions, operator: Keypair, network: Network, io: DeployIo, random: () => Keypair) {
    this.o = o;
    this.operator = operator;
    this.network = network;
    this.io = io;
    this.random = random;
  }

  private async phase<T>(step: string, body: () => Promise<T>): Promise<T> {
    try {
      return await body();
    } catch (error) {
      if (error instanceof DeployStop) throw error;
      throw new DeployStop(step, (error as Error).message);
    }
  }

  private async accountExists(g: string): Promise<boolean> {
    const read = await this.network.getLedgerEntries([accountKey(g)]);
    return read.entries.length > 0;
  }

  private async loadAccount(g: string, step: string): Promise<Account> {
    const read = await this.network.getLedgerEntries([accountKey(g)]);
    const entry = read.entries[0];
    if (entry === undefined || entry.data.type !== "account") throw new DeployStop(step, `la cuenta ${g} no existe en la red`);
    return new Account(g, entry.data.account.seqNum.toString());
  }

  /** Construye, simula y ensambla una transacción de Soroban con una operación. */
  private async prepare(step: string, source: string, op: xdr.Operation): Promise<{ tx: Transaction; sim: RawSimulation }> {
    const account = await this.loadAccount(source, step);
    const draft = new TransactionBuilder(account, { fee: INCLUSION_FEE, networkPassphrase: this.o.networkPassphrase })
      .addOperation(op)
      .setTimeout(TX_TIMEOUT_SECONDS)
      .build();
    const sim = await this.network.simulate(draft);
    if (sim.error !== undefined) throw new DeployStop(step, `la simulación falló: ${snippet(sim.error, 400)}`);
    if (sim.restorePreamble !== undefined) throw new DeployStop(step, "la simulación pide restaurar entradas archivadas; no se hace a ciegas");
    for (const raw of sim.results?.[0]?.auth ?? []) {
      const entry = xdr.SorobanAuthorizationEntry.fromXdr(raw, "base64");
      if (entry.credentials.type !== "sorobanCredentialsSourceAccount") {
        const who =
          entry.credentials.type === "sorobanCredentialsAddress"
            ? Address.fromScAddress(entry.credentials.address.address).toString()
            : entry.credentials.type;
        throw new DeployStop(step, `la llamada pide la autorización de ${who}, que no es la cuenta que firma la transacción (la sección 4 no la pide)`);
      }
    }
    return { tx: rpc.assembleTransaction(draft, sim).build(), sim };
  }

  /**
   * Envía, espera, comprueba que lo que devuelve la red es la transacción que se firmó y que se
   * aplicó, y escribe su archivo de evidencia. Si algo no cuadra, se detiene en este paso sin
   * escribir nada de esta transacción.
   */
  private async send(step: string, tx: Transaction): Promise<Sent> {
    const signed = toHex(tx.hash());
    let outcome: TxOutcome;
    try {
      outcome = await this.network.submit(tx);
    } catch (error) {
      if (error instanceof SubmitError) throw new DeployStop(step, error.message);
      throw error;
    }
    if (outcome.hash !== signed) {
      throw new DeployStop(step, `la red devolvió la transacción ${outcome.hash} y la que se firmó es ${signed}; no se escribe su evidencia`);
    }
    let decoded: DecodedTx;
    try {
      decoded = decodeTx(outcome.envelopeXdr, outcome.resultXdr, outcome.resultMetaXdr, this.o.networkPassphrase);
    } catch (error) {
      throw new DeployStop(step, `la red devolvió la transacción ${outcome.hash} en una forma que no se puede leer: ${(error as Error).message}`);
    }
    if (decoded.hash !== signed) {
      throw new DeployStop(step, `la red devolvió un sobre con hash ${decoded.hash} y la transacción que se firmó es ${signed}; no se escribe su evidencia`);
    }
    if (outcome.status !== "SUCCESS" || !applied(decoded.result)) {
      throw new DeployStop(step, `la transacción ${outcome.hash} falló en el ledger ${outcome.ledger}: ${resultCode(decoded.result)}`);
    }
    const record = this.recorder!.write(step, outcome);
    this.io.out(`  ${record.file}  ${outcome.hash}  ledger ${outcome.ledger}`);
    return { hash: outcome.hash, outcome, decoded, parts: metaParts(decoded.meta), record };
  }

  private async simulateRead(step: string, contract: string, fn: string): Promise<xdr.ScVal> {
    const op = Operation.invokeContractFunction({ contract, function: fn, args: [] });
    const { sim } = await this.prepare(step, this.operator.publicKey(), op);
    const raw = sim.results?.[0]?.xdr;
    if (raw === undefined) throw new DeployStop(step, `la simulación de ${fn} no devolvió valor`);
    return xdr.ScVal.fromXdr(raw, "base64");
  }

  private async liveUntil(keys: readonly xdr.LedgerKey[], step: string): Promise<{ latestLedger: number; values: number[] }> {
    const read = await this.network.getLedgerEntries(keys);
    const values = keys.map((key) => {
      const found = read.entries.find((e) => e.key.toXdr("base64") === key.toXdr("base64"));
      if (found === undefined || found.liveUntilLedgerSeq === null) throw new DeployStop(step, "no se pudo leer el TTL de una entrada recién creada");
      return found.liveUntilLedgerSeq;
    });
    return { latestLedger: read.latestLedger, values };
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

    mkdirSync(o.outDir, { recursive: true });
    const partial = join(o.outDir, `.deploy-parcial-${randomBytes(4).toString("hex")}`);
    const evidenceDir = join(partial, "evidence", "e2");
    mkdirSync(evidenceDir, { recursive: true });
    this.recorder = new Recorder(evidenceDir);
    try {
      return await this.steps(wasms, wasmHashes, keyClassesSha256, partial, evidenceDir);
    } catch (error) {
      const stop = error instanceof DeployStop ? error : new DeployStop("despliegue", (error as Error).message);
      stop.partialDir = partial;
      throw stop;
    }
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
        const { tx } = await this.prepare(step, deployer.publicKey(), Operation.uploadContractWasm({ wasm: wasms[name] }));
        tx.sign(deployer);
        const sent = await this.send(step, tx);
        const ret = sent.parts.returnValue === null ? null : bytesOf(sent.parts.returnValue);
        if (ret === null || toHex(ret) !== wasmHashes[name]) throw new DeployStop(step, `la subida no devolvió el hash del Wasm local (${wasmHashes[name]})`);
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
        const op = Operation.createCustomContract({
          address: new Address(deployer.publicKey()),
          wasmHash: Buffer.from(wasmHashes[name], "hex"),
          salt: salts[name],
          constructorArgs: ctorArgs[name].map((a) => addr(a.value)),
        });
        const { tx } = await this.prepare(step, deployer.publicKey(), op);
        tx.sign(deployer);
        const sent = await this.send(step, tx);
        const ret = sent.parts.returnValue === null ? null : addressOf(sent.parts.returnValue);
        if (ret !== ids[name]) throw new DeployStop(step, `el despliegue creó ${ret ?? "otro contrato"} y el ID calculado es ${ids[name]}`);
        deployTx[name] = sent.hash;
        charged.push(chargedOf(step, sent));
      });
    }

    // Paso 5: comprobar la cadena. Cada instancia ejecuta el Wasm local y config() enlaza lo esperado.
    await this.phase("comprobación en cadena", async () => {
      const step = "comprobación en cadena";
      const keys = CONTRACT_NAMES.map((name) => instanceKey(ids[name]));
      const read = await this.network.getLedgerEntries(keys);
      for (const name of CONTRACT_NAMES) {
        const key = instanceKey(ids[name]).toXdr("base64");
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
        const config = symbolMap(await this.simulateRead(step, ids[name], "config"));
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
      const keys = CONTRACT_NAMES.flatMap((name) => [instanceKey(ids[name]), codeKey(wasmHashes[name])]);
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
    const faucetTx = await this.phase(TX_NAMES.faucet, async () => {
      await this.network.friendbot(payer.publicKey());
      const text = await this.network.faucet(payer.publicKey());
      const tx = parseFaucetResponse(text, payer.publicKey(), passphrase);
      tx.sign(payer);
      const hash = (await this.send(TX_NAMES.faucet, tx)).hash;
      const key = xdr.LedgerKey.trustline(
        new xdr.LedgerKeyTrustLine({
          accountId: xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(payer.publicKey())),
          asset: asset.toTrustLineXDRObject(),
        }),
      );
      const read = await this.network.getLedgerEntries([key]);
      const entry = read.entries[0];
      const balance = entry !== undefined && entry.data.type === "trustline" ? entry.data.trustLine.balance : 0n;
      if (balance < needed) {
        throw new DeployStop(TX_NAMES.faucet, `el pagador tiene ${balance} unidades de ${o.asset.code} y los dos pagos necesitan ${needed}`);
      }
      return hash;
    });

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
        transactions: this.recorder!.records,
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
      const finalEvidence = join(o.outDir, "evidence", "e2");
      moveIntoPlace(partial, evidenceDir, o.outDir, finalEvidence);
      rmSync(partial, { recursive: true, force: true });
      this.io.out(`evidencia verificada y escrita en ${o.outDir}`);
      return {
        manifestPath: join(o.outDir, "manifest.json"),
        deploymentsPath: join(o.outDir, "deployments.json"),
        evidenceDir: finalEvidence,
        manifest,
      };
    });
  }
}

/**
 * Mueve la evidencia verificada a `--out` sin sobrescribir nada y sin dejarla a medias: comprueba
 * otra vez que los tres destinos están libres, mueve primero `evidence/e2` y luego copia
 * `deployments.json` y `manifest.json` sin sobrescribir (COPYFILE_EXCL). Si un paso falla, deshace
 * los anteriores: en `--out` no queda nada de este despliegue y todo sigue en la carpeta parcial.
 */
function moveIntoPlace(partial: string, evidenceDir: string, outDir: string, finalEvidence: string): void {
  const step = "escritura";
  const taken = ["manifest.json", "deployments.json", "evidence/e2"].filter((target) => existsSync(join(outDir, ...target.split("/"))));
  if (taken.length > 0) {
    throw new DeployStop(step, `ya existe ${taken.join(" y ")} en ${outDir}; no se sobrescribe nada y la evidencia verificada queda en ${partial}`);
  }
  const done: Array<() => void> = [];
  const undo = () => {
    for (const back of done.reverse()) {
      try {
        back();
      } catch {
        // Lo que no se pueda deshacer queda a la vista en --out; la carpeta parcial conserva el original.
      }
    }
  };
  try {
    const parent = join(outDir, "evidence");
    if (!existsSync(parent)) {
      mkdirSync(parent, { recursive: true });
      // Solo si sigue vacía: lo que haya puesto otro se queda.
      done.push(() => rmdirSync(parent));
    }
    renameSync(evidenceDir, finalEvidence);
    done.push(() => renameSync(finalEvidence, evidenceDir));
    for (const file of ["deployments.json", "manifest.json"]) {
      copyFileSync(join(partial, file), join(outDir, file), fsConstants.COPYFILE_EXCL);
      done.push(() => rmSync(join(outDir, file)));
    }
  } catch (error) {
    undo();
    const why = (error as NodeJS.ErrnoException).code ?? (error as Error).message;
    throw new DeployStop(step, `no se pudo mover la evidencia a ${outDir} (${why}); se deshizo lo movido y la evidencia verificada queda en ${partial}`);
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

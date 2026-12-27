// Lo que comparten el despliegue de v2 (deploy.ts) y el de `pocket` (pocket/deploy.ts): preparar,
// enviar y comprobar cada transacción, escribir su evidencia en una carpeta parcial y moverla a su
// sitio solo cuando está verificada. Aquí nada se reintenta: si un paso falla, el despliegue se detiene.
import { randomBytes } from "node:crypto";
import { constants as fsConstants, copyFileSync, existsSync, mkdirSync, readFileSync, renameSync, rmSync, rmdirSync } from "node:fs";
import { dirname, join } from "node:path";
import {
  Account,
  Address,
  Asset,
  FeeBumpTransaction,
  Networks,
  Operation,
  StrKey,
  TransactionBuilder,
  rpc,
  xdr,
  type Keypair,
  type Transaction,
} from "@stellar/stellar-sdk";
import { addressOf, applied, baseAccount, bytesOf, decodeTx, metaParts, resultCode, signedBy, type DecodedTx, type MetaParts } from "./chain.ts";
import { TESTNET_DEFAULTS, TX_NAMES } from "./constants.ts";
import { toHex } from "./ids.ts";
import { writeCanonicalJson } from "./jsonfile.ts";
import { SubmitError, snippet, type Network, type RawSimulation, type TxOutcome } from "./network.ts";
import {
  CLI_VERSION_PATTERN,
  COMMIT_PATTERN,
  NETWORK_NAME_PATTERN,
  PINNED_IMAGE_PATTERN,
  RELEASE_PATTERN,
  type BuildRecord,
  type EvidenceFile,
  type TransactionRecord,
} from "./schema.ts";

/** Comisión de inclusión por operación (stroops); la de recursos sale de la simulación. */
export const INCLUSION_FEE = "10000";
/** Las transacciones caducan a los 120 s: una que no entra no puede entrar más tarde. */
export const TX_TIMEOUT_SECONDS = 120;

const WASM_MAGIC = Buffer.from([0x00, 0x61, 0x73, 0x6d]);

/** Qué release se despliega, desde qué commit y con qué se compiló. */
export interface BuiltRelease {
  readonly release: string;
  readonly commit: string;
  readonly build: BuildRecord;
}

/** Solo se despliega en testnet. Un valor que no se reconoce no se repite: puede ser cualquier cosa. */
export function networkProblems(network: string, networkPassphrase: string): string[] {
  const p: string[] = [];
  if (network !== TESTNET_DEFAULTS.network) {
    p.push(
      NETWORK_NAME_PATTERN.test(network)
        ? `--network es ${network} y esta herramienta solo despliega en testnet`
        : "--network no es testnet y esta herramienta solo despliega en testnet",
    );
  }
  if (networkPassphrase !== Networks.TESTNET) {
    p.push(
      (Object.values(Networks) as string[]).includes(networkPassphrase)
        ? `--network-passphrase es "${networkPassphrase}" y la de testnet es "${Networks.TESTNET}"`
        : `--network-passphrase no es la de testnet ("${Networks.TESTNET}")`,
    );
  }
  return p;
}

/** Una frase por cada opción de compilación que no tiene la forma debida. */
export function releaseProblems(o: BuiltRelease): string[] {
  const p: string[] = [];
  if (!RELEASE_PATTERN.test(o.release)) p.push("--release tiene que ser vX.Y.Z, con sufijo opcional (v0.5.0-alpha.1)");
  if (!COMMIT_PATTERN.test(o.commit)) p.push("--commit tiene que ser un commit completo (40 caracteres hexadecimales en minúsculas)");
  if (!PINNED_IMAGE_PATTERN.test(o.build.image)) p.push("--build-image tiene que estar fijada por digest (<imagen>@sha256:<64 hex>)");
  if (!CLI_VERSION_PATTERN.test(o.build.cliVersion)) p.push("--cli-version tiene que ser X.Y.Z");
  if (!o.build.command.split(/\s+/).join(" ").includes(`--image ${o.build.image}`)) {
    p.push("--build-command tiene que compilar con la imagen de --build-image (… --image <imagen> …)");
  }
  return p;
}

/** Los Wasm que faltan en `dir` o que no lo son. */
export function wasmProblems(dir: string, names: readonly string[]): string[] {
  return names.flatMap((name) => {
    const path = join(dir, `${name}.wasm`);
    if (!existsSync(path)) return [`--wasm-dir: falta ${name}.wasm`];
    return readFileSync(path).subarray(0, 4).equals(WASM_MAGIC) ? [] : [`--wasm-dir: ${name}.wasm no es un módulo Wasm`];
  });
}

/** Los destinos que ya existen en `outDir`. */
export function takenProblems(outDir: string, targets: readonly string[]): string[] {
  return targets.filter((target) => existsSync(join(outDir, ...target.split("/")))).map((target) => `--out: ya existe ${target} en ${outDir}; no se sobrescribe`);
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

/**
 * Lee la respuesta del faucet de Blend antes de firmarla: tiene que ser un sobre de transacción
 * (no un fee bump) para esta passphrase, su origen no puede ser el pagador (pagaría la comisión y
 * gastaría su secuencia), toda operación cuyo origen sea el pagador tiene que ser un `changeTrust` y
 * solo puede traer la firma de su origen. Una dirección M… (muxed) del pagador es el pagador. Si no,
 * se detiene sin firmar nada.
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
  if (tx.signatures.length !== 1 || !signedBy(tx, baseAccount(tx.source))) {
    throw new DeployStop(step, `la transacción del faucet no lleva una sola firma, la de su origen (${tx.source}); no se firma nada`);
  }
  return tx;
}

export interface Sent {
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

const accountIdOf = (g: string): xdr.PublicKey => xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(g));

export const accountKey = (g: string): xdr.LedgerKey => xdr.LedgerKey.account(new xdr.LedgerKeyAccount({ accountId: accountIdOf(g) }));

export const trustlineKey = (g: string, asset: Asset): xdr.LedgerKey =>
  xdr.LedgerKey.trustline(new xdr.LedgerKeyTrustLine({ accountId: accountIdOf(g), asset: asset.toTrustLineXDRObject() }));

export const codeKey = (hashHex: string): xdr.LedgerKey =>
  xdr.LedgerKey.contractCode(new xdr.LedgerKeyContractCode({ hash: Buffer.from(hashHex, "hex") }));

/** Una entrada persistente de un contrato; sin `key`, su instancia. */
export const contractDataKey = (id: string, key: xdr.ScVal = xdr.ScVal.scvLedgerKeyContractInstance()): xdr.LedgerKey =>
  xdr.LedgerKey.contractData(new xdr.LedgerKeyContractData({ contract: new Address(id).toScAddress(), key, durability: xdr.ContractDataDurability.persistent }));

export abstract class Session {
  protected readonly network: Network;
  protected readonly io: DeployIo;
  /** Crea las cuentas de un solo uso: sus claves viven en memoria. */
  protected readonly random: () => Keypair;
  private readonly passphrase: string;
  private recorder: Recorder | null = null;

  constructor(network: Network, networkPassphrase: string, io: DeployIo, random: () => Keypair) {
    this.network = network;
    this.passphrase = networkPassphrase;
    this.io = io;
    this.random = random;
  }

  /** Las transacciones enviadas hasta ahora, en orden. */
  protected get records(): readonly TransactionRecord[] {
    return this.recorder?.records ?? [];
  }

  /**
   * Corre `steps` con una carpeta parcial dentro de `outDir` para lo que se escriba. Si se detiene,
   * la carpeta se queda y el error dice cuál es.
   */
  protected async inPartialDir<T>(outDir: string, evidence: string, steps: (partial: string, evidenceDir: string) => Promise<T>): Promise<T> {
    mkdirSync(outDir, { recursive: true });
    const partial = join(outDir, `.deploy-parcial-${randomBytes(4).toString("hex")}`);
    const evidenceDir = join(partial, ...evidence.split("/"));
    mkdirSync(evidenceDir, { recursive: true });
    this.recorder = new Recorder(evidenceDir);
    try {
      return await steps(partial, evidenceDir);
    } catch (error) {
      const stop = error instanceof DeployStop ? error : new DeployStop("despliegue", (error as Error).message);
      stop.partialDir = partial;
      throw stop;
    }
  }

  protected async phase<T>(step: string, body: () => Promise<T>): Promise<T> {
    try {
      return await body();
    } catch (error) {
      if (error instanceof DeployStop) throw error;
      throw new DeployStop(step, (error as Error).message);
    }
  }

  protected async accountExists(g: string): Promise<boolean> {
    const read = await this.network.getLedgerEntries([accountKey(g)]);
    return read.entries.length > 0;
  }

  protected async loadAccount(g: string, step: string): Promise<Account> {
    const read = await this.network.getLedgerEntries([accountKey(g)]);
    const entry = read.entries[0];
    if (entry === undefined || entry.data.type !== "account") throw new DeployStop(step, `la cuenta ${g} no existe en la red`);
    return new Account(g, entry.data.account.seqNum.toString());
  }

  /** Construye, simula y ensambla una transacción de Soroban con una operación. */
  protected async prepare(step: string, source: string, op: xdr.Operation): Promise<{ tx: Transaction; sim: RawSimulation }> {
    const account = await this.loadAccount(source, step);
    const draft = new TransactionBuilder(account, { fee: INCLUSION_FEE, networkPassphrase: this.passphrase })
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
        throw new DeployStop(step, `la llamada pide la autorización de ${who}, que no es la cuenta que firma la transacción (la interfaz no la pide)`);
      }
    }
    return { tx: rpc.assembleTransaction(draft, sim).build(), sim };
  }

  /**
   * Envía, espera, comprueba que lo que devuelve la red es la transacción que se firmó y que se
   * aplicó, y escribe su archivo de evidencia. Si algo no cuadra, se detiene en este paso sin
   * escribir nada de esta transacción.
   */
  protected async send(step: string, tx: Transaction): Promise<Sent> {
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
      decoded = decodeTx(outcome.envelopeXdr, outcome.resultXdr, outcome.resultMetaXdr, this.passphrase);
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

  /** Sube un Wasm. La red tiene que devolver el hash del archivo local. */
  protected async upload(step: string, deployer: Keypair, wasm: Uint8Array, wasmHash: string): Promise<Sent> {
    const { tx } = await this.prepare(step, deployer.publicKey(), Operation.uploadContractWasm({ wasm }));
    tx.sign(deployer);
    const sent = await this.send(step, tx);
    const ret = sent.parts.returnValue === null ? null : bytesOf(sent.parts.returnValue);
    if (ret === null || toHex(ret) !== wasmHash) throw new DeployStop(step, `la subida no devolvió el hash del Wasm local (${wasmHash})`);
    return sent;
  }

  /** Despliega un contrato con su constructor. La red tiene que devolver el ID que ya se calculó. */
  protected async create(step: string, deployer: Keypair, wasmHash: string, salt: Uint8Array, constructorArgs: xdr.ScVal[], id: string): Promise<Sent> {
    const op = Operation.createCustomContract({
      address: new Address(deployer.publicKey()),
      wasmHash: Buffer.from(wasmHash, "hex"),
      salt,
      constructorArgs,
    });
    const { tx } = await this.prepare(step, deployer.publicKey(), op);
    tx.sign(deployer);
    const sent = await this.send(step, tx);
    const ret = sent.parts.returnValue === null ? null : addressOf(sent.parts.returnValue);
    if (ret !== id) throw new DeployStop(step, `el despliegue creó ${ret ?? "otro contrato"} y el ID calculado es ${id}`);
    return sent;
  }

  /** Lo que devuelve una función, sin enviar nada. */
  protected async simulateRead(step: string, source: string, contract: string, fn: string, args: xdr.ScVal[] = []): Promise<xdr.ScVal> {
    const { sim } = await this.prepare(step, source, Operation.invokeContractFunction({ contract, function: fn, args }));
    const raw = sim.results?.[0]?.xdr;
    if (raw === undefined) throw new DeployStop(step, `la simulación de ${fn} no devolvió valor`);
    return xdr.ScVal.fromXdr(raw, "base64");
  }

  /** Fondea al pagador con friendbot y con el faucet de Blend. Tiene que quedar con `needed` o más. */
  protected async fundPayer(payer: Keypair, asset: Asset, needed: bigint): Promise<string> {
    const step = TX_NAMES.faucet;
    await this.network.friendbot(payer.publicKey());
    const text = await this.network.faucet(payer.publicKey());
    const tx = parseFaucetResponse(text, payer.publicKey(), this.passphrase);
    tx.sign(payer);
    const { hash } = await this.send(step, tx);
    const read = await this.network.getLedgerEntries([trustlineKey(payer.publicKey(), asset)]);
    const entry = read.entries[0];
    const balance = entry !== undefined && entry.data.type === "trustline" ? entry.data.trustLine.balance : 0n;
    if (balance < needed) throw new DeployStop(step, `el pagador tiene ${balance} unidades de ${asset.getCode()} y necesita ${needed}`);
    return hash;
  }

  protected async liveUntil(keys: readonly xdr.LedgerKey[], step: string): Promise<{ latestLedger: number; values: number[] }> {
    const read = await this.network.getLedgerEntries(keys);
    const values = keys.map((key) => {
      const found = read.entries.find((e) => e.key.toXdr("base64") === key.toXdr("base64"));
      if (found === undefined || found.liveUntilLedgerSeq === null) throw new DeployStop(step, "no se pudo leer el TTL de una entrada recién creada");
      return found.liveUntilLedgerSeq;
    });
    return { latestLedger: read.latestLedger, values };
  }
}

/**
 * Mueve la evidencia verificada de `partial` a `outDir` sin sobrescribir nada y sin dejarla a medias:
 * comprueba otra vez que los destinos están libres, mueve primero la carpeta `evidence` y luego copia
 * `files`, en su orden, sin sobrescribir (COPYFILE_EXCL). Si un paso falla, deshace los anteriores: en
 * `outDir` no queda nada de este despliegue y todo sigue en la carpeta parcial.
 */
export function moveIntoPlace(partial: string, outDir: string, evidence: string, files: readonly string[]): void {
  const step = "escritura";
  const at = (root: string, target: string) => join(root, ...target.split("/"));
  const taken = [...files, evidence].filter((target) => existsSync(at(outDir, target)));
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
    // Cada carpeta que falte, de fuera adentro. Al deshacer, cada una solo si sigue vacía: lo que
    // haya puesto otro se queda.
    const parents: string[] = [];
    for (let dir = dirname(at(outDir, evidence)); !existsSync(dir); dir = dirname(dir)) parents.unshift(dir);
    for (const dir of parents) {
      mkdirSync(dir);
      done.push(() => rmdirSync(dir));
    }
    renameSync(at(partial, evidence), at(outDir, evidence));
    done.push(() => renameSync(at(outDir, evidence), at(partial, evidence)));
    for (const file of files) {
      copyFileSync(at(partial, file), at(outDir, file), fsConstants.COPYFILE_EXCL);
      done.push(() => rmSync(at(outDir, file)));
    }
  } catch (error) {
    undo();
    const why = (error as NodeJS.ErrnoException).code ?? (error as Error).message;
    throw new DeployStop(step, `no se pudo mover la evidencia a ${outDir} (${why}); se deshizo lo movido y la evidencia verificada queda en ${partial}`);
  }
  rmSync(partial, { recursive: true, force: true });
}

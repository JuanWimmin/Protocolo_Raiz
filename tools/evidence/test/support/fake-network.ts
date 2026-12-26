// Red falsa en memoria para los tests de `deploy`. Hace lo mínimo de Soroban y de las operaciones
// clásicas que usa el despliegue (subir Wasm, crear contratos con constructor, invocar el Pool,
// líneas de confianza, pagos clásicos y extensiones de TTL simuladas) y devuelve sobres, resultados
// y metadatos v4 construidos con los constructores XDR del SDK, como el RPC de hoy. No hay red.
//
// Los metadatos tienen la forma que da stellar-core: un OperationMeta por operación del sobre (si
// la transacción se aplica), y en cada lista cada entrada una sola vez, como un created o como un
// state seguido de su updated, partiendo del valor en que la dejó la lista anterior. Un changeTrust
// que crea la línea de confianza sube las subentradas de su cuenta (state + updated de la cuenta y
// created de la línea), como en la red.
//
// No ejecuta Wasm: lo que hace cada función del Pool está copiado a mano de contracts/pool/src/lib.rs
// y de Rewards.accrue_points (contracts/rewards/src/lib.rs). test/contracts.test.ts compara con ese
// código los argumentos, los campos de config(), TerritoryData, MerchantData y las constantes, y
// test/vectors.test.ts compara los eventos con contracts/vectors/. Diferencias que se saben: no
// escribe los índices AllTerritories ni TerritoryMerchants ni entradas TTL de los datos, no
// comprueba nombres ni coordenadas, los eventos de transferencia del activo son una imitación de
// los del SAC, y la comisión se descuenta en txChangesBefore (en la red de hoy se cobra antes de
// aplicar la transacción y no sale en sus metadatos).
import { createHash } from "node:crypto";
import {
  Account,
  Address,
  Asset,
  FeeBumpTransaction,
  Keypair,
  Networks,
  Operation,
  SorobanDataBuilder,
  StrKey,
  TransactionBuilder,
  extractBaseAddress,
  nativeToScVal,
  scValToNative,
  xdr,
  type Transaction,
} from "@stellar/stellar-sdk";
import { CONTRACT_NAMES, expectedContribution, type ContractName } from "../../src/constants.ts";
import { SECTION4_CONSTRUCTORS, type ArgSpec } from "../../src/interface.ts";
import { SubmitError, type LedgerEntryRead, type Network, type RawSimulation, type TxOutcome } from "../../src/network.ts";

export const FAKE_PASSPHRASE = Networks.TESTNET;
/** TTL mínimo de una entrada persistente nueva y TTL máximo (los de testnet hoy). */
export const MIN_PERSISTENT_TTL = 120_960;
export const MAX_ENTRY_TTL = 3_110_400;
/** El faucet falso da 1 000 unidades del activo (7 decimales), como el de Blend. */
export const FAUCET_AMOUNT = 10_000_000_000n;
/** `Rewards.accrue_points`: un punto por cada 100 000 unidades de aporte (POINTS_PER_STROOP_DIVISOR). */
export const FAKE_POINTS_DIVISOR = 100_000n;

const sha256 = (data: Uint8Array | string): Uint8Array => new Uint8Array(createHash("sha256").update(data).digest());
const hex = (bytes: Uint8Array): string => Buffer.from(bytes).toString("hex");

/** Los cinco de v2 y pocket, que añade fake-pocket.ts. */
export type FakeContract = ContractName | "pocket";

export interface CallInfo {
  readonly kind: "upload" | "create" | "invoke" | "classic" | "extend";
  readonly contract?: FakeContract;
  readonly fn?: string;
  readonly classicOps?: readonly string[];
}

export interface FakeOptions {
  readonly wasms: Record<ContractName, Uint8Array>;
  readonly asset: { readonly code: string; readonly issuer: string; readonly contract: string };
  /** La transacción que cumpla esto se aplica con resultado `txFailed`. */
  readonly failWhen?: (call: CallInfo) => boolean;
  /** La transacción que cumpla esto se rechaza al enviarla (SubmitError con ese código). */
  readonly rejectWhen?: (call: CallInfo) => string | null;
  /** Cambia lo que devuelve `config()` de un contrato. */
  readonly configOverride?: (name: FakeContract, fields: Map<string, xdr.ScVal>) => void;
  /** La instancia de este contrato apunta a otro código. */
  readonly wrongExecutableFor?: ContractName;
  /** Como el constructor de C5: deja el TTL de instancia y código en el máximo. */
  readonly constructorExtendsTtlToMax?: boolean;
  /** Respuesta del faucet en lugar de la normal. */
  readonly faucetResponse?: (payer: string, fake: FakeNetwork) => string;
  /** `register_merchant` exige además la firma del comercio. */
  readonly merchantMustAuthorize?: boolean;
  /** Se llama después de aplicar cada transacción enviada. */
  readonly afterSubmit?: (call: CallInfo, fake: FakeNetwork) => void;
  /** Lo que devuelve la red en lugar del resultado de verdad (undefined: el de verdad). */
  readonly outcomeOverride?: (call: CallInfo, outcome: TxOutcome, previous: readonly TxOutcome[]) => TxOutcome | undefined;
}

interface AccountState {
  balance: bigint;
  seq: bigint;
  /** numSubEntries: aquí, sus líneas de confianza. */
  subentries: number;
  lastModified: number;
}

interface InstanceState {
  readonly name: FakeContract;
  readonly wasmHash: string;
  readonly ctor: Map<string, string>;
  liveUntil: number;
  readonly lastModified: number;
}

/** `TerritoryData` del Pool. */
interface TerritoryState {
  readonly name: string;
  poolBalance: bigint;
  totalCollected: bigint;
  paymentCount: bigint;
  lastModified: number;
}

/** Lo que hace (o haría, al simular) una función de un contrato. */
export interface HostRun {
  readonly changes: xdr.LedgerEntryChange[];
  readonly events: xdr.ContractEvent[];
  readonly returnValue: xdr.ScVal | null;
  readonly authFor: string[];
  readonly size: number;
  readonly rentFee: bigint;
  /** El SHA-256 de cada Wasm que corre; van en la huella. Aquí solo lo dice pocket. */
  readonly wasms?: readonly string[];
}

interface Applied {
  /** Una lista de cambios (y sus eventos) por operación del sobre, como los OperationMeta de la red. */
  readonly operations: ReadonlyArray<{ readonly changes: xdr.LedgerEntryChange[]; readonly events: xdr.ContractEvent[] }>;
  readonly returnValue: xdr.ScVal | null;
  readonly opResults: xdr.OperationResult[];
  readonly rentFee: bigint;
}

export class OpFailure extends Error {}

const ledgerEntry = (data: xdr.LedgerEntryData, lastModified: number): xdr.LedgerEntry =>
  new xdr.LedgerEntry({ lastModifiedLedgerSeq: lastModified, data, ext: xdr.LedgerEntryExt.v0() });

const publicKey = (g: string): xdr.PublicKey => xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(g));

const sym = (s: string): xdr.ScVal => xdr.ScVal.scvSymbol(s);
const addr = (a: string): xdr.ScVal => new Address(a).toScVal();
const i128 = (v: bigint): xdr.ScVal => nativeToScVal(v, { type: "i128" });
const bytes = (hexText: string): xdr.ScVal => xdr.ScVal.scvBytes(Buffer.from(hexText, "hex"));

/** Una dirección M… (muxed) cuenta como su cuenta base, como en la red. */
const baseAccount = (address: string): string => (StrKey.isValidMed25519PublicKey(address) ? extractBaseAddress(address) : address);

export function symMap(fields: Map<string, xdr.ScVal>): xdr.ScVal {
  const keys = [...fields.keys()].sort();
  return xdr.ScVal.scvMap(keys.map((k) => new xdr.ScMapEntry({ key: sym(k), val: fields.get(k)! })));
}

function contractIdOf(contract: string): xdr.ContractId {
  const sc = new Address(contract).toScAddress();
  if (sc.type !== "scAddressTypeContract") throw new Error(`${contract} no es un contrato`);
  return sc.contractId;
}

export function contractEvent(contract: string, topics: xdr.ScVal[], data: xdr.ScVal): xdr.ContractEvent {
  return new xdr.ContractEvent({
    ext: xdr.ExtensionPoint.v0(),
    contractId: contractIdOf(contract),
    type: xdr.ContractEventType.contract,
    body: xdr.ContractEventBody.v0(new xdr.ContractEventV0({ topics, data })),
  });
}

// Los eventos del Pool, con la forma de `#[contractevent]` (contracts/pool/src/lib.rs): el nombre
// y los campos `#[topic]` como temas; el resto, un mapa por nombre de campo con las claves en orden.

export function paymentV2Event(
  pool: string,
  territoryHex: string,
  merchant: string,
  asset: string,
  price: bigint,
  contribution: bigint,
  contribute: boolean,
): xdr.ContractEvent {
  const data = new Map<string, xdr.ScVal>([
    ["asset", addr(asset)],
    ["price", i128(price)],
    ["contribution", i128(contribution)],
    ["contribute", xdr.ScVal.scvBool(contribute)],
  ]);
  return contractEvent(pool, [sym("payment_v2"), bytes(territoryHex), addr(merchant)], symMap(data));
}

export function territoryRegisteredEvent(pool: string, territoryHex: string, name: string): xdr.ContractEvent {
  return contractEvent(pool, [sym("territory_registered"), bytes(territoryHex)], symMap(new Map([["name", xdr.ScVal.scvString(name)]])));
}

export function merchantRegisteredEvent(
  pool: string,
  territoryHex: string,
  merchant: string,
  category: string,
  latE3: number,
  lngE3: number,
  consentHex: string,
): xdr.ContractEvent {
  const data = new Map<string, xdr.ScVal>([
    ["category", sym(category)],
    ["lat_e3", xdr.ScVal.scvI32(latE3)],
    ["lng_e3", xdr.ScVal.scvI32(lngE3)],
    ["consent", bytes(consentHex)],
  ]);
  return contractEvent(pool, [sym("merchant_registered"), bytes(territoryHex), addr(merchant)], symMap(data));
}

function sorobanDataOf(tx: Transaction): xdr.SorobanTransactionData | null {
  const env = tx.toEnvelope();
  if (env.type !== "envelopeTypeTx") return null;
  const ext = env.value.tx.ext;
  return ext.type === "sorobanData" ? ext.value : null;
}

function addressArg(val: xdr.ScVal | undefined): string {
  if (val === undefined || val.type !== "scvAddress") throw new OpFailure("se esperaba una dirección");
  return Address.fromScAddress(val.address).toString();
}

export class FakeNetwork implements Network {
  readonly options: FakeOptions;
  readonly passphrase = FAKE_PASSPHRASE;
  ledger = 5_000_000;
  closeTime = 1_796_800_000;
  /** Lo que se hizo, en orden: `friendbot G…`, `faucet G…`, `submit upload:pool`, `simulate …`. */
  readonly log: string[] = [];
  /** Cada transacción enviada, con su sobre en base64. */
  readonly submittedEnvelopes: string[] = [];
  /** Respuestas del faucet que se entregaron. */
  readonly faucetHandedOut: string[] = [];
  /** El resultado de verdad de cada transacción aplicada, en orden. */
  readonly outcomes: TxOutcome[] = [];

  /** Cuenta que reparte el activo en el faucet (la falsa guarda su clave; la real es de Blend). */
  readonly distributor = Keypair.fromRawEd25519Seed(Buffer.from(sha256("raiz/test/distribuidor")));
  /** Otro activo que el faucet también reparte, para que la transacción se parezca a la de Blend. */
  readonly otherAsset: Asset;

  private readonly accounts = new Map<string, AccountState>();
  private readonly trustlines = new Map<string, { balance: bigint; lastModified: number }>();
  private readonly codes = new Map<string, { wasm: Uint8Array; liveUntil: number; lastModified: number }>();
  protected readonly instances = new Map<string, InstanceState>();
  private readonly sacBalances = new Map<string, { amount: bigint; lastModified: number }>();
  private readonly territories = new Map<string, TerritoryState>();
  protected readonly merchants = new Map<string, string>();
  /** `Merchant(address)` del Pool: el `MerchantData` del contrato. */
  private readonly merchantData = new Map<string, xdr.ScVal>();
  /** `Points(payer)` de Rewards. */
  private readonly points = new Map<string, { points: bigint; lastModified: number }>();
  private readonly wasmNames = new Map<string, FakeContract>();
  /** Los argumentos de cada constructor. */
  private readonly constructors = new Map<FakeContract, readonly ArgSpec[]>();
  private nonce = 1n;

  constructor(options: FakeOptions) {
    this.options = options;
    for (const name of CONTRACT_NAMES) this.addContract(name, options.wasms[name], SECTION4_CONSTRUCTORS[name]);
    this.otherAsset = new Asset("BLND", this.distributor.publicKey());
    this.createAccount(this.distributor.publicKey());
    this.trustlines.set(this.tlKey(this.distributor.publicKey(), this.asset()), { balance: 10n ** 15n, lastModified: this.ledger });
    this.accounts.get(this.distributor.publicKey())!.subentries = 1;
  }

  /** Un contrato que esta red sabe desplegar. */
  protected addContract(name: FakeContract, wasm: Uint8Array, constructor: readonly ArgSpec[]): void {
    this.wasmNames.set(hex(sha256(wasm)), name);
    this.constructors.set(name, constructor);
  }

  // ── Consultas para los tests ──────────────────────────────────────────────

  asset(): Asset {
    return new Asset(this.options.asset.code, this.options.asset.issuer);
  }

  accountExists(g: string): boolean {
    return this.accounts.has(g);
  }

  /** Fondea una cuenta sin pasar por el registro (para preparar un test). */
  fundDirectly(g: string): void {
    this.createAccount(g);
  }

  instanceLiveUntil(id: string): number | undefined {
    return this.instances.get(id)?.liveUntil;
  }

  // ── Network ───────────────────────────────────────────────────────────────

  async friendbot(address: string): Promise<void> {
    this.log.push(`friendbot ${address}`);
    if (this.accounts.has(address)) throw new Error(`friendbot respondió 400 para ${address}: createAccountAlreadyExist`);
    this.ledger += 1;
    this.closeTime += 5;
    this.createAccount(address);
  }

  async faucet(address: string): Promise<string> {
    this.log.push(`faucet ${address}`);
    const text = this.options.faucetResponse?.(address, this) ?? this.defaultFaucet(address);
    this.faucetHandedOut.push(text);
    return text;
  }

  /** La transacción del faucet: el distribuidor la origina y la firma; el pagador pone las líneas de confianza. */
  faucetTx(payer: string, extraPayerOps: readonly xdr.Operation[] = []): Transaction {
    const dist = this.accounts.get(this.distributor.publicKey())!;
    const tx = new TransactionBuilder(new Account(this.distributor.publicKey(), dist.seq.toString()), {
      fee: "1000",
      networkPassphrase: this.passphrase,
    })
      .addOperation(Operation.changeTrust({ asset: this.asset(), source: payer }))
      .addOperation(Operation.payment({ destination: payer, asset: this.asset(), amount: "1000" }))
      .addOperation(Operation.changeTrust({ asset: this.otherAsset, source: payer }))
      .addOperation(Operation.payment({ destination: payer, asset: this.otherAsset, amount: "10" }));
    for (const op of extraPayerOps) tx.addOperation(op);
    const built = tx.setTimeout(300).build();
    built.sign(this.distributor);
    return built;
  }

  private defaultFaucet(address: string): string {
    // El faucet de Blend devuelve el XDR entre comillas (una cadena JSON).
    return `"${this.faucetTx(address).toXDR()}"`;
  }

  async getLedgerEntries(keys: readonly xdr.LedgerKey[]): Promise<{ latestLedger: number; entries: LedgerEntryRead[] }> {
    const entries: LedgerEntryRead[] = [];
    for (const key of keys) {
      const found = this.readEntry(key);
      if (found !== null) entries.push({ key, data: found.data, liveUntilLedgerSeq: found.liveUntil });
    }
    return { latestLedger: this.ledger, entries };
  }

  async simulate(tx: Transaction): Promise<RawSimulation> {
    const base = { id: "1", latestLedger: this.ledger };
    try {
      const op = this.singleOp(tx);
      if (op.type === "extendFootprintTtl") {
        this.log.push("simulate extend");
        const keys = sorobanDataOf(tx)?.resources.footprint.readOnly ?? [];
        if (keys.length !== 1 || keys[0]!.type !== "contractCode") throw new OpFailure("footprint de solo lectura inesperado");
        const code = this.codes.get(hex(keys[0]!.contractCode.hash.value));
        if (code === undefined) throw new OpFailure("el código no existe");
        if (op.extendTo > MAX_ENTRY_TTL - 1) {
          return { ...base, error: `HostError: extendTo ${op.extendTo} supera el TTL máximo (${MAX_ENTRY_TTL - 1})` };
        }
        const newLiveUntil = this.ledger + op.extendTo;
        const extra = BigInt(Math.max(0, newLiveUntil - code.liveUntil));
        const fee = 40_000n + (BigInt(code.wasm.length) * extra) / 1_000n;
        return {
          ...base,
          minResourceFee: fee.toString(),
          transactionData: new SorobanDataBuilder().setReadOnly(keys).setResourceFee(fee).build().toXdr("base64"),
        };
      }
      if (op.type !== "invokeHostFunction") throw new OpFailure(`operación ${op.type} sin simulación`);
      const source = baseAccount(op.source ?? tx.source);
      this.log.push(`simulate ${this.describe(tx).kind}${this.describe(tx).fn === undefined ? "" : ` ${this.describe(tx).fn}`}`);
      const result = this.runHostFunction(op.func, source, true);
      const auth = result.authFor.map((who) => this.authEntry(op.func, who, source).toXdr("base64"));
      const fee = 100_000n + BigInt(result.size);
      return {
        ...base,
        minResourceFee: fee.toString(),
        transactionData: new SorobanDataBuilder()
          .setReadOnly((result.wasms ?? []).map((hash) => xdr.LedgerKey.contractCode(new xdr.LedgerKeyContractCode({ hash: Buffer.from(hash, "hex") }))))
          .setResources(1_000_000, 10_000, 10_000 + result.size)
          .setResourceFee(fee)
          .build()
          .toXdr("base64"),
        results: [{ auth, xdr: (result.returnValue ?? xdr.ScVal.scvVoid()).toXdr("base64") }],
      };
    } catch (error) {
      if (error instanceof OpFailure) return { ...base, error: `HostError: ${error.message}` };
      throw error;
    }
  }

  async submit(tx: Transaction): Promise<TxOutcome> {
    if ((tx as unknown) instanceof FeeBumpTransaction) throw new Error("la red falsa no acepta fee bumps");
    const call = this.describe(tx);
    this.log.push(`submit ${call.kind}${call.contract === undefined ? "" : `:${call.contract}`}${call.fn === undefined ? "" : `.${call.fn}`}${call.classicOps === undefined ? "" : `:${call.classicOps.join(",")}`}`);
    const hash = hex(tx.hash());
    const rejected = this.options.rejectWhen?.(call) ?? null;
    if (rejected !== null) throw new SubmitError(`la red rechazó la transacción ${hash}: ${rejected}`, rejected, hash);

    const txSource = baseAccount(tx.source);
    const sourceState = this.accounts.get(txSource);
    if (sourceState === undefined) throw new SubmitError(`la red rechazó la transacción ${hash}: txNoAccount`, "txNoAccount", hash);
    if (BigInt(tx.sequence) !== sourceState.seq + 1n) {
      throw new SubmitError(`la red rechazó la transacción ${hash}: txBadSeq`, "txBadSeq", hash);
    }
    // Firma la cuenta base: una dirección M… es la misma cuenta con un id.
    const signers = new Set<string>([txSource, ...tx.operations.map((op) => baseAccount(op.source ?? tx.source))]);
    for (const signer of signers) {
      const kp = Keypair.fromPublicKey(signer);
      const ok = tx.signatures.some((s) => Buffer.from(s.hint.value).equals(Buffer.from(kp.signatureHint())) && kp.verify(tx.hash(), s.signature.value));
      if (!ok) throw new SubmitError(`la red rechazó la transacción ${hash}: txBadAuth`, "txBadAuth", hash);
    }
    this.submittedEnvelopes.push(tx.toXDR());

    this.ledger += 1;
    this.closeTime += 5;
    const ledger = this.ledger;
    const sorobanData = sorobanDataOf(tx);
    const resourceFee = sorobanData?.resourceFee ?? 0n;
    const feeCharged = 100n * BigInt(tx.operations.length) + resourceFee;
    const before = this.accountEntry(txSource);
    sourceState.balance -= feeCharged;
    sourceState.seq += 1n;
    sourceState.lastModified = ledger;
    const txChangesBefore = [xdr.LedgerEntryChange.ledgerEntryState(before), xdr.LedgerEntryChange.ledgerEntryUpdated(this.accountEntry(txSource))];

    let applied: Applied | null = null;
    let failure: xdr.OperationResult[] | null = null;
    const snapshot = this.snapshot();
    try {
      if (this.options.failWhen?.(call) === true) throw new OpFailure("fallo inyectado por el test");
      applied = this.apply(tx, ledger);
    } catch (error) {
      if (!(error instanceof OpFailure)) throw error;
      this.restore(snapshot);
      failure = tx.operations.map((op) =>
        op.type === "invokeHostFunction"
          ? xdr.OperationResult.opInner(xdr.OperationResultTr.invokeHostFunction(xdr.InvokeHostFunctionResult.invokeHostFunctionTrapped()))
          : xdr.OperationResult.opInner(xdr.OperationResultTr.changeTrust(xdr.ChangeTrustResult.changeTrustMalformed())),
      );
    }

    const isSoroban = sorobanData !== null;
    const result = new xdr.TransactionResult({
      feeCharged,
      result: failure === null ? xdr.TransactionResultResult.txSuccess(applied!.opResults) : xdr.TransactionResultResult.txFailed(failure),
      ext: xdr.TransactionResultExt.v0(),
    });
    const meta = xdr.TransactionMeta.v4(
      new xdr.TransactionMetaV4({
        ext: xdr.ExtensionPoint.v0(),
        txChangesBefore,
        // Sin aplicar, la red no da ningún OperationMeta; aplicada, uno por operación.
        operations: applied === null ? [] : applied.operations.map((op) => new xdr.OperationMetaV2({ ext: xdr.ExtensionPoint.v0(), changes: op.changes, events: op.events })),
        txChangesAfter: [],
        sorobanMeta: isSoroban
          ? new xdr.SorobanTransactionMetaV2({
              ext: xdr.SorobanTransactionMetaExt.v1(
                new xdr.SorobanTransactionMetaExtV1({
                  ext: xdr.ExtensionPoint.v0(),
                  totalNonRefundableResourceFeeCharged: resourceFee / 2n,
                  totalRefundableResourceFeeCharged: resourceFee / 4n,
                  rentFeeCharged: applied?.rentFee ?? 0n,
                }),
              ),
              returnValue: applied?.returnValue ?? null,
            })
          : null,
        events: [],
        diagnosticEvents: [],
      }),
    );
    const outcome: TxOutcome = {
      status: failure === null ? "SUCCESS" : "FAILED",
      hash,
      ledger,
      createdAt: this.closeTime,
      envelopeXdr: tx.toXDR(),
      resultXdr: result.toXdr("base64"),
      resultMetaXdr: meta.toXdr("base64"),
    };
    const handed = this.options.outcomeOverride?.(call, outcome, this.outcomes) ?? outcome;
    this.outcomes.push(outcome);
    this.options.afterSubmit?.(call, this);
    return handed;
  }

  // ── Aplicación ────────────────────────────────────────────────────────────

  describe(tx: Transaction): CallInfo {
    const op = tx.operations[0];
    if (tx.operations.length === 1 && op?.type === "invokeHostFunction") {
      const func = op.func;
      if (func.type === "hostFunctionTypeUploadContractWasm") {
        const name = this.wasmNames.get(hex(sha256(func.wasm)));
        return name === undefined ? { kind: "upload" } : { kind: "upload", contract: name };
      }
      if (func.type === "hostFunctionTypeCreateContractV2") {
        const exe = func.createContractV2.executable;
        const name = exe.type === "contractExecutableWasm" ? this.wasmNames.get(hex(exe.wasmHash.value)) : undefined;
        return name === undefined ? { kind: "create" } : { kind: "create", contract: name };
      }
      if (func.type === "hostFunctionTypeInvokeContract") {
        const id = Address.fromScAddress(func.invokeContract.contractAddress).toString();
        const name = this.instances.get(id)?.name;
        const fn = func.invokeContract.functionName.toString();
        return name === undefined ? { kind: "invoke", fn } : { kind: "invoke", contract: name, fn };
      }
    }
    if (tx.operations.length === 1 && op?.type === "extendFootprintTtl") return { kind: "extend" };
    return { kind: "classic", classicOps: tx.operations.map((o) => o.type) };
  }

  private singleOp(tx: Transaction) {
    if (tx.operations.length !== 1) throw new OpFailure("una transacción de Soroban lleva una sola operación");
    return tx.operations[0]!;
  }

  private apply(tx: Transaction, ledger: number): Applied {
    const op0 = tx.operations[0]!;
    if (tx.operations.length === 1 && op0.type === "invokeHostFunction") {
      const source = baseAccount(op0.source ?? tx.source);
      this.checkAuth(op0.func, op0.auth ?? [], source, tx);
      const run = this.runHostFunction(op0.func, source, false, ledger);
      const preimage = new xdr.InvokeHostFunctionSuccessPreImage({ returnValue: run.returnValue ?? xdr.ScVal.scvVoid(), events: run.events });
      const opResult = xdr.OperationResult.opInner(
        xdr.OperationResultTr.invokeHostFunction(xdr.InvokeHostFunctionResult.invokeHostFunctionSuccess(sha256(preimage.toXdr()))),
      );
      return { operations: [{ changes: run.changes, events: run.events }], returnValue: run.returnValue, opResults: [opResult], rentFee: run.rentFee };
    }
    const operations: Array<{ changes: xdr.LedgerEntryChange[]; events: xdr.ContractEvent[] }> = [];
    const opResults: xdr.OperationResult[] = [];
    for (const op of tx.operations) {
      const source = baseAccount(op.source ?? tx.source);
      // La lista de esta operación: cada entrada una vez (ninguna operación de aquí toca dos veces la misma).
      const changes: xdr.LedgerEntryChange[] = [];
      operations.push({ changes, events: [] });
      if (op.type === "changeTrust") {
        const line = op.line;
        if (!(line instanceof Asset)) throw new OpFailure("changeTrust de un pool de liquidez");
        const account = this.accounts.get(source);
        if (account === undefined) throw new OpFailure("changeTrust de una cuenta que no existe");
        const key = this.tlKey(source, line);
        if (!this.trustlines.has(key)) {
          // La línea nueva es una subentrada de la cuenta: la red cambia también la cuenta.
          changes.push(xdr.LedgerEntryChange.ledgerEntryState(this.accountEntry(source)));
          account.subentries += 1;
          account.lastModified = ledger;
          changes.push(xdr.LedgerEntryChange.ledgerEntryUpdated(this.accountEntry(source)));
          this.trustlines.set(key, { balance: 0n, lastModified: ledger });
          changes.push(xdr.LedgerEntryChange.ledgerEntryCreated(this.trustlineEntry(source, line)));
        }
        opResults.push(xdr.OperationResult.opInner(xdr.OperationResultTr.changeTrust(xdr.ChangeTrustResult.changeTrustSuccess())));
      } else if (op.type === "payment") {
        const asset = op.asset;
        const destination = baseAccount(op.destination);
        const amount = BigInt(Math.round(Number(op.amount) * 1e7));
        const fromKey = this.tlKey(source, asset);
        const toKey = this.tlKey(destination, asset);
        const from = this.trustlines.get(fromKey);
        const to = this.trustlines.get(toKey);
        if (asset.isNative()) {
          const a = this.accounts.get(source);
          const b = this.accounts.get(destination);
          if (a === undefined || b === undefined || a.balance < amount) throw new OpFailure("pago nativo imposible");
          changes.push(xdr.LedgerEntryChange.ledgerEntryState(this.accountEntry(source)));
          a.balance -= amount;
          changes.push(xdr.LedgerEntryChange.ledgerEntryUpdated(this.accountEntry(source)));
          changes.push(xdr.LedgerEntryChange.ledgerEntryState(this.accountEntry(destination)));
          b.balance += amount;
          changes.push(xdr.LedgerEntryChange.ledgerEntryUpdated(this.accountEntry(destination)));
          opResults.push(xdr.OperationResult.opInner(xdr.OperationResultTr.payment(xdr.PaymentResult.paymentSuccess())));
          continue;
        }
        // El emisor no tiene línea de confianza de su activo: lo que envía se emite.
        const minting = source === asset.getIssuer();
        if ((!minting && (from === undefined || from.balance < amount)) || to === undefined) {
          throw new OpFailure("pago sin línea de confianza o sin saldo");
        }
        if (!minting && from !== undefined) {
          changes.push(xdr.LedgerEntryChange.ledgerEntryState(this.trustlineEntry(source, asset)));
          from.balance -= amount;
          from.lastModified = ledger;
          changes.push(xdr.LedgerEntryChange.ledgerEntryUpdated(this.trustlineEntry(source, asset)));
        }
        changes.push(xdr.LedgerEntryChange.ledgerEntryState(this.trustlineEntry(destination, asset)));
        to.balance += amount;
        to.lastModified = ledger;
        changes.push(xdr.LedgerEntryChange.ledgerEntryUpdated(this.trustlineEntry(destination, asset)));
        opResults.push(xdr.OperationResult.opInner(xdr.OperationResultTr.payment(xdr.PaymentResult.paymentSuccess())));
      } else {
        throw new OpFailure(`operación ${op.type} no soportada por la red falsa`);
      }
    }
    return { operations, returnValue: null, opResults, rentFee: 0n };
  }

  protected requiredAuth(func: xdr.HostFunction): string[] {
    if (func.type === "hostFunctionTypeCreateContractV2") {
      const pre = func.createContractV2.contractIdPreimage;
      if (pre.type !== "contractIdPreimageFromAddress") throw new OpFailure("preimagen de ID inesperada");
      return [Address.fromScAddress(pre.fromAddress.address).toString()];
    }
    if (func.type !== "hostFunctionTypeInvokeContract") return [];
    const call = func.invokeContract;
    const id = Address.fromScAddress(call.contractAddress).toString();
    const inst = this.instances.get(id);
    if (inst === undefined || inst.name !== "pool") return [];
    const fn = call.functionName.toString();
    const operator = inst.ctor.get("operator")!;
    if (fn === "register_territory") return [operator];
    if (fn === "register_merchant") {
      return this.options.merchantMustAuthorize === true ? [operator, addressArg(call.args[0])] : [operator];
    }
    if (fn === "pay_merchant") return [addressArg(call.args[0])];
    return [];
  }

  private authEntry(func: xdr.HostFunction, who: string, source: string): xdr.SorobanAuthorizationEntry {
    const fn =
      func.type === "hostFunctionTypeCreateContractV2"
        ? xdr.SorobanAuthorizedFunction.sorobanAuthorizedFunctionTypeCreateContractV2HostFn(func.createContractV2)
        : xdr.SorobanAuthorizedFunction.sorobanAuthorizedFunctionTypeContractFn(
            func.type === "hostFunctionTypeInvokeContract" ? func.invokeContract : (() => { throw new OpFailure("autorización inesperada"); })(),
          );
    const credentials =
      who === source
        ? xdr.SorobanCredentials.sorobanCredentialsSourceAccount()
        : xdr.SorobanCredentials.sorobanCredentialsAddress(
            new xdr.SorobanAddressCredentials({
              address: new Address(who).toScAddress(),
              nonce: this.nonce++,
              signatureExpirationLedger: 0,
              signature: xdr.ScVal.scvVoid(),
            }),
          );
    return new xdr.SorobanAuthorizationEntry({
      credentials,
      rootInvocation: new xdr.SorobanAuthorizedInvocation({ function: fn, subInvocations: [] }),
    });
  }

  private checkAuth(func: xdr.HostFunction, auth: readonly xdr.SorobanAuthorizationEntry[], source: string, tx: Transaction): void {
    for (const who of this.requiredAuth(func)) {
      if (who === source && baseAccount(tx.source) === source) {
        const ok = auth.some((a) => a.credentials.type === "sorobanCredentialsSourceAccount");
        if (!ok) throw new OpFailure(`falta la autorización de la cuenta origen ${who}`);
        continue;
      }
      throw new OpFailure(`falta la autorización de ${who}`);
    }
  }

  protected runHostFunction(func: xdr.HostFunction, source: string, dryRun: boolean, ledger = this.ledger + 1): HostRun {
    const authFor = this.requiredAuth(func);
    if (func.type === "hostFunctionTypeUploadContractWasm") {
      const wasm = func.wasm;
      const hash = sha256(wasm);
      const changes: xdr.LedgerEntryChange[] = [];
      const key = xdr.LedgerKey.contractCode(new xdr.LedgerKeyContractCode({ hash }));
      if (!dryRun && !this.codes.has(hex(hash))) {
        this.codes.set(hex(hash), { wasm, liveUntil: ledger + MIN_PERSISTENT_TTL - 1, lastModified: ledger });
        changes.push(xdr.LedgerEntryChange.ledgerEntryCreated(this.codeEntry(hex(hash))));
        changes.push(xdr.LedgerEntryChange.ledgerEntryCreated(this.ttlEntry(key, ledger + MIN_PERSISTENT_TTL - 1, ledger)));
      }
      return { changes, events: [], returnValue: xdr.ScVal.scvBytes(hash), authFor, size: wasm.length, rentFee: BigInt(wasm.length) * 3n };
    }
    if (func.type === "hostFunctionTypeCreateContractV2") {
      const args = func.createContractV2;
      const pre = args.contractIdPreimage;
      if (pre.type !== "contractIdPreimageFromAddress") throw new OpFailure("preimagen de ID inesperada");
      if (args.executable.type !== "contractExecutableWasm") throw new OpFailure("ejecutable inesperado");
      const wasmHash = hex(args.executable.wasmHash.value);
      const code = this.codes.get(wasmHash);
      if (code === undefined) throw new OpFailure("el código no está subido");
      const name = this.wasmNames.get(wasmHash);
      if (name === undefined) throw new OpFailure("código desconocido para la red falsa");
      const deployer = Address.fromScAddress(pre.fromAddress.address).toString();
      const preimage = xdr.HashIdPreimage.envelopeTypeContractId(
        new xdr.HashIdPreimageContractId({
          networkId: sha256(this.passphrase),
          contractIdPreimage: xdr.ContractIdPreimage.contractIdPreimageFromAddress(
            new xdr.ContractIdPreimageFromAddress({ address: new Address(deployer).toScAddress(), salt: pre.fromAddress.salt.value }),
          ),
        }),
      );
      const id = StrKey.encodeContract(sha256(preimage.toXdr()));
      if (this.instances.has(id)) throw new OpFailure("el contrato ya existe");
      const expected = this.constructors.get(name)!;
      if (args.constructorArgs.length !== expected.length) throw new OpFailure(`el constructor de ${name} pide ${expected.length} argumentos`);
      const ctor = new Map<string, string>();
      expected.forEach((arg, i) => ctor.set(arg.name, addressArg(args.constructorArgs[i])));
      const changes: xdr.LedgerEntryChange[] = [];
      if (!dryRun) {
        const toMax = this.options.constructorExtendsTtlToMax === true;
        const liveUntil = toMax ? ledger + MAX_ENTRY_TTL - 1 : ledger + MIN_PERSISTENT_TTL - 1;
        const executable = this.options.wrongExecutableFor === name ? hex(sha256("otro wasm")) : wasmHash;
        this.instances.set(id, { name, wasmHash: executable, ctor, liveUntil, lastModified: ledger });
        const key = this.instanceKey(id);
        changes.push(xdr.LedgerEntryChange.ledgerEntryCreated(this.instanceEntry(id)));
        changes.push(xdr.LedgerEntryChange.ledgerEntryCreated(this.ttlEntry(key, liveUntil, ledger)));
        if (toMax && code.liveUntil < liveUntil) {
          const codeKey = xdr.LedgerKey.contractCode(new xdr.LedgerKeyContractCode({ hash: Buffer.from(wasmHash, "hex") }));
          changes.push(xdr.LedgerEntryChange.ledgerEntryState(this.ttlEntry(codeKey, code.liveUntil, code.lastModified)));
          code.liveUntil = liveUntil;
          changes.push(xdr.LedgerEntryChange.ledgerEntryUpdated(this.ttlEntry(codeKey, liveUntil, ledger)));
        }
      }
      return { changes, events: [], returnValue: addr(id), authFor, size: 2_000, rentFee: 5_000n };
    }
    if (func.type !== "hostFunctionTypeInvokeContract") throw new OpFailure("función de host no soportada");
    const call = func.invokeContract;
    const id = Address.fromScAddress(call.contractAddress).toString();
    const inst = this.instances.get(id);
    if (inst === undefined) throw new OpFailure(`el contrato ${id} no existe`);
    const fn = call.functionName.toString();
    const args = call.args;
    if (fn === "config") {
      const fields = new Map<string, xdr.ScVal>();
      for (const [k, v] of inst.ctor) fields.set(k, addr(v));
      if (inst.name === "pool") {
        fields.set("contribution_bps", xdr.ScVal.scvU32(200));
        fields.set("cushion_bps", xdr.ScVal.scvU32(2000));
      }
      this.options.configOverride?.(inst.name, fields);
      return { changes: [], events: [], returnValue: symMap(fields), authFor: [], size: 0, rentFee: 0n };
    }
    if (inst.name !== "pool") throw new OpFailure(`${inst.name}.${fn} no existe en la red falsa`);
    if (fn === "register_territory") {
      if (args.length !== 2 || args[0]!.type !== "scvBytes" || args[1]!.type !== "scvString") throw new OpFailure("argumentos de register_territory");
      const tid = hex(args[0]!.bytes.value);
      if (this.territories.has(tid)) throw new OpFailure("territorio repetido");
      const changes: xdr.LedgerEntryChange[] = [];
      const events: xdr.ContractEvent[] = [];
      if (!dryRun) {
        const name = args[1]!.str.toString();
        this.territories.set(tid, { name, poolBalance: 0n, totalCollected: 0n, paymentCount: 0n, lastModified: ledger });
        changes.push(xdr.LedgerEntryChange.ledgerEntryCreated(this.territoryEntry(id, tid)));
        events.push(territoryRegisteredEvent(id, tid, name));
      }
      return { changes, events, returnValue: null, authFor, size: 200, rentFee: 300n };
    }
    if (fn === "register_merchant") {
      const types = ["scvAddress", "scvBytes", "scvString", "scvSymbol", "scvI32", "scvI32", "scvBytes"];
      if (args.length !== types.length || args.some((a, i) => a.type !== types[i])) throw new OpFailure("argumentos de register_merchant");
      const merchant = addressArg(args[0]);
      const tid = args[1]!.type === "scvBytes" ? hex(args[1]!.bytes.value) : "";
      if (!this.territories.has(tid)) throw new OpFailure("territorio desconocido");
      if (this.merchants.has(merchant)) throw new OpFailure("comercio repetido");
      const changes: xdr.LedgerEntryChange[] = [];
      const events: xdr.ContractEvent[] = [];
      if (!dryRun) {
        const [, , , category, lat, lng, consent] = args as [xdr.ScVal, xdr.ScVal, xdr.ScVal, xdr.ScVal, xdr.ScVal, xdr.ScVal, xdr.ScVal];
        if (category.type === "scvSymbol" && lat.type === "scvI32" && lng.type === "scvI32" && consent.type === "scvBytes") {
          events.push(merchantRegisteredEvent(id, tid, merchant, category.sym.toString(), lat.i32, lng.i32, hex(consent.bytes.value)));
        }
        this.merchants.set(merchant, tid);
        const data = symMap(
          new Map<string, xdr.ScVal>([
            ["address", args[0]!],
            ["territory_id", args[1]!],
            ["name", args[2]!],
            ["category", args[3]!],
            ["lat_e3", args[4]!],
            ["lng_e3", args[5]!],
            ["consent", args[6]!],
            ["registered_at", nativeToScVal(BigInt(this.closeTime), { type: "u64" })],
          ]),
        );
        this.merchantData.set(merchant, data);
        changes.push(xdr.LedgerEntryChange.ledgerEntryCreated(this.contractDataEntry(id, xdr.ScVal.scvVec([sym("Merchant"), args[0]!]), data, ledger)));
      }
      return { changes, events, returnValue: null, authFor, size: 300, rentFee: 400n };
    }
    if (fn === "get_merchant") {
      const data = this.merchantData.get(addressArg(args[0]));
      if (data === undefined) throw new OpFailure("comercio no registrado");
      return { changes: [], events: [], returnValue: data, authFor: [], size: 0, rentFee: 0n };
    }
    if (fn === "pay_merchant") {
      if (args.length !== 4 || args[2]!.type !== "scvI128" || args[3]!.type !== "scvBool") throw new OpFailure("argumentos de pay_merchant");
      const paid = this.payMerchant(id, addressArg(args[0]), addressArg(args[1]), scValToNative(args[2]!) as bigint, args[3]!.b, dryRun, ledger);
      void source;
      return { changes: paid.changes, events: paid.events, returnValue: i128(paid.contribution), authFor, size: 400, rentFee: 0n };
    }
    throw new OpFailure(`pool.${fn} no existe en la red falsa`);
  }

  /** `pay_merchant` del Pool. Quien paga puede ser una cuenta o un contrato. */
  protected payMerchant(
    pool: string,
    payer: string,
    merchant: string,
    price: bigint,
    contribute: boolean,
    dryRun: boolean,
    ledger: number,
  ): { readonly changes: xdr.LedgerEntryChange[]; readonly events: xdr.ContractEvent[]; readonly contribution: bigint } {
    const tid = this.merchants.get(merchant);
    if (tid === undefined) throw new OpFailure("comercio no registrado");
    if (price <= 0n) throw new OpFailure("precio no positivo");
    const c = expectedContribution(price, contribute);
    const flows: Array<readonly [string, bigint]> = [
      [payer, -(price + c)],
      [merchant, price],
    ];
    if (c > 0n) flows.push([pool, c]);
    const changes = this.move(flows, dryRun, ledger);
    if (dryRun) return { changes, events: [], contribution: c };

    const events = [this.transferEvent(payer, merchant, price)];
    if (c > 0n) events.push(this.transferEvent(payer, pool, c));
    // TerritoryData: el fondo, lo recaudado y el número de pagos.
    const territory = this.territories.get(tid)!;
    changes.push(xdr.LedgerEntryChange.ledgerEntryState(this.territoryEntry(pool, tid)));
    territory.poolBalance += c;
    territory.totalCollected += c;
    territory.paymentCount += 1n;
    territory.lastModified = ledger;
    changes.push(xdr.LedgerEntryChange.ledgerEntryUpdated(this.territoryEntry(pool, tid)));
    // Rewards.accrue_points(payer, c): Points(payer) en el almacenamiento de Rewards, sin evento.
    if (c > 0n) {
      const rewards = this.instances.get(pool)!.ctor.get("rewards")!;
      const added = c / FAKE_POINTS_DIVISOR;
      const current = this.points.get(payer);
      if (current === undefined) {
        this.points.set(payer, { points: added, lastModified: ledger });
        changes.push(xdr.LedgerEntryChange.ledgerEntryCreated(this.pointsEntry(rewards, payer)));
      } else {
        changes.push(xdr.LedgerEntryChange.ledgerEntryState(this.pointsEntry(rewards, payer)));
        current.points += added;
        current.lastModified = ledger;
        changes.push(xdr.LedgerEntryChange.ledgerEntryUpdated(this.pointsEntry(rewards, payer)));
      }
    }
    events.push(paymentV2Event(pool, tid, merchant, this.options.asset.contract, price, c, contribute));
    return { changes, events, contribution: c };
  }

  /** El evento de una transferencia del activo, como el de su contrato. */
  protected transferEvent(from: string, to: string, amount: bigint): xdr.ContractEvent {
    const asset = this.asset();
    const name = xdr.ScVal.scvString(`${asset.getCode()}:${asset.getIssuer()}`);
    return contractEvent(this.options.asset.contract, [sym("transfer"), addr(from), addr(to), name], i128(amount));
  }

  /** Suma a cada saldo del activo lo suyo: una línea de confianza si es una cuenta, y si no, el que guarda el contrato del activo. */
  protected move(flows: ReadonlyArray<readonly [string, bigint]>, dryRun: boolean, ledger: number): xdr.LedgerEntryChange[] {
    const asset = this.asset();
    for (const [holder, amount] of flows) {
      const line = this.trustlines.get(this.tlKey(holder, asset));
      if (line === undefined && !StrKey.isValidContract(holder)) throw new OpFailure("falta una línea de confianza");
      if ((line?.balance ?? this.sacBalances.get(holder)?.amount ?? 0n) + amount < 0n) throw new OpFailure("saldo insuficiente");
    }
    if (dryRun) return [];
    const changes: xdr.LedgerEntryChange[] = [];
    for (const [holder, amount] of flows) {
      const line = this.trustlines.get(this.tlKey(holder, asset));
      const held = this.sacBalances.get(holder);
      if (line !== undefined) {
        changes.push(xdr.LedgerEntryChange.ledgerEntryState(this.trustlineEntry(holder, asset)));
        line.balance += amount;
        line.lastModified = ledger;
        changes.push(xdr.LedgerEntryChange.ledgerEntryUpdated(this.trustlineEntry(holder, asset)));
      } else if (held !== undefined) {
        changes.push(xdr.LedgerEntryChange.ledgerEntryState(this.sacBalanceEntry(holder)));
        held.amount += amount;
        held.lastModified = ledger;
        changes.push(xdr.LedgerEntryChange.ledgerEntryUpdated(this.sacBalanceEntry(holder)));
      } else {
        this.sacBalances.set(holder, { amount, lastModified: ledger });
        changes.push(xdr.LedgerEntryChange.ledgerEntryCreated(this.sacBalanceEntry(holder)));
      }
    }
    return changes;
  }

  // ── Estado ────────────────────────────────────────────────────────────────

  private snapshot(): string {
    const big = (_k: string, v: unknown) => (typeof v === "bigint" ? `${v}n` : v instanceof Map ? [...v.entries()] : v);
    return JSON.stringify(
      {
        accounts: [...this.accounts.entries()],
        trustlines: [...this.trustlines.entries()],
        sac: [...this.sacBalances.entries()],
        territories: [...this.territories.entries()],
        merchants: [...this.merchants.entries()],
        points: [...this.points.entries()],
        instances: [...this.instances.keys()],
      },
      big,
    );
  }

  private restore(snapshot: string): void {
    // Los fallos inyectados ocurren antes de tocar el estado; un fallo a mitad de una operación
    // clásica deja la cuenta origen ya cobrada, como en la red. Basta con comprobar que nada cambió.
    if (snapshot !== this.snapshot()) {
      throw new Error("la red falsa cambió estado en una operación que falló");
    }
  }

  private createAccount(g: string): void {
    this.accounts.set(g, { balance: 10_000n * 10_000_000n, seq: BigInt(this.ledger) << 32n, subentries: 0, lastModified: this.ledger });
  }

  private tlKey(g: string, asset: Asset): string {
    return `${g}|${asset.getCode()}:${asset.getIssuer()}`;
  }

  private accountEntry(g: string): xdr.LedgerEntry {
    const a = this.accounts.get(g)!;
    return ledgerEntry(
      xdr.LedgerEntryData.account(
        new xdr.AccountEntry({
          accountId: publicKey(g),
          balance: a.balance,
          seqNum: a.seq,
          numSubEntries: a.subentries,
          inflationDest: null,
          flags: 0,
          homeDomain: "",
          thresholds: new Uint8Array([1, 0, 0, 0]),
          signers: [],
          ext: xdr.AccountEntryExt.v0(),
        }),
      ),
      a.lastModified,
    );
  }

  private trustlineEntry(g: string, asset: Asset): xdr.LedgerEntry {
    const t = this.trustlines.get(this.tlKey(g, asset))!;
    return ledgerEntry(
      xdr.LedgerEntryData.trustline(
        new xdr.TrustLineEntry({
          accountId: publicKey(g),
          asset: asset.toTrustLineXDRObject(),
          balance: t.balance,
          limit: 9_223_372_036_854_775_807n,
          flags: 1,
          ext: xdr.TrustLineEntryExt.v0(),
        }),
      ),
      t.lastModified,
    );
  }

  private codeEntry(hash: string): xdr.LedgerEntry {
    const c = this.codes.get(hash)!;
    return ledgerEntry(
      xdr.LedgerEntryData.contractCode(
        new xdr.ContractCodeEntry({ ext: xdr.ContractCodeEntryExt.v0(), hash: Buffer.from(hash, "hex"), code: c.wasm }),
      ),
      c.lastModified,
    );
  }

  private instanceKey(id: string): xdr.LedgerKey {
    return xdr.LedgerKey.contractData(
      new xdr.LedgerKeyContractData({
        contract: new Address(id).toScAddress(),
        key: xdr.ScVal.scvLedgerKeyContractInstance(),
        durability: xdr.ContractDataDurability.persistent,
      }),
    );
  }

  private instanceEntry(id: string): xdr.LedgerEntry {
    const inst = this.instances.get(id)!;
    return ledgerEntry(
      xdr.LedgerEntryData.contractData(
        new xdr.ContractDataEntry({
          ext: xdr.ExtensionPoint.v0(),
          contract: new Address(id).toScAddress(),
          key: xdr.ScVal.scvLedgerKeyContractInstance(),
          durability: xdr.ContractDataDurability.persistent,
          val: xdr.ScVal.scvContractInstance(
            new xdr.ScContractInstance({
              executable: xdr.ContractExecutable.contractExecutableWasm(Buffer.from(inst.wasmHash, "hex")),
              storage: null,
            }),
          ),
        }),
      ),
      inst.lastModified,
    );
  }

  private sacBalanceEntry(holder: string): xdr.LedgerEntry {
    const b = this.sacBalances.get(holder)!;
    const val = symMap(
      new Map<string, xdr.ScVal>([
        ["amount", i128(b.amount)],
        ["authorized", xdr.ScVal.scvBool(true)],
        ["clawback", xdr.ScVal.scvBool(false)],
      ]),
    );
    return ledgerEntry(
      xdr.LedgerEntryData.contractData(
        new xdr.ContractDataEntry({
          ext: xdr.ExtensionPoint.v0(),
          contract: new Address(this.options.asset.contract).toScAddress(),
          key: xdr.ScVal.scvVec([sym("Balance"), addr(holder)]),
          durability: xdr.ContractDataDurability.persistent,
          val,
        }),
      ),
      b.lastModified,
    );
  }

  protected contractDataEntry(contract: string, key: xdr.ScVal, val: xdr.ScVal, lastModified: number): xdr.LedgerEntry {
    return ledgerEntry(
      xdr.LedgerEntryData.contractData(
        new xdr.ContractDataEntry({
          ext: xdr.ExtensionPoint.v0(),
          contract: new Address(contract).toScAddress(),
          key,
          durability: xdr.ContractDataDurability.persistent,
          val,
        }),
      ),
      lastModified,
    );
  }

  /** `Territory(id)` del Pool: el `TerritoryData` del contrato. */
  private territoryEntry(pool: string, tid: string): xdr.LedgerEntry {
    const t = this.territories.get(tid)!;
    const val = symMap(
      new Map<string, xdr.ScVal>([
        ["id", bytes(tid)],
        ["name", xdr.ScVal.scvString(t.name)],
        ["pool_balance", i128(t.poolBalance)],
        ["total_collected", i128(t.totalCollected)],
        ["payment_count", nativeToScVal(t.paymentCount, { type: "u64" })],
      ]),
    );
    return this.contractDataEntry(pool, xdr.ScVal.scvVec([sym("Territory"), bytes(tid)]), val, t.lastModified);
  }

  /** `Points(payer)` de Rewards: un u64. */
  private pointsEntry(rewards: string, payer: string): xdr.LedgerEntry {
    const p = this.points.get(payer)!;
    return this.contractDataEntry(rewards, xdr.ScVal.scvVec([sym("Points"), addr(payer)]), nativeToScVal(p.points, { type: "u64" }), p.lastModified);
  }

  protected ttlEntry(key: xdr.LedgerKey, liveUntil: number, lastModified: number): xdr.LedgerEntry {
    return ledgerEntry(xdr.LedgerEntryData.ttl(new xdr.TtlEntry({ keyHash: sha256(key.toXdr()), liveUntilLedgerSeq: liveUntil })), lastModified);
  }

  private readEntry(key: xdr.LedgerKey): { data: xdr.LedgerEntryData; liveUntil: number | null } | null {
    switch (key.type) {
      case "account": {
        const g = StrKey.encodeEd25519PublicKey(key.account.accountId.ed25519.value);
        return this.accounts.has(g) ? { data: this.accountEntry(g).data, liveUntil: null } : null;
      }
      case "trustline": {
        const g = StrKey.encodeEd25519PublicKey(key.trustLine.accountId.ed25519.value);
        const asset = this.asset();
        const same = key.trustLine.asset.toXdr("base64") === asset.toTrustLineXDRObject().toXdr("base64");
        return same && this.trustlines.has(this.tlKey(g, asset)) ? { data: this.trustlineEntry(g, asset).data, liveUntil: null } : null;
      }
      case "contractCode": {
        const h = hex(key.contractCode.hash.value);
        const c = this.codes.get(h);
        return c === undefined ? null : { data: this.codeEntry(h).data, liveUntil: c.liveUntil };
      }
      case "contractData": {
        const id = Address.fromScAddress(key.contractData.contract).toString();
        if (key.contractData.key.type === "scvLedgerKeyContractInstance") {
          const inst = this.instances.get(id);
          return inst === undefined ? null : { data: this.instanceEntry(id).data, liveUntil: inst.liveUntil };
        }
        if (id !== this.options.asset.contract) return null;
        const holder = [...this.sacBalances.keys()].find((h) => key.contractData.key.toXdr("base64") === xdr.ScVal.scvVec([sym("Balance"), addr(h)]).toXdr("base64"));
        return holder === undefined ? null : { data: this.sacBalanceEntry(holder).data, liveUntil: null };
      }
      default:
        return null;
    }
  }
}

// Esquemas de los tres tipos de archivo: `manifest.json` (raiz-manifest/1), `deployments.json`
// (raiz-deployments/2, plan 4.5) y cada archivo de evidencia. Validadores a mano: cada campo que
// falta, sobra o no tiene la forma esperada es un problema con su ruta.
import { StrKey } from "@stellar/stellar-sdk";
import {
  CONTRACT_NAMES,
  DEPLOYMENTS_SCHEMA,
  MANIFEST_SCHEMA,
  type ContractName,
} from "./constants.ts";

export interface Problem {
  readonly file: string;
  readonly message: string;
}

// ── Tipos ────────────────────────────────────────────────────────────────────

export interface ConstructorArg {
  readonly name: string;
  readonly value: string;
}

export interface ContractRecord {
  readonly salt: string;
  readonly wasmSha256: string;
  readonly wasmSize: number;
  readonly id: string;
  readonly uploadTx: string;
  readonly deployTx: string;
  readonly constructorArgs: readonly ConstructorArg[];
}

export interface BuildRecord {
  readonly image: string;
  readonly cliVersion: string;
  readonly command: string;
}

export interface AssetRecord {
  readonly contract: string;
  readonly code: string;
  readonly issuer: string;
  readonly networkPassphrase: string;
  /** De dónde salen las direcciones del activo y del pool de Blend (solo hay despliegues en testnet). */
  readonly provenance: Provenance;
}

export interface Provenance {
  readonly repository: string;
  readonly file: string;
  readonly commit: string;
  readonly url: string;
}

export interface TerritoryRecord {
  readonly slug: string;
  readonly id: string;
  readonly name: string;
  readonly tx: string;
}

export interface MerchantRecord {
  readonly label: string;
  readonly address: string;
  readonly name: string;
  readonly category: string;
  readonly latE3: number;
  readonly lngE3: number;
  readonly consent: string;
  readonly trustlineTx: string;
  readonly registerTx: string;
}

export interface PayerRecord {
  readonly address: string;
  readonly faucetTx: string;
}

export interface PaymentRecord {
  readonly tx: string;
  readonly merchant: string;
  readonly price: string;
  readonly contribute: boolean;
  readonly contribution: string;
}

export interface TransactionRecord {
  readonly file: string;
  readonly name: string;
  readonly hash: string;
}

export interface TtlSimulation {
  readonly contract: ContractName;
  /** El código cuyo TTL se simula: el Wasm del contrato. */
  readonly wasmSha256: string;
  readonly step: string;
  readonly ledgersAboveCurrent: number;
  readonly extendTo: number;
  readonly liveUntilLedgerSeq: number;
  readonly latestLedger: number;
  readonly minResourceFee: string | null;
  readonly error: string | null;
  /** La frase que dice qué es este número. */
  readonly text: string;
}

export interface ChargedFee {
  readonly name: string;
  readonly hash: string;
  readonly feeCharged: string;
  readonly rentFeeCharged: string | null;
  readonly text: string;
}

export interface TtlAfterDeploy {
  readonly contract: ContractName;
  /** La instancia leída (el ID del contrato) y su código (el Wasm). */
  readonly id: string;
  readonly wasmSha256: string;
  readonly instanceLiveUntilLedgerSeq: number;
  readonly codeLiveUntilLedgerSeq: number;
  readonly text: string;
}

export interface Fees {
  readonly ttlExtension: { readonly description: string; readonly simulations: readonly TtlSimulation[] };
  readonly charged: { readonly description: string; readonly transactions: readonly ChargedFee[] };
  readonly ttlAfterDeploy: {
    readonly description: string;
    readonly readAtLedger: number;
    readonly contracts: readonly TtlAfterDeploy[];
  };
}

export interface Manifest {
  readonly schema: typeof MANIFEST_SCHEMA;
  readonly network: string;
  readonly networkPassphrase: string;
  readonly release: string;
  readonly commit: string;
  readonly build: BuildRecord;
  readonly deployer: string;
  readonly admin: string;
  readonly operator: string;
  readonly asset: AssetRecord;
  readonly blendPool: string;
  readonly contracts: Readonly<Record<ContractName, ContractRecord>>;
  readonly seed: { readonly territory: TerritoryRecord; readonly merchants: readonly MerchantRecord[] };
  readonly payer: PayerRecord;
  readonly payments: readonly PaymentRecord[];
  readonly transactions: readonly TransactionRecord[];
  readonly fees: Fees;
  readonly keyClassesSha256: string;
}

export interface Deployments {
  readonly schema: typeof DEPLOYMENTS_SCHEMA;
  readonly network: string;
  readonly networkPassphrase: string;
  readonly release: string;
  readonly admin: string;
  readonly operator: string;
  readonly asset: { readonly contract: string; readonly code: string; readonly issuer: string };
  readonly blendPool: string;
  readonly contracts: Readonly<Record<ContractName, { readonly id: string; readonly wasmHash: string }>>;
}

export interface EvidenceFile {
  readonly name: string;
  readonly hash: string;
  readonly ledger: number;
  readonly createdAt: number;
  readonly envelopeXdr: string;
  readonly resultXdr: string;
  readonly resultMetaXdr: string;
}

// ── Formas ───────────────────────────────────────────────────────────────────

/** Release: vX.Y.Z con sufijo opcional (también va en salts y en el nombre de una rama). */
export const RELEASE_PATTERN = /^v[0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z]+(?:\.[0-9A-Za-z]+)*)?$/;
export const COMMIT_PATTERN = /^[0-9a-f]{40}$/;
export const HEX32_PATTERN = /^[0-9a-f]{64}$/;
/** Imagen fijada por digest: `<nombre>@sha256:<64 hex>`. */
export const PINNED_IMAGE_PATTERN = /^[a-z0-9][a-z0-9./_:-]*@sha256:[0-9a-f]{64}$/;
export const CLI_VERSION_PATTERN = /^[0-9]+\.[0-9]+\.[0-9]+$/;
export const NETWORK_NAME_PATTERN = /^[a-z][a-z0-9-]*$/;
export const ASSET_CODE_PATTERN = /^[A-Za-z0-9]{1,12}$/;
export const EVIDENCE_FILE_PATTERN = /^[0-9]{2}-[a-z0-9_-]+\.json$/;
const STROOPS_PATTERN = /^(0|[1-9][0-9]*)$/;
const SIGNED_STROOPS_PATTERN = /^(0|-?[1-9][0-9]*)$/;
/** Ledgers, fechas de cierre (segundos), TTL y tamaños caben en un u32. */
const U32_MAX = 4_294_967_295;
const I32_MIN = -2_147_483_648;
const I32_MAX = 2_147_483_647;

export const isAccount = (value: string): boolean => StrKey.isValidEd25519PublicKey(value);
export const isContract = (value: string): boolean => StrKey.isValidContract(value);

export class Checker {
  readonly problems: Problem[] = [];
  private readonly file: string;

  constructor(file: string) {
    this.file = file;
  }

  fail(path: string, message: string): void {
    this.problems.push({ file: this.file, message: path === "" ? message : `${path}: ${message}` });
  }

  object(value: unknown, path: string, keys: readonly string[]): Record<string, unknown> | undefined {
    if (typeof value !== "object" || value === null || Array.isArray(value)) {
      this.fail(path, "tiene que ser un objeto");
      return undefined;
    }
    const actual = Object.keys(value);
    const missing = keys.filter((k) => !actual.includes(k));
    const extra = actual.filter((k) => !keys.includes(k));
    if (missing.length > 0) this.fail(path, `faltan los campos ${missing.join(", ")}`);
    if (extra.length > 0) this.fail(path, `tiene campos que el esquema no define: ${extra.join(", ")}`);
    return missing.length > 0 || extra.length > 0 ? undefined : (value as Record<string, unknown>);
  }

  array(value: unknown, path: string): unknown[] | undefined {
    if (!Array.isArray(value)) {
      this.fail(path, "tiene que ser una lista");
      return undefined;
    }
    return value;
  }

  string(value: unknown, path: string, pattern?: RegExp, what?: string): string | undefined {
    if (typeof value !== "string" || value.length === 0) {
      this.fail(path, "tiene que ser un texto no vacío");
      return undefined;
    }
    if (pattern !== undefined && !pattern.test(value)) {
      this.fail(path, `"${value}" no es ${what ?? `de la forma ${pattern.source}`}`);
      return undefined;
    }
    return value;
  }

  literal<T extends string>(value: unknown, path: string, expected: T): T | undefined {
    if (value !== expected) {
      this.fail(path, `tiene que ser "${expected}"`);
      return undefined;
    }
    return expected;
  }

  account(value: unknown, path: string): string | undefined {
    const text = this.string(value, path);
    if (text === undefined) return undefined;
    if (!isAccount(text)) {
      this.fail(path, `"${text}" no es una dirección de cuenta (G…) válida`);
      return undefined;
    }
    return text;
  }

  contract(value: unknown, path: string): string | undefined {
    const text = this.string(value, path);
    if (text === undefined) return undefined;
    if (!isContract(text)) {
      this.fail(path, `"${text}" no es una dirección de contrato (C…) válida`);
      return undefined;
    }
    return text;
  }

  hex32(value: unknown, path: string): string | undefined {
    return this.string(value, path, HEX32_PATTERN, "un hash de 32 bytes en hexadecimal en minúsculas");
  }

  /** Un entero entre `min` y `max`; por defecto, lo que cabe en un u32 (ledgers, fechas, TTL). */
  integer(value: unknown, path: string, min: number, max = U32_MAX): number | undefined {
    if (typeof value !== "number" || !Number.isSafeInteger(value) || value < min || value > max) {
      this.fail(path, `tiene que ser un entero entre ${min} y ${max}`);
      return undefined;
    }
    return value;
  }

  boolean(value: unknown, path: string): boolean | undefined {
    if (typeof value !== "boolean") {
      this.fail(path, "tiene que ser true o false");
      return undefined;
    }
    return value;
  }

  stroops(value: unknown, path: string): string | undefined {
    return this.string(value, path, STROOPS_PATTERN, "un entero no negativo escrito como texto");
  }

  nullable<T>(value: unknown, read: (v: unknown) => T | undefined): T | null | undefined {
    return value === null ? null : read(value);
  }
}

/** El valor leído, si no hubo ningún problema. */
export function done<T>(checker: Checker, value: T): { value: T | undefined; problems: Problem[] } {
  return { value: checker.problems.length === 0 ? value : undefined, problems: checker.problems };
}

// ── deployments.json ─────────────────────────────────────────────────────────

export function parseDeployments(file: string, raw: unknown): { value: Deployments | undefined; problems: Problem[] } {
  const c = new Checker(file);
  const o = c.object(raw, "", [
    "schema",
    "network",
    "networkPassphrase",
    "release",
    "admin",
    "operator",
    "asset",
    "blendPool",
    "contracts",
  ]);
  if (o === undefined) return done(c, undefined as unknown as Deployments);
  const asset = c.object(o["asset"], "asset", ["contract", "code", "issuer"]);
  const contractsRaw = c.object(o["contracts"], "contracts", CONTRACT_NAMES);
  const contracts = {} as Record<ContractName, { id: string; wasmHash: string }>;
  for (const name of CONTRACT_NAMES) {
    const entry = contractsRaw === undefined ? undefined : c.object(contractsRaw[name], `contracts.${name}`, ["id", "wasmHash"]);
    contracts[name] = {
      id: c.contract(entry?.["id"], `contracts.${name}.id`) ?? "",
      wasmHash: c.hex32(entry?.["wasmHash"], `contracts.${name}.wasmHash`) ?? "",
    };
  }
  const value: Deployments = {
    schema: c.literal(o["schema"], "schema", DEPLOYMENTS_SCHEMA) ?? DEPLOYMENTS_SCHEMA,
    network: c.string(o["network"], "network", NETWORK_NAME_PATTERN, "un nombre de red") ?? "",
    networkPassphrase: c.string(o["networkPassphrase"], "networkPassphrase") ?? "",
    release: c.string(o["release"], "release", RELEASE_PATTERN, "una release vX.Y.Z") ?? "",
    admin: c.account(o["admin"], "admin") ?? "",
    operator: c.account(o["operator"], "operator") ?? "",
    asset: {
      contract: c.contract(asset?.["contract"], "asset.contract") ?? "",
      code: c.string(asset?.["code"], "asset.code", ASSET_CODE_PATTERN, "un código de activo") ?? "",
      issuer: c.account(asset?.["issuer"], "asset.issuer") ?? "",
    },
    blendPool: c.contract(o["blendPool"], "blendPool") ?? "",
    contracts,
  };
  return done(c, value);
}

// ── Archivo de evidencia ─────────────────────────────────────────────────────

export function parseEvidenceFile(file: string, raw: unknown): { value: EvidenceFile | undefined; problems: Problem[] } {
  const c = new Checker(file);
  const o = c.object(raw, "", ["name", "hash", "ledger", "createdAt", "envelopeXdr", "resultXdr", "resultMetaXdr"]);
  if (o === undefined) return done(c, undefined as unknown as EvidenceFile);
  const base64 = /^[A-Za-z0-9+/]+={0,2}$/;
  const value: EvidenceFile = {
    name: c.string(o["name"], "name", /^[a-z0-9_-]+$/, "un nombre de paso") ?? "",
    hash: c.hex32(o["hash"], "hash") ?? "",
    ledger: c.integer(o["ledger"], "ledger", 1) ?? 0,
    createdAt: c.integer(o["createdAt"], "createdAt", 0) ?? 0,
    envelopeXdr: c.string(o["envelopeXdr"], "envelopeXdr", base64, "XDR en base64") ?? "",
    resultXdr: c.string(o["resultXdr"], "resultXdr", base64, "XDR en base64") ?? "",
    resultMetaXdr: c.string(o["resultMetaXdr"], "resultMetaXdr", base64, "XDR en base64") ?? "",
  };
  return done(c, value);
}

// ── manifest.json ────────────────────────────────────────────────────────────

const MANIFEST_KEYS = [
  "schema",
  "network",
  "networkPassphrase",
  "release",
  "commit",
  "build",
  "deployer",
  "admin",
  "operator",
  "asset",
  "blendPool",
  "contracts",
  "seed",
  "payer",
  "payments",
  "transactions",
  "fees",
  "keyClassesSha256",
] as const;

/** La imagen, la CLI y la orden con que se compiló: igual en todos los manifiestos. */
export function parseBuild(c: Checker, raw: unknown): BuildRecord {
  const build = c.object(raw, "build", ["image", "cliVersion", "command"]);
  return {
    image: c.string(build?.["image"], "build.image", PINNED_IMAGE_PATTERN, "una imagen fijada por digest (…@sha256:…)") ?? "",
    cliVersion: c.string(build?.["cliVersion"], "build.cliVersion", CLI_VERSION_PATTERN, "una versión X.Y.Z") ?? "",
    command: c.string(build?.["command"], "build.command") ?? "",
  };
}

/** Las transacciones de la evidencia, en orden: igual en todos los manifiestos. */
export function parseTransactions(c: Checker, raw: unknown): TransactionRecord[] {
  return (c.array(raw, "transactions") ?? []).map((item, i) => {
    const p = `transactions[${i}]`;
    const t = c.object(item, p, ["file", "name", "hash"]);
    return {
      file: c.string(t?.["file"], `${p}.file`, EVIDENCE_FILE_PATTERN, "un nombre NN-<nombre>.json") ?? "",
      name: c.string(t?.["name"], `${p}.name`, /^[a-z0-9_-]+$/, "un nombre de paso") ?? "",
      hash: c.hex32(t?.["hash"], `${p}.hash`) ?? "",
    };
  });
}

function parseContract(c: Checker, raw: unknown, path: string): ContractRecord {
  const o = c.object(raw, path, ["salt", "wasmSha256", "wasmSize", "id", "uploadTx", "deployTx", "constructorArgs"]);
  const args = (o === undefined ? undefined : c.array(o["constructorArgs"], `${path}.constructorArgs`)) ?? [];
  return {
    salt: c.hex32(o?.["salt"], `${path}.salt`) ?? "",
    wasmSha256: c.hex32(o?.["wasmSha256"], `${path}.wasmSha256`) ?? "",
    wasmSize: c.integer(o?.["wasmSize"], `${path}.wasmSize`, 1) ?? 0,
    id: c.contract(o?.["id"], `${path}.id`) ?? "",
    uploadTx: c.hex32(o?.["uploadTx"], `${path}.uploadTx`) ?? "",
    deployTx: c.hex32(o?.["deployTx"], `${path}.deployTx`) ?? "",
    constructorArgs: args.map((arg, i) => {
      const a = c.object(arg, `${path}.constructorArgs[${i}]`, ["name", "value"]);
      return {
        name: c.string(a?.["name"], `${path}.constructorArgs[${i}].name`, /^[a-z_]+$/, "un nombre de argumento") ?? "",
        value: c.string(a?.["value"], `${path}.constructorArgs[${i}].value`) ?? "",
      };
    }),
  };
}

function parseFees(c: Checker, raw: unknown): Fees {
  const o = c.object(raw, "fees", ["ttlExtension", "charged", "ttlAfterDeploy"]);
  const ext = c.object(o?.["ttlExtension"], "fees.ttlExtension", ["description", "simulations"]);
  const charged = c.object(o?.["charged"], "fees.charged", ["description", "transactions"]);
  const after = c.object(o?.["ttlAfterDeploy"], "fees.ttlAfterDeploy", ["description", "readAtLedger", "contracts"]);
  const contractName = (v: unknown, path: string): ContractName | undefined =>
    c.string(v, path, new RegExp(`^(${CONTRACT_NAMES.join("|")})$`), "uno de los cinco contratos") as ContractName | undefined;
  const sims = (ext === undefined ? undefined : c.array(ext["simulations"], "fees.ttlExtension.simulations")) ?? [];
  const txs = (charged === undefined ? undefined : c.array(charged["transactions"], "fees.charged.transactions")) ?? [];
  const ttl = (after === undefined ? undefined : c.array(after["contracts"], "fees.ttlAfterDeploy.contracts")) ?? [];
  return {
    ttlExtension: {
      description: c.string(ext?.["description"], "fees.ttlExtension.description") ?? "",
      simulations: sims.map((raw, i) => {
        const p = `fees.ttlExtension.simulations[${i}]`;
        const s = c.object(raw, p, [
          "contract",
          "wasmSha256",
          "step",
          "ledgersAboveCurrent",
          "extendTo",
          "liveUntilLedgerSeq",
          "latestLedger",
          "minResourceFee",
          "error",
          "text",
        ]);
        return {
          contract: contractName(s?.["contract"], `${p}.contract`) ?? "pool",
          wasmSha256: c.hex32(s?.["wasmSha256"], `${p}.wasmSha256`) ?? "",
          step: c.string(s?.["step"], `${p}.step`, /^[0-9]+d$/, "un paso en días") ?? "",
          ledgersAboveCurrent: c.integer(s?.["ledgersAboveCurrent"], `${p}.ledgersAboveCurrent`, 1) ?? 0,
          extendTo: c.integer(s?.["extendTo"], `${p}.extendTo`, 1) ?? 0,
          liveUntilLedgerSeq: c.integer(s?.["liveUntilLedgerSeq"], `${p}.liveUntilLedgerSeq`, 0) ?? 0,
          latestLedger: c.integer(s?.["latestLedger"], `${p}.latestLedger`, 1) ?? 0,
          minResourceFee: c.nullable(s?.["minResourceFee"], (v) => c.stroops(v, `${p}.minResourceFee`)) ?? null,
          error: c.nullable(s?.["error"], (v) => c.string(v, `${p}.error`)) ?? null,
          text: c.string(s?.["text"], `${p}.text`) ?? "",
        };
      }),
    },
    charged: {
      description: c.string(charged?.["description"], "fees.charged.description") ?? "",
      transactions: txs.map((raw, i) => {
        const p = `fees.charged.transactions[${i}]`;
        const t = c.object(raw, p, ["name", "hash", "feeCharged", "rentFeeCharged", "text"]);
        return {
          name: c.string(t?.["name"], `${p}.name`) ?? "",
          hash: c.hex32(t?.["hash"], `${p}.hash`) ?? "",
          feeCharged: c.stroops(t?.["feeCharged"], `${p}.feeCharged`) ?? "",
          rentFeeCharged: c.nullable(t?.["rentFeeCharged"], (v) => c.stroops(v, `${p}.rentFeeCharged`)) ?? null,
          text: c.string(t?.["text"], `${p}.text`) ?? "",
        };
      }),
    },
    ttlAfterDeploy: {
      description: c.string(after?.["description"], "fees.ttlAfterDeploy.description") ?? "",
      readAtLedger: c.integer(after?.["readAtLedger"], "fees.ttlAfterDeploy.readAtLedger", 1) ?? 0,
      contracts: ttl.map((raw, i) => {
        const p = `fees.ttlAfterDeploy.contracts[${i}]`;
        const t = c.object(raw, p, ["contract", "id", "wasmSha256", "instanceLiveUntilLedgerSeq", "codeLiveUntilLedgerSeq", "text"]);
        return {
          contract: contractName(t?.["contract"], `${p}.contract`) ?? "pool",
          id: c.contract(t?.["id"], `${p}.id`) ?? "",
          wasmSha256: c.hex32(t?.["wasmSha256"], `${p}.wasmSha256`) ?? "",
          instanceLiveUntilLedgerSeq: c.integer(t?.["instanceLiveUntilLedgerSeq"], `${p}.instanceLiveUntilLedgerSeq`, 0) ?? 0,
          codeLiveUntilLedgerSeq: c.integer(t?.["codeLiveUntilLedgerSeq"], `${p}.codeLiveUntilLedgerSeq`, 0) ?? 0,
          text: c.string(t?.["text"], `${p}.text`) ?? "",
        };
      }),
    },
  };
}

export function parseManifest(file: string, raw: unknown): { value: Manifest | undefined; problems: Problem[] } {
  const c = new Checker(file);
  const o = c.object(raw, "", MANIFEST_KEYS);
  if (o === undefined) return done(c, undefined as unknown as Manifest);

  const asset = c.object(o["asset"], "asset", ["contract", "code", "issuer", "networkPassphrase", "provenance"]);
  const provenanceRaw = asset?.["provenance"];
  if (asset !== undefined && provenanceRaw === null) c.fail("asset.provenance", "tiene que decir de dónde salen las direcciones de Blend (solo hay despliegues en testnet)");
  const provenance = asset === undefined || provenanceRaw === null ? undefined : c.object(provenanceRaw, "asset.provenance", ["repository", "file", "commit", "url"]);
  const contractsRaw = c.object(o["contracts"], "contracts", CONTRACT_NAMES);
  const contracts = {} as Record<ContractName, ContractRecord>;
  for (const name of CONTRACT_NAMES) {
    contracts[name] = parseContract(c, contractsRaw?.[name], `contracts.${name}`);
  }
  const seed = c.object(o["seed"], "seed", ["territory", "merchants"]);
  const territory = c.object(seed?.["territory"], "seed.territory", ["slug", "id", "name", "tx"]);
  const merchants = (seed === undefined ? undefined : c.array(seed["merchants"], "seed.merchants")) ?? [];
  const payer = c.object(o["payer"], "payer", ["address", "faucetTx"]);
  const payments = c.array(o["payments"], "payments") ?? [];

  const value: Manifest = {
    schema: c.literal(o["schema"], "schema", MANIFEST_SCHEMA) ?? MANIFEST_SCHEMA,
    network: c.string(o["network"], "network", NETWORK_NAME_PATTERN, "un nombre de red") ?? "",
    networkPassphrase: c.string(o["networkPassphrase"], "networkPassphrase") ?? "",
    release: c.string(o["release"], "release", RELEASE_PATTERN, "una release vX.Y.Z") ?? "",
    commit: c.string(o["commit"], "commit", COMMIT_PATTERN, "un commit de 40 caracteres hexadecimales") ?? "",
    build: parseBuild(c, o["build"]),
    deployer: c.account(o["deployer"], "deployer") ?? "",
    admin: c.account(o["admin"], "admin") ?? "",
    operator: c.account(o["operator"], "operator") ?? "",
    asset: {
      contract: c.contract(asset?.["contract"], "asset.contract") ?? "",
      code: c.string(asset?.["code"], "asset.code", ASSET_CODE_PATTERN, "un código de activo") ?? "",
      issuer: c.account(asset?.["issuer"], "asset.issuer") ?? "",
      networkPassphrase: c.string(asset?.["networkPassphrase"], "asset.networkPassphrase") ?? "",
      // Si falta, el problema ya está apuntado y el manifiesto no se devuelve.
      provenance:
        provenance === undefined
          ? { repository: "", file: "", commit: "", url: "" }
          : {
              repository: c.string(provenance["repository"], "asset.provenance.repository", /^https:\/\//, "un enlace https") ?? "",
              file: c.string(provenance["file"], "asset.provenance.file") ?? "",
              commit: c.string(provenance["commit"], "asset.provenance.commit", COMMIT_PATTERN, "un commit de 40 caracteres hexadecimales") ?? "",
              url: c.string(provenance["url"], "asset.provenance.url", /^https:\/\//, "un enlace https") ?? "",
            },
    },
    blendPool: c.contract(o["blendPool"], "blendPool") ?? "",
    contracts,
    seed: {
      territory: {
        slug: c.string(territory?.["slug"], "seed.territory.slug", /^[a-z0-9-]+$/, "un slug en minúsculas y guiones") ?? "",
        id: c.hex32(territory?.["id"], "seed.territory.id") ?? "",
        name: c.string(territory?.["name"], "seed.territory.name") ?? "",
        tx: c.hex32(territory?.["tx"], "seed.territory.tx") ?? "",
      },
      merchants: merchants.map((raw, i) => {
        const p = `seed.merchants[${i}]`;
        const m = c.object(raw, p, [
          "label",
          "address",
          "name",
          "category",
          "latE3",
          "lngE3",
          "consent",
          "trustlineTx",
          "registerTx",
        ]);
        // lat_e3 y lng_e3 son i32 en el contrato.
        const int = (v: unknown, path: string): number | undefined => c.integer(v, path, I32_MIN, I32_MAX);
        return {
          label: c.string(m?.["label"], `${p}.label`, /^[A-Z]$/, "una letra mayúscula") ?? "",
          address: c.account(m?.["address"], `${p}.address`) ?? "",
          name: c.string(m?.["name"], `${p}.name`) ?? "",
          category: c.string(m?.["category"], `${p}.category`, /^[a-z_]+$/, "una categoría") ?? "",
          latE3: int(m?.["latE3"], `${p}.latE3`) ?? 0,
          lngE3: int(m?.["lngE3"], `${p}.lngE3`) ?? 0,
          consent: c.hex32(m?.["consent"], `${p}.consent`) ?? "",
          trustlineTx: c.hex32(m?.["trustlineTx"], `${p}.trustlineTx`) ?? "",
          registerTx: c.hex32(m?.["registerTx"], `${p}.registerTx`) ?? "",
        };
      }),
    },
    payer: {
      address: c.account(payer?.["address"], "payer.address") ?? "",
      faucetTx: c.hex32(payer?.["faucetTx"], "payer.faucetTx") ?? "",
    },
    payments: payments.map((raw, i) => {
      const p = `payments[${i}]`;
      const pay = c.object(raw, p, ["tx", "merchant", "price", "contribute", "contribution"]);
      return {
        tx: c.hex32(pay?.["tx"], `${p}.tx`) ?? "",
        merchant: c.account(pay?.["merchant"], `${p}.merchant`) ?? "",
        price: c.stroops(pay?.["price"], `${p}.price`) ?? "",
        contribute: c.boolean(pay?.["contribute"], `${p}.contribute`) ?? false,
        contribution: c.string(pay?.["contribution"], `${p}.contribution`, SIGNED_STROOPS_PATTERN, "un entero escrito como texto") ?? "",
      };
    }),
    transactions: parseTransactions(c, o["transactions"]),
    fees: parseFees(c, o["fees"]),
    keyClassesSha256: c.hex32(o["keyClassesSha256"], "keyClassesSha256") ?? "",
  };
  return done(c, value);
}

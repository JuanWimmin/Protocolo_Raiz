// `evidence/s3/d1/manifest.json` y `deployments.pocket.json`: sus campos, en el orden en que se escriben.
import { existsSync } from "node:fs";
import type { AssetRef } from "../chain.ts";
import { sha256 } from "../ids.ts";
import { NOT_CANONICAL, readJson, toCanonicalJson } from "../jsonfile.ts";
import {
  ASSET_CODE_PATTERN,
  COMMIT_PATTERN,
  Checker,
  NETWORK_NAME_PATTERN,
  RELEASE_PATTERN,
  done,
  parseBuild,
  parseTransactions,
  type BuildRecord,
  type Problem,
  type TransactionRecord,
} from "../schema.ts";
import type { PocketRun } from "./calls.ts";

export const POCKET_MANIFEST_SCHEMA = "raiz-pocket-evidence/1";
export const POCKET_DEPLOYMENT_SCHEMA = "raiz-pocket-deployment/1";

/** El salt de `pocket`: SHA-256("raiz/pocket/<release>"). */
export const pocketSalt = (release: string): Uint8Array => sha256(`raiz/pocket/${release}`);

/** Las llaves de la evidencia son de software: su `attestation_hash` es el SHA-256 de esta frase. */
export const NO_ATTESTATION = "raiz/s3/d1/evidencia: llaves P-256 de software, sin atestación";

/** Las dos transacciones que no tocan al comercio ni al Pool: sus saldos se leen aparte. */
export const READ_AFTER = ["open-pocket", "refund-pocket"] as const;
export type ReadAfter = (typeof READ_AFTER)[number];

/** Lo que tenían el comercio y el Pool justo después de una transacción que no los toca. */
export interface BalanceReading {
  readonly after: ReadAfter;
  readonly ledger: number;
  readonly merchant: string;
  readonly pool: string;
}

export interface PocketManifest extends PocketRun {
  readonly schema: string;
  readonly network: string;
  readonly release: string;
  readonly commit: string;
  readonly build: BuildRecord;
  readonly deployer: string;
  readonly admin: string;
  /** La release de v2 de donde salen el Pool, el contrato de puntos, el activo, el admin y el comercio. */
  readonly poolRelease: string;
  readonly contract: { readonly id: string; readonly salt: string; readonly wasmSha256: string; readonly wasmSize: number };
  readonly readings: readonly BalanceReading[];
  readonly transactions: readonly TransactionRecord[];
}

/** Dónde está `pocket`: lo que leen la app, el relayer y verify-tag.sh. */
export interface PocketDeployment {
  readonly schema: string;
  readonly network: string;
  readonly networkPassphrase: string;
  readonly release: string;
  readonly id: string;
  readonly wasmHash: string;
  readonly pool: string;
  readonly asset: AssetRef;
}

export interface Parsed<T> {
  readonly value: T | undefined;
  readonly problems: readonly Problem[];
}

/** Lee un archivo con `parse`. `shown` es cómo se le nombra en los problemas. */
export function readAs<T>(path: string, shown: string, parse: (file: string, raw: unknown) => Parsed<T>): Parsed<T> {
  if (!existsSync(path)) return { value: undefined, problems: [{ file: shown, message: "no existe" }] };
  const read = readJson(path);
  if (!read.ok) return { value: undefined, problems: [{ file: shown, message: read.message }] };
  const { value, problems } = parse(shown, read.value);
  if (value !== undefined && read.text !== toCanonicalJson(value)) return { value, problems: [...problems, { file: shown, message: NOT_CANONICAL }] };
  return { value, problems };
}

function parseAsset(c: Checker, raw: unknown): AssetRef {
  const asset = c.object(raw, "asset", ["contract", "code", "issuer"]);
  return {
    contract: c.contract(asset?.["contract"], "asset.contract") ?? "",
    code: c.string(asset?.["code"], "asset.code", ASSET_CODE_PATTERN, "un código de activo") ?? "",
    issuer: c.account(asset?.["issuer"], "asset.issuer") ?? "",
  };
}

export function parsePocketManifest(file: string, raw: unknown): Parsed<PocketManifest> {
  const c = new Checker(file);
  const o = c.object(raw, "", [
    "schema",
    "network",
    "networkPassphrase",
    "release",
    "commit",
    "build",
    "deployer",
    "admin",
    "asset",
    "pool",
    "rewards",
    "poolRelease",
    "contract",
    "payer",
    "collector",
    "merchant",
    "pocket",
    "envelope",
    "readings",
    "transactions",
  ]);
  if (o === undefined) return done(c, undefined as unknown as PocketManifest);
  const contract = c.object(o["contract"], "contract", ["id", "salt", "wasmSha256", "wasmSize"]);
  const merchant = c.object(o["merchant"], "merchant", ["address", "territory"]);
  const pocket = c.object(o["pocket"], "pocket", ["id", "publicKeys", "cap", "validUntil", "redeemUntil", "attestationHash"]);
  const envelope = c.object(o["envelope"], "envelope", ["keyIndex", "amount", "contribute", "signature"]);
  const keys = (pocket === undefined ? undefined : c.array(pocket["publicKeys"], "pocket.publicKeys")) ?? [];
  const value: PocketManifest = {
    schema: c.literal(o["schema"], "schema", POCKET_MANIFEST_SCHEMA) ?? "",
    network: c.string(o["network"], "network", NETWORK_NAME_PATTERN, "un nombre de red") ?? "",
    networkPassphrase: c.string(o["networkPassphrase"], "networkPassphrase") ?? "",
    release: c.string(o["release"], "release", RELEASE_PATTERN, "una release vX.Y.Z") ?? "",
    commit: c.string(o["commit"], "commit", COMMIT_PATTERN, "un commit de 40 caracteres hexadecimales") ?? "",
    build: parseBuild(c, o["build"]),
    deployer: c.account(o["deployer"], "deployer") ?? "",
    admin: c.account(o["admin"], "admin") ?? "",
    asset: parseAsset(c, o["asset"]),
    pool: c.contract(o["pool"], "pool") ?? "",
    rewards: c.contract(o["rewards"], "rewards") ?? "",
    poolRelease: c.string(o["poolRelease"], "poolRelease", RELEASE_PATTERN, "una release vX.Y.Z") ?? "",
    contract: {
      id: c.contract(contract?.["id"], "contract.id") ?? "",
      salt: c.hex32(contract?.["salt"], "contract.salt") ?? "",
      wasmSha256: c.hex32(contract?.["wasmSha256"], "contract.wasmSha256") ?? "",
      wasmSize: c.integer(contract?.["wasmSize"], "contract.wasmSize", 1) ?? 0,
    },
    payer: c.account(o["payer"], "payer") ?? "",
    collector: c.account(o["collector"], "collector") ?? "",
    merchant: {
      address: c.account(merchant?.["address"], "merchant.address") ?? "",
      territory: c.hex32(merchant?.["territory"], "merchant.territory") ?? "",
    },
    pocket: {
      id: c.hex32(pocket?.["id"], "pocket.id") ?? "",
      publicKeys: keys.map((key, i) => c.string(key, `pocket.publicKeys[${i}]`, /^04[0-9a-f]{128}$/, "una clave pública P-256 sin comprimir, en hexadecimal") ?? ""),
      cap: c.stroops(pocket?.["cap"], "pocket.cap") ?? "0",
      validUntil: c.integer(pocket?.["validUntil"], "pocket.validUntil", 1) ?? 0,
      redeemUntil: c.integer(pocket?.["redeemUntil"], "pocket.redeemUntil", 1) ?? 0,
      attestationHash: c.hex32(pocket?.["attestationHash"], "pocket.attestationHash") ?? "",
    },
    envelope: {
      keyIndex: c.integer(envelope?.["keyIndex"], "envelope.keyIndex", 0) ?? 0,
      amount: c.stroops(envelope?.["amount"], "envelope.amount") ?? "0",
      contribute: c.boolean(envelope?.["contribute"], "envelope.contribute") ?? false,
      signature: c.string(envelope?.["signature"], "envelope.signature", /^[0-9a-f]{128}$/, "una firma P-256 de 64 bytes en hexadecimal") ?? "",
    },
    readings: (c.array(o["readings"], "readings") ?? []).map((item, i) => {
      const p = `readings[${i}]`;
      const reading = c.object(item, p, ["after", "ledger", "merchant", "pool"]);
      return {
        after: (c.string(reading?.["after"], `${p}.after`, new RegExp(`^(${READ_AFTER.join("|")})$`), READ_AFTER.join(" ni ")) ?? "") as ReadAfter,
        ledger: c.integer(reading?.["ledger"], `${p}.ledger`, 1) ?? 0,
        merchant: c.stroops(reading?.["merchant"], `${p}.merchant`) ?? "0",
        pool: c.stroops(reading?.["pool"], `${p}.pool`) ?? "0",
      };
    }),
    transactions: parseTransactions(c, o["transactions"]),
  };
  return done(c, value);
}

export function parsePocketDeployment(file: string, raw: unknown): Parsed<PocketDeployment> {
  const c = new Checker(file);
  const o = c.object(raw, "", ["schema", "network", "networkPassphrase", "release", "id", "wasmHash", "pool", "asset"]);
  if (o === undefined) return done(c, undefined as unknown as PocketDeployment);
  const value: PocketDeployment = {
    schema: c.literal(o["schema"], "schema", POCKET_DEPLOYMENT_SCHEMA) ?? "",
    network: c.string(o["network"], "network", NETWORK_NAME_PATTERN, "un nombre de red") ?? "",
    networkPassphrase: c.string(o["networkPassphrase"], "networkPassphrase") ?? "",
    release: c.string(o["release"], "release", RELEASE_PATTERN, "una release vX.Y.Z") ?? "",
    id: c.contract(o["id"], "id") ?? "",
    wasmHash: c.hex32(o["wasmHash"], "wasmHash") ?? "",
    pool: c.contract(o["pool"], "pool") ?? "",
    asset: parseAsset(c, o["asset"]),
  };
  return done(c, value);
}

/** Lo que `deployments.pocket.json` dice de ese manifiesto. */
export function deploymentOf(m: PocketManifest): PocketDeployment {
  return {
    schema: POCKET_DEPLOYMENT_SCHEMA,
    network: m.network,
    networkPassphrase: m.networkPassphrase,
    release: m.release,
    id: m.contract.id,
    wasmHash: m.contract.wasmSha256,
    pool: m.pool,
    asset: { contract: m.asset.contract, code: m.asset.code, issuer: m.asset.issuer },
  };
}

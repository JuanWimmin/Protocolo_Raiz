/**
 * Lo que la CLI lee de `deployments.json`, esquema 2 (plan 4.5): la red, las cuentas de
 * administración, el activo, el pool de Blend y el ID y el hash del Wasm de cada contrato. El
 * archivo de v1 no sirve.
 */
import { readFile } from "node:fs/promises";
import { StrKey } from "@stellar/stellar-sdk";
import { contentSha256 } from "./canonical.ts";
import { TtlError } from "./errors.ts";

export const DEPLOYMENTS_SCHEMA = "raiz-deployments/2";

export interface Deployments {
  network: string;
  networkPassphrase: string;
  admin: string;
  operator: string;
  asset: { contract: string; code: string; issuer: string };
  blendPool: string;
  contracts: Record<string, { id: string; wasmHash: string }>;
}

/** El valor de un campo de `deployments.json` que el manifiesto puede nombrar (`admin`, `contracts.pool.id`…). */
export function deploymentsValue(d: Deployments, field: string): string | undefined {
  switch (field) {
    case "admin":
      return d.admin;
    case "operator":
      return d.operator;
    case "asset.contract":
      return d.asset.contract;
    case "asset.issuer":
      return d.asset.issuer;
    case "blendPool":
      return d.blendPool;
  }
  const match = /^contracts\.([a-z][a-z0-9_]*)\.id$/.exec(field);
  return match === null ? undefined : d.contracts[match[1] as string]?.id;
}

/** Lee `deployments.json`; `sha256` es la huella de su contenido JSON, para el plan. */
export async function readDeployments(path: string): Promise<{ deployments: Deployments; sha256: string }> {
  const fail = (what: string): never => {
    throw new TtlError("DEPLOYMENTS", `${path}: ${what}`);
  };
  let text = "";
  try {
    text = await readFile(path, "utf8");
  } catch (e) {
    fail(`no se puede leer (${(e as Error).message})`);
  }
  let raw: unknown;
  try {
    raw = JSON.parse(text);
  } catch (e) {
    return fail(`no es JSON (${(e as Error).message})`);
  }
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) return fail("no es un objeto JSON");
  const o = raw as Record<string, unknown>;
  if (o["schema"] !== DEPLOYMENTS_SCHEMA) return fail(`no es del esquema ${DEPLOYMENTS_SCHEMA} (dice ${JSON.stringify(o["schema"] ?? null)})`);
  const text_ = (value: unknown, field: string): string => (typeof value === "string" && value !== "" ? value : fail(`${field} falta o no es un texto`));
  const account = (value: unknown, field: string): string => (typeof value === "string" && StrKey.isValidEd25519PublicKey(value) ? value : fail(`${field} no es una cuenta (G…)`));
  const contract = (value: unknown, field: string): string => (typeof value === "string" && StrKey.isValidContract(value) ? value : fail(`${field} no es un ID de contrato (C…)`));
  const asset = (typeof o["asset"] === "object" && o["asset"] !== null ? o["asset"] : {}) as Record<string, unknown>;
  const contractsRaw = o["contracts"];
  if (typeof contractsRaw !== "object" || contractsRaw === null || Array.isArray(contractsRaw)) return fail("contracts falta o no es un objeto");
  const contracts: Record<string, { id: string; wasmHash: string }> = {};
  for (const [name, entry] of Object.entries(contractsRaw as Record<string, unknown>)) {
    const e = (typeof entry === "object" && entry !== null ? entry : {}) as Record<string, unknown>;
    const hash = e["wasmHash"];
    contracts[name] = {
      id: contract(e["id"], `contracts.${name}.id`),
      wasmHash: typeof hash === "string" && /^[0-9a-f]{64}$/.test(hash) ? hash : fail(`contracts.${name}.wasmHash no es un hash de 64 cifras hexadecimales`),
    };
  }
  const deployments: Deployments = {
    network: text_(o["network"], "network"),
    networkPassphrase: text_(o["networkPassphrase"], "networkPassphrase"),
    admin: account(o["admin"], "admin"),
    operator: account(o["operator"], "operator"),
    asset: {
      contract: contract(asset["contract"], "asset.contract"),
      code: text_(asset["code"], "asset.code"),
      issuer: account(asset["issuer"], "asset.issuer"),
    },
    blendPool: contract(o["blendPool"], "blendPool"),
    contracts,
  };
  return { deployments, sha256: contentSha256(raw) };
}

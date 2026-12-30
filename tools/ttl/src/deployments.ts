/**
 * Lo que la CLI lee del archivo de un despliegue: la red, el activo, el ID y el hash del Wasm de
 * cada contrato, y las direcciones que esos contratos guardan. Hay dos:
 *
 *  - `deployments.json`, esquema 2 (plan 4.5), el de los cinco contratos de v2. Trae además las
 *    cuentas de administración y el pool de Blend. El archivo de v1 no sirve.
 *  - `deployments.pocket.json`, el de `pocket`, el contrato del pago diferido, que se despliega
 *    aparte. Trae además el Pool por el que cobra. No dice quién es su admin, y operador no tiene.
 */
import { readFile } from "node:fs/promises";
import { basename } from "node:path";
import { StrKey } from "@stellar/stellar-sdk";
import { contentSha256 } from "./canonical.ts";
import { TtlError } from "./errors.ts";

export const DEPLOYMENTS_SCHEMA = "raiz-deployments/2";
export const POCKET_DEPLOYMENT_SCHEMA = "raiz-pocket-deployment/1";

export interface Deployments {
  /** El nombre del archivo, para los mensajes. */
  file: string;
  network: string;
  networkPassphrase: string;
  asset: { contract: string; code: string; issuer: string };
  contracts: Record<string, { id: string; wasmHash: string }>;
  /** Solo en el de v2. */
  admin?: string | undefined;
  operator?: string | undefined;
  blendPool?: string | undefined;
  /** Solo en el de `pocket`: el Pool de v2. */
  pool?: string | undefined;
}

/** El valor de un campo del archivo de despliegue que el manifiesto puede nombrar (`admin`, `contracts.pool.id`…). */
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
    case "pool":
      return d.pool;
  }
  const match = /^contracts\.([a-z][a-z0-9_]*)\.id$/.exec(field);
  return match === null ? undefined : d.contracts[match[1] as string]?.id;
}

/** Lee el archivo de un despliegue; `sha256` es la huella de su contenido JSON, para el plan. */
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
  const ofPocket = o["schema"] === POCKET_DEPLOYMENT_SCHEMA;
  if (!ofPocket && o["schema"] !== DEPLOYMENTS_SCHEMA) {
    return fail(`no es del esquema ${DEPLOYMENTS_SCHEMA}, ni del de pocket, ${POCKET_DEPLOYMENT_SCHEMA} (dice ${JSON.stringify(o["schema"] ?? null)})`);
  }
  const text_ = (value: unknown, field: string): string => (typeof value === "string" && value !== "" ? value : fail(`${field} falta o no es un texto`));
  const account = (value: unknown, field: string): string => (typeof value === "string" && StrKey.isValidEd25519PublicKey(value) ? value : fail(`${field} no es una cuenta (G…)`));
  const contract = (value: unknown, field: string): string => (typeof value === "string" && StrKey.isValidContract(value) ? value : fail(`${field} no es un ID de contrato (C…)`));
  const deployed = (entry: Record<string, unknown>, at: string): { id: string; wasmHash: string } => {
    const hash = entry["wasmHash"];
    return {
      id: contract(entry["id"], `${at}id`),
      wasmHash: typeof hash === "string" && /^[0-9a-f]{64}$/.test(hash) ? hash : fail(`${at}wasmHash no es un hash de 64 cifras hexadecimales`),
    };
  };
  const asset = (typeof o["asset"] === "object" && o["asset"] !== null ? o["asset"] : {}) as Record<string, unknown>;
  const shared = {
    file: basename(path),
    network: text_(o["network"], "network"),
    networkPassphrase: text_(o["networkPassphrase"], "networkPassphrase"),
    asset: {
      contract: contract(asset["contract"], "asset.contract"),
      code: text_(asset["code"], "asset.code"),
      issuer: account(asset["issuer"], "asset.issuer"),
    },
  };
  const sha256 = contentSha256(raw);
  // El de pocket lleva un solo contrato, con su ID y su hash en la raíz del archivo.
  if (ofPocket) return { deployments: { ...shared, contracts: { pocket: deployed(o, "") }, pool: contract(o["pool"], "pool") }, sha256 };
  const contractsRaw = o["contracts"];
  if (typeof contractsRaw !== "object" || contractsRaw === null || Array.isArray(contractsRaw)) return fail("contracts falta o no es un objeto");
  const contracts: Record<string, { id: string; wasmHash: string }> = {};
  for (const [name, entry] of Object.entries(contractsRaw as Record<string, unknown>)) {
    contracts[name] = deployed((typeof entry === "object" && entry !== null ? entry : {}) as Record<string, unknown>, `contracts.${name}.`);
  }
  const deployments: Deployments = {
    ...shared,
    contracts,
    admin: account(o["admin"], "admin"),
    operator: account(o["operator"], "operator"),
    blendPool: contract(o["blendPool"], "blendPool"),
  };
  return { deployments, sha256 };
}

/**
 * Lo que la métrica lee de `deployments.json`, esquema 2 (plan 4.5): la red y
 * el ID del Pool. El archivo de v1 no sirve: su Pool no emite `payment_v2`.
 */
import { readFile } from "node:fs/promises";
import { StrKey } from "@stellar/stellar-sdk";
import { MetricError } from "./errors.ts";

export const DEPLOYMENTS_SCHEMA = "raiz-deployments/2";

export interface MetricDeployments {
  network: string;
  networkPassphrase: string;
  /** El Pool (C…). */
  pool: string;
}

function fail(path: string, what: string): never {
  throw new MetricError("DEPLOYMENTS", `${path}: ${what}`);
}

export async function readDeployments(path: string): Promise<MetricDeployments> {
  let text: string;
  try {
    text = await readFile(path, "utf8");
  } catch (e) {
    return fail(path, `no se puede leer (${(e as Error).message})`);
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch (e) {
    return fail(path, `no es JSON (${(e as Error).message})`);
  }
  if (typeof parsed !== "object" || parsed === null || Array.isArray(parsed)) return fail(path, "no es un objeto JSON");
  const file = parsed as Record<string, unknown>;
  if (file.schema !== DEPLOYMENTS_SCHEMA) {
    return fail(path, `no es del esquema ${DEPLOYMENTS_SCHEMA} (dice ${JSON.stringify(file.schema ?? null)}): la métrica se lee del Pool de v2`);
  }
  if (typeof file.network !== "string" || file.network === "") return fail(path, "no dice su red (network)");
  if (typeof file.networkPassphrase !== "string" || file.networkPassphrase === "") return fail(path, "no dice la frase de su red (networkPassphrase)");
  const contracts = file.contracts as Record<string, unknown> | undefined;
  const pool = (typeof contracts === "object" && contracts !== null ? contracts.pool : undefined) as Record<string, unknown> | undefined;
  const id = typeof pool === "object" && pool !== null ? pool.id : undefined;
  if (typeof id !== "string" || !StrKey.isValidContract(id)) return fail(path, "contracts.pool.id no es un ID de contrato (C…)");
  return { network: file.network, networkPassphrase: file.networkPassphrase, pool: id };
}

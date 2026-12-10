/**
 * Lo que la siembra lee de deployments.json, esquema 2 (plan 4.5): la red, el tag del release, la
 * cuenta del operador y el Pool. El archivo de v1 no sirve: su Pool no tiene territorios, no dice
 * quién es el operador y, con él, el relayer no tiene la ruta de alta de territorios.
 */
import { readFile } from "node:fs/promises";
import { StrKey } from "@stellar/stellar-sdk";
import { SeedError } from "./errors.ts";

export const DEPLOYMENTS_SCHEMA = "raiz-deployments/2";

export type SeedDeployments = {
  network: string;
  release: string;
  /** La cuenta del operador (G…): la que firma en el relayer y la de la audiencia. */
  operator: string;
  /** El Pool (C…). */
  pool: string;
};

const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);

export async function readDeployments(path: string): Promise<SeedDeployments> {
  const fail = (what: string): never => {
    throw new SeedError("DEPLOYMENTS", `${path}: ${what}`);
  };
  let text = "";
  try {
    text = await readFile(path, "utf8");
  } catch {
    fail("no se puede leer");
  }
  let parsed: unknown;
  try {
    parsed = JSON.parse(text);
  } catch {
    fail("no es JSON válido");
  }
  if (!isRecord(parsed)) return fail("no es un objeto JSON");
  if (parsed.schema !== DEPLOYMENTS_SCHEMA) {
    // Solo se repite el valor si tiene forma de esquema: de un archivo cualquiera no se copia nada más.
    const found =
      parsed.schema === undefined
        ? "no lleva el campo schema, como el de v1"
        : typeof parsed.schema === "string" && /^[\w.-]{1,40}\/\d{1,3}$/.test(parsed.schema)
          ? `es del esquema ${JSON.stringify(parsed.schema)}`
          : "su campo schema no es el de un esquema";
    return fail(
      `no es del esquema ${DEPLOYMENTS_SCHEMA}: ${found}. La siembra es de v2: ` +
        "el archivo de v1 no tiene operador ni territorios, y con él el relayer no da de alta territorios",
    );
  }
  if (typeof parsed.network !== "string" || parsed.network === "") return fail("no dice su red (network)");
  if (typeof parsed.release !== "string" || parsed.release === "") return fail("no dice su release");
  if (typeof parsed.operator !== "string" || !StrKey.isValidEd25519PublicKey(parsed.operator)) return fail("operator no es una cuenta G…");
  const pool = isRecord(parsed.contracts) && isRecord(parsed.contracts.pool) ? parsed.contracts.pool.id : undefined;
  if (typeof pool !== "string" || !StrKey.isValidContract(pool)) return fail("contracts.pool.id no es un ID de contrato (C…)");
  return { network: parsed.network, release: parsed.release, operator: parsed.operator, pool };
}

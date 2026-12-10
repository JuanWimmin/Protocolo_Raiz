/**
 * La evidencia de la siembra: un JSON por pasada que registró algo, en evidence/e3/seed/, con los
 * `txHash` de lo registrado. No lleva nombres ni coordenadas de los comercios: están en el fixture,
 * del que la evidencia guarda el SHA-256. Ni la clave secreta, que no pasa por aquí.
 *
 *   {
 *     "schema": "raiz-seed-evidence/1",
 *     "startedAt": "…", "finishedAt": "…",
 *     "complete": true,                      false si la pasada paró antes de acabar
 *     "stoppedBy": null,                     o { code, httpStatus, retryAfterSeconds }
 *     "fixture": { "file", "sha256", "slug" },
 *     "deployment": { "network", "release", "pool", "operator" },
 *     "relayer": { "origin", "version", "release", "audience" },
 *     "registryKeyId": "…",                  el id público de la llave que firmó el alta
 *     "consent": "…",
 *     "territory": { "id", "status", "txHash", "ledger" },
 *     "merchants": [{ "index", "address", "idempotencyKey", "status", "txHash", "ledger" }]
 *   }
 *
 * `status` es "registrado" (en esta pasada), "ya estaba" o "falta". Un comercio que se quedó con su
 * transacción sin confirmar lleva además `pendingTxHash`.
 *
 * Las pasadas anteriores sirven para reconocer una respuesta repetida: dentro de su
 * IDEMPOTENCY_TTL_MS, el relayer contesta a la misma idempotency-key con el mismo 200 y el mismo
 * txHash. Si ese txHash ya está en la evidencia del mismo Pool, el comercio "ya estaba".
 */
import { mkdir, readdir, readFile, writeFile } from "node:fs/promises";
import { join } from "node:path";
import { SeedError } from "./errors.ts";

export const EVIDENCE_SCHEMA = "raiz-seed-evidence/1";

export type ItemStatus = "registrado" | "ya estaba" | "falta";

export type EvidenceItem = { status: ItemStatus; txHash: string | null; ledger: number | null; pendingTxHash?: string };

export type EvidenceRecord = {
  schema: typeof EVIDENCE_SCHEMA;
  startedAt: string;
  finishedAt: string;
  complete: boolean;
  stoppedBy: { code: string; httpStatus: number | null; retryAfterSeconds: number | null } | null;
  fixture: { file: string; sha256: string; slug: string };
  deployment: { network: string; release: string; pool: string; operator: string };
  relayer: { origin: string; version: string | null; release: string | null; audience: string };
  registryKeyId: string;
  consent: string;
  territory: { id: string } & EvidenceItem;
  merchants: ({ index: number; address: string; idempotencyKey: string } & EvidenceItem)[];
};

const isRecord = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);

/** Los txHash que las pasadas anteriores registraron contra ese Pool. */
export async function knownTxHashes(dir: string, pool: string): Promise<Set<string>> {
  const known = new Set<string>();
  let names: string[];
  try {
    names = await readdir(dir);
  } catch {
    return known;
  }
  for (const name of names.filter((n) => n.endsWith(".json")).sort()) {
    let record: unknown;
    try {
      record = JSON.parse(await readFile(join(dir, name), "utf8"));
    } catch {
      throw new SeedError("EVIDENCE", `${join(dir, name)}: no se puede leer como JSON`);
    }
    if (!isRecord(record) || record.schema !== EVIDENCE_SCHEMA) continue;
    if (!isRecord(record.deployment) || record.deployment.pool !== pool) continue;
    const items = [record.territory, ...(Array.isArray(record.merchants) ? record.merchants : [])];
    for (const item of items) {
      if (isRecord(item) && item.status === "registrado" && typeof item.txHash === "string") known.add(item.txHash);
    }
  }
  return known;
}

/** Escribe la evidencia de una pasada sin pisar ninguna anterior. Devuelve la ruta. */
export async function writeEvidence(dir: string, record: EvidenceRecord): Promise<string> {
  const stamp = record.startedAt.replace(/[-:.]/g, "");
  const text = `${JSON.stringify(record, null, 2)}\n`;
  try {
    await mkdir(dir, { recursive: true });
  } catch {
    throw new SeedError("EVIDENCE", `no se puede crear la carpeta ${dir}`);
  }
  for (let n = 1; n < 100; n++) {
    const path = join(dir, `${record.fixture.slug}-${stamp}${n === 1 ? "" : `-${n}`}.json`);
    try {
      await writeFile(path, text, { encoding: "utf8", flag: "wx" });
      return path;
    } catch (e) {
      if ((e as NodeJS.ErrnoException).code !== "EEXIST") throw new SeedError("EVIDENCE", `no se puede escribir ${path}`);
    }
  }
  throw new SeedError("EVIDENCE", `no se encontró un nombre libre en ${dir}`);
}

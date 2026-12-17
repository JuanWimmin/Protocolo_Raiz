/** Recorre el índice y vuelve a comprobar cada fila: sus enlaces y sus órdenes. */
import { spawn } from "node:child_process";
import { existsSync } from "node:fs";
import { join } from "node:path";
import { AcceptanceError, describeError } from "./errors.ts";
import { type Check, type EvidenceIndex, isUrl, type Row } from "./index-file.ts";
import { type Remote, request } from "./remote.ts";
import { shell } from "./render.ts";

/** Dónde está cada repositorio en esta máquina. */
export interface Checkouts {
  Protocolo_Raiz: string;
  "raiz-relayer": string | null;
}

export type Outcome = "ok" | "failed" | "pending" | "person";

export interface Result {
  id: string;
  outcome: Outcome;
  /** Lo que se comprobó o lo que falló, una línea por cosa. */
  notes: string[];
}

const COMMAND_TIMEOUT_MS = 10 * 60_000;

/** `in` empieza por el nombre del repositorio; lo que sigue es una carpeta suya. */
export function folderOf(check: Check, checkouts: Checkouts): string {
  const [repository, ...rest] = check.in.split("/");
  const base = checkouts[repository as keyof Checkouts];
  if (base === null) throw new AcceptanceError("USAGE", `la orden corre en ${repository}: falta decir dónde está con --relayer`);
  return join(base, ...rest);
}

/** Corre la orden sin shell: tiene que salir con 0 y escribir `output`. Devuelve su última línea; si falla, las últimas. */
export function run(check: Check, checkouts: Checkouts, timeoutMs = COMMAND_TIMEOUT_MS): Promise<string> {
  const cwd = folderOf(check, checkouts);
  const [program = "", ...args] = check.run;
  return new Promise((resolve, reject) => {
    const child = spawn(program, args, { cwd, stdio: ["ignore", "pipe", "pipe"], timeout: timeoutMs, killSignal: "SIGKILL" });
    let output = "";
    const keep = (chunk: Buffer): void => {
      output = (output + chunk.toString("utf8")).slice(-4_000);
    };
    child.stdout.on("data", keep);
    child.stderr.on("data", keep);
    child.on("error", (e) => reject(new AcceptanceError("CLAIM", `${shell(check.run)}: ${e.message}`)));
    child.on("close", (code, signal) => {
      const lines = output.trim().split(/\r?\n/);
      if (code !== 0) reject(new AcceptanceError("CLAIM", `${shell(check.run)} terminó con ${signal ?? `código ${code}`}: ${lines.slice(-5).join(" / ")}`));
      else if (check.output !== undefined && !output.includes(check.output)) reject(new AcceptanceError("CLAIM", `${shell(check.run)} no dijo "${check.output}": ${lines.slice(-5).join(" / ")}`));
      else resolve(check.output ?? lines.at(-1) ?? "");
    });
  });
}

/** El enlace lleva a algo: la ruta está en el repositorio o la URL responde. */
async function checkLink(to: string, root: string, remote: Remote): Promise<void> {
  if (!isUrl(to)) {
    if (!existsSync(join(root, to))) throw new AcceptanceError("CLAIM", `${to} no está en el repositorio`);
    return;
  }
  const response = await request(to, remote);
  await response.body?.cancel();
  if (!response.ok) throw new AcceptanceError("CLAIM", `${to} respondió ${response.status}`);
}

async function verifyRow(row: Row, checkouts: Checkouts, remote: Remote): Promise<Result> {
  if (row.pending !== undefined) return { id: row.id, outcome: "pending", notes: [row.pending.es] };
  const notes: string[] = [];
  let failed = false;
  for (const { to } of row.links) {
    try {
      await checkLink(to, checkouts.Protocolo_Raiz, remote);
    } catch (e) {
      failed = true;
      notes.push(describeError(e));
    }
  }
  for (const check of row.checks) {
    try {
      notes.push(await run(check, checkouts));
    } catch (e) {
      failed = true;
      notes.push(describeError(e));
    }
  }
  if (row.person !== undefined) notes.push(`lo comprueba una persona: ${row.person.es}`);
  if (notes.length === 0) notes.push(`${row.links.length} enlaces abren`);
  return { id: row.id, outcome: failed ? "failed" : row.person !== undefined && row.checks.length === 0 ? "person" : "ok", notes };
}

export async function verify(index: EvidenceIndex, checkouts: Checkouts, remote: Remote, progress: (result: Result) => void = () => {}): Promise<Result[]> {
  const results: Result[] = [];
  for (const row of index.deliverables.flatMap((deliverable) => deliverable.rows)) {
    const result = await verifyRow(row, checkouts, remote);
    progress(result);
    results.push(result);
  }
  return results;
}

export const OUTCOME_TEXT: Readonly<Record<Outcome, string>> = { ok: "bien", failed: "**FALLA**", pending: "pendiente", person: "persona (enlaces bien)" };

/** El resumen para la página del run. */
export function summary(results: readonly Result[]): string {
  const count = (outcome: Outcome): number => results.filter((result) => result.outcome === outcome).length;
  return [
    "## Evidencia del SOW 2",
    "",
    `${count("ok")} comprobadas, ${count("failed")} fallan, ${count("person")} las mira una persona, ${count("pending")} pendientes.`,
    "",
    "| Fila | Resultado | Detalle |",
    "|---|---|---|",
    ...results.map((result) => `| ${result.id} | ${OUTCOME_TEXT[result.outcome]} | ${result.notes.map((note) => note.replaceAll("|", "\\|").replaceAll("<", "&lt;")).join("<br>")} |`),
    "",
  ].join("\n");
}

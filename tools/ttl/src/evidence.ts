/**
 * La evidencia de una corrida de la CLI en testnet (la que deja ttl-testnet.yml y se archiva en
 * evidence/e4/ttl/): una carpeta con
 *
 *   plan/            la carpeta que escribió `plan` (plan.json, instructions.md y los tx-NNN.xdr);
 *   submit.json      el resultado de `submit` con ese plan;
 *   footprints.json  el informe de `footprints`, de las mismas entradas que el plan;
 *   REPORT.md        un resumen corto, que escribe `report` desde los tres anteriores.
 *
 * `verify` lo comprueba todo sin red: el plan cuadra consigo mismo (lo mismo que comprueba submit
 * antes de firmar), el resultado es de ese plan (su planHash, sus transacciones y sus entradas, y
 * un desenlace coherente con ellas), el informe de huellas tiene las mismas entradas que el plan y
 * cuadra consigo mismo, y REPORT.md es, byte a byte, el que sale de los tres. Con `--deployments`,
 * además, las entradas son las de ese archivo de despliegue.
 */
import { readdir, readFile, stat } from "node:fs/promises";
import { join } from "node:path";
import { compactJson } from "./canonical.ts";
import { readDeployments } from "./deployments.ts";
import { describeError, TtlError } from "./errors.ts";
import { writeNewFile } from "./files.ts";
import { FINDING_KINDS, FOOTPRINTS_SCHEMA, type FootprintsReport, type FunctionStatus, KEY_KINDS, type KeyKind } from "./footprints.ts";
import { ledgersToDays } from "./limits.ts";
import type { PlanDocument } from "./plan.ts";
import { loadPlan, SUBMIT_SCHEMA, type SubmitResult, type TxOutcome } from "./submit.ts";

export const REPORT_FILE = "REPORT.md";
const FILES = ["plan", "submit.json", "footprints.json", REPORT_FILE];

export interface Evidence {
  plan: PlanDocument;
  submit: SubmitResult;
  footprints: FootprintsReport;
}

async function kind(path: string): Promise<"file" | "dir" | undefined> {
  try {
    const s = await stat(path);
    return s.isDirectory() ? "dir" : "file";
  } catch {
    return undefined;
  }
}

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === "object" && v !== null && !Array.isArray(v);

async function readJson(dir: string, name: string): Promise<Record<string, unknown>> {
  let raw: unknown;
  try {
    raw = JSON.parse(await readFile(join(dir, name), "utf8"));
  } catch (e) {
    throw new TtlError("EVIDENCE", `${name}: ${e instanceof SyntaxError ? `no es JSON (${e.message})` : `no se puede leer (${describeError(e)})`}`);
  }
  if (!isObject(raw)) throw new TtlError("EVIDENCE", `${name}: no es un objeto JSON`);
  return raw;
}

/** Lee la carpeta: tiene que llevar los archivos de la evidencia y nada más (sin REPORT.md, para `report`). */
export async function readEvidence(dir: string, withReport: boolean): Promise<Evidence> {
  if ((await kind(dir)) !== "dir") throw new TtlError("EVIDENCE", `${dir} no existe o no es una carpeta`);
  const expected = withReport ? FILES : FILES.filter((f) => f !== REPORT_FILE);
  const names = await readdir(dir);
  const problems = [
    ...expected.filter((f) => !names.includes(f)).map((f) => `falta ${f}`),
    ...names.filter((f) => !expected.includes(f)).map((f) => (f === REPORT_FILE ? `ya hay un ${REPORT_FILE}: no se pisa` : `lleva ${f}, que no es de la evidencia`)),
  ];
  if (problems.length > 0) throw new TtlError(withReport ? "EVIDENCE" : names.includes(REPORT_FILE) ? "OUTPUT" : "EVIDENCE", `${dir}: ${problems.join("; ")}`);
  if ((await kind(join(dir, "plan"))) !== "dir") throw new TtlError("EVIDENCE", `${dir}: plan no es una carpeta`);
  const { plan } = await loadPlan(join(dir, "plan"));
  const submit = (await readJson(dir, "submit.json")) as unknown as SubmitResult;
  const footprints = (await readJson(dir, "footprints.json")) as unknown as FootprintsReport;
  return { plan, submit, footprints };
}

const ENTERED: readonly TxOutcome[] = ["applied", "applied-before", "failed", "failed-before"];
const OUTCOMES: readonly TxOutcome[] = ["applied", "applied-before", "failed", "failed-before", "rejected", "lost", "unknown", "not-sent"];

/** El resultado de submit, contra el plan: que sea suyo y que su desenlace cuadre con lo que dice. */
function checkSubmit(plan: PlanDocument, r: SubmitResult): string[] {
  const p: string[] = [];
  const at = "submit.json";
  if (r.schema !== SUBMIT_SCHEMA) p.push(`${at}: no es del esquema ${SUBMIT_SCHEMA}`);
  if (r.planHash !== plan.planHash) p.push(`${at}: es del plan ${String(r.planHash)} y plan/ es el ${plan.planHash} (planHash)`);
  if (compactJson(r.network) !== compactJson(plan.network)) p.push(`${at}: la red no es la del plan`);
  if (r.account !== plan.source.account) p.push(`${at}: lo pagó ${String(r.account)} y el plan, ${plan.source.account}`);
  if (r.target?.ledgers !== plan.target.ledgers) p.push(`${at}: el objetivo no es el del plan`);
  if (r.ledgers?.plan !== plan.ledger || r.ledgers.maxLedger !== plan.validity.maxLedger) p.push(`${at}: el ledger del plan o su maxLedger no son los del plan`);
  const txs = Array.isArray(r.transactions) ? r.transactions : [];
  if (txs.length !== plan.transactions.length) p.push(`${at}: lleva ${txs.length} transacciones y el plan, ${plan.transactions.length}`);
  plan.transactions.forEach((t, i) => {
    const x = txs[i];
    if (x === undefined) return;
    const differ = [
      x.file !== t.file ? "el archivo" : "",
      x.hash !== t.hash ? "el hash" : "",
      x.sequence !== t.sequence ? "la secuencia" : "",
      x.maxFee !== t.fee ? "la comisión máxima" : "",
    ].filter((d) => d !== "");
    if (differ.length > 0) p.push(`${at}: la transacción ${i + 1} (${t.file}) no es la del plan: ${differ.join(", ")}`);
    if (!OUTCOMES.includes(x.status)) p.push(`${at}: la transacción ${i + 1} tiene un estado que no existe (${String(x.status)})`);
    if (ENTERED.includes(x.status)) {
      if (!Number.isSafeInteger(x.ledger) || (x.ledger as number) >= plan.validity.maxLedger) p.push(`${at}: la transacción ${i + 1} entró y su ledger no es válido para el plan`);
      if (typeof x.feeCharged !== "string" || !/^\d+$/.test(x.feeCharged)) p.push(`${at}: la transacción ${i + 1} entró y no dice cuánto cobró`);
    }
  });
  const extended = plan.entries.filter((e) => e.transaction !== undefined);
  const entries = Array.isArray(r.entries) ? r.entries : [];
  const expected = extended.map((e) => compactJson([e.contract, e.class, e.args, e.key, e.transaction, e.liveUntilLedgerSeq ?? null, e.ttl ?? null]));
  const actual = entries.map((e) => compactJson([e.contract, e.class, e.args, e.key, e.transaction, e.liveUntilBefore ?? null, e.ttlBefore ?? null]));
  if (compactJson(expected) !== compactJson(actual)) p.push(`${at}: sus entradas no son las que extiende el plan (${actual.length} de ${expected.length}, o con otros datos)`);

  // El desenlace, como lo decide submit (un plan sin transacciones sale complete).
  const all = txs.every((t) => t.status === "applied" || t.status === "applied-before");
  const landed = txs.some((t) => [...ENTERED, "unknown"].includes(t.status));
  const allOk = entries.every((e) => e.ok === true);
  const coherent =
    r.outcome === "complete"
      ? all && allOk
      : r.outcome === "reread-mismatch"
        ? all && (!allOk || (Array.isArray(r.problems) && r.problems.length > 0))
        : r.outcome === "partial"
          ? !all && landed
          : r.outcome === "nothing-applied"
            ? !landed
            : false;
  if (!coherent) p.push(`${at}: dice ${String(r.outcome)} y sus transacciones y su relectura no dan eso`);
  return p;
}

/** El informe de huellas: de las mismas entradas que el plan y coherente consigo mismo. */
function checkFootprints(plan: PlanDocument, f: FootprintsReport): string[] {
  const p: string[] = [];
  const at = "footprints.json";
  if (f.schema !== FOOTPRINTS_SCHEMA) p.push(`${at}: no es del esquema ${FOOTPRINTS_SCHEMA}`);
  if (compactJson(f.network) !== compactJson(plan.network)) p.push(`${at}: la red no es la del plan`);
  if (compactJson(f.inputs) !== compactJson(plan.inputs)) p.push(`${at}: sus entradas (manifiesto, archivo de despliegue, listas) no son las del plan`);
  const functions = Array.isArray(f.functions) ? f.functions : [];
  const statuses: FunctionStatus[] = ["checked", "declared", "no-case", "unchecked"];
  const keys = new Map<KeyKind, Set<string>>(KEY_KINDS.map((k) => [k, new Set<string>()]));
  const all = new Set<string>();
  const findings: string[] = [];
  for (const fn of functions) {
    if (!statuses.includes(fn.status)) p.push(`${at}: ${fn.contract}.${fn.function} tiene un estado que no existe (${String(fn.status)})`);
    if ((fn.status === "checked") !== Array.isArray(fn.keys)) p.push(`${at}: ${fn.contract}.${fn.function} ${fn.status === "checked" ? "no lleva" : "lleva"} claves`);
    for (const k of fn.keys ?? []) {
      if (!KEY_KINDS.includes(k.kind)) p.push(`${at}: ${fn.contract}.${fn.function} tiene una clave de una clase que no existe (${String(k.kind)})`);
      keys.get(k.kind)?.add(k.key);
      all.add(k.key);
      if (FINDING_KINDS.includes(k.kind)) findings.push(compactJson([fn.contract, fn.function, k.key, k.kind]));
    }
  }
  const count = (s: FunctionStatus): number => functions.filter((x) => x.status === s).length;
  const totals = {
    functions: functions.length,
    checked: count("checked"),
    declared: count("declared"),
    noCase: count("no-case"),
    unchecked: count("unchecked"),
    keys: all.size,
    byKind: Object.fromEntries(KEY_KINDS.map((k) => [k, keys.get(k)?.size ?? 0])),
    findings: findings.length,
  };
  if (compactJson(totals) !== compactJson(f.totals)) p.push(`${at}: totals no cuadra con sus funciones y sus claves`);
  const listed = (Array.isArray(f.findings) ? f.findings : []).map((x) => compactJson([x.contract, x.function, x.key, x.kind]));
  if (compactJson(listed) !== compactJson(findings)) p.push(`${at}: findings no son las claves de sus funciones que son hallazgos`);
  const outcome = totals.findings > 0 || totals.noCase > 0 ? "findings" : totals.unchecked > 0 ? "incomplete" : "complete";
  if (f.outcome !== outcome) p.push(`${at}: outcome dice ${String(f.outcome)} y sus totales dan ${outcome}`);
  return p;
}

/** Todo lo que no cuadra entre los tres archivos (vacío si cuadran). */
export function checkEvidence(e: Evidence): string[] {
  const guard = (name: string, run: () => string[]): string[] => {
    try {
      return run();
    } catch (err) {
      return [`${name}: no tiene la forma de su esquema (${describeError(err)})`];
    }
  };
  return [...guard("submit.json", () => checkSubmit(e.plan, e.submit)), ...guard("footprints.json", () => checkFootprints(e.plan, e.footprints))];
}

// ── REPORT.md ────────────────────────────────────────────────────────────────

function xlm(stroops: bigint): string {
  const whole = stroops / 10_000_000n;
  const frac = (stroops % 10_000_000n).toString().padStart(7, "0");
  return `${whole},${frac}`;
}

const many = (n: number, one: string, more: string): string => `${n} ${n === 1 ? one : more}`;

const STATUS_TEXT: Record<FunctionStatus, string> = { checked: "comprobada", declared: "no se simula", "no-case": "sin caso", unchecked: "sin comprobar" };

/** El archivo de despliegue de un plan: `pocket` se despliega aparte y tiene el suyo. */
const deploymentsFile = (plan: PlanDocument): string => (plan.entries.some((x) => x.contract === "pocket") ? "deployments.pocket.json" : "deployments.json");

/** REPORT.md: siempre el mismo texto para los mismos tres archivos. */
export function renderReport(e: Evidence): string {
  const { plan, submit: r, footprints: f } = e;
  const days = (ledgers: number | undefined): string => (ledgers === undefined ? "—" : `${ledgers} (${ledgersToDays(ledgers, plan.limits)} días)`);
  const extended = r.entries.length;
  const reached = r.entries.filter((x) => x.ok === true).length;
  const file = deploymentsFile(plan);
  const lists = Object.entries(plan.inputs.lists)
    .sort(([a], [b]) => (a < b ? -1 : a > b ? 1 : 0))
    .map(([name, l]) => `, lista \`${name}\` \`${l.sha256}\``)
    .join("");
  const lines = [
    "# TTL de RAÍZ en testnet: plan, envío y huellas",
    "",
    "Lo escribe `node src/cli.ts report` (tools/ttl) con los archivos de esta carpeta, y lo comprueba sin red",
    `\`node src/cli.ts verify --dir <esta carpeta> --deployments <${file}>\`: el plan cuadra`,
    "consigo mismo, el resultado de `submit` es de ese plan, el informe de huellas tiene sus mismas",
    "entradas y este archivo sale de los tres.",
    "",
    `- Red: \`${plan.network.name}\` (\`${plan.network.passphrase}\`).`,
    `- Plan \`${plan.planHash}\`, leído en el ledger ${plan.ledger}: ${many(plan.transactions.length, "transacción", "transacciones")} para ${many(extended, "entrada", "entradas")}, ` +
      `hasta ${plan.target.days} días (${plan.target.ledgers} ledgers), ${plan.transactions.length === 1 ? "válida" : "válidas"} antes del ledger ${plan.validity.maxLedger}. ` +
      `Paga \`${plan.source.account}\`.`,
    extended === 0
      ? `- Envío: \`${r.outcome}\`, sin nada que enviar.`
      : `- Envío: \`${r.outcome}\`.${r.ledgers.reread === undefined ? "" : ` Relectura en el ledger ${r.ledgers.reread}:`} ${reached} de ${extended} entradas llegan al objetivo.`,
    `- Huellas, en el ledger ${f.ledger}: \`${f.outcome}\`; ${f.totals.functions} funciones: ${f.totals.checked} comprobadas, ${f.totals.declared} que no se simulan, ` +
      `${f.totals.unchecked} sin comprobar y ${f.totals.noCase} sin caso; ${f.totals.findings} hallazgos.`,
    `- Entradas (SHA-256 de su contenido): manifiesto \`${plan.inputs.manifest}\`, \`${file}\` \`${plan.inputs.deployments}\`${lists}.`,
    "",
    "## Transacciones",
    "",
  ];
  if (r.transactions.length === 0) {
    lines.push("El plan no tiene transacciones: no había nada por debajo del objetivo.", "");
    return `${[...lines, ...footprintLines(f)].join("\n")}\n`;
  }
  lines.push("| # | Hash | Estado | Ledger | Comisión máxima | Comisión cobrada | Resultado | Entradas |", "| --- | --- | --- | --- | --- | --- | --- | --- |");
  r.transactions.forEach((t, i) => {
    const entries = r.entries.filter((x) => x.transaction === i + 1).length;
    lines.push(`| ${i + 1} | ${t.hash} | ${t.status} | ${t.ledger ?? "—"} | ${t.maxFee} | ${t.feeCharged ?? "—"} | ${t.resultCode ?? "—"} | ${entries} |`);
  });
  const charged = r.transactions.reduce((sum, t) => sum + BigInt(t.feeCharged ?? "0"), 0n);
  const max = r.transactions.reduce((sum, t) => sum + BigInt(t.maxFee), 0n);
  lines.push("", `Comisiones en stroops. Cobrado en total: ${charged} stroops (${xlm(charged)} XLM), de un máximo de ${max}.`, "");

  lines.push(
    "## TTL antes y después",
    "",
    "Por clase, el TTL más bajo de sus entradas extendidas: antes, en el ledger del plan; después, en el de la relectura.",
    "",
    "| Clase | Entradas | TTL antes | TTL después | Llegan al objetivo |",
    "| --- | --- | --- | --- | --- |",
  );
  const groups = new Map<string, SubmitResult["entries"]>();
  for (const x of r.entries) {
    const name = `${x.contract} ${x.class}`;
    groups.set(name, [...(groups.get(name) ?? []), x]);
  }
  const lowest = (values: Array<number | undefined>): number | undefined => {
    const known = values.filter((v): v is number => v !== undefined);
    return known.length === values.length && known.length > 0 ? Math.min(...known) : undefined;
  };
  for (const [name, group] of groups) {
    lines.push(
      `| ${name} | ${group.length} | ${days(lowest(group.map((x) => x.ttlBefore)))} | ${days(lowest(group.map((x) => x.ttlAfter)))} | ` +
        `${group.filter((x) => x.ok === true).length} de ${group.length} |`,
    );
  }
  lines.push("");
  return `${[...lines, ...footprintLines(f)].join("\n")}\n`;
}

/** La sección de huellas: lo que no quedó comprobado y los hallazgos. */
function footprintLines(f: FootprintsReport): string[] {
  const lines = ["## Huellas", ""];
  const pending = f.functions.filter((x) => x.status === "unchecked" || x.status === "no-case");
  if (pending.length === 0) lines.push("Todas las funciones están comprobadas o tienen su razón para no simularse.");
  for (const x of pending) lines.push(`- \`${x.contract}.${x.function}\`: ${STATUS_TEXT[x.status]}: ${x.reason ?? ""}`);
  lines.push("");
  if (f.findings.length === 0) lines.push("Hallazgos: ninguno. Toda clave de RAÍZ de las huellas está en lo que la CLI enumera o tiene su razón.");
  else {
    lines.push(`Hallazgos: ${f.findings.length}.`, "");
    for (const x of f.findings) lines.push(`- \`${x.contract}.${x.function}\` → ${x.label}: ${x.problem}`);
  }
  return lines;
}

// ── Las órdenes ──────────────────────────────────────────────────────────────

/** `report`: comprueba la evidencia y escribe su REPORT.md, que no puede existir. */
export async function writeReport(dir: string): Promise<Evidence> {
  const e = await readEvidence(dir, false);
  const problems = checkEvidence(e);
  if (problems.length > 0) throw new TtlError("EVIDENCE", problems.join("\n"));
  await writeNewFile(join(dir, REPORT_FILE), renderReport(e));
  return e;
}

/** `verify`: sin carpeta, nada que verificar (`undefined`); con ella, todo tiene que cuadrar. */
export async function verifyEvidence(dir: string, deploymentsPath?: string): Promise<Evidence | undefined> {
  if ((await kind(dir)) === undefined) return undefined;
  const e = await readEvidence(dir, true);
  const problems = checkEvidence(e);
  const written = (await readFile(join(dir, REPORT_FILE), "utf8")).replace(/\r\n/g, "\n");
  if (written !== renderReport(e)) problems.push(`${REPORT_FILE}: no es el que sale de plan/, submit.json y footprints.json (se escribe con report)`);
  if (deploymentsPath !== undefined) {
    const { sha256 } = await readDeployments(deploymentsPath);
    if (sha256 !== e.plan.inputs.deployments) problems.push(`${deploymentsPath}: el plan se hizo con otro archivo de despliegue (su huella es ${e.plan.inputs.deployments} y la de este, ${sha256})`);
  }
  if (problems.length > 0) throw new TtlError("EVIDENCE", problems.join("\n"));
  return e;
}

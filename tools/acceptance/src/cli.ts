/**
 * Índice de evidencia de los SOW 2 y 3 (evidence/index.json).
 *
 *   node src/cli.ts render                      escribe EVIDENCE.md y EVIDENCE.en.md
 *   node src/cli.ts check                       sin red: el índice vale y las páginas están al día
 *   node src/cli.ts verify --relayer DIR        vuelve a comprobar cada fila
 *   node src/cli.ts run|release|claims|tx …     las comprobaciones contra GitHub y Horizon
 *
 * Salida: 0 bien; 1 algo no se cumple o no se pudo comprobar; 2 argumentos mal puestos.
 */
import { appendFileSync, existsSync, readFileSync, writeFileSync } from "node:fs";
import { join, resolve } from "node:path";
import { parseArgs } from "node:util";
import { AcceptanceError, describeError } from "./errors.ts";
import { type EvidenceIndex, isUrl, readIndex, repoLinkProblem } from "./index-file.ts";
import { checkClaims, checkRelease, checkRun, checkTransactions, type Remote } from "./remote.ts";
import { type Contracts, type Deployments, type Language, PAGES, render } from "./render.ts";
import { type Checkouts, folderOf, summary, verify } from "./verify.ts";

export const USAGE = `Índice de evidencia de los SOW 2 y 3 de RAÍZ (evidence/index.json).

Uso:
  node src/cli.ts render
  node src/cli.ts check   [--relayer DIR]
  node src/cli.ts verify  [--relayer DIR] [--allow-pending] [--summary ARCHIVO]
  node src/cli.ts run     --repo DUEÑO/REPO --id N --workflow ARCHIVO.yml --commit SHA [--job NOMBRE]…
  node src/cli.ts release --repo DUEÑO/REPO --tag TAG
  node src/cli.ts claims  --repo DUEÑO/REPO --tag TAG --commit SHA
  node src/cli.ts tx      HASH…

  render   Genera EVIDENCE.md y EVIDENCE.en.md del índice, de deployments.json y de
           deployments.pocket.json.
  check    Sin red: el índice tiene la forma de su esquema y todas las filas que pide el SOW, sus
           rutas y los archivos de sus órdenes existen, y las dos páginas son las que salen de él.
  verify   Comprueba los enlaces y corre las órdenes de cada fila. Una fila pendiente es un fallo,
           salvo con --allow-pending. --relayer es la copia de raiz-relayer, con sus tags.
  run      Un run de GitHub Actions está en verde, y es de ese workflow y de ese commit.
  release  Un Release está publicado, es inmutable y sus adjuntos tienen el SHA-256 que publica.
  claims   Su claims-report.json respalda cada afirmación del modelo de amenazas de ese commit.
  tx       Las transacciones se aplicaron en testnet.

  Con GH_TOKEN en el entorno, las peticiones a la API de GitHub van con ese token.

Salida: 0 bien; 1 algo no se cumple o no se pudo comprobar; 2 argumentos mal puestos.`;

export interface Io {
  out(line: string): void;
  err(line: string): void;
}

export interface CliDeps {
  root?: string;
  remote?: Remote;
}

const OPTIONS = {
  render: {},
  check: { relayer: { type: "string" } },
  verify: { relayer: { type: "string" }, "allow-pending": { type: "boolean" }, summary: { type: "string" } },
  run: { repo: { type: "string" }, id: { type: "string" }, workflow: { type: "string" }, commit: { type: "string" }, job: { type: "string", multiple: true } },
  release: { repo: { type: "string" }, tag: { type: "string" } },
  claims: { repo: { type: "string" }, tag: { type: "string" }, commit: { type: "string" } },
  tx: {},
} as const;

type Command = keyof typeof OPTIONS;
type Values = Record<string, string | boolean | string[] | undefined>;

const FORMS: Readonly<Record<string, RegExp>> = {
  repo: /^[\w-]+\/[\w-]+$/,
  id: /^[1-9]\d*$/,
  workflow: /^[\w-]+\.yml$/,
  commit: /^[0-9a-f]{40}$/,
  tag: /^v[\w.-]+$/,
};

function usage(message: string): never {
  throw new AcceptanceError("USAGE", message);
}

function required(values: Values, name: string): string {
  const value = values[name];
  if (typeof value !== "string" || value === "") return usage(`falta --${name}`);
  const form = FORMS[name];
  if (form !== undefined && !form.test(value)) return usage(`--${name} no tiene la forma esperada: "${value}"`);
  return value;
}

/** Los contratos de cada despliegue: los de v2 en el E2 (nada mientras `deployments.json` sea el de v1) y `pocket` en el D1. */
function deploymentsOf(root: string): Deployments {
  const read = <T>(name: string, schema: string): (T & { networkPassphrase: string }) | null => {
    const path = join(root, name);
    const file = existsSync(path) ? JSON.parse(readFileSync(path, "utf8")) : null;
    return file?.schema === schema ? file : null;
  };
  const v2 = read<{ contracts: Record<string, { id: string }> }>("deployments.json", "raiz-deployments/2");
  const pocket = read<{ id: string }>("deployments.pocket.json", "raiz-pocket-deployment/1");
  const found: Record<string, Contracts> = {};
  if (v2 !== null) found["E2"] = { passphrase: v2.networkPassphrase, ids: Object.entries(v2.contracts).map(([name, { id }]) => [name, id] as const) };
  if (pocket !== null) found["D1"] = { passphrase: pocket.networkPassphrase, ids: [["pocket", pocket.id]] };
  return found;
}

const pages = (root: string, index: EvidenceIndex): Array<[path: string, content: string]> =>
  (Object.keys(PAGES) as Language[]).map((language) => [PAGES[language], render(index, language, deploymentsOf(root))]);

/** Lo que se puede comprobar sin red. Devuelve lo que está mal. */
export function offline(root: string, checkouts: Checkouts): string[] {
  const index = readIndex(join(root, "evidence/index.json"));
  const problems: string[] = [];
  for (const row of index.deliverables.flatMap((deliverable) => deliverable.rows)) {
    for (const { to } of row.links) {
      const problem = isUrl(to) ? null : repoLinkProblem(root, to);
      if (problem !== null) problems.push(`${row.id}: ${problem}`);
    }
    for (const check of row.checks) {
      // Sin la copia del relayer, sus órdenes no se pueden mirar aquí: las corre verify.
      if (check.run[0] === "gh" || (check.in.startsWith("raiz-relayer") && checkouts["raiz-relayer"] === null)) continue;
      if (!existsSync(join(folderOf(check, checkouts), check.run[1] as string))) problems.push(`${row.id}: ${check.in}/${check.run[1]} no existe`);
    }
  }
  for (const [path, content] of pages(root, index)) {
    const current = existsSync(join(root, path)) ? readFileSync(join(root, path), "utf8").replaceAll("\r\n", "\n") : null;
    if (current !== content) problems.push(`${path} no es el que sale del índice: corre "node tools/acceptance/src/cli.ts render"`);
  }
  return problems;
}

async function dispatch(command: Command, values: Values, positionals: string[], io: Io, deps: CliDeps): Promise<number> {
  const root = deps.root ?? resolve(import.meta.dirname, "../../..");
  const remote = deps.remote ?? { fetch, token: process.env["GH_TOKEN"] };
  const relayer = typeof values["relayer"] === "string" ? resolve(values["relayer"]) : null;
  const checkouts: Checkouts = { Protocolo_Raiz: root, "raiz-relayer": relayer };
  if (command !== "tx" && positionals.length > 0) usage(`sobra "${positionals[0]}"`);

  switch (command) {
    case "render": {
      for (const [path, content] of pages(root, readIndex(join(root, "evidence/index.json")))) {
        writeFileSync(join(root, path), content);
        io.out(`escrito ${path}`);
      }
      return 0;
    }
    case "check": {
      const problems = offline(root, checkouts);
      for (const problem of problems) io.err(`  - ${problem}`);
      if (problems.length > 0) return 1;
      const rows = readIndex(join(root, "evidence/index.json")).deliverables.flatMap((deliverable) => deliverable.rows);
      io.out(`El índice de evidencia vale: ${rows.length} filas, ${rows.filter((row) => row.pending !== undefined).length} pendientes. Las páginas están al día.`);
      return 0;
    }
    case "verify": {
      const problems = offline(root, checkouts);
      for (const problem of problems) io.err(`  - ${problem}`);
      if (problems.length > 0) return 1;
      const results = await verify(readIndex(join(root, "evidence/index.json")), checkouts, remote, (result) => {
        io.out(`${result.id} ${result.outcome}`);
        for (const note of result.notes) io.out(`    ${note}`);
      });
      if (typeof values["summary"] === "string") appendFileSync(values["summary"], summary(results));
      const bad = results.filter(({ outcome }) => outcome === "failed" || (outcome === "pending" && values["allow-pending"] !== true));
      if (bad.length > 0) io.err(`No se cumplen o faltan: ${bad.map(({ id }) => id).join(", ")}`);
      return bad.length > 0 ? 1 : 0;
    }
    case "run": {
      const options = { repo: required(values, "repo"), id: required(values, "id"), workflow: required(values, "workflow"), commit: required(values, "commit") };
      io.out(await checkRun({ ...options, jobs: (values["job"] as string[] | undefined) ?? [] }, remote));
      return 0;
    }
    case "release":
      io.out(await checkRelease({ repo: required(values, "repo"), tag: required(values, "tag") }, remote));
      return 0;
    case "claims":
      io.out(await checkClaims({ repo: required(values, "repo"), tag: required(values, "tag"), commit: required(values, "commit") }, remote));
      return 0;
    case "tx": {
      if (positionals.length === 0) usage("falta el hash de la transacción");
      for (const hash of positionals) if (!/^[0-9a-f]{64}$/.test(hash)) usage(`no es el hash de una transacción: "${hash}"`);
      io.out(await checkTransactions(positionals, remote));
      return 0;
    }
  }
}

export async function main(argv: readonly string[], io: Io = { out: console.log, err: console.error }, deps: CliDeps = {}): Promise<number> {
  const [command, ...rest] = argv;
  if (command === "--help" || command === "-h" || command === "help") {
    io.out(USAGE);
    return 0;
  }
  try {
    if (command === undefined || !Object.hasOwn(OPTIONS, command)) usage(command === undefined ? "falta la orden" : `orden desconocida: ${command}`);
    let parsed: { values: Values; positionals: string[] };
    try {
      const { values, positionals } = parseArgs({ args: [...rest], options: OPTIONS[command as Command], strict: true, allowPositionals: true });
      parsed = { values: values as Values, positionals };
    } catch (e) {
      return usage(describeError(e));
    }
    return await dispatch(command as Command, parsed.values, parsed.positionals, io, deps);
  } catch (e) {
    if (!(e instanceof AcceptanceError)) {
      io.err(`error inesperado: ${describeError(e)}`);
      return 1;
    }
    io.err(`error (${e.code}): ${e.message}`);
    if (e.code !== "USAGE") return 1;
    io.err("");
    io.err(USAGE);
    return 2;
  }
}

if (import.meta.main) process.exitCode = await main(process.argv.slice(2));

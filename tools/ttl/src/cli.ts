/**
 * Línea de órdenes de la CLI de TTL (plan del SOW 2, 10.2). Formatos y ejemplos en el README.
 *
 *   node src/cli.ts check  --manifest M --deployments D [--list NOMBRE=ARCHIVO …] [--key-classes K] [--rpc-url URL] --threshold-days N
 *   node src/cli.ts plan   --manifest M --deployments D [--list NOMBRE=ARCHIVO …] [--key-classes K] [--rpc-url URL]
 *                          --source G… --target-days N [--inclusion-fee STROOPS] --out CARPETA
 *   node src/cli.ts submit --plan CARPETA --secret-env NOMBRE [--rpc-url URL] [--out ARCHIVO]
 *   node src/cli.ts footprints --manifest M --deployments D [--list NOMBRE=ARCHIVO …] [--key-classes K] [--rpc-url URL]
 *                          --source G… [--out ARCHIVO]
 *   node src/cli.ts fill   --manifest M --deployments D
 *   node src/cli.ts report --dir CARPETA
 *   node src/cli.ts verify --dir CARPETA [--deployments D]
 *
 * check, plan y footprints solo leen la red y simulan; fill, report y verify no la usan. submit es
 * lo único que firma y envía, y solo los XDR de un plan; la clave sale de una variable de entorno y
 * ninguna salida la muestra.
 */
import { parseArgs } from "node:util";
import { canonicalJson } from "./canonical.ts";
import { readDeployments } from "./deployments.ts";
import { describeError, TtlError } from "./errors.ts";
import { verifyEvidence, writeReport } from "./evidence.ts";
import { assertFileFree, writeNewFile } from "./files.ts";
import { fillManifest, readManifestText, writeManifestText } from "./fill.ts";
import { footprints, renderFootprints, type FootprintsOutcome } from "./footprints.ts";
import { ledgersToDays, daysToLedgers } from "./limits.ts";
import { createStellarNetwork, type TtlNetwork } from "./network.ts";
import { DEFAULT_INCLUSION_FEE, MAX_INCLUSION_FEE, plan } from "./plan.ts";
import { submit, writeResult, type SubmitOutcome } from "./submit.ts";
import { entryLabel, survey, type EntryState } from "./survey.ts";

/** Los códigos de salida. */
export const EXIT = {
  /** check: todo lo que debe vivir está por encima del umbral. plan: plan completo escrito. */
  OK: 0,
  /** check: algo que debe vivir está por debajo del umbral o archivado. footprints: algún hallazgo o una función sin caso. */
  BELOW_THRESHOLD: 1,
  /** Argumentos que faltan o no tienen la forma esperada. */
  USAGE: 2,
  /** plan: plan escrito, pero hay entradas que deben vivir archivadas y quedaron fuera. footprints: sin hallazgos, con funciones sin comprobar. */
  ARCHIVED: 3,
  /** Fallo: validación, red, simulación o escritura. No se escribió nada. submit: no entró nada del plan. */
  FAILURE: 4,
  /** submit: entró una parte del plan, o una entró y falló, o no se sabe si entró. */
  PARTIAL: 5,
  /** submit: entró todo el plan, pero la relectura no cuadra (o no se pudo hacer). */
  REREAD: 6,
} as const;

const FOOTPRINTS_EXIT: Record<FootprintsOutcome, number> = {
  complete: EXIT.OK,
  findings: EXIT.BELOW_THRESHOLD,
  incomplete: EXIT.ARCHIVED,
};

const SUBMIT_EXIT: Record<SubmitOutcome, number> = {
  complete: EXIT.OK,
  "reread-mismatch": EXIT.REREAD,
  partial: EXIT.PARTIAL,
  "nothing-applied": EXIT.FAILURE,
};

export const DEFAULT_RPC_URL = "https://soroban-testnet.stellar.org";

export const USAGE = `CLI de TTL de RAÍZ (tools/ttl/README.md).

Uso:
  node src/cli.ts check  --manifest M --deployments D [--list NOMBRE=ARCHIVO …] [--key-classes K]
                         [--rpc-url URL] --threshold-days N
  node src/cli.ts plan   --manifest M --deployments D [--list NOMBRE=ARCHIVO …] [--key-classes K]
                         [--rpc-url URL] --source G… --target-days N [--inclusion-fee STROOPS] --out CARPETA
  node src/cli.ts submit --plan CARPETA --secret-env NOMBRE [--rpc-url URL] [--out ARCHIVO]
  node src/cli.ts footprints --manifest M --deployments D [--list NOMBRE=ARCHIVO …] [--key-classes K]
                         [--rpc-url URL] --source G… [--out ARCHIVO]
  node src/cli.ts fill   --manifest M --deployments D
  node src/cli.ts report --dir CARPETA
  node src/cli.ts verify --dir CARPETA [--deployments D]

  check   Solo lee. Enumera las entradas del manifiesto, las valida contra la red y lista lo que
          debe vivir y tiene un TTL por debajo de N días, o está archivado.
  plan    Valida igual y escribe en CARPETA (que no existe o está vacía) plan.json,
          instructions.md y una transacción ExtendFootprintTTL sin firmar por archivo, que llevan
          al objetivo de N días lo que debe vivir. Todo o nada. Lo archivado queda fuera.
  submit  Comprueba el plan de CARPETA contra sí mismo y contra la red, firma sus XDR tal cual con
          la clave de la variable de entorno NOMBRE, los envía en orden, uno a uno, y relee. El
          resultado, en JSON, va por la salida y a ARCHIVO. Si se corta, se vuelve a correr igual.
  footprints  Valida igual, simula desde la cuenta G… (que tiene que existir) cada función pública de
          los contratos, con la lista de funciones de su Wasm en la cadena, y comprueba que cada
          clave de RAÍZ de sus huellas esté en lo enumerado o tenga su razón. El informe, en JSON,
          va a ARCHIVO (que no puede existir), entero o nada.
  fill    Tras el despliegue (npm run manifest:fill, o manifest:fill:pocket): copia al manifiesto M
          el ID y el hash del Wasm de cada contrato, y el ID del activo, desde D. Cambia solo esos
          valores. Sin red.
  report  Sin red. Comprueba la evidencia de CARPETA (plan/, submit.json y footprints.json, como
          evidence/e4/ttl/) y escribe su REPORT.md, que no puede existir.
  verify  Sin red. Comprueba la evidencia de CARPETA: el plan cuadra consigo mismo, el resultado
          es de ese plan, las huellas son de sus mismas entradas y REPORT.md sale de los tres; con
          --deployments, las entradas son las de D. Sin CARPETA, lo dice y sale con 0.

  --list           El archivo de cada lista del manifiesto (regla list), p. ej. credentials=creds.json.
  --key-classes    El inventario de claves de esos contratos: contracts/key-classes.json o, con pocket,
                   contracts/vectors/pocket/key-classes.json. El manifiesto tiene que tener
                   exactamente sus clases.
  --inclusion-fee  Comisión de inclusión por transacción, de ${DEFAULT_INCLUSION_FEE} (por defecto) a ${MAX_INCLUSION_FEE} stroops.
  --rpc-url        Por defecto, ${DEFAULT_RPC_URL}.

Salida: 0 bien; 1 check: algo por debajo del umbral o archivado; footprints: algún hallazgo o
una función sin caso; 2 argumentos mal puestos; 3 plan: escrito, pero hay archivadas que deben
vivir fuera de él; footprints: sin hallazgos, con funciones sin comprobar; 4 fallo (no se escribió
nada; submit: no entró nada del plan); 5 submit: entró una parte; 6 submit: entró todo y la
relectura no cuadra.`;

export interface Io {
  out(line: string): void;
  err(line: string): void;
}

/** Para los tests: la red real se cambia por la falsa, el entorno por uno propio y las esperas por nada. */
export interface CliDeps {
  createNetwork?: ((url: string) => TtlNetwork) | undefined;
  env?: Record<string, string | undefined> | undefined;
  sleep?: ((ms: number) => Promise<void>) | undefined;
}

export const REDACTED = "[secreto oculto]";

/** Una clave secreta de Stellar suelta: S y 55 caracteres en base32. */
const SECRET_PATTERN = /(?<![A-Z2-7])S[A-Z2-7]{55}(?![A-Z2-7])/g;

/** Tapa en cada línea de salida lo que parezca una clave secreta y la de la variable de submit. */
class Redactor {
  private readonly secrets = new Set<string>();

  add(secret: string): void {
    if (secret.length >= 8) this.secrets.add(secret);
  }

  apply(text: string): string {
    let out = text;
    for (const secret of this.secrets) out = out.split(secret).join(REDACTED);
    return out.replace(SECRET_PATTERN, REDACTED);
  }
}

const consoleIo: Io = {
  out: (line) => console.log(line),
  err: (line) => console.error(line),
};

const COMMON = {
  manifest: { type: "string" },
  deployments: { type: "string" },
  list: { type: "string", multiple: true },
  "key-classes": { type: "string" },
  "rpc-url": { type: "string" },
} as const;

const OPTIONS = {
  check: { ...COMMON, "threshold-days": { type: "string" } },
  plan: { ...COMMON, source: { type: "string" }, "target-days": { type: "string" }, "inclusion-fee": { type: "string" }, out: { type: "string" } },
  submit: { plan: { type: "string" }, "secret-env": { type: "string" }, "rpc-url": { type: "string" }, out: { type: "string" } },
  footprints: { ...COMMON, source: { type: "string" }, out: { type: "string" } },
  fill: { manifest: { type: "string" }, deployments: { type: "string" } },
  report: { dir: { type: "string" } },
  verify: { dir: { type: "string" }, deployments: { type: "string" } },
} as const;

type Command = keyof typeof OPTIONS;

function usage(message: string): never {
  throw new TtlError("USAGE", message);
}

function required(values: Record<string, unknown>, name: string): string {
  const value = values[name];
  if (typeof value !== "string" || value === "") usage(`falta --${name}`);
  return value;
}

function days(values: Record<string, unknown>, name: string, min: number): number {
  const text = required(values, name);
  const n = Number(text);
  if (!/^\d+$/.test(text) || !Number.isSafeInteger(n) || n < min) usage(`--${name} es un número entero de días, desde ${min}, y llegó "${text}"`);
  return n;
}

function optional(values: Record<string, unknown>, name: string): string | undefined {
  const value = values[name];
  if (value === undefined) return undefined;
  if (typeof value !== "string" || value === "") usage(`--${name} está vacío`);
  return value;
}

function inclusionFee(values: Record<string, unknown>): number | undefined {
  const text = optional(values, "inclusion-fee");
  if (text === undefined) return undefined;
  const n = Number(text);
  if (!/^\d+$/.test(text) || !Number.isSafeInteger(n) || n < DEFAULT_INCLUSION_FEE || n > MAX_INCLUSION_FEE) {
    usage(`--inclusion-fee va en stroops, de ${DEFAULT_INCLUSION_FEE} a ${MAX_INCLUSION_FEE}, y llegó "${text}"`);
  }
  return n;
}

function common(values: Record<string, unknown>) {
  return {
    manifestPath: required(values, "manifest"),
    deploymentsPath: required(values, "deployments"),
    lists: lists(values),
    keyClassesPath: optional(values, "key-classes"),
  };
}

function lists(values: Record<string, unknown>): Record<string, string> {
  const out: Record<string, string> = {};
  for (const item of (values["list"] as string[] | undefined) ?? []) {
    const match = /^([a-z][a-z0-9-]*)=(.+)$/.exec(item);
    if (match === null) usage(`--list va como NOMBRE=ARCHIVO y llegó "${item}"`);
    const [, name, path] = match as unknown as [string, string, string];
    if (Object.hasOwn(out, name)) usage(`--list ${name} está dos veces`);
    out[name] = path;
  }
  return out;
}

function rpcUrl(values: Record<string, unknown>): string {
  const text = (values["rpc-url"] as string | undefined) ?? DEFAULT_RPC_URL;
  let url: URL;
  try {
    url = new URL(text);
  } catch {
    return usage(`--rpc-url no es una URL: "${text}"`);
  }
  if (url.protocol !== "https:" && url.protocol !== "http:") usage("--rpc-url tiene que ser http o https");
  return text;
}

function plural(n: number, one: string, many: string): string {
  return `${n} ${n === 1 ? one : many}`;
}

/** Una línea por clase: cuántas viven, la más baja y lo que no cuenta. */
function classSummary(entries: EntryState[], ledgersPerDay: (ledgers: number) => string): string[] {
  const groups = new Map<string, EntryState[]>();
  for (const e of entries) {
    const name = `${e.contract} ${e.class}`;
    groups.set(name, [...(groups.get(name) ?? []), e]);
  }
  return [...groups].map(([name, group]) => {
    const live = group.filter((e) => e.mustLive && e.status === "live");
    const archived = group.filter((e) => e.mustLive && e.status === "archived").length;
    const absent = group.filter((e) => e.status === "absent").length;
    const outside = group.filter((e) => !e.mustLive && e.status !== "absent").length;
    let line = `${name}: ${plural(live.length, "entrada", "entradas")}`;
    if (live.length > 0) {
      const lowest = Math.min(...live.map((e) => e.ttl ?? 0));
      line += `, la más baja con ${lowest} ledgers (${ledgersPerDay(lowest)} días)`;
    }
    if (archived > 0) line += `; ${plural(archived, "archivada", "archivadas")}`;
    if (absent > 0) line += `; ${plural(absent, "ausente", "ausentes")} (optional)`;
    if (outside > 0) line += `; ${outside} fuera de su when`;
    return line;
  });
}

async function run(command: Command, values: Record<string, unknown>, io: Io, deps: CliDeps, redactor: Redactor): Promise<number> {
  switch (command) {
    case "check": {
      const inputs = common(values);
      const url = rpcUrl(values);
      const thresholdDays = days(values, "threshold-days", 0);
      const net = (deps.createNetwork ?? createStellarNetwork)(url);
      const s = await survey({ ...inputs, net });
      const threshold = daysToLedgers(thresholdDays, s.limits);
      const toDays = (ledgers: number): string => ledgersToDays(ledgers, s.limits);
      io.out(`Red "${s.manifest.networkPassphrase}", ledger ${s.latestLedger}: ${plural(s.entries.length, "entrada enumerada", "entradas enumeradas")}.`);
      for (const line of classSummary(s.entries, toDays)) io.out(`  ${line}`);
      const below = s.entries.filter((e) => e.mustLive && e.status === "live" && (e.ttl ?? 0) < threshold);
      const archived = s.entries.filter((e) => e.mustLive && e.status === "archived");
      const umbral = `umbral de ${thresholdDays} días (${threshold} ledgers)`;
      if (below.length === 0 && archived.length === 0) {
        io.out(`Todo lo que debe vivir está por encima del ${umbral}.`);
        return EXIT.OK;
      }
      if (below.length > 0) {
        io.err(`Por debajo del ${umbral}: ${below.length}`);
        for (const e of below) io.err(`  ${entryLabel(e)}: ${e.ttl} ledgers (${toDays(e.ttl ?? 0)} días)`);
      }
      if (archived.length > 0) {
        io.err(`Archivadas que deben vivir: ${archived.length}`);
        for (const e of archived) io.err(`  ${entryLabel(e)}: archivada, ${e.size ?? 0} B`);
      }
      return EXIT.BELOW_THRESHOLD;
    }
    case "plan": {
      const inputs = common(values);
      const url = rpcUrl(values);
      const options = {
        ...inputs,
        source: required(values, "source"),
        targetDays: days(values, "target-days", 1),
        inclusionFee: inclusionFee(values),
        out: required(values, "out"),
      };
      const net = (deps.createNetwork ?? createStellarNetwork)(url);
      const result = await plan({ ...options, net });
      const p = result.plan;
      io.out(
        `Plan escrito en ${result.out}: ${plural(p.totals.transactions, "transacción", "transacciones")} sin firmar para ` +
          `${plural(p.totals.extend, "entrada", "entradas")}, ${p.totals.transactions === 1 ? "válida" : "válidas"} antes del ledger ${p.validity.maxLedger}. planHash ${p.planHash}`,
      );
      io.out(`  ${p.totals.covered} ya llegan al objetivo, ${p.totals.absent} ausentes (optional), ${p.totals.outsideWhen} fuera de su when.`);
      if (result.archived.length === 0) return EXIT.OK;
      const n = result.archived.length;
      io.err(
        n === 1
          ? "1 entrada que debe vivir está archivada: queda fuera del plan, que no restaura:"
          : `${n} entradas que deben vivir están archivadas: quedan fuera del plan, que no restaura:`,
      );
      for (const e of result.archived) io.err(`  ${entryLabel(e)}: archivada, ${e.size ?? 0} B`);
      return EXIT.ARCHIVED;
    }
    case "submit":
      return runSubmit(values, io, deps, redactor);
    case "footprints": {
      const inputs = common(values);
      const url = rpcUrl(values);
      const source = required(values, "source");
      const out = optional(values, "out");
      if (out !== undefined) await assertFileFree(out);
      const net = (deps.createNetwork ?? createStellarNetwork)(url);
      const report = await footprints({ ...inputs, source, net });
      if (out !== undefined) await writeNewFile(out, canonicalJson(report));
      const lines = renderFootprints(report);
      for (const line of lines.out) io.out(line);
      for (const line of lines.err) io.err(line);
      if (out !== undefined) io.out(`Informe escrito en ${out}.`);
      return FOOTPRINTS_EXIT[report.outcome];
    }
    case "fill": {
      const manifestPath = required(values, "manifest");
      const deploymentsPath = required(values, "deployments");
      const text = await readManifestText(manifestPath);
      const { deployments } = await readDeployments(deploymentsPath);
      const filled = fillManifest(text, deployments);
      if (filled.changes.length === 0) {
        io.out(`${manifestPath} ya lleva los ID y los hashes de ${deploymentsPath}: nada que cambiar.`);
        return EXIT.OK;
      }
      await writeManifestText(manifestPath, filled.text);
      io.out(`${manifestPath}: ${plural(filled.changes.length, "valor copiado", "valores copiados")} de ${deploymentsPath}.`);
      for (const change of filled.changes) io.out(`  ${change.field}: ${change.from} → ${change.to}`);
      return EXIT.OK;
    }
    case "report": {
      const dir = required(values, "dir");
      const e = await writeReport(dir);
      io.out(`REPORT.md escrito en ${dir}: plan ${e.plan.planHash}, envío ${e.submit.outcome}, huellas ${e.footprints.outcome}.`);
      return EXIT.OK;
    }
    case "verify": {
      const dir = required(values, "dir");
      const deploymentsPath = optional(values, "deployments");
      const e = await verifyEvidence(dir, deploymentsPath);
      if (e === undefined) {
        io.out(`En ${dir} no hay evidencia de TTL todavía: nada que verificar.`);
        return EXIT.OK;
      }
      io.out(
        `Evidencia de TTL en ${dir}: el plan ${e.plan.planHash} cuadra consigo mismo; el resultado de submit (${e.submit.outcome}) es de ese plan; ` +
          `el informe de huellas (${e.footprints.outcome}) tiene sus mismas entradas; REPORT.md sale de los tres` +
          `${deploymentsPath === undefined ? "" : `; y las entradas son las de ${deploymentsPath}`}.`,
      );
      return EXIT.OK;
    }
  }
}

async function runSubmit(values: Record<string, unknown>, io: Io, deps: CliDeps, redactor: Redactor): Promise<number> {
  const planDir = required(values, "plan");
  const secretEnv = required(values, "secret-env");
  const out = optional(values, "out");
  const url = rpcUrl(values);
  if (!/^[A-Za-z_][A-Za-z0-9_]*$/.test(secretEnv)) usage(`--secret-env es el nombre de una variable de entorno (letras, cifras y _) y llegó "${secretEnv}"`);
  const raw = (deps.env ?? process.env)[secretEnv];
  const secret = raw?.trim() ?? "";
  if (secret === "") {
    usage(`la variable de entorno ${secretEnv} no está o está vacía: submit lee de ella la clave secreta de la cuenta que paga, nunca de un argumento ni de un archivo`);
  }
  redactor.add(raw as string);
  redactor.add(secret);
  const net = (deps.createNetwork ?? createStellarNetwork)(url);
  const report = await submit({ planDir, secret, secretEnv, net, log: (line) => io.err(line), sleep: deps.sleep });
  for (const e of report.errors) io.err(`error (${e.code}): ${e.message}`);
  // El resultado, entero y con la clave tapada si algo la hubiera repetido, a la salida y al archivo.
  const text = redactor.apply(canonicalJson(report.result));
  io.out(text.trimEnd());
  if (out !== undefined) {
    try {
      await writeResult(out, text);
      io.err(`Resultado escrito en ${out}.`);
    } catch (e) {
      io.err(`no se pudo escribir el resultado en ${out} (${describeError(e)}): queda solo en la salida`);
    }
  }
  return SUBMIT_EXIT[report.result.outcome];
}

export async function main(argv: readonly string[], console_: Io = consoleIo, deps: CliDeps = {}): Promise<number> {
  const redactor = new Redactor();
  const io: Io = { out: (line) => console_.out(redactor.apply(line)), err: (line) => console_.err(redactor.apply(line)) };
  const [command, ...rest] = argv;
  if (command === "--help" || command === "-h" || command === "help") {
    io.out(USAGE);
    return EXIT.OK;
  }
  try {
    if (command === undefined || !Object.hasOwn(OPTIONS, command)) usage(command === undefined ? "falta la orden" : `orden desconocida: ${command}`);
    let values: Record<string, unknown>;
    try {
      ({ values } = parseArgs({ args: [...rest], options: OPTIONS[command as Command], strict: true, allowPositionals: false }));
    } catch (e) {
      return usage((e as Error).message);
    }
    return await run(command as Command, values, io, deps, redactor);
  } catch (e) {
    if (e instanceof TtlError) {
      io.err(`error (${e.code}): ${e.message}`);
      if (e.code === "USAGE") {
        io.err("");
        io.err(USAGE);
        return EXIT.USAGE;
      }
      return EXIT.FAILURE;
    }
    io.err(`error inesperado: ${describeError(e)}`);
    return EXIT.FAILURE;
  }
}

if (import.meta.main) {
  process.exitCode = await main(process.argv.slice(2));
}

/**
 * Línea de órdenes de la CLI de TTL (plan del SOW 2, 10.2). Formatos y ejemplos en el README.
 *
 *   node src/cli.ts check --manifest M --deployments D [--list NOMBRE=ARCHIVO …] [--rpc-url URL] --threshold-days N
 *   node src/cli.ts plan  --manifest M --deployments D [--list NOMBRE=ARCHIVO …] [--rpc-url URL]
 *                         --source G… --target-days N --out CARPETA
 *
 * Solo lee la red y simula: no firma ni envía nada.
 */
import { parseArgs } from "node:util";
import { describeError, TtlError } from "./errors.ts";
import { ledgersToDays, daysToLedgers } from "./limits.ts";
import { createStellarNetwork, type TtlNetwork } from "./network.ts";
import { plan } from "./plan.ts";
import { entryLabel, survey, type EntryState } from "./survey.ts";

/** Los códigos de salida. */
export const EXIT = {
  /** check: todo lo que debe vivir está por encima del umbral. plan: plan completo escrito. */
  OK: 0,
  /** check: algo que debe vivir está por debajo del umbral o archivado. */
  BELOW_THRESHOLD: 1,
  /** Argumentos que faltan o no tienen la forma esperada. */
  USAGE: 2,
  /** plan: plan escrito, pero hay entradas que deben vivir archivadas y quedaron fuera. */
  ARCHIVED: 3,
  /** Fallo: validación, red, simulación o escritura. No se escribió nada. */
  FAILURE: 4,
} as const;

export const DEFAULT_RPC_URL = "https://soroban-testnet.stellar.org";

export const USAGE = `CLI de TTL de RAÍZ (tools/ttl/README.md).

Uso:
  node src/cli.ts check --manifest M --deployments D [--list NOMBRE=ARCHIVO …] [--rpc-url URL] --threshold-days N
  node src/cli.ts plan  --manifest M --deployments D [--list NOMBRE=ARCHIVO …] [--rpc-url URL]
                        --source G… --target-days N --out CARPETA

  check  Solo lee. Enumera las entradas del manifiesto, las valida contra la red y lista lo que
         debe vivir y tiene un TTL por debajo de N días, o está archivado.
  plan   Valida igual y escribe en CARPETA (que no existe o está vacía) plan.json,
         instructions.md y una transacción ExtendFootprintTTL sin firmar por archivo, que llevan
         al objetivo de N días lo que debe vivir. Todo o nada. Lo archivado queda fuera.

  --list   El archivo de cada lista del manifiesto (regla list), p. ej. credentials=creds.json.
  --rpc-url  Por defecto, ${DEFAULT_RPC_URL}.

Salida: 0 bien; 1 check: algo por debajo del umbral o archivado; 2 argumentos mal puestos;
3 plan: escrito, pero hay archivadas que deben vivir fuera de él; 4 fallo (no se escribió nada).`;

export interface Io {
  out(line: string): void;
  err(line: string): void;
}

/** Para los tests: la red real se cambia por la falsa. */
export interface CliDeps {
  createNetwork?: ((url: string) => TtlNetwork) | undefined;
}

const consoleIo: Io = {
  out: (line) => console.log(line),
  err: (line) => console.error(line),
};

const COMMON = {
  manifest: { type: "string" },
  deployments: { type: "string" },
  list: { type: "string", multiple: true },
  "rpc-url": { type: "string" },
} as const;

const OPTIONS = {
  check: { ...COMMON, "threshold-days": { type: "string" } },
  plan: { ...COMMON, source: { type: "string" }, "target-days": { type: "string" }, out: { type: "string" } },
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

async function run(command: Command, values: Record<string, unknown>, io: Io, deps: CliDeps): Promise<number> {
  const common = { manifestPath: required(values, "manifest"), deploymentsPath: required(values, "deployments"), lists: lists(values) };
  const url = rpcUrl(values);
  switch (command) {
    case "check": {
      const thresholdDays = days(values, "threshold-days", 0);
      const net = (deps.createNetwork ?? createStellarNetwork)(url);
      const s = await survey({ ...common, net });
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
      const options = { ...common, source: required(values, "source"), targetDays: days(values, "target-days", 1), out: required(values, "out") };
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
  }
}

export async function main(argv: readonly string[], io: Io = consoleIo, deps: CliDeps = {}): Promise<number> {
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
    return await run(command as Command, values, io, deps);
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

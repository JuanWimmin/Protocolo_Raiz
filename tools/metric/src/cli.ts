/**
 * Línea de órdenes de la métrica del aporte (docs/metric.md).
 *
 *   node src/cli.ts collect --rpc-url URL --deployments deployments.json --from-ledger A --to-ledger B --out DIR
 *   node src/cli.ts verify --dir DIR [--deployments deployments.json]
 *   node src/cli.ts compare --relayer-url URL --dir DIR [--deployments deployments.json]
 *
 * Salida: 0 bien (también `verify` sin métrica archivada); 1 la métrica no se
 * pudo calcular, no se sostiene o no coincide; 2 argumentos mal puestos.
 */
import { parseArgs } from "node:util";
import { collect } from "./collect.ts";
import { compareWithRelayer } from "./compare.ts";
import { NO_DATA } from "./definition.ts";
import { describeError, MetricError } from "./errors.ts";
import { createRelayerClient, type RelayerMetrics } from "./relayer.ts";
import { createStellarRpc, type MetricRpc } from "./rpc.ts";
import { verifyArchive } from "./verify.ts";

export const USAGE = `Métrica del aporte de RAÍZ (definición en docs/metric.md).

Uso:
  node src/cli.ts collect --rpc-url URL --deployments deployments.json --from-ledger A --to-ledger B --out DIR
  node src/cli.ts verify --dir DIR [--deployments deployments.json]
  node src/cli.ts compare --relayer-url URL --dir DIR [--deployments deployments.json]

  collect  Lee del RPC los eventos payment_v2 del Pool de deployments.json (esquema 2) en los
           ledgers [A, B], aplica la definición y escribe en DIR las páginas crudas y metric.json.
           Todo o nada. DIR no puede tener contenido (vale vacía o con solo .gitkeep). Falla si
           el RPC ya no conserva el ledger A o todavía no llegó al B.
  verify   Sin red. Recalcula la métrica desde las páginas archivadas en DIR y falla si no
           coincide con metric.json. Si DIR no existe, está vacía o solo tiene .gitkeep, lo dice
           y sale con 0.
  compare  Comprueba DIR como verify y pide al relayer GET /v1/metrics/contribution del mismo
           rango. Falla si los conteos difieren o si el relayer dice que su índice no está completo.

  Con --deployments, verify y compare exigen además que la métrica archivada sea del Pool
  (contracts.pool.id) y de la red (networkPassphrase) de ese deployments.json.

Salida: 0 bien; 1 la métrica no se pudo calcular, no se sostiene o no coincide; 2 argumentos mal puestos.`;

export interface Io {
  out(line: string): void;
  err(line: string): void;
}

/** Para los tests: la red real se cambia por las falsas. */
export interface CliDeps {
  createRpc?: ((url: string) => MetricRpc) | undefined;
  createRelayer?: ((url: string) => RelayerMetrics) | undefined;
}

const consoleIo: Io = {
  out: (line) => console.log(line),
  err: (line) => console.error(line),
};

const OPTIONS = {
  collect: {
    "rpc-url": { type: "string" },
    deployments: { type: "string" },
    "from-ledger": { type: "string" },
    "to-ledger": { type: "string" },
    out: { type: "string" },
  },
  verify: { dir: { type: "string" }, deployments: { type: "string" } },
  compare: { "relayer-url": { type: "string" }, dir: { type: "string" }, deployments: { type: "string" } },
} as const;

type Command = keyof typeof OPTIONS;

function usage(message: string): never {
  throw new MetricError("USAGE", message);
}

function required(values: Record<string, unknown>, name: string): string {
  const value = values[name];
  if (typeof value !== "string" || value === "") usage(`falta --${name}`);
  return value;
}

function optional(values: Record<string, unknown>, name: string): string | undefined {
  return values[name] === undefined ? undefined : required(values, name);
}

function ledger(values: Record<string, unknown>, name: string): number {
  const text = required(values, name);
  const n = Number(text);
  if (!/^[1-9]\d*$/.test(text) || !Number.isSafeInteger(n)) usage(`--${name} es un número de ledger (entero positivo) y llegó "${text}"`);
  return n;
}

function httpUrl(values: Record<string, unknown>, name: string): string {
  const text = required(values, name);
  let url: URL;
  try {
    url = new URL(text);
  } catch {
    return usage(`--${name} no es una URL: "${text}"`);
  }
  if (url.protocol !== "https:" && url.protocol !== "http:") usage(`--${name} tiene que ser http o https`);
  return text;
}

/** El cociente para leerlo: 6/7 → "0.857142… (85,71 %)". */
export function formatRatio(ratio: number | typeof NO_DATA): string {
  if (ratio === NO_DATA) return NO_DATA;
  return `${ratio} (${(ratio * 100).toFixed(2).replace(".", ",")} %)`;
}

async function run(command: Command, values: Record<string, unknown>, io: Io, deps: CliDeps): Promise<number> {
  switch (command) {
    case "collect": {
      const rpcUrl = httpUrl(values, "rpc-url");
      const options = {
        rpcUrl,
        deploymentsPath: required(values, "deployments"),
        fromLedger: ledger(values, "from-ledger"),
        toLedger: ledger(values, "to-ledger"),
        out: required(values, "out"),
      };
      const rpc = (deps.createRpc ?? createStellarRpc)(rpcUrl);
      const metric = await collect({ ...options, rpc });
      io.out(`Métrica archivada en ${options.out}`);
      io.out(`  red: ${metric.network} · Pool: ${metric.contract} · ledgers ${metric.fromLedger}–${metric.toLedger}`);
      io.out(`  pagos v2 (total): ${metric.total} · con el aporte encendido: ${metric.contributing} · cociente: ${formatRatio(metric.ratio)}`);
      io.out(
        `  el RPC conservaba desde el ledger ${metric.rpc.oldestLedger} (último: ${metric.rpc.latestLedger}) · ` +
          `${metric.pages.length} páginas · ${metric.events.served} eventos servidos (${metric.events.duplicates} repetidos)`,
      );
      return 0;
    }
    case "verify": {
      const dir = required(values, "dir");
      const deploymentsPath = optional(values, "deployments");
      const result = await verifyArchive(dir, { deploymentsPath });
      if (result.status === "absent") {
        io.out(`Aún no hay métrica archivada en ${dir}: nada que verificar.`);
        return 0;
      }
      if (result.status === "mismatch") {
        io.err(`La métrica archivada en ${dir} no se sostiene:`);
        for (const problem of result.problems) io.err(`  - ${problem}`);
        return 1;
      }
      const m = result.metric;
      io.out(
        `La métrica archivada en ${dir} coincide con el recálculo desde sus eventos crudos: ` +
          `${m.contributing} con el aporte encendido de ${m.total} pagos v2, cociente ${formatRatio(m.ratio)}, ` +
          `ledgers ${m.fromLedger}–${m.toLedger} del Pool ${m.contract} (${m.network}).`,
      );
      if (deploymentsPath !== undefined) io.out(`  Es del Pool y de la red de ${deploymentsPath}.`);
      return 0;
    }
    case "compare": {
      const relayerUrl = httpUrl(values, "relayer-url");
      const dir = required(values, "dir");
      const deploymentsPath = optional(values, "deployments");
      const relayer = (deps.createRelayer ?? createRelayerClient)(relayerUrl);
      const result = await compareWithRelayer(dir, relayer, { deploymentsPath });
      if (result.status === "archive-mismatch") {
        io.err(`La métrica archivada en ${dir} no se sostiene; no se compara con el relayer:`);
        for (const problem of result.problems) io.err(`  - ${problem}`);
        return 1;
      }
      if (result.status === "differs") {
        io.err(`El relayer no coincide con la métrica archivada en ${dir}:`);
        for (const problem of result.problems) io.err(`  - ${problem}`);
        return 1;
      }
      io.out(
        `El relayer coincide con la métrica archivada: ${result.metric.contributing} con el aporte encendido de ` +
          `${result.metric.total} pagos v2, ledgers ${result.metric.fromLedger}–${result.metric.toLedger}, índice completo.`,
      );
      return 0;
    }
  }
}

export async function main(argv: readonly string[], io: Io = consoleIo, deps: CliDeps = {}): Promise<number> {
  const [command, ...rest] = argv;
  if (command === "--help" || command === "-h" || command === "help") {
    io.out(USAGE);
    return 0;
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
    if (e instanceof MetricError) {
      io.err(`error (${e.code}): ${e.message}`);
      if (e.code === "USAGE") {
        io.err("");
        io.err(USAGE);
        return 2;
      }
      return 1;
    }
    io.err(`error inesperado: ${describeError(e)}`);
    return 1;
  }
}

if (import.meta.main) {
  process.exitCode = await main(process.argv.slice(2));
}

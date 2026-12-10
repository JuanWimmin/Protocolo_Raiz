/**
 * `compare`: el valor archivado contra el del relayer. Primero comprueba el
 * archivo como `verify`, con el mismo `deployments.json` si se da (no se
 * compara un valor que no se sostiene ni uno de otro Pool o de otra red);
 * después pide al relayer la métrica del mismo rango y falla si los conteos
 * difieren, si responde por otro rango o si dice que su índice no está completo.
 */
import type { MetricFile } from "./archive.ts";
import { MetricError } from "./errors.ts";
import type { RelayerContribution, RelayerMetrics } from "./relayer.ts";
import { verifyArchive, type VerifyOptions } from "./verify.ts";

export type CompareResult =
  | { status: "ok"; metric: MetricFile; relayer: RelayerContribution }
  | { status: "differs"; metric: MetricFile; relayer: RelayerContribution; problems: string[] }
  /** El archivo no se sostiene: no se llegó a preguntar al relayer. */
  | { status: "archive-mismatch"; problems: string[] };

export async function compareWithRelayer(dir: string, relayer: RelayerMetrics, options: VerifyOptions = {}): Promise<CompareResult> {
  const verified = await verifyArchive(dir, options);
  if (verified.status === "absent") throw new MetricError("ARCHIVE", `no hay métrica archivada en ${dir}: no hay nada que comparar`);
  if (verified.status === "mismatch") return { status: "archive-mismatch", problems: verified.problems };
  const { metric } = verified;
  const answer = await relayer.contribution(metric.fromLedger, metric.toLedger);
  const problems: string[] = [];
  if (answer.fromLedger !== metric.fromLedger || answer.toLedger !== metric.toLedger) {
    problems.push(`el relayer respondió por los ledgers ${answer.fromLedger}–${answer.toLedger} y se pidieron ${metric.fromLedger}–${metric.toLedger}`);
  }
  if (!answer.complete) problems.push("el relayer dice que su índice no está completo para ese rango (complete: false)");
  if (answer.total !== metric.total) problems.push(`total: el relayer dice ${answer.total} y el archivo, ${metric.total}`);
  if (answer.contributing !== metric.contributing) {
    problems.push(`encendidos: el relayer dice ${answer.contributing} y el archivo, ${metric.contributing}`);
  }
  return problems.length > 0 ? { status: "differs", metric, relayer: answer, problems } : { status: "ok", metric, relayer: answer };
}

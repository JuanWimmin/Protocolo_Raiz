/**
 * La cadena de páginas de `getEvents`: el filtro con el que se piden y la
 * comprobación de que, juntas, cubren el rango. La usan `verify`, sobre las
 * páginas archivadas, y `collect`, sobre las que va a escribir: así `collect`
 * no escribe una carpeta que `verify` rechazaría.
 */
import { isDeepStrictEqual } from "node:util";
import type { MetricFile } from "./archive.ts";
import { parsePosition, scannedThrough } from "./cursor.ts";
import { PAYMENT_V2, PAYMENT_V2_TOPIC } from "./payment-v2.ts";
import type { GetEventsRequest } from "./rpc.ts";

/** El filtro de cada petición: el Pool por ID de contrato y `payment_v2` como primer tema. */
export function eventFilters(pool: string): GetEventsRequest["filters"] {
  return [{ type: "contract", contractIds: [pool], topics: [[PAYMENT_V2_TOPIC, "**"]] }];
}

export function isLedgerNumber(n: unknown): n is number {
  return typeof n === "number" && Number.isSafeInteger(n) && n >= 1;
}

/** Una página tal como queda en el archivo: `{ request, response }` y su ruta. */
export interface PageRecord {
  file: string;
  request: Record<string, unknown>;
  response: Record<string, unknown>;
}

/**
 * ¿Cubren las páginas el rango, sin huecos y sin páginas de más? La primera
 * se pidió desde `desde`, cada una con el cursor de la anterior y todas con el
 * filtro del Pool y `payment_v2`; el RPC conservaba `desde` al servir la
 * primera; los cursores avanzan, y la última es la primera cuyo cursor recorrió
 * `hasta`. Devuelve los problemas; vacía si la cadena se sostiene.
 */
export function chainProblems(scope: Pick<MetricFile, "contract" | "fromLedger" | "toLedger">, pages: readonly PageRecord[]): string[] {
  const problems: string[] = [];
  const filters = eventFilters(scope.contract);
  let previousCursor: string | undefined;
  for (const [index, page] of pages.entries()) {
    const { request, response } = page;
    if (!isDeepStrictEqual(request.filters, filters)) problems.push(`${page.file}: la petición no lleva el filtro del Pool y ${PAYMENT_V2}`);
    if (index === 0) {
      if (request.startLedger !== scope.fromLedger || request.cursor !== undefined) {
        problems.push(`${page.file}: la primera página no se pidió desde el ledger ${scope.fromLedger}`);
      }
      if (!isLedgerNumber(response.oldestLedger) || response.oldestLedger > scope.fromLedger) {
        problems.push(`${page.file}: el RPC no conservaba el ledger ${scope.fromLedger} al servir la primera página`);
      }
    } else if (request.cursor !== previousCursor || request.startLedger !== undefined) {
      problems.push(`${page.file}: no se pidió con el cursor de la página anterior`);
    }
    if (!Array.isArray(response.events)) problems.push(`${page.file}: la respuesta no tiene lista de eventos`);
    const cursor = response.cursor;
    const position = typeof cursor === "string" ? parsePosition(cursor) : undefined;
    if (position === undefined) {
      problems.push(`${page.file}: la respuesta no tiene un cursor con la forma esperada`);
      return problems;
    }
    if (previousCursor !== undefined && (cursor as string) <= previousCursor) problems.push(`${page.file}: el cursor no avanza`);
    const reached = scannedThrough(position) >= scope.toLedger;
    const isLast = index === pages.length - 1;
    if (reached && !isLast) problems.push(`${page.file}: ya recorrió el ledger ${scope.toLedger}; las páginas siguientes sobran`);
    if (!reached && isLast) problems.push(`${page.file}: es la última y su cursor no llega al ledger ${scope.toLedger}: el rango no está entero`);
    previousCursor = cursor as string;
  }
  return problems;
}

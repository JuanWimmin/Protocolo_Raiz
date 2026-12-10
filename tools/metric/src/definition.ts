/**
 * La definición de la métrica (docs/metric.md, plan 9.5), como función pura.
 * La usan `collect`, al calcular, y `verify`, al recalcular desde el archivo:
 * es la única copia de la regla.
 *
 * Un evento entra en la métrica si, en este orden:
 *
 *  1. es de tipo `contract` (no de sistema ni de diagnóstico);
 *  2. lo emitió el Pool de `deployments.json`;
 *  3. su primer tema, decodificado, es el símbolo `payment_v2` (se compara el
 *     símbolo, no el texto base64; si no se puede leer, el cálculo falla);
 *  4. no viene marcado como de una llamada fallida (`inSuccessfulContractCall:
 *     false`, el campo que traían los RPC anteriores al 30.0.0);
 *  5. su ledger está en `[desde, hasta]`, los dos incluidos. Antes de mirarlo,
 *     el ledger se coteja con el de su id: si no coinciden, el cálculo falla.
 *
 * El que no cumple una de esas reglas queda contado por la primera que falla y
 * no entra. El que las cumple se decodifica con la forma de 4.2 (si no tiene
 * esa forma, el cálculo falla) y se deduplica por hash de transacción e índice
 * de evento: las copias idénticas cuentan una vez; dos eventos distintos con la
 * misma clave, o con el mismo id, hacen fallar el cálculo. No se filtra por
 * territorio: cuentan los pagos de todos los territorios del Pool.
 *
 * Encendido es `contribute = true`, también cuando `contribution = 0`. La
 * métrica es `encendidos / total`; con total 0 es "sin datos".
 */
import { MetricError } from "./errors.ts";
import { parsePosition } from "./cursor.ts";
import { decodePaymentV2, isPaymentV2Topic, type PaymentV2 } from "./payment-v2.ts";

export const NO_DATA = "sin datos";

export interface MetricScope {
  /** El Pool (C…). */
  contractId: string;
  fromLedger: number;
  toLedger: number;
}

/** Por qué un evento servido por el RPC no entra en la métrica. */
export interface Excluded {
  /** De tipo distinto de `contract`. */
  notContract: number;
  /** De otro contrato. */
  otherContract: number;
  /** Del Pool, pero con otro primer tema. */
  otherTopic: number;
  /** Marcado como de una llamada fallida. */
  failedCall: number;
  /** Fuera de `[desde, hasta]`. */
  outOfRange: number;
}

export interface MetricResult {
  total: number;
  contributing: number;
  /** `encendidos / total`, o "sin datos" con total 0. */
  ratio: number | typeof NO_DATA;
  /** Eventos servidos por el RPC, contados todos, también los repetidos. */
  served: number;
  /** Copias idénticas de un evento ya contado. */
  duplicates: number;
  excluded: Excluded;
}

export interface CountedEvent extends PaymentV2 {
  id: string;
  ledger: number;
  txHash: string;
  eventIndex: number;
}

const HEX64 = /^[0-9a-f]{64}$/i;

function where(raw: Record<string, unknown>, position: number): string {
  return typeof raw.id === "string" ? `el evento ${raw.id}` : `el evento número ${position + 1}`;
}

function malformed(raw: Record<string, unknown>, position: number, what: string): never {
  throw new MetricError("EVENT_SHAPE", `${where(raw, position)} ${what}`);
}

/** Las partes del evento que comparan dos copias: si difieren, no son el mismo evento. */
function fingerprint(raw: Record<string, unknown>): string {
  return JSON.stringify([raw.id, raw.ledger, raw.contractId, raw.type, raw.topic, raw.value]);
}

export function ratioOf(contributing: number, total: number): number | typeof NO_DATA {
  return total === 0 ? NO_DATA : contributing / total;
}

/**
 * Aplica la definición a los eventos tal como los sirvió el RPC, en el orden
 * en que llegaron (todas las páginas seguidas).
 */
export function computeMetric(events: Iterable<unknown>, scope: MetricScope): { result: MetricResult; counted: CountedEvent[] } {
  const excluded: Excluded = { notContract: 0, otherContract: 0, otherTopic: 0, failedCall: 0, outOfRange: 0 };
  const byKey = new Map<string, { fingerprint: string; event: CountedEvent }>();
  const keyById = new Map<string, string>();
  let served = 0;
  let duplicates = 0;

  for (const item of events) {
    const position = served;
    served += 1;
    if (typeof item !== "object" || item === null || Array.isArray(item)) {
      throw new MetricError("EVENT_SHAPE", `el evento número ${position + 1} no es un objeto`);
    }
    const raw = item as Record<string, unknown>;
    if (typeof raw.type !== "string") malformed(raw, position, "no trae su tipo");
    if (raw.type !== "contract") {
      excluded.notContract += 1;
      continue;
    }
    if (typeof raw.contractId !== "string") malformed(raw, position, "no trae su contrato");
    if (raw.contractId !== scope.contractId) {
      excluded.otherContract += 1;
      continue;
    }
    const topic = raw.topic;
    if (!Array.isArray(topic) || topic.length === 0 || !topic.every((t): t is string => typeof t === "string")) {
      malformed(raw, position, "no trae sus temas en XDR base64");
    }
    let isPayment: boolean;
    try {
      isPayment = isPaymentV2Topic(topic[0] as string);
    } catch (e) {
      if (e instanceof MetricError) malformed(raw, position, `no se puede leer: ${e.message}`);
      throw e;
    }
    if (!isPayment) {
      excluded.otherTopic += 1;
      continue;
    }
    if (raw.inSuccessfulContractCall !== undefined && typeof raw.inSuccessfulContractCall !== "boolean") {
      malformed(raw, position, "trae inSuccessfulContractCall y no es un booleano");
    }
    if (raw.inSuccessfulContractCall === false) {
      excluded.failedCall += 1;
      continue;
    }
    if (typeof raw.ledger !== "number" || !Number.isSafeInteger(raw.ledger) || raw.ledger < 1) {
      malformed(raw, position, "no trae su ledger");
    }
    // El rango se decide por el ledger, así que antes se coteja con el de su id:
    // un evento incoherente no se descarta en silencio como fuera de rango.
    const id = raw.id;
    const at = typeof id === "string" ? parsePosition(id) : undefined;
    if (at === undefined || at.endOfLedger) malformed(raw, position, "no trae un id con la forma <19 dígitos>-<10 dígitos>");
    if (at.ledger !== raw.ledger) malformed(raw, position, `dice estar en el ledger ${raw.ledger} y su id apunta al ${at.ledger}`);
    if (raw.ledger < scope.fromLedger || raw.ledger > scope.toLedger) {
      excluded.outOfRange += 1;
      continue;
    }

    // Entra en la métrica: tiene que poder leerse entero.
    if (typeof raw.txHash !== "string" || !HEX64.test(raw.txHash)) malformed(raw, position, "no trae el hash de su transacción");
    if (typeof raw.value !== "string") malformed(raw, position, "no trae sus datos en XDR base64");
    let payment: PaymentV2;
    try {
      payment = decodePaymentV2(topic, raw.value);
    } catch (e) {
      if (e instanceof MetricError) malformed(raw, position, `no tiene la forma de payment_v2 (4.2): ${e.message}`);
      throw e;
    }

    const txHash = raw.txHash.toLowerCase();
    const key = `${txHash}:${at.eventIndex}`;
    const print = fingerprint(raw);
    const seen = byKey.get(key);
    if (seen !== undefined) {
      if (seen.fingerprint !== print) {
        throw new MetricError(
          "EVENT_CONFLICT",
          `el RPC sirvió dos eventos distintos con la transacción ${txHash} y el índice ${at.eventIndex}: ${seen.event.id} y ${id as string}`,
        );
      }
      duplicates += 1;
      continue;
    }
    const otherKey = keyById.get(id as string);
    if (otherKey !== undefined && otherKey !== key) {
      throw new MetricError("EVENT_CONFLICT", `el RPC sirvió dos eventos distintos con el mismo id ${id as string}`);
    }
    keyById.set(id as string, key);
    byKey.set(key, {
      fingerprint: print,
      event: { ...payment, id: id as string, ledger: raw.ledger, txHash, eventIndex: at.eventIndex },
    });
  }

  const counted = [...byKey.values()].map((entry) => entry.event);
  const total = counted.length;
  const contributing = counted.filter((event) => event.contribute).length;
  return {
    result: { total, contributing, ratio: ratioOf(contributing, total), served, duplicates, excluded },
    counted,
  };
}

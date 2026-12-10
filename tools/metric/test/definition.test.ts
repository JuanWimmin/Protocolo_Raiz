import { xdr } from "@stellar/stellar-sdk";
import { describe, expect, it } from "vitest";
import { computeMetric, NO_DATA } from "../src/definition.ts";
import { MetricError } from "../src/errors.ts";
import { PAYMENT_V2_TOPIC } from "../src/payment-v2.ts";
import { type ChainEvent, idOf, toRawEvent, txHashFor } from "./helpers/fake-rpc.ts";
import { OTHER_CONTRACT, otherPoolEvent, payment, POOL, withField } from "./helpers/scenario.ts";
import { eventVectors } from "./helpers/vectors.ts";

const scope = { contractId: POOL, fromLedger: 100, toLedger: 200 };
const raw = (events: ChainEvent[]) => events.map(toRawEvent);

function metricError(fn: () => unknown): MetricError {
  try {
    fn();
  } catch (e) {
    expect(e).toBeInstanceOf(MetricError);
    return e as MetricError;
  }
  throw new Error("se esperaba que el cálculo fallara");
}

describe("la definición", () => {
  it("cuenta el total y los encendidos de los cinco casos de los vectores", () => {
    const events = raw([
      payment("contribution-off", 110, 1),
      payment("contribution-on", 120, 1),
      payment("rounds-to-zero", 130, 1),
      payment("first-contribution", 140, 1),
      payment("default", 150, 1),
    ]);
    const { result, counted } = computeMetric(events, scope);
    expect(result).toMatchObject({ total: 5, contributing: 4, ratio: 4 / 5, served: 5, duplicates: 0 });
    expect(counted.map((e) => e.contribute)).toEqual([false, true, true, true, true]);
  });

  it("un aporte que redondea a 0 con la bandera encendida cuenta como encendido", () => {
    const { result, counted } = computeMetric(raw([payment("rounds-to-zero", 150, 1)]), scope);
    expect(counted[0]?.contribution).toBe("0");
    expect(result).toMatchObject({ total: 1, contributing: 1, ratio: 1 });
  });

  it("con total 0 la métrica es \"sin datos\", también si llegaron eventos que no entran", () => {
    expect(computeMetric([], scope).result).toMatchObject({ total: 0, contributing: 0, ratio: NO_DATA });
    const onlyExcluded = raw([payment("contribution-on", 250, 1), otherPoolEvent("territory_registered", 150, 1)]);
    expect(computeMetric(onlyExcluded, scope).result).toMatchObject({ total: 0, contributing: 0, ratio: NO_DATA, served: 2 });
    expect(NO_DATA).toBe("sin datos");
  });

  it("deduplica por hash de transacción e índice de evento: una copia idéntica cuenta una vez", () => {
    const first = payment("contribution-on", 120, 1);
    const events = raw([first, payment("contribution-off", 130, 1), first]);
    const { result } = computeMetric(events, scope);
    expect(result).toMatchObject({ total: 2, contributing: 1, served: 3, duplicates: 1 });
  });

  it("dos eventos de la misma transacción con distinto índice son dos pagos", () => {
    const txHash = txHashFor("dos-pagos-en-una-transaccion");
    const events = raw([payment("contribution-on", 120, 1, { txHash, index: 2 }), payment("contribution-off", 120, 1, { txHash, index: 5 })]);
    expect(computeMetric(events, scope).result).toMatchObject({ total: 2, contributing: 1, duplicates: 0 });
  });

  it("la clave no distingue mayúsculas en el hash", () => {
    const event = payment("contribution-on", 120, 1);
    const upper = { ...toRawEvent(event), txHash: event.txHash.toUpperCase() };
    expect(computeMetric([toRawEvent(event), upper], scope).result).toMatchObject({ total: 1, duplicates: 1 });
  });

  it("dos eventos distintos con la misma transacción e índice hacen fallar el cálculo", () => {
    const event = payment("contribution-on", 120, 1);
    const changed = { ...event, value: withField(event.value, "contribute", false) };
    const error = metricError(() => computeMetric(raw([event, changed]), scope));
    expect(error.code).toBe("EVENT_CONFLICT");
  });

  it("dos eventos distintos con el mismo id hacen fallar el cálculo", () => {
    const event = payment("contribution-on", 120, 1);
    const other = { ...toRawEvent(event), txHash: txHashFor("otra") };
    expect(metricError(() => computeMetric([toRawEvent(event), other], scope)).code).toBe("EVENT_CONFLICT");
  });

  it("no cuentan los eventos de otro contrato ni los del Pool con otro tema 0", () => {
    const poolEvents: ChainEvent[] = eventVectors.events
      .filter((e) => e.contract === "pool" && e.event.name !== "payment_v2")
      .map((e, i) => otherPoolEvent(e.event.name, 150, i + 10));
    const events = raw([
      ...poolEvents,
      payment("contribution-on", 150, 1, { contractId: OTHER_CONTRACT }),
      payment("contribution-on", 160, 2),
    ]);
    const { result } = computeMetric(events, scope);
    expect(poolEvents.length).toBeGreaterThanOrEqual(6);
    expect(result.total).toBe(1);
    expect(result.excluded).toEqual({ notContract: 0, otherContract: 1, otherTopic: poolEvents.length, failedCall: 0, outOfRange: 0 });
  });

  it("los eventos de Governance y del Treasury de los vectores, servidos como del Pool, tampoco son pagos", () => {
    const foreign = eventVectors.events
      .filter((e) => e.contract !== "pool")
      .map((e, i) => ({ ...toRawEvent(payment("contribution-on", 150, i + 1)), topic: e.event.topics.map((t) => t.xdr), value: e.event.data.xdr }));
    expect(computeMetric(foreign, scope).result).toMatchObject({ total: 0, ratio: NO_DATA });
  });

  it("no cuenta un evento de una transacción fallida ni uno de diagnóstico", () => {
    const events = raw([
      payment("contribution-on", 150, 1, { inSuccessfulContractCall: false }),
      payment("contribution-on", 151, 1, { type: "diagnostic", inSuccessfulContractCall: false }),
      payment("contribution-on", 152, 1, { type: "system" }),
      payment("contribution-off", 153, 1, { inSuccessfulContractCall: true }),
    ]);
    const { result } = computeMetric(events, scope);
    expect(result).toMatchObject({ total: 1, contributing: 0 });
    expect(result.excluded).toMatchObject({ failedCall: 1, notContract: 2 });
  });

  it("el rango incluye sus dos extremos y nada más", () => {
    const events = raw([
      payment("contribution-on", 99, 1),
      payment("contribution-on", 100, 1),
      payment("contribution-off", 200, 1),
      payment("contribution-on", 201, 1),
    ]);
    const { result, counted } = computeMetric(events, scope);
    expect(counted.map((e) => e.ledger)).toEqual([100, 200]);
    expect(result).toMatchObject({ total: 2, contributing: 1 });
    expect(result.excluded.outOfRange).toBe(2);
  });

  it("un payment_v2 del Pool con otra forma hace fallar el cálculo, no se descarta en silencio", () => {
    const event = payment("contribution-on", 150, 1);
    const broken = { ...toRawEvent(event), topic: event.topic.slice(0, 2) };
    expect(metricError(() => computeMetric([broken], scope)).code).toBe("EVENT_SHAPE");
  });

  it("un evento que entra sin id coherente con su ledger hace fallar el cálculo", () => {
    const event = toRawEvent(payment("contribution-on", 150, 1));
    expect(metricError(() => computeMetric([{ ...event, ledger: 151 }], scope)).code).toBe("EVENT_SHAPE");
    expect(metricError(() => computeMetric([{ ...event, id: "1-2" }], scope)).code).toBe("EVENT_SHAPE");
    expect(metricError(() => computeMetric([{ ...event, txHash: "abc" }], scope)).code).toBe("EVENT_SHAPE");
  });

  it("coteja el ledger con el id antes de decidir el rango: un evento incoherente hace fallar el cálculo, no se descarta en silencio", () => {
    // El id apunta al ledger 150, dentro del rango 100–200; el campo ledger dice 250, fuera.
    const event = toRawEvent(payment("contribution-on", 150, 1));
    const outside = metricError(() => computeMetric([{ ...event, ledger: 250 }], scope));
    expect(outside.code).toBe("EVENT_SHAPE");
    expect(outside.message).toContain("dice estar en el ledger 250 y su id apunta al 150");
    // Fuera del rango y con un id que no se puede leer: tampoco se descarta en silencio.
    expect(metricError(() => computeMetric([{ ...event, ledger: 250, id: "1-2" }], scope)).code).toBe("EVENT_SHAPE");
  });

  it("compara el primer tema como símbolo decodificado, no como texto base64", () => {
    const chainEvent = payment("contribution-on", 150, 1);
    const event = toRawEvent(chainEvent);
    const rest = chainEvent.topic.slice(1);
    // El mismo ScVal sin el relleno "=": el XDR es el mismo símbolo payment_v2.
    const unpadded = PAYMENT_V2_TOPIC.replace(/=+$/, "");
    expect(unpadded).not.toBe(PAYMENT_V2_TOPIC);
    const { result } = computeMetric([{ ...event, topic: [unpadded, ...rest] }], scope);
    expect(result).toMatchObject({ total: 1, contributing: 1, excluded: { otherTopic: 0 } });
    // Un primer tema del Pool que no se puede leer hace fallar el cálculo.
    const unreadable = { ...event, topic: [PAYMENT_V2_TOPIC.slice(0, 8), ...rest] };
    expect(metricError(() => computeMetric([unreadable], scope)).code).toBe("EVENT_SHAPE");
    // El texto "payment_v2" como cadena, no como símbolo, es otro tema.
    const asString = { ...event, topic: [xdr.ScVal.scvString("payment_v2").toXdr("base64"), ...rest] };
    expect(computeMetric([asString], scope).result).toMatchObject({ total: 0, excluded: { otherTopic: 1 } });
  });

  it("cuenta los pagos de todos los territorios del Pool, sin filtrar por territorio", () => {
    const first = payment("contribution-on", 150, 1);
    const otherTerritory = xdr.ScVal.scvBytes(Buffer.alloc(32, 7)).toXdr("base64");
    const second = payment("contribution-off", 160, 1, { topic: [first.topic[0] as string, otherTerritory, first.topic[2] as string] });
    const { result, counted } = computeMetric(raw([first, second]), scope);
    expect(new Set(counted.map((e) => e.territory)).size).toBe(2);
    expect(result).toMatchObject({ total: 2, contributing: 1 });
  });

  it("el índice del evento sale de los 10 últimos dígitos del id", () => {
    const event = payment("contribution-on", 150, 7, { index: 42 });
    expect(idOf(event).endsWith("-0000000042")).toBe(true);
    expect(computeMetric(raw([event]), scope).counted[0]?.eventIndex).toBe(42);
  });
});

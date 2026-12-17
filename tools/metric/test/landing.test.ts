import { existsSync, readFileSync } from "node:fs";
import { describe, expect, it } from "vitest";

/**
 * El panel de la métrica en la landing (plan 9.5, D2). La página no tiene paso de compilación: sus
 * dos funciones puras van entre las marcas `metrica:inicio` y `metrica:fin` de `landing/index.html`,
 * y aquí se ejecutan tal como están publicadas.
 */
interface Tramo { desde: number; hasta: number }
interface Texto { cifra: string; detalle: string; etiqueta: string; vivo: boolean }
interface Panel {
  TRAMO_MAXIMO: number;
  tramoAporte(desde: number, hasta: number, leidoHasta: unknown): Tramo | null;
  textoAporte(respuesta: unknown): Texto | null;
}

const html = readFileSync(new URL("../../../landing/index.html", import.meta.url), "utf8");

/** El rango que declara la página: `desde` 0, sin declarar; `hasta` 0, hasta donde llegue el índice. */
function declarado(): Tramo {
  const found = /var METRICA = \{ relayer: 'https:\/\/[a-z0-9.-]+', desde: (\d+), hasta: (\d+) \};/.exec(html);
  if (!found) throw new Error("landing/index.html no declara METRICA con relayer, desde y hasta");
  return { desde: Number(found[1]), hasta: Number(found[2]) };
}

function panel(): Panel {
  const found = /\/\* metrica:inicio[^*]*\*\/([\s\S]*?)\/\* metrica:fin \*\//.exec(html);
  if (!found?.[1]) throw new Error("landing/index.html no tiene las marcas metrica:inicio y metrica:fin");
  return new Function(`"use strict";${found[1]}\nreturn { TRAMO_MAXIMO, tramoAporte, textoAporte };`)() as Panel;
}

/** La respuesta de ejemplo de `docs/api.md` del relayer 0.5.0. */
const COMPLETA = {
  ok: true,
  contractId: "CCLFMQ4G…",
  fromLedger: 6034000,
  toLedger: 6155229,
  total: 25,
  contributeOn: 20,
  ratio: 0.8,
  noData: false,
  complete: true,
  incompleteReasons: [] as string[],
  source: { startLedger: 6030000, lastLedger: 6155300, updatedAt: 1796799796 },
  gaps: [],
  gapCount: 0,
};

describe("el panel del aporte en la landing", () => {
  it("con el índice completo enseña la proporción, los dos conteos y el rango", () => {
    expect(panel().textoAporte(COMPLETA)).toEqual({
      cifra: "80 %",
      detalle: "20 de 25 pagos con el aporte encendido. Ledgers 6.034.000 a 6.155.229, índice completo.",
      etiqueta: "en vivo",
      vivo: true,
    });
  });

  it("no redondea hacia arriba: 999 de 1000 no es el 100 %", () => {
    expect(panel().textoAporte({ ...COMPLETA, total: 1000, contributeOn: 999 })?.cifra).toBe("99,9 %");
    expect(panel().textoAporte({ ...COMPLETA, total: 3000, contributeOn: 2999 })?.cifra).toBe("99,9 %");
    expect(panel().textoAporte({ ...COMPLETA, total: 3, contributeOn: 3 })?.cifra).toBe("100 %");
  });

  it("sin pagos dice «Sin datos», no 0 %", () => {
    const texto = panel().textoAporte({ ...COMPLETA, total: 0, contributeOn: 0, ratio: null, noData: true });
    expect(texto?.cifra).toBe("Sin datos");
    expect(texto?.detalle).not.toContain("%");
  });

  it("un solo pago va en singular", () => {
    expect(panel().textoAporte({ ...COMPLETA, total: 1, contributeOn: 1 })?.detalle).toContain("1 de 1 pago con");
  });

  it("con el índice incompleto no enseña los conteos y dice por qué", () => {
    const texto = panel().textoAporte({ ...COMPLETA, complete: false, incompleteReasons: ["not_read_through", "gaps", "una_causa_nueva"] });
    expect(texto).toMatchObject({ cifra: "Sin métrica por ahora", etiqueta: "índice incompleto", vivo: false });
    expect(texto?.detalle).toContain("aún no ha leído hasta el último ledger; hay ledgers que no pudo leer.");
    expect(texto?.detalle).not.toMatch(/\b(20|25)\b/);
  });

  it("una respuesta con otra forma no se enseña", () => {
    const { contributeOn, ...sinEncendidos } = COMPLETA;
    for (const rara of [null, {}, { ...COMPLETA, ok: false }, { ...sinEncendidos, contributing: contributeOn },
      { ...COMPLETA, contributeOn: 26 }, { ...COMPLETA, total: "25" }, { ...COMPLETA, complete: undefined }]) {
      expect(panel().textoAporte(rara)).toBeNull();
    }
  });

  it("sin último ledger declarado, pide hasta donde llega el índice", () => {
    expect(panel().tramoAporte(6034000, 0, 6155229)).toEqual({ desde: 6034000, hasta: 6155229 });
    expect(panel().tramoAporte(6034000, 0, 6034000)).toEqual({ desde: 6034000, hasta: 6034000 });
  });

  it("con los dos declarados pide ese tramo, sin mirar el índice", () => {
    expect(panel().tramoAporte(6034000, 6100000, 6155229)).toEqual({ desde: 6034000, hasta: 6100000 });
    expect(panel().tramoAporte(6034000, 6100000, null)).toEqual({ desde: 6034000, hasta: 6100000 });
    expect(panel().tramoAporte(6034000, 6033999, null)).toBeNull();
  });

  it("no pide nada sin ledger declarado o si el índice no ha llegado", () => {
    for (const leido of [null, undefined, "6155229", 6033999]) expect(panel().tramoAporte(6034000, 0, leido)).toBeNull();
    expect(panel().tramoAporte(0, 0, 6155229)).toBeNull();
    expect(panel().tramoAporte(0, 6100000, 6155229)).toBeNull();
  });

  it("no pasa del tope de ledgers por consulta del relayer, contando los dos extremos", () => {
    const { TRAMO_MAXIMO, tramoAporte } = panel();
    expect(TRAMO_MAXIMO).toBe(1_000_000);
    const tramo = tramoAporte(1000, 0, 5_000_000);
    expect(tramo).toEqual({ desde: 4_000_001, hasta: 5_000_000 });
    expect(tramo!.hasta - tramo!.desde + 1).toBe(TRAMO_MAXIMO);
  });

  it("no sale en la página hasta que se declara el primer ledger", () => {
    expect(html).toMatch(/<div class="[^"]*\bexec-block\b[^"]*" data-aporte hidden>/);
    const { desde, hasta } = declarado();
    expect(hasta === 0 || hasta >= desde).toBe(true);
  });

  // "El script reproduce el valor del panel" (plan 9.7): los dos miran el mismo rango.
  it("con una métrica archivada, la página enseña ese mismo rango", () => {
    const file = new URL("../../../evidence/e3/metric/metric.json", import.meta.url);
    if (!existsSync(file)) return;
    const metric = JSON.parse(readFileSync(file, "utf8")) as { fromLedger: number; toLedger: number };
    expect(declarado()).toEqual({ desde: metric.fromLedger, hasta: metric.toLedger });
  });
});

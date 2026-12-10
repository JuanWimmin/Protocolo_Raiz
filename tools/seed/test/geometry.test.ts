/**
 * La geometría del fixture (src/geometry.ts), en milésimas de grado y con aritmética entera.
 *
 * Una celda es el punto (latE3, lngE3) que registra el Pool. El plan no fija todavía si quien
 * registra redondea al más cercano o trunca (hallazgo A5a-4): según la regla, la celda real cae
 * a un lado u otro del punto. Por eso se exige que el cuadrado de ±1 milésima alrededor del
 * punto quede dentro del polígono: vale con cualquiera de las dos reglas.
 */
import { describe, expect, it } from "vitest";
import { cellInsidePolygon, isSimplePolygon, locate, type PointE3 } from "../src/geometry.ts";

const p = (latE3: number, lngE3: number): PointE3 => ({ latE3, lngE3 });

/** Un cuadrado de 10 × 10 milésimas, con la esquina de abajo a la izquierda en (0, 0). */
const square = [p(0, 0), p(10, 0), p(10, 10), p(0, 10)];

/**
 * Una L: el cuadrado de 10 × 10 sin el cuarto de arriba a la derecha. La esquina de dentro,
 * (5, 5), es cóncava.
 */
const ell = [p(0, 0), p(10, 0), p(10, 5), p(5, 5), p(5, 10), p(0, 10)];

describe("locate", () => {
  it("distingue dentro, borde y fuera", () => {
    expect(locate(p(5, 5), square)).toBe("inside");
    expect(locate(p(0, 5), square)).toBe("boundary");
    expect(locate(p(10, 10), square)).toBe("boundary");
    expect(locate(p(11, 5), square)).toBe("outside");
    expect(locate(p(-1, -1), square)).toBe("outside");
  });

  it("no cuenta dos veces un vértice que queda a la altura del punto", () => {
    const diamond = [p(0, 5), p(5, 10), p(10, 5), p(5, 0)];
    expect(locate(p(5, 5), diamond)).toBe("inside");
    expect(locate(p(5, -1), diamond)).toBe("outside");
    expect(locate(p(5, 11), diamond)).toBe("outside");
  });

  it("acepta el polígono en cualquier sentido", () => {
    expect(locate(p(5, 5), [...square].reverse())).toBe("inside");
    expect(locate(p(11, 5), [...square].reverse())).toBe("outside");
  });
});

describe("cellInsidePolygon", () => {
  it("una celda con margen está dentro; una que toca el borde, también", () => {
    expect(cellInsidePolygon(p(5, 5), square)).toBe(true);
    expect(cellInsidePolygon(p(1, 1), square)).toBe(true);
    expect(cellInsidePolygon(p(9, 9), square)).toBe(true);
  });

  it("una celda cuyo cuadrado de ±1 se sale del polígono no vale, aunque el punto esté dentro", () => {
    expect(locate(p(0, 5), square)).toBe("boundary");
    expect(cellInsidePolygon(p(0, 5), square)).toBe(false);
    expect(locate(p(5, 9), square)).toBe("inside");
    expect(cellInsidePolygon(p(5, 10), square)).toBe(false);
    expect(cellInsidePolygon(p(20, 20), square)).toBe(false);
  });

  it("en un polígono cóncavo, las cuatro esquinas dentro no bastan si el borde entra en la celda", () => {
    // El cuadrado alrededor de (6, 6) tiene la esquina cóncava (5, 5) en su borde y una parte fuera de la L.
    expect(cellInsidePolygon(p(6, 6), ell)).toBe(false);
    // Una muesca que entra hasta el centro de la celda con las cuatro esquinas dentro.
    const notch = [p(0, 0), p(10, 0), p(10, 10), p(5, 10), p(5, 5), p(4, 10), p(0, 10)];
    for (const corner of [p(4, 4), p(4, 6), p(6, 4), p(6, 6)]) expect(locate(corner, notch)).not.toBe("outside");
    expect(cellInsidePolygon(p(5, 5), notch)).toBe(false);
    expect(cellInsidePolygon(p(2, 2), ell)).toBe(true);
    expect(cellInsidePolygon(p(2, 8), ell)).toBe(true);
    expect(cellInsidePolygon(p(8, 2), ell)).toBe(true);
  });

  it("una cuña fina que atraviesa la celda sin tocar su centro ni sus esquinas la deja fuera", () => {
    // Un rectángulo de 40 × 80 con una cuña que entra por el lado de lng 80 entre lat 21 y 22 y
    // llega hasta (20, 1). En lng 19..21 la cuña va de lat ≈ 20,23 a lat ≈ 20,51: cruza la celda
    // de (20, 20) de lado a lado, por encima del centro y por debajo de las esquinas de arriba.
    const wedge = [p(0, 0), p(40, 0), p(40, 80), p(22, 80), p(20, 1), p(21, 80), p(0, 80)];
    expect(isSimplePolygon(wedge)).toBe(true);
    expect(locate(p(20, 20), wedge)).toBe("inside");
    for (const corner of [p(19, 19), p(19, 21), p(21, 19), p(21, 21)]) expect(locate(corner, wedge)).toBe("inside");
    expect(cellInsidePolygon(p(20, 20), wedge)).toBe(false);
    expect(cellInsidePolygon(p(10, 20), wedge)).toBe(true);
  });
});

describe("isSimplePolygon", () => {
  it("acepta un triángulo, un cuadrado y una L", () => {
    expect(isSimplePolygon([p(0, 0), p(10, 0), p(0, 10)])).toBe(true);
    expect(isSimplePolygon(square)).toBe(true);
    expect(isSimplePolygon(ell)).toBe(true);
  });

  it("rechaza menos de tres vértices, vértices repetidos, una pajarita, una punta sobre sí misma y área cero", () => {
    expect(isSimplePolygon([p(0, 0), p(10, 0)])).toBe(false);
    expect(isSimplePolygon([p(0, 0), p(10, 0), p(10, 0), p(0, 10)])).toBe(false);
    expect(isSimplePolygon([p(0, 0), p(10, 10), p(10, 0), p(0, 10)])).toBe(false);
    expect(isSimplePolygon([p(0, 0), p(10, 0), p(10, 10), p(10, 5)])).toBe(false);
    expect(isSimplePolygon([p(0, 0), p(5, 5), p(10, 10)])).toBe(false);
  });

  it("rechaza dos lados que se tocan sin ser vecinos", () => {
    // El vértice (5, 5) cae sobre el lado de (0, 5) a (10, 5)... que no es vecino suyo.
    expect(isSimplePolygon([p(0, 0), p(0, 5), p(10, 5), p(10, 0), p(5, 5), p(5, 0)])).toBe(false);
  });
});

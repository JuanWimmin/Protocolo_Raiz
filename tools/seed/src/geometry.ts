/**
 * Geometría del fixture en milésimas de grado: puntos y polígonos con coordenadas enteras, como
 * las guarda el Pool (`lat_e3`, `lng_e3`). Todo es aritmética entera o fracciones comparadas en
 * cruz: con coordenadas de hasta 180 000, los productos caben de sobra en un double sin perder
 * nada. x es la longitud e y la latitud.
 *
 * Una celda es el punto que registra el Pool. El plan no fija todavía si quien registra redondea
 * al más cercano o trunca (hallazgo A5a-4 de la revisión del 8-dic): según la regla, la posición
 * real cae a un lado u otro del punto, pero siempre dentro del cuadrado de ±1 milésima alrededor
 * de él. Por eso una celda está dentro del polígono si ese cuadrado lo está.
 */

export type PointE3 = { readonly latE3: number; readonly lngE3: number };
export type Location = "inside" | "boundary" | "outside";

/** Media anchura del cuadrado que cubre la celda con cualquier regla de redondeo. */
export const CELL_HALF_SIDE_E3 = 1;

/** > 0 si c queda a la izquierda de a→b, < 0 a la derecha, 0 si los tres están alineados. */
function orient(a: PointE3, b: PointE3, c: PointE3): number {
  return (b.lngE3 - a.lngE3) * (c.latE3 - a.latE3) - (b.latE3 - a.latE3) * (c.lngE3 - a.lngE3);
}

function onSegment(p: PointE3, a: PointE3, b: PointE3): boolean {
  return (
    orient(a, b, p) === 0 &&
    Math.min(a.lngE3, b.lngE3) <= p.lngE3 &&
    p.lngE3 <= Math.max(a.lngE3, b.lngE3) &&
    Math.min(a.latE3, b.latE3) <= p.latE3 &&
    p.latE3 <= Math.max(a.latE3, b.latE3)
  );
}

/** Si dos segmentos cerrados tienen algún punto en común (también si solo se tocan o se solapan). */
function segmentsIntersect(p1: PointE3, p2: PointE3, q1: PointE3, q2: PointE3): boolean {
  const o1 = Math.sign(orient(p1, p2, q1));
  const o2 = Math.sign(orient(p1, p2, q2));
  const o3 = Math.sign(orient(q1, q2, p1));
  const o4 = Math.sign(orient(q1, q2, p2));
  if (o1 * o2 < 0 && o3 * o4 < 0) return true;
  return onSegment(q1, p1, p2) || onSegment(q2, p1, p2) || onSegment(p1, q1, q2) || onSegment(p2, q1, q2);
}

/** Dentro, en el borde o fuera del polígono (cerrado; vale en cualquier sentido de giro). */
export function locate(p: PointE3, polygon: readonly PointE3[]): Location {
  let inside = false;
  for (let i = 0; i < polygon.length; i++) {
    const a = polygon[i]!;
    const b = polygon[(i + 1) % polygon.length]!;
    if (onSegment(p, a, b)) return "boundary";
    // Rayo hacia el este desde p. Cada lado cuenta en [y mínima, y máxima): un vértice a la altura
    // de p no se cuenta dos veces.
    const aAbove = a.latE3 > p.latE3;
    const bAbove = b.latE3 > p.latE3;
    if (aAbove === bAbove) continue;
    const o = orient(a, b, p);
    // Si el lado sube, lo cruza el rayo cuando p le queda a la izquierda; si baja, a la derecha.
    if (bAbove ? o > 0 : o < 0) inside = !inside;
  }
  return inside ? "inside" : "outside";
}

/** Una fracción n/d con d > 0. */
type Frac = { n: number; d: number };
const less = (a: Frac, b: Frac): boolean => a.n * b.d < b.n * a.d;

/** Los t de a + t·d que caen en el intervalo abierto (lo, hi) de un eje. */
function openRange(a: number, d: number, lo: number, hi: number): { lower: Frac; upper: Frac } | "all" | "none" {
  if (d === 0) return lo < a && a < hi ? "all" : "none";
  if (d > 0) return { lower: { n: lo - a, d }, upper: { n: hi - a, d } };
  return { lower: { n: a - hi, d: -d }, upper: { n: a - lo, d: -d } };
}

/** Si el segmento a→b tiene algún punto en el interior abierto de la caja. */
function segmentMeetsOpenBox(
  a: PointE3,
  b: PointE3,
  box: { lat0: number; lat1: number; lng0: number; lng1: number },
): boolean {
  const ranges = [openRange(a.lngE3, b.lngE3 - a.lngE3, box.lng0, box.lng1), openRange(a.latE3, b.latE3 - a.latE3, box.lat0, box.lat1)];
  const lowers: Frac[] = [];
  const uppers: Frac[] = [];
  for (const r of ranges) {
    if (r === "none") return false;
    if (r === "all") continue;
    lowers.push(r.lower);
    uppers.push(r.upper);
  }
  // (máx. de las cotas abiertas de abajo, mín. de las de arriba) ∩ [0, 1] no es vacío si cada
  // cota de abajo queda por debajo de cada cota de arriba.
  const zero = { n: 0, d: 1 };
  const one = { n: 1, d: 1 };
  for (const lower of lowers) {
    if (!less(lower, one)) return false;
    for (const upper of uppers) if (!less(lower, upper)) return false;
  }
  for (const upper of uppers) if (!less(zero, upper)) return false;
  return true;
}

/**
 * Si el cuadrado de ±1 milésima alrededor de la celda queda dentro del polígono (cerrado).
 *
 * Es exacto: el cuadrado está dentro si su centro está dentro y ningún lado del polígono entra
 * en su interior abierto. Un lado de un polígono simple tiene dentro a un lado y fuera al otro:
 * si entrara en el cuadrado, una parte del cuadrado quedaría fuera.
 */
export function cellInsidePolygon(cell: PointE3, polygon: readonly PointE3[]): boolean {
  if (locate(cell, polygon) !== "inside") return false;
  const h = CELL_HALF_SIDE_E3;
  const box = { lat0: cell.latE3 - h, lat1: cell.latE3 + h, lng0: cell.lngE3 - h, lng1: cell.lngE3 + h };
  for (let i = 0; i < polygon.length; i++) {
    if (segmentMeetsOpenBox(polygon[i]!, polygon[(i + 1) % polygon.length]!, box)) return false;
  }
  return true;
}

/**
 * Un polígono simple: al menos tres vértices distintos, área distinta de cero, y ningún par de
 * lados que se corte o se toque, salvo dos vecinos en su vértice común (sin volver sobre sí).
 */
export function isSimplePolygon(polygon: readonly PointE3[]): boolean {
  const n = polygon.length;
  if (n < 3) return false;
  if (new Set(polygon.map((v) => `${v.latE3},${v.lngE3}`)).size !== n) return false;
  let twiceArea = 0;
  for (let i = 0; i < n; i++) {
    const a = polygon[i]!;
    const b = polygon[(i + 1) % n]!;
    twiceArea += a.lngE3 * b.latE3 - b.lngE3 * a.latE3;
  }
  if (twiceArea === 0) return false;
  for (let i = 0; i < n; i++) {
    for (let j = i + 1; j < n; j++) {
      const a1 = polygon[i]!;
      const a2 = polygon[(i + 1) % n]!;
      const b1 = polygon[j]!;
      const b2 = polygon[(j + 1) % n]!;
      const nextTo = j === i + 1 || (i === 0 && j === n - 1);
      if (!nextTo) {
        if (segmentsIntersect(a1, a2, b1, b2)) return false;
        continue;
      }
      // Vecinos: comparten un vértice; no pueden seguir uno encima del otro.
      const [shared, p, q] = j === i + 1 ? [a2, a1, b2] : [a1, a2, b1];
      const dot = (p.lngE3 - shared.lngE3) * (q.lngE3 - shared.lngE3) + (p.latE3 - shared.latE3) * (q.latE3 - shared.latE3);
      if (orient(p, shared, q) === 0 && dot > 0) return false;
    }
  }
  return true;
}

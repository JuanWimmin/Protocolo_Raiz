/**
 * El fixture de un territorio (`raiz-territory-fixture/1`): el territorio, su polígono y los
 * comercios que se registran en él. El lector es estricto: un campo de más o de menos, o un dato
 * que el Pool o el relayer rechazarían, para antes de tocar la red.
 *
 *   {
 *     "schema": "raiz-territory-fixture/1",
 *     "network": "testnet",
 *     "notice": "…",                         texto: qué son estos datos y qué no se puede hacer con ellos
 *     "territory": {
 *       "slug": "la-candelaria",             minúsculas y guiones (plan 4.6)
 *       "id": "<hex de 64>",                 SHA-256("raiz/territory/<slug>")
 *       "name": "La Candelaria",             de 2 a 40 caracteres
 *       "polygonNote": "…",                  texto: de dónde sale el polígono
 *       "polygon": [{ "latE3": 4601, "lngE3": -74078 }, …]
 *     },
 *     "merchants": [
 *       { "address": "G…", "name": "…", "category": "cafe", "latE3": 4598, "lngE3": -74074 }
 *     ]
 *   }
 *
 * Reglas y de dónde salen:
 *  - nombre: de 2 a 40 caracteres (puntos de código) y 160 bytes como mucho, como `check_name`
 *    del Pool; Unicode bien formado, como `merchantNameV2` del relayer. El Pool acepta un comercio
 *    sin nombre, pero en el fixture todos lo llevan. Además, sin caracteres de control ni
 *    espacios en los extremos: se ven en un mapa;
 *  - categoría: un `Symbol` de Soroban no vacío, ^[A-Za-z0-9_]{1,32}$ (relayer);
 *  - coordenadas: enteros en milésimas de grado, lat en ±90 000 y lng en ±180 000 (Pool);
 *  - dirección: una cuenta G… (el relayer acepta también un contrato C…; el fixture, no);
 *  - cada celda, dentro del polígono con cualquier regla de redondeo (src/geometry.ts);
 *  - ninguna dirección repetida (el Pool no registra dos veces la misma, ni en otro territorio)
 *    y ningún par de comercios en la misma celda (en el mapa quedarían uno encima del otro).
 *
 * Ningún mensaje de error repite un nombre ni unas coordenadas: dicen dónde está el problema
 * (`merchants[3].name`), no el dato.
 */
import { createHash } from "node:crypto";
import { readFile } from "node:fs/promises";
import { basename } from "node:path";
import { StrKey } from "@stellar/stellar-sdk";
import { SeedError } from "./errors.ts";
import { cellInsidePolygon, isSimplePolygon, type PointE3 } from "./geometry.ts";

export const FIXTURE_SCHEMA = "raiz-territory-fixture/1";
/** El relayer solo funciona en testnet (su NETWORK). */
export const FIXTURE_NETWORKS = ["testnet"] as const;
export const SLUG_RE = /^[a-z0-9]+(?:-[a-z0-9]+)*$/;
export const CATEGORY_RE = /^[A-Za-z0-9_]{1,32}$/;
export const NAME_MIN_CHARS = 2;
export const NAME_MAX_CHARS = 40;
export const NAME_MAX_BYTES = 160;
export const LAT_E3_MAX = 90_000;
export const LNG_E3_MAX = 180_000;

export type FixtureMerchant = {
  address: string;
  name: string;
  category: string;
  latE3: number;
  lngE3: number;
};

export type Fixture = {
  schema: typeof FIXTURE_SCHEMA;
  network: string;
  notice: string;
  territory: {
    slug: string;
    id: string;
    name: string;
    polygonNote: string;
    polygon: PointE3[];
  };
  merchants: FixtureMerchant[];
};

export function sha256Hex(data: string | Uint8Array): string {
  return createHash("sha256").update(data).digest("hex");
}

/** Identificador de territorio por convención: SHA-256("raiz/territory/<slug>") (plan 4.6). */
export function territoryIdFor(slug: string): string {
  return sha256Hex(`raiz/territory/${slug}`);
}

/**
 * Lo que el Pool o el relayer dirían de un nombre, o undefined si lo aceptan. Un comercio puede
 * ir sin nombre (vacío); un territorio, no.
 */
export function poolNameProblem(name: string, kind: "territory" | "merchant"): string | undefined {
  if (!name.isWellFormed()) return "no es Unicode bien formado";
  if (name === "") return kind === "territory" ? "está vacío, y el de un territorio es obligatorio" : undefined;
  const chars = [...name].length;
  if (chars < NAME_MIN_CHARS || chars > NAME_MAX_CHARS) return `tiene ${chars} caracteres y tienen que ser de ${NAME_MIN_CHARS} a ${NAME_MAX_CHARS}`;
  if (Buffer.byteLength(name, "utf8") > NAME_MAX_BYTES) return `pasa de ${NAME_MAX_BYTES} bytes`;
  return undefined;
}

/** Lo que además pide el fixture a un nombre que se va a ver en un mapa. */
function nameHygieneProblem(name: string): string | undefined {
  if (/[\p{Cc}\p{Cf}]/u.test(name)) return "lleva caracteres de control o invisibles";
  if (name !== name.trim()) return "empieza o acaba con espacios";
  return undefined;
}

type Json = Record<string, unknown>;

class Reader {
  readonly source: string;

  constructor(source: string) {
    this.source = source;
  }

  fail(path: string, what: string): never {
    throw new SeedError("FIXTURE", `${this.source}: ${path === "" ? "" : `${path}: `}${what}`);
  }

  object(value: unknown, path: string, keys: readonly string[]): Json {
    if (typeof value !== "object" || value === null || Array.isArray(value)) this.fail(path, "no es un objeto JSON");
    const obj = value as Json;
    for (const key of Object.keys(obj)) {
      if (!keys.includes(key)) this.fail(path === "" ? key : `${path}.${key}`, "campo desconocido");
    }
    for (const key of keys) {
      if (!(key in obj)) this.fail(path === "" ? key : `${path}.${key}`, "falta");
    }
    return obj;
  }

  text(value: unknown, path: string): string {
    if (typeof value !== "string" || value.trim() === "") this.fail(path, "tiene que ser un texto no vacío");
    return value;
  }

  integer(value: unknown, path: string, max: number): number {
    if (typeof value !== "number" || !Number.isInteger(value)) this.fail(path, "tiene que ser un entero (milésimas de grado)");
    if (value < -max || value > max) this.fail(path, `se sale de ±${max}`);
    return value;
  }

  point(value: unknown, path: string): PointE3 {
    const p = this.object(value, path, ["latE3", "lngE3"]);
    return { latE3: this.integer(p.latE3, `${path}.latE3`, LAT_E3_MAX), lngE3: this.integer(p.lngE3, `${path}.lngE3`, LNG_E3_MAX) };
  }

  name(value: unknown, path: string, kind: "territory" | "merchant"): string {
    if (typeof value !== "string" || value === "") this.fail(path, "tiene que ser un texto no vacío");
    const problem = poolNameProblem(value, kind) ?? nameHygieneProblem(value);
    if (problem !== undefined) this.fail(path, problem);
    return value;
  }
}

/** Valida un fixture ya leído como JSON. `source` es el nombre con el que salen los errores. */
export function parseFixture(raw: unknown, source = "fixture"): Fixture {
  // Con el tipo explícito, TypeScript sabe que tras `r.fail(...)` no se sigue.
  const r: Reader = new Reader(source);
  const root = r.object(raw, "", ["schema", "network", "notice", "territory", "merchants"]);
  if (root.schema !== FIXTURE_SCHEMA) r.fail("schema", `tiene que ser ${FIXTURE_SCHEMA}`);
  if (!FIXTURE_NETWORKS.includes(root.network as (typeof FIXTURE_NETWORKS)[number])) {
    r.fail("network", `tiene que ser ${FIXTURE_NETWORKS.join(" o ")}: el relayer solo funciona ahí`);
  }
  const notice = r.text(root.notice, "notice");

  const t = r.object(root.territory, "territory", ["slug", "id", "name", "polygonNote", "polygon"]);
  const slug = r.text(t.slug, "territory.slug");
  if (!SLUG_RE.test(slug)) r.fail("territory.slug", "tiene que ir en minúsculas y guiones (plan 4.6)");
  if (t.id !== territoryIdFor(slug)) r.fail("territory.id", 'no es SHA-256("raiz/territory/<slug>") en hex y en minúsculas');
  const territoryName = r.name(t.name, "territory.name", "territory");
  const polygonNote = r.text(t.polygonNote, "territory.polygonNote");
  if (!Array.isArray(t.polygon)) r.fail("territory.polygon", "no es una lista de vértices");
  const polygon = t.polygon.map((v, i) => r.point(v, `territory.polygon[${i}]`));
  if (!isSimplePolygon(polygon)) {
    r.fail("territory.polygon", "no es un polígono simple: hacen falta al menos tres vértices distintos, área y ningún lado que corte a otro");
  }

  if (!Array.isArray(root.merchants) || root.merchants.length === 0) r.fail("merchants", "tiene que ser una lista con al menos un comercio");
  const addresses = new Map<string, number>();
  const cells = new Map<string, number>();
  const merchants = root.merchants.map((value, i): FixtureMerchant => {
    const path = `merchants[${i}]`;
    const m = r.object(value, path, ["address", "name", "category", "latE3", "lngE3"]);
    if (typeof m.address !== "string" || !StrKey.isValidEd25519PublicKey(m.address)) r.fail(`${path}.address`, "no es una cuenta G… válida");
    const name = r.name(m.name, `${path}.name`, "merchant");
    if (typeof m.category !== "string" || !CATEGORY_RE.test(m.category)) {
      r.fail(`${path}.category`, "no es un Symbol de Soroban (de 1 a 32 caracteres: letras sin tilde, dígitos y _)");
    }
    const latE3 = r.integer(m.latE3, `${path}.latE3`, LAT_E3_MAX);
    const lngE3 = r.integer(m.lngE3, `${path}.lngE3`, LNG_E3_MAX);
    if (!cellInsidePolygon({ latE3, lngE3 }, polygon)) r.fail(path, "su celda no queda dentro del polígono del territorio");
    const seenAddress = addresses.get(m.address);
    if (seenAddress !== undefined) r.fail(`${path}.address`, `repite la de merchants[${seenAddress}]`);
    addresses.set(m.address, i);
    const cell = `${latE3},${lngE3}`;
    const seenCell = cells.get(cell);
    if (seenCell !== undefined) r.fail(path, `está en la misma celda que merchants[${seenCell}]`);
    cells.set(cell, i);
    return { address: m.address, name, category: m.category, latE3, lngE3 };
  });

  return {
    schema: FIXTURE_SCHEMA,
    network: root.network as string,
    notice,
    territory: { slug, id: t.id as string, name: territoryName, polygonNote, polygon },
    merchants,
  };
}

export type LoadedFixture = {
  fixture: Fixture;
  /** El nombre del archivo, sin la carpeta: es lo que va a la evidencia. */
  fileName: string;
  /** SHA-256 de los bytes del archivo. */
  sha256: string;
};

export async function loadFixture(path: string): Promise<LoadedFixture> {
  const fileName = basename(path);
  let bytes: Buffer;
  try {
    bytes = await readFile(path);
  } catch {
    throw new SeedError("FIXTURE", `${fileName}: no se puede leer`);
  }
  let raw: unknown;
  try {
    raw = JSON.parse(bytes.toString("utf8"));
  } catch {
    // El mensaje de JSON.parse lleva un trozo del texto: no se copia.
    throw new SeedError("FIXTURE", `${fileName}: no es JSON válido`);
  }
  return { fixture: parseFixture(raw, fileName), fileName, sha256: sha256Hex(bytes) };
}

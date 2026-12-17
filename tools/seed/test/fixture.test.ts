/**
 * El fixture del territorio de la demo, fixtures/la-candelaria.testnet.json, y el lector
 * estricto que lo valida (src/fixture.ts).
 *
 * Reglas que se comprueban y de dónde salen:
 *  - id del territorio: SHA-256("raiz/territory/<slug>"), plan 4.6;
 *  - nombre: de 2 a 40 caracteres (puntos de código), 160 bytes como mucho (Pool, `check_name`
 *    en contracts/pool/src/lib.rs) y Unicode bien formado (relayer, `merchantNameV2` en su
 *    src/schemas.ts);
 *  - categoría: un `Symbol` de Soroban, ^[A-Za-z0-9_]{1,32}$, no vacío (relayer);
 *  - coordenadas: enteros en milésimas de grado, lat en ±90 000 y lng en ±180 000 (Pool);
 *  - de 8 a 10 comercios: el registro tiene un cupo de 10 por IP y día (relayer, docs/api.md);
 *  - cada celda, dentro del polígono con cualquier regla de redondeo (test/geometry.test.ts).
 */
import { createHash } from "node:crypto";
import { readFileSync } from "node:fs";
import { fileURLToPath } from "node:url";
import { StrKey } from "@stellar/stellar-sdk";
import { describe, expect, it } from "vitest";
import { type Fixture, parseFixture, poolNameProblem, territoryIdFor } from "../src/fixture.ts";
import { cellInsidePolygon, isSimplePolygon } from "../src/geometry.ts";

const FIXTURE_PATH = fileURLToPath(new URL("../../../fixtures/la-candelaria.testnet.json", import.meta.url));
const text = readFileSync(FIXTURE_PATH, "utf8");
const raw = JSON.parse(text) as Record<string, unknown>;
const fixture: Fixture = parseFixture(raw, "la-candelaria.testnet.json");

/** El id del plan 4.6 para `la-candelaria`, escrito a mano: no se recalcula con el mismo código que se prueba. */
const LA_CANDELARIA_ID = "32371b845c1dfcd76314af492b3ac3690b86f06978f354708891982fbc1571c8";

/** Las categorías que la app sabe rotular (android/.../data/model/Merchant.kt, `MerchantCategory`). */
const APP_CATEGORIES = ["cafe", "restaurante", "artesania", "tienda", "cultura", "hospedaje", "otro"];

const codePoints = (s: string): number => [...s].length;

describe("el fixture de La Candelaria", () => {
  it("es del esquema raiz-territory-fixture/1, de testnet, y pasa el lector estricto", () => {
    expect(fixture.schema).toBe("raiz-territory-fixture/1");
    expect(fixture.network).toBe("testnet");
  });

  it("el territorio es la-candelaria, con el id de la convención 4.6 y el nombre La Candelaria", () => {
    expect(fixture.territory.slug).toBe("la-candelaria");
    expect(fixture.territory.id).toBe(LA_CANDELARIA_ID);
    expect(createHash("sha256").update("raiz/territory/la-candelaria", "utf8").digest("hex")).toBe(LA_CANDELARIA_ID);
    expect(territoryIdFor("la-candelaria")).toBe(LA_CANDELARIA_ID);
    expect(fixture.territory.name).toBe("La Candelaria");
    expect(poolNameProblem(fixture.territory.name, "territory")).toBeUndefined();
  });

  it("tiene entre 8 y 10 comercios: el registro tiene un cupo de 10 por IP y día", () => {
    expect(fixture.merchants.length).toBeGreaterThanOrEqual(8);
    expect(fixture.merchants.length).toBeLessThanOrEqual(10);
  });

  it("cada nombre cumple las reglas del Pool y del relayer", () => {
    for (const m of fixture.merchants) {
      expect(codePoints(m.name)).toBeGreaterThanOrEqual(2);
      expect(codePoints(m.name)).toBeLessThanOrEqual(40);
      expect(Buffer.byteLength(m.name, "utf8")).toBeLessThanOrEqual(160);
      expect(m.name.isWellFormed()).toBe(true);
      expect(m.name).toBe(m.name.trim());
      expect(poolNameProblem(m.name, "merchant")).toBeUndefined();
    }
  });

  it("ningún nombre se repite ni parece una dirección postal", () => {
    const names = fixture.merchants.map((m) => m.name.toLowerCase());
    expect(new Set(names).size).toBe(names.length);
    for (const name of names) expect(name).not.toMatch(/\d|#|\b(calle|carrera|cra|cl|kr|avenida|av|diagonal|transversal|n[oº°])\b/u);
  });

  it("cada categoría es un Symbol válido, de las que rotula la app, y hay al menos cinco distintas", () => {
    for (const m of fixture.merchants) {
      expect(m.category).toMatch(/^[A-Za-z0-9_]{1,32}$/);
      expect(APP_CATEGORIES).toContain(m.category);
    }
    expect(new Set(fixture.merchants.map((m) => m.category)).size).toBeGreaterThanOrEqual(5);
  });

  it("el polígono es simple, de pocos vértices, en milésimas de grado enteras", () => {
    const polygon = fixture.territory.polygon;
    expect(polygon.length).toBeGreaterThanOrEqual(3);
    expect(polygon.length).toBeLessThanOrEqual(12);
    for (const v of polygon) {
      expect(Number.isInteger(v.latE3) && Number.isInteger(v.lngE3)).toBe(true);
    }
    expect(isSimplePolygon(polygon)).toBe(true);
  });

  it("cada comercio está en una celda dentro del polígono, con cualquier regla de redondeo", () => {
    for (const m of fixture.merchants) {
      expect(Number.isInteger(m.latE3) && Number.isInteger(m.lngE3)).toBe(true);
      expect(cellInsidePolygon({ latE3: m.latE3, lngE3: m.lngE3 }, fixture.territory.polygon)).toBe(true);
    }
  });

  it("no hay direcciones repetidas ni dos comercios en la misma celda, y las direcciones son cuentas G", () => {
    const addresses = fixture.merchants.map((m) => m.address);
    expect(new Set(addresses).size).toBe(addresses.length);
    for (const a of addresses) expect(StrKey.isValidEd25519PublicKey(a)).toBe(true);
    const cells = fixture.merchants.map((m) => `${m.latE3},${m.lngE3}`);
    expect(new Set(cells).size).toBe(cells.length);
  });

  it("el aviso dice que los comercios son de muestra, que cobran USDC de prueba y que nadie puede moverlo", () => {
    expect(fixture.notice).toMatch(/de muestra/);
    expect(fixture.notice).toMatch(/cobrar el USDC de prueba/);
    expect(fixture.notice).toMatch(/Nadie puede mover/);
    expect(fixture.territory.polygonNote.length).toBeGreaterThan(0);
  });

  it("no lleva ninguna clave secreta", () => {
    expect(text).not.toMatch(/\bS[A-Z2-7]{55}\b/);
  });
});

// ─── El lector estricto ─────────────────────────────────────────────────────

/** Una copia del fixture real con un cambio. */
function variant(change: (f: Record<string, any>) => void): Record<string, unknown> {
  const copy = structuredClone(raw) as Record<string, any>;
  change(copy);
  return copy;
}

function rejection(input: unknown): string {
  try {
    parseFixture(input, "variante.json");
  } catch (e) {
    expect((e as { code?: string }).code).toBe("FIXTURE");
    return (e as Error).message;
  }
  throw new Error("el lector aceptó una variante que debía rechazar");
}

describe("el lector del fixture rechaza", () => {
  it("un esquema, una red o un campo que no son los suyos", () => {
    expect(rejection(variant((f) => (f.schema = "raiz-territory-fixture/2")))).toContain("schema");
    expect(rejection(variant((f) => (f.network = "mainnet")))).toContain("network");
    expect(rejection(variant((f) => (f.extra = true)))).toContain("extra");
    expect(rejection(variant((f) => (f.territory.extra = 1)))).toContain("territory.extra");
    expect(rejection(variant((f) => (f.merchants[0].phone = "x")))).toContain("merchants[0].phone");
    expect(rejection(variant((f) => delete f.notice))).toContain("notice");
    expect(rejection([])).toContain("objeto");
  });

  it("un slug que no es de minúsculas y guiones, o un id que no es el de su slug", () => {
    expect(rejection(variant((f) => (f.territory.slug = "La Candelaria")))).toContain("territory.slug");
    expect(rejection(variant((f) => (f.territory.slug = "la--candelaria")))).toContain("territory.slug");
    expect(rejection(variant((f) => (f.territory.id = "00".repeat(32))))).toContain("territory.id");
    expect(rejection(variant((f) => (f.territory.id = LA_CANDELARIA_ID.toUpperCase())))).toContain("territory.id");
  });

  it("un nombre de territorio o de comercio fuera de las reglas, sin repetir el nombre en el mensaje", () => {
    expect(rejection(variant((f) => (f.territory.name = "L")))).toContain("territory.name");
    const long = "Comercio con un nombre de más de cuarenta letras";
    const message = rejection(variant((f) => (f.merchants[1].name = long)));
    expect(message).toContain("merchants[1].name");
    expect(message).not.toContain(long);
    expect(rejection(variant((f) => (f.merchants[1].name = "")))).toContain("merchants[1].name");
    expect(rejection(variant((f) => (f.merchants[1].name = "A\uD800b")))).toContain("merchants[1].name");
    expect(rejection(variant((f) => (f.merchants[1].name = " Café")))).toContain("merchants[1].name");
    expect(rejection(variant((f) => (f.merchants[1].name = "Ca\u0007fé")))).toContain("merchants[1].name");
    // 40 caracteres de 4 bytes: 160 bytes, todavía vale; 41, ya no.
    expect(() => parseFixture(variant((f) => (f.merchants[1].name = "😀".repeat(40))), "v.json")).not.toThrow();
    expect(rejection(variant((f) => (f.merchants[1].name = "😀".repeat(41))))).toContain("merchants[1].name");
  });

  it("una categoría que no es un Symbol", () => {
    for (const bad of ["", "con-guion", "con espacio", "x".repeat(33), "café"]) {
      expect(rejection(variant((f) => (f.merchants[2].category = bad)))).toContain("merchants[2].category");
    }
  });

  it("coordenadas que no son enteras o se salen de rango", () => {
    expect(rejection(variant((f) => (f.merchants[0].latE3 = 4597.5)))).toContain("merchants[0].latE3");
    expect(rejection(variant((f) => (f.merchants[0].lngE3 = "-74073")))).toContain("merchants[0].lngE3");
    expect(rejection(variant((f) => (f.merchants[0].latE3 = 90_001)))).toContain("merchants[0].latE3");
    expect(rejection(variant((f) => (f.territory.polygon[0].lngE3 = -180_001)))).toContain("territory.polygon[0].lngE3");
  });

  it("un polígono que no es simple", () => {
    expect(rejection(variant((f) => (f.territory.polygon = f.territory.polygon.slice(0, 2))))).toContain("territory.polygon");
    const message = rejection(
      variant((f) => {
        const [a, b, c, d] = f.territory.polygon;
        f.territory.polygon = [a, c, b, d];
      }),
    );
    expect(message).toContain("territory.polygon");
  });

  it("un comercio cuya celda no queda dentro del polígono, sin repetir sus coordenadas", () => {
    const message = rejection(variant((f) => Object.assign(f.merchants[3], { latE3: 4611, lngE3: -74073 })));
    expect(message).toContain("merchants[3]");
    expect(message).not.toContain("4611");
    expect(message).not.toContain("74073");
  });

  it("una dirección que no es una cuenta G, repetida, o dos comercios en la misma celda", () => {
    expect(rejection(variant((f) => (f.merchants[4].address = "GNOVALIDA")))).toContain("merchants[4].address");
    expect(rejection(variant((f) => (f.merchants[4].address = StrKey.encodeContract(Buffer.alloc(32, 7)))))).toContain(
      "merchants[4].address",
    );
    expect(rejection(variant((f) => (f.merchants[5].address = f.merchants[0].address)))).toContain("merchants[5].address");
    expect(rejection(variant((f) => Object.assign(f.merchants[6], { latE3: f.merchants[0].latE3, lngE3: f.merchants[0].lngE3 })))).toContain(
      "merchants[6]",
    );
  });

  it("una lista de comercios vacía", () => {
    expect(rejection(variant((f) => (f.merchants = [])))).toContain("merchants");
  });
});

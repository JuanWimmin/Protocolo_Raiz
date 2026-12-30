/**
 * Completitud, primer nivel (plan 10.2): el manifiesto tiene una clase por cada clase del
 * inventario de sus contratos, que escriben ellos (`contracts/key-classes.json` o, con `pocket`,
 * `contracts/vectors/pocket/key-classes.json`), ninguna más, y con los mismos argumentos,
 * durabilidad y ciclo de vida. Las de `foreign` no son de RAÍZ y no cuentan.
 */
import { readFile } from "node:fs/promises";
import { TtlError } from "./errors.ts";
import type { Manifest } from "./manifest.ts";

export const KEY_CLASSES_SCHEMA = "raiz-key-classes/1";

export interface KeyClass {
  variant: string;
  args: string[];
  durability: string;
  lifecycle: string;
}

export interface KeyClasses {
  schema: typeof KEY_CLASSES_SCHEMA;
  contracts: Record<string, { instance?: unknown; wasm?: unknown; classes: KeyClass[] }>;
}

export async function readKeyClasses(path: string): Promise<KeyClasses> {
  const fail = (what: string): never => {
    throw new TtlError("CLASSES", `${path}: ${what}`);
  };
  let raw: unknown;
  try {
    raw = JSON.parse(await readFile(path, "utf8"));
  } catch (e) {
    return fail(e instanceof SyntaxError ? `no es JSON (${e.message})` : `no se puede leer (${(e as Error).message})`);
  }
  const o = (typeof raw === "object" && raw !== null ? raw : {}) as Record<string, unknown>;
  if (o["schema"] !== KEY_CLASSES_SCHEMA) fail(`no es del esquema ${KEY_CLASSES_SCHEMA} (dice ${JSON.stringify(o["schema"] ?? null)})`);
  const contracts = o["contracts"];
  if (typeof contracts !== "object" || contracts === null) return fail("contracts falta o no es un objeto");
  for (const [name, c] of Object.entries(contracts as Record<string, unknown>)) {
    const classes = (c as { classes?: unknown } | null)?.classes;
    const ok =
      Array.isArray(classes) &&
      classes.every((k) => {
        const x = k as Record<string, unknown>;
        return typeof x["variant"] === "string" && Array.isArray(x["args"]) && typeof x["durability"] === "string" && typeof x["lifecycle"] === "string";
      });
    if (!ok) fail(`contracts.${name}.classes no tiene la forma de ${KEY_CLASSES_SCHEMA}`);
  }
  return raw as KeyClasses;
}

/** Lo que no cuadra entre las clases del manifiesto y las de key-classes.json, en un orden fijo. */
export function classProblems(manifest: Manifest, keyClasses: KeyClasses): string[] {
  const problems: string[] = [];
  for (const [name, expected] of Object.entries(keyClasses.contracts)) {
    const declared = manifest.contracts[name];
    if (declared === undefined) {
      problems.push(`${name}: está en key-classes.json y no en el manifiesto`);
      continue;
    }
    for (const k of expected.classes) {
      const m = declared.classes.find((c) => c.variant === k.variant);
      if (m === undefined) {
        problems.push(`${name}.${k.variant}: falta en el manifiesto`);
        continue;
      }
      const fields: [string, unknown, unknown][] = [
        ["args", m.args, k.args],
        ["durability", m.durability, k.durability],
        ["lifecycle", m.lifecycle, k.lifecycle],
      ];
      for (const [field, a, b] of fields) {
        if (JSON.stringify(a) !== JSON.stringify(b)) problems.push(`${name}.${k.variant}: ${field} ${JSON.stringify(a)} en el manifiesto y ${JSON.stringify(b)} en key-classes.json`);
      }
    }
    for (const m of declared.classes) {
      if (!expected.classes.some((k) => k.variant === m.variant)) problems.push(`${name}.${m.variant}: sobra en el manifiesto: no está en key-classes.json`);
    }
  }
  for (const name of Object.keys(manifest.contracts)) {
    if (!Object.hasOwn(keyClasses.contracts, name)) problems.push(`${name}: está en el manifiesto y no en key-classes.json`);
  }
  return problems;
}

/** Lanza `TtlError("CLASSES")` con todos los problemas, si los hay. */
export async function checkClasses(manifest: Manifest, path: string): Promise<void> {
  const problems = classProblems(manifest, await readKeyClasses(path));
  if (problems.length > 0) throw new TtlError("CLASSES", `el manifiesto no tiene las clases de ${path}:\n${problems.map((p) => `  - ${p}`).join("\n")}`);
}

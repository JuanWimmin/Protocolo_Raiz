/**
 * `ttl fill` (`npm run manifest:fill`, y `manifest:fill:pocket` para el de `pocket`): tras un
 * despliegue, copia al manifiesto el ID y el hash del Wasm de cada contrato, y el ID de cada
 * contrato ajeno, desde el archivo de ese despliegue.
 *
 * Cambia solo esos valores: reemplaza su texto en el archivo y deja todo lo demás igual, byte a
 * byte (formato, notas, fines de línea). Antes comprueba que el manifiesto es válido y que los
 * dos dicen la misma red; después, que lo escrito sigue siendo válido.
 */
import { randomBytes } from "node:crypto";
import { readFile, rename, rm, writeFile } from "node:fs/promises";
import { deploymentsValue, type Deployments } from "./deployments.ts";
import { describeError, TtlError } from "./errors.ts";
import { type Manifest, parseManifest, PENDING } from "./manifest.ts";

export interface FillChange {
  /** El campo del manifiesto: `contracts.pool.id`, `foreign.asset.id`… */
  field: string;
  from: string;
  to: string;
}

/** Dónde empieza y acaba (sin las comillas) cada texto JSON de `text`, por su ruta (`contracts.pool.id`). */
function stringSpans(text: string): Map<string, { start: number; end: number }> {
  const spans = new Map<string, { start: number; end: number }>();
  let i = 0;
  const space = (): void => {
    while (i < text.length && /\s/.test(text[i] as string)) i += 1;
  };
  const string = (): { start: number; end: number } => {
    const start = i + 1;
    i += 1;
    while (text[i] !== '"') i += text[i] === "\\" ? 2 : 1;
    i += 1;
    return { start, end: i - 1 };
  };
  const value = (path: string): void => {
    space();
    const c = text[i];
    if (c === "{") {
      i += 1;
      space();
      while (text[i] !== "}") {
        const key = string();
        const name = JSON.parse(text.slice(key.start - 1, key.end + 1)) as string;
        space();
        i += 1; // :
        value(path === "" ? name : `${path}.${name}`);
        space();
        if (text[i] === ",") i += 1;
        space();
      }
      i += 1;
    } else if (c === "[") {
      i += 1;
      space();
      let n = 0;
      while (text[i] !== "]") {
        value(`${path}[${n++}]`);
        space();
        if (text[i] === ",") i += 1;
        space();
      }
      i += 1;
    } else if (c === '"') {
      spans.set(path, string());
    } else {
      while (i < text.length && !/[\s,\]}]/.test(text[i] as string)) i += 1;
    }
  };
  value("");
  return spans;
}

function parse(text: string): Manifest {
  let raw: unknown;
  try {
    raw = JSON.parse(text);
  } catch (e) {
    throw new TtlError("MANIFEST", `el manifiesto no es JSON (${(e as Error).message})`);
  }
  return parseManifest(raw, "el manifiesto");
}

/** Lo que el manifiesto tendría que decir según el archivo de despliegue, campo a campo, en su orden. */
function targets(m: Manifest, d: Deployments): Array<{ field: string; current: string; wanted: string }> {
  const problems: string[] = [];
  if (m.network !== d.network) problems.push(`network: el manifiesto es de "${m.network}" y ${d.file} de "${d.network}"`);
  if (m.networkPassphrase !== d.networkPassphrase) {
    problems.push(`networkPassphrase: el manifiesto es de "${m.networkPassphrase}" y ${d.file} de "${d.networkPassphrase}"`);
  }
  const out: Array<{ field: string; current: string; wanted: string }> = [];
  for (const [name, c] of Object.entries(m.contracts)) {
    const deployed = d.contracts[name];
    if (deployed === undefined) {
      problems.push(`contracts.${name}: está en el manifiesto y no en ${d.file}`);
      continue;
    }
    out.push({ field: `contracts.${name}.id`, current: c.id, wanted: deployed.id });
    out.push({ field: `contracts.${name}.wasmHash`, current: c.wasmHash, wanted: deployed.wasmHash });
  }
  for (const [name, f] of Object.entries(m.foreign)) {
    const id = deploymentsValue(d, f.deployments);
    if (id === undefined) problems.push(`foreign.${name}.id: ${d.file} no tiene ${f.deployments}`);
    else out.push({ field: `foreign.${name}.id`, current: f.id, wanted: id });
    if (f.wasmHash === PENDING) problems.push(`foreign.${name}.wasmHash: ${d.file} no trae el hash de un contrato ajeno; cópialo a mano`);
  }
  if (problems.length > 0) throw new TtlError("MISMATCH", problems.join("\n"));
  return out;
}

/** El manifiesto con los valores del archivo de despliegue, y qué cambió. Sin cambios, el mismo texto. */
export function fillManifest(text: string, d: Deployments): { text: string; changes: FillChange[] } {
  const changes = targets(parse(text), d)
    .filter((t) => t.current !== t.wanted)
    .map((t) => ({ field: t.field, from: t.current, to: t.wanted }));
  if (changes.length === 0) return { text, changes };
  const spans = stringSpans(text);
  const edits = changes.map((change) => {
    const span = spans.get(change.field);
    if (span === undefined) throw new TtlError("MANIFEST", `${change.field}: no está en el texto del manifiesto`);
    return { ...span, to: change.to };
  });
  edits.sort((a, b) => b.start - a.start);
  let out = text;
  for (const e of edits) out = `${out.slice(0, e.start)}${e.to}${out.slice(e.end)}`;
  parse(out);
  return { text: out, changes };
}

/**
 * Los campos en los que el manifiesto no dice lo del archivo de despliegue (relleno incluido), como
 * los dice `check`. Vacío si coinciden. Es la guarda del test del repositorio.
 */
export function manifestDrift(text: string, d: Deployments): string[] {
  return targets(parse(text), d)
    .filter((t) => t.current !== t.wanted)
    .map((t) => `${t.field}: el manifiesto dice ${t.current} y ${d.file} dice ${t.wanted}`);
}

/** Lee el manifiesto como texto. */
export async function readManifestText(path: string): Promise<string> {
  try {
    return await readFile(path, "utf8");
  } catch (e) {
    throw new TtlError("MANIFEST", `${path}: no se puede leer (${describeError(e)})`);
  }
}

/** Escribe el manifiesto entero o nada: a un temporal de la misma carpeta, y lo pone en su sitio. */
export async function writeManifestText(path: string, text: string): Promise<void> {
  const temp = `${path}.${randomBytes(6).toString("hex")}.tmp`;
  try {
    await writeFile(temp, text, { encoding: "utf8", flag: "wx" });
    await rename(temp, path);
  } catch (e) {
    await rm(temp, { force: true });
    throw new TtlError("OUTPUT", `${path}: no se pudo escribir (${describeError(e)}); queda como estaba`);
  }
}

/**
 * `evidence/index.json` (esquema `raiz-evidence-index/1`): qué se afirma en cada verificación de la
 * tabla de aceptación de cada SOW, dónde está la prueba y con qué orden se recomprueba.
 *
 * Cómo se comprueba cada fila lo dice el archivo:
 *   - con `pending`, todavía falta, y dice qué;
 *   - con órdenes (`checks`), la recomprueba el CI;
 *   - con `person`, la mira una persona, y dice por qué no puede una máquina;
 *   - sin nada de eso, lo que se afirma es que los documentos están donde dicen sus enlaces.
 * Los enlaces los abre el CI en todas las que no están pendientes.
 */
import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { AcceptanceError, describeError } from "./errors.ts";

export const SCHEMA = "raiz-evidence-index/1";

/** Un texto en los dos idiomas de la evidencia. */
export interface Text {
  es: string;
  en: string;
}

/** `to` es una URL https o una ruta del repositorio `Protocolo_Raiz`. La de un Markdown puede llevar la sección que se abre. */
export interface Link {
  text: Text;
  to: string;
}

/** Una orden sin shell: `run[0]` es el programa. `in` empieza por el nombre del repositorio. */
export interface Check {
  in: string;
  run: string[];
  /** Además de salir con 0, la orden tiene que escribir este texto: por ejemplo, el SHA de un commit. */
  output?: string;
  expect: Text;
}

export interface Row {
  id: string;
  claim: Text;
  links: Link[];
  checks: Check[];
  person?: Text;
  pending?: Text;
  complementary?: true;
}

export interface Deliverable {
  id: string;
  title: Text;
  repo: string;
  tag: string;
  /** El SHA del commit del tag; `null` mientras el tag no exista. */
  commit: string | null;
  rows: Row[];
}

export interface EvidenceIndex {
  schema: typeof SCHEMA;
  deliverables: Deliverable[];
}

/** Los entregables de cada SOW, en el orden de la página. Los del 3 entran según se entregan. */
export const SOWS: Readonly<Record<string, readonly string[]>> = { "SOW 2": ["E1", "E2", "E3", "E4"], "SOW 3": ["D1", "D2", "D3"] };

/**
 * Las verificaciones que pide la sección 6.1 de cada SOW (la tabla de aceptación del día 28 y la
 * matriz de evidencia que la acompaña). El índice tiene que traerlas todas, y ninguna más: quitar una
 * fila del archivo no quita lo que el SOW pide.
 */
export const REQUIRED: Readonly<Record<string, Readonly<Record<string, string>>>> = {
  E1: {
    "E1.1": "el tag firmado resuelve al SHA del commit",
    "E1.2": "el run de CI está en verde",
    "E1.3": "cada afirmación del modelo de amenazas tiene un test que pasa",
    "E1.4": "el arranque con Compose está en verde",
    "E1.5": "digest de la imagen",
    "E1.6": "una credencial emitida con un código canjeado (complementaria)",
    "E1.7": "LICENSE, NOTICE y SECURITY.md en main, y build reproducible",
  },
  E2: {
    "E2.1": "el tag firmado resuelve al SHA del commit",
    "E2.2": "manifiesto y deployments.json con los IDs de v2",
    "E2.3": "el run de CI está en verde",
    "E2.4": "los dos pagos: el comercio recibe P y el fondo c",
    "E2.5": "la enumeración de claves con su durabilidad y ciclo de vida",
  },
  E3: {
    "E3.1": "el tag firmado resuelve al SHA del commit",
    "E3.2": "el Release pasa verify-apk",
    "E3.3": "el run de CI en verde: privacidad, atadura del aporte y ES/EN",
    "E3.4": "el script de la métrica da el valor del panel",
    "E3.5": "fixture de territorio y protocolo de onboarding",
    "E3.6": "evidencia en un teléfono físico",
    "E3.7": "capturas de invitación, consentimiento, control del aporte y recibo",
  },
  E4: {
    "E4.1": "las rutas de la documentación resuelven en main",
    "E4.2": "el run de CI de la herramienta de TTL está en verde",
    "E4.3": "su ejecución en testnet tiene transacciones de extensión",
    "E4.4": "la versión candidata pasa verify-apk",
    "E4.5": "la versión candidata pasa la lista de verificación",
    "E4.6": "video demo (complementario)",
  },
  D1: {
    "D1.1": "el tag firmado resuelve al SHA del commit",
    "D1.2": "el run de CI en verde, con sus tests: conservación, un cobro por llave, dos comercios, repetición, alteración, tope y plazos",
    "D1.3": "la especificación y sus vectores, iguales en Node, Rust y Kotlin",
    "D1.4": "el manifiesto del despliegue y el inventario de claves",
    "D1.5": "abrir, cobrar por una tercera cuenta y reembolsar en testnet, con eventos y saldos",
  },
  D2: {
    "D2.1": "el tag del relayer resuelve al SHA del commit; la imagen, con su digest",
    "D2.2": "el run de CI en verde, con sus tests: reinicio, idempotencia, cuenta que paga la comisión y verificador",
    "D2.3": "un cobro enviado por el relayer y otro por la CLI, en testnet",
    "D2.4": "la salida del verificador para las llaves de los teléfonos de prueba",
  },
  D3: {
    "D3.1": "el tag firmado resuelve al SHA del commit",
    "D3.2": "el Release pasa verify-apk",
    "D3.3": "el run de CI en verde, con sus tests: máquina de estados, vectores y ES/EN",
    "D3.4": "dos aparatos en modo avión: un pago aceptado, cobrado después en testnet, y su repetición rechazada",
    "D3.5": "informe de cada aparato, con el guion, el resultado del verificador, el de la segunda firma y los límites",
    "D3.6": "capturas de separar el dinero, pagar y cobrar",
  },
};

/** Los repositorios donde puede correr una orden. */
export const REPOSITORIES = ["Protocolo_Raiz", "raiz-relayer"] as const;
/** Los programas que puede nombrar una orden. Ninguno es un shell que interprete el texto de la orden. */
const PROGRAMS = ["node", "bash", "gh", "python3"];
/** Lo que el CI no ve en la caja de la orden no debe ir ahí: una línea, sin caracteres de control. */
const PRINTABLE = /^[^\p{Cc}\p{Cf}]+$/u;

const isObject = (value: unknown): value is Record<string, unknown> => typeof value === "object" && value !== null && !Array.isArray(value);

/** Valida el índice entero y dice todo lo que está mal, no solo lo primero. */
export function parseIndex(source: string): EvidenceIndex {
  let raw: unknown;
  try {
    raw = JSON.parse(source);
  } catch (e) {
    throw new AcceptanceError("INDEX", `no es JSON: ${describeError(e)}`);
  }
  const problems: string[] = [];
  const fail = (where: string, what: string): void => void problems.push(`${where}: ${what}`);

  const object = (value: unknown, where: string, allowed: readonly string[]): Record<string, unknown> => {
    if (!isObject(value)) {
      fail(where, "tiene que ser un objeto");
      return {};
    }
    for (const key of Object.keys(value)) if (!allowed.includes(key)) fail(where, `campo desconocido: ${key}`);
    return value;
  };
  const line = (value: unknown, where: string): void => {
    if (typeof value !== "string" || value.trim() !== value || !PRINTABLE.test(value)) fail(where, "tiene que ser una línea de texto");
  };
  const text = (value: unknown, where: string): void => {
    const pair = object(value, where, ["es", "en"]);
    line(pair["es"], `${where}.es`);
    line(pair["en"], `${where}.en`);
  };
  const list = (value: unknown, where: string): unknown[] => {
    if (Array.isArray(value)) return value;
    fail(where, "tiene que ser una lista");
    return [];
  };

  const root = object(raw, "índice", ["schema", "deliverables"]);
  if (root["schema"] !== SCHEMA) fail("schema", `tiene que ser "${SCHEMA}"`);
  const deliverables = list(root["deliverables"], "deliverables");
  sameIds(deliverables, Object.keys(REQUIRED), "deliverables", fail);

  for (const entry of deliverables) {
    const deliverable = object(entry, "entregable", ["id", "title", "repo", "tag", "commit", "rows"]);
    const id = String(deliverable["id"]);
    text(deliverable["title"], `${id}.title`);
    if (!/^[\w-]+\/[\w-]+$/.test(String(deliverable["repo"]))) fail(`${id}.repo`, "tiene que ser dueño/repositorio");
    if (!/^v\d+\.\d+\.\d+(-(alpha|beta|rc)\.\d+)?$/.test(String(deliverable["tag"]))) fail(`${id}.tag`, "no es el tag de una versión");
    const commit = deliverable["commit"];
    if (commit !== null && !/^[0-9a-f]{40}$/.test(String(commit))) fail(`${id}.commit`, "tiene que ser el SHA completo o null");

    const rows = list(deliverable["rows"], `${id}.rows`);
    sameIds(rows, Object.keys(REQUIRED[id] ?? {}), `${id}.rows`, fail);
    for (const item of rows) {
      const row = object(item, `${id}.rows`, ["id", "claim", "links", "checks", "person", "pending", "complementary"]);
      const where = String(row["id"]);
      text(row["claim"], `${where}.claim`);
      if (row["person"] !== undefined) text(row["person"], `${where}.person`);
      if (row["pending"] !== undefined) text(row["pending"], `${where}.pending`);
      if (row["complementary"] !== undefined && row["complementary"] !== true) fail(`${where}.complementary`, "solo puede ser true");

      const links = list(row["links"], `${where}.links`);
      for (const [i, link] of links.entries()) {
        const { text: label, to } = object(link, `${where}.links[${i}]`, ["text", "to"]);
        text(label, `${where}.links[${i}].text`);
        if (typeof to !== "string" || !(isUrl(to) || isRepoLink(to))) fail(`${where}.links[${i}].to`, "tiene que ser una URL https o una ruta del repositorio");
      }
      const checks = list(row["checks"], `${where}.checks`);
      for (const [i, check] of checks.entries()) {
        const at = `${where}.checks[${i}]`;
        const { in: folder, run, output, expect } = object(check, at, ["in", "run", "output", "expect"]);
        text(expect, `${at}.expect`);
        if (output !== undefined) line(output, `${at}.output`);
        const [repository, ...rest] = String(folder).split("/");
        if (!(REPOSITORIES as readonly string[]).includes(repository ?? "") || (rest.length > 0 && !isRepoPath(rest.join("/")))) {
          fail(`${at}.in`, `tiene que empezar por ${REPOSITORIES.join(" o ")} y ser una carpeta suya`);
        }
        const argv = list(run, `${at}.run`);
        for (const [n, arg] of argv.entries()) line(arg, `${at}.run[${n}]`);
        if (!PROGRAMS.includes(String(argv[0]))) fail(`${at}.run`, `el programa tiene que ser uno de: ${PROGRAMS.join(", ")}`);
        // `bash -c` y `node -e` meterían un guion dentro de la orden: aquí solo se llama a archivos que están en el repositorio.
        if (argv[0] !== "gh" && !/^[\w./-]+\.(?:ts|mjs|js|sh|py)$/.test(String(argv[1]))) fail(`${at}.run`, "tiene que llamar a un archivo del repositorio");
      }
      if (row["pending"] === undefined && links.length === 0) fail(where, "no dice dónde está la prueba (links) ni que esté pendiente (pending)");
    }
  }
  if (problems.length > 0) throw new AcceptanceError("INDEX", `el índice no vale:\n${problems.map((p) => `  - ${p}`).join("\n")}`);
  return raw as EvidenceIndex;
}

/** Los mismos ids, en el mismo orden, sin repetir: la página sale en el orden de la tabla del SOW. */
function sameIds(items: unknown[], expected: string[], where: string, fail: (where: string, what: string) => void): void {
  const ids = items.map((item) => (isObject(item) ? String(item["id"]) : "?"));
  if (ids.join() !== expected.join()) fail(where, `tienen que ser ${expected.join(", ")}, en ese orden, y son ${ids.join(", ") || "ninguno"}`);
}

export const isUrl = (to: string): boolean => URL.canParse(to) && new URL(to).protocol === "https:" && PRINTABLE.test(to) && !/[\s()<>"]/.test(to);

/** Una ruta relativa, con `/`, que no sale del repositorio. */
export const isRepoPath = (to: string): boolean => /^[\w.-]+(?:\/[\w.-]+)*\/?$/.test(to) && !to.split("/").some((part) => part === ".." || part === ".");

/** Lo mismo y, si es un Markdown, con la sección que se abre: `docs/limits.md#el-pago-sin-señal`. */
export const isRepoLink = (to: string): boolean => {
  const [path = "", section, ...rest] = to.split("#");
  return isRepoPath(path) && rest.length === 0 && (section === undefined || (path.endsWith(".md") && /^[\p{L}\p{N}_-]+$/u.test(section)));
};

/** Qué falla en un enlace del repositorio, o `null`: el archivo está y, si el enlace lleva sección, el documento la tiene. */
export function repoLinkProblem(root: string, to: string): string | null {
  const [path = "", section] = to.split("#");
  if (!existsSync(join(root, path))) return `${to} no está en el repositorio`;
  if (section !== undefined && !sectionsOf(readFileSync(join(root, path), "utf8")).has(section)) return `${path} no tiene la sección #${section}`;
  return null;
}

/** Las secciones de un Markdown, con el nombre que les pone GitHub: el título en minúsculas, sin signos y con guiones por espacios. */
const sectionsOf = (markdown: string): Set<string> =>
  new Set([...markdown.matchAll(/^#{1,6} +(.+?)\s*$/gm)].map(([, title = ""]) => title.toLowerCase().replace(/[^\p{L}\p{M}\p{N} _-]/gu, "").replaceAll(" ", "-")));

export function readIndex(path: string): EvidenceIndex {
  let source: string;
  try {
    source = readFileSync(path, "utf8");
  } catch (e) {
    throw new AcceptanceError("INDEX", `no se puede leer ${path}: ${describeError(e)}`);
  }
  return parseIndex(source);
}

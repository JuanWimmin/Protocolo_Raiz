/**
 * El manifiesto de claves (esquema `raiz-ttl-manifest/1`; plan del SOW 2, 10.2): qué entradas de
 * cada contrato tiene que mantener vivas la CLI y cómo se enumeran. Hay uno por despliegue:
 * `ttl-manifest.json`, el de los cinco contratos de v2, y `pocket-manifest.json`, el de `pocket`.
 * El formato, con ejemplos, está en el README.
 *
 * El validador está hecho a mano, sin dependencias: recorre el documento entero, junta todos
 * los problemas y dice de cada uno qué campo falla y por qué.
 */
import { readFile } from "node:fs/promises";
import { StrKey } from "@stellar/stellar-sdk";
import { contentSha256 } from "./canonical.ts";
import { TtlError } from "./errors.ts";
import { ARG_TYPES, argProblem, type ArgType } from "./keys.ts";

export type { ArgType } from "./keys.ts";

export const MANIFEST_SCHEMA = "raiz-ttl-manifest/1";

/** El relleno de un ID o un hash que aún no existe: v2 no está desplegado. */
export const PENDING = "PENDIENTE-DESPLIEGUE-V2";

export type Durability = "instance" | "persistent";
/**
 * `debe-vivir`: la CLI la enumera y la mantiene. Las otras dos no se enumeran. `puede-archivarse`:
 * se restaura cuando haga falta. `vive-hasta-su-plazo`: la llamada que la crea la deja viva hasta
 * que deja de hacer falta, como lo de un bolsillo de `pocket`; después puede archivarse.
 */
export type Lifecycle = "debe-vivir" | "puede-archivarse" | "vive-hasta-su-plazo";

/** Un argumento fijo de una clave `static`: el valor como texto, o un campo del archivo de despliegue. */
export type ArgValue = string | { deployments: string };

/** Una clase de un contrato de RAÍZ del manifiesto. */
export interface ClassRef {
  contract: string;
  variant: string;
}

export type Enumerate =
  /** Una clave sin argumentos o, con `keys`, una por cada juego de argumentos fijos. */
  | { rule: "static"; keys?: ArgValue[][] }
  /** Una clave por cada elemento de la lista que guarda cada entrada de la clase `source`. */
  | { rule: "forEach"; source: ClassRef }
  /** Una clave por cada entero de 0 al valor de `counter` menos uno. */
  | { rule: "range"; counter: ClassRef }
  /** Una clave por cada elemento del archivo `list` que entrega quien opera. */
  | { rule: "list"; list: string };

/** La entrada debe vivir si su campo `field` vale uno de `in`; si no, puede archivarse. */
export interface When {
  field: string;
  in: string[];
}

export interface ClassDecl {
  variant: string;
  args: ArgType[];
  durability: Durability;
  lifecycle: Lifecycle;
  /** `null`: no se enumera (solo una clase que no debe vivir siempre). */
  enumerate: Enumerate | null;
  /** Es legítimo que la entrada no exista. */
  optional: boolean;
  when?: When | undefined;
}

export interface ContractDecl {
  id: string;
  wasmHash: string;
  /** Campo de `config()` → campo del archivo de despliegue con el que tiene que coincidir. */
  config: Record<string, string>;
  classes: ClassDecl[];
}

export type Executable = "stellar-asset" | "wasm";

/** Un contrato que no es de RAÍZ y que tiene entradas que RAÍZ necesita vivas. */
export interface ForeignDecl {
  id: string;
  /** El campo del archivo de despliegue que tiene que llevar el mismo ID. */
  deployments: string;
  executable: Executable;
  wasmHash?: string | undefined;
  classes: ClassDecl[];
}

export interface Manifest {
  schema: typeof MANIFEST_SCHEMA;
  notes: string[];
  network: string;
  networkPassphrase: string;
  contracts: Record<string, ContractDecl>;
  foreign: Record<string, ForeignDecl>;
}

const NAME = /^[a-z][a-z0-9_]*$/;
const VARIANT = /^[A-Za-z_][A-Za-z0-9_]{0,31}$/;
const LIST_NAME = /^[a-z][a-z0-9-]*$/;
const FIELD = /^[A-Za-z_][A-Za-z0-9_]{0,31}$/;
const HEX32 = /^[0-9a-f]{64}$/;
const RULES = ["static", "forEach", "range", "list"];

/** Lo que se dice de una clase que no se enumera, según su ciclo de vida. */
const NOT_ENUMERATED: Record<Exclude<Lifecycle, "debe-vivir">, string> = {
  "puede-archivarse": "una clase que puede archivarse no se enumera (null)",
  "vive-hasta-su-plazo": "una clase que vive hasta su plazo no se enumera (null): la mantiene su contrato",
};

/**
 * Los campos del archivo de despliegue que el manifiesto puede nombrar. `admin`, `operator` y
 * `blendPool` solo los trae el de v2; `pool`, solo el de `pocket`.
 */
export function deploymentsFields(contracts: readonly string[]): string[] {
  return ["admin", "operator", "asset.contract", "asset.issuer", "blendPool", "pool", ...contracts.map((c) => `contracts.${c}.id`)];
}

type Json = Record<string, unknown>;

class Checker {
  readonly problems: string[] = [];

  fail(path: string, message: string): undefined {
    this.problems.push(`${path}: ${message}`);
    return undefined;
  }

  /** Un objeto con solo los campos `allowed`; los de `required` tienen que estar. */
  object(raw: unknown, path: string, allowed: readonly string[], required: readonly string[] = allowed): Json | undefined {
    if (raw === undefined) return this.fail(path, "falta");
    if (typeof raw !== "object" || raw === null || Array.isArray(raw)) return this.fail(path, "tiene que ser un objeto");
    const o = raw as Json;
    for (const key of Object.keys(o)) if (!allowed.includes(key)) this.fail(join(path, key), "campo desconocido");
    for (const key of required) if (o[key] === undefined) this.fail(join(path, key), "falta");
    return o;
  }

  string(raw: unknown, path: string): string | undefined {
    if (raw === undefined) return undefined;
    if (typeof raw !== "string" || raw === "") return this.fail(path, "tiene que ser un texto no vacío");
    return raw;
  }

  oneOf<T extends string>(raw: unknown, path: string, values: readonly T[]): T | undefined {
    if (raw === undefined) return undefined;
    if (typeof raw !== "string" || !values.includes(raw as T)) {
      return this.fail(path, `tiene que ser ${values.map((v) => `"${v}"`).join(values.length === 2 ? " o " : ", ").replace(/, ([^,]*)$/, " o $1")}`);
    }
    return raw as T;
  }

  array(raw: unknown, path: string): unknown[] | undefined {
    if (raw === undefined) return undefined;
    if (!Array.isArray(raw)) return this.fail(path, "tiene que ser una lista");
    return raw;
  }
}

function join(path: string, key: string): string {
  return path === "" ? key : `${path}.${key}`;
}

/** Comprueba la forma de un manifiesto ya leído como JSON. Lanza `TtlError("MANIFEST")` con todos los problemas. */
export function parseManifest(raw: unknown, file: string): Manifest {
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) throw new TtlError("MANIFEST", `${file}: no es un objeto JSON`);
  const c = new Checker();
  const o = c.object(raw, "", ["schema", "notes", "network", "networkPassphrase", "contracts", "foreign"], ["schema", "network", "networkPassphrase", "contracts"]) as Json;
  if (o["schema"] !== undefined && o["schema"] !== MANIFEST_SCHEMA) {
    c.fail("schema", `tiene que ser "${MANIFEST_SCHEMA}" y es ${JSON.stringify(o["schema"])}`);
  }
  const notes = c.array(o["notes"], "notes") ?? [];
  notes.forEach((note, i) => c.string(note, `notes[${i}]`));
  const network = c.string(o["network"], "network") ?? "";
  const networkPassphrase = c.string(o["networkPassphrase"], "networkPassphrase") ?? "";

  const keysOf = (v: unknown): string[] => (typeof v === "object" && v !== null && !Array.isArray(v) ? Object.keys(v) : []);
  const contractsRaw = o["contracts"] === undefined ? undefined : c.object(o["contracts"], "contracts", keysOf(o["contracts"]), []);
  const foreignRaw = o["foreign"] === undefined ? {} : c.object(o["foreign"], "foreign", keysOf(o["foreign"]), []);
  const contractNames = Object.keys(contractsRaw ?? {});
  if (contractsRaw !== undefined && contractNames.length === 0) c.fail("contracts", "no declara ningún contrato");
  const fields = deploymentsFields(contractNames);

  const contracts: Record<string, ContractDecl> = {};
  for (const name of contractNames) {
    const path = `contracts.${name}`;
    if (!NAME.test(name)) c.fail(path, "el nombre de un contrato va en minúsculas, con cifras y guiones bajos");
    const d = c.object(contractsRaw?.[name], path, ["id", "wasmHash", "config", "classes"], ["id", "wasmHash", "classes"]);
    if (d === undefined) continue;
    const config: Record<string, string> = {};
    const configRaw = d["config"] === undefined ? {} : c.object(d["config"], `${path}.config`, Object.keys((d["config"] as Json | undefined) ?? {}), []);
    for (const [field, target] of Object.entries(configRaw ?? {})) {
      const at = `${path}.config.${field}`;
      if (!FIELD.test(field)) c.fail(at, "no es el nombre de un campo de config()");
      else if (typeof target !== "string" || !fields.includes(target)) c.fail(at, `${JSON.stringify(target)} no es un campo del archivo de despliegue (${fields.join(", ")})`);
      else config[field] = target;
    }
    contracts[name] = {
      id: contractId(c, d["id"], `${path}.id`),
      wasmHash: wasmHash(c, d["wasmHash"], `${path}.wasmHash`),
      config,
      classes: classes(c, d["classes"], path, name, fields, false),
    };
  }

  const foreign: Record<string, ForeignDecl> = {};
  for (const name of Object.keys(foreignRaw ?? {})) {
    const path = `foreign.${name}`;
    if (!NAME.test(name)) c.fail(path, "el nombre de un contrato va en minúsculas, con cifras y guiones bajos");
    if (contractNames.includes(name)) c.fail(path, `${name} ya es un contrato de RAÍZ del manifiesto`);
    const d = c.object(foreignRaw?.[name], path, ["id", "deployments", "executable", "wasmHash", "classes"], ["id", "deployments", "executable", "classes"]);
    if (d === undefined) continue;
    const executable = c.oneOf<Executable>(d["executable"], `${path}.executable`, ["stellar-asset", "wasm"]) ?? "wasm";
    if (executable === "wasm" && d["wasmHash"] === undefined) c.fail(`${path}.wasmHash`, "falta: un contrato ajeno con Wasm declara su hash");
    if (executable === "stellar-asset" && d["wasmHash"] !== undefined) c.fail(`${path}.wasmHash`, "el contrato de un activo no tiene Wasm");
    const deployments = d["deployments"];
    if (typeof deployments !== "string" || !fields.includes(deployments)) c.fail(`${path}.deployments`, `${JSON.stringify(deployments)} no es un campo del archivo de despliegue`);
    foreign[name] = {
      id: contractId(c, d["id"], `${path}.id`),
      deployments: typeof deployments === "string" ? deployments : "",
      executable,
      wasmHash: d["wasmHash"] === undefined ? undefined : wasmHash(c, d["wasmHash"], `${path}.wasmHash`),
      classes: classes(c, d["classes"], path, name, fields, true),
    };
  }

  references(c, contracts);
  if (c.problems.length > 0) {
    throw new TtlError("MANIFEST", `${file} no tiene la forma de ${MANIFEST_SCHEMA}:\n${c.problems.map((p) => `  - ${p}`).join("\n")}`);
  }
  return { schema: MANIFEST_SCHEMA, notes: notes as string[], network, networkPassphrase, contracts, foreign };
}

function contractId(c: Checker, raw: unknown, path: string): string {
  if (raw === undefined) return "";
  if (raw === PENDING) return PENDING;
  if (typeof raw !== "string" || !StrKey.isValidContract(raw)) return c.fail(path, `no es un ID de contrato (C…) ni el relleno ${PENDING}`) ?? "";
  return raw;
}

function wasmHash(c: Checker, raw: unknown, path: string): string {
  if (raw === undefined) return "";
  if (raw === PENDING) return PENDING;
  if (typeof raw !== "string" || !HEX32.test(raw)) return c.fail(path, `no es un hash de 64 cifras hexadecimales en minúscula ni el relleno ${PENDING}`) ?? "";
  return raw;
}

function classes(c: Checker, raw: unknown, path: string, contract: string, fields: string[], foreign: boolean): ClassDecl[] {
  const list = c.array(raw, `${path}.classes`);
  if (list === undefined) return [];
  if (list.length === 0) c.fail(`${path}.classes`, "no declara ninguna clase");
  const out: ClassDecl[] = [];
  const seen = new Set<string>();
  list.forEach((item, i) => {
    const at = `${path}.classes[${i}]`;
    const d = c.object(item, at, ["variant", "args", "durability", "lifecycle", "enumerate", "optional", "when"], ["variant", "args", "durability", "lifecycle", "enumerate"]);
    if (d === undefined) return;
    const variant = c.string(d["variant"], `${at}.variant`) ?? "";
    if (variant !== "" && !VARIANT.test(variant)) c.fail(`${at}.variant`, "no es el nombre de una variante (un símbolo de Soroban: letras, cifras y _, hasta 32)");
    if (variant !== "" && seen.has(variant)) c.fail(`${at}.variant`, `${variant} ya está en ${contract}`);
    seen.add(variant);
    const args: ArgType[] = [];
    (c.array(d["args"], `${at}.args`) ?? []).forEach((type, j) => {
      if (typeof type !== "string" || !ARG_TYPES.includes(type as ArgType)) {
        c.fail(`${at}.args[${j}]`, `el tipo ${JSON.stringify(type)} no está entre los que la CLI sabe codificar (${ARG_TYPES.join(", ")})`);
      } else args.push(type as ArgType);
    });
    const durability = c.oneOf<Durability>(d["durability"], `${at}.durability`, ["instance", "persistent"]);
    const lifecycle = c.oneOf<Lifecycle>(d["lifecycle"], `${at}.lifecycle`, ["debe-vivir", "puede-archivarse", "vive-hasta-su-plazo"]);
    const optional = d["optional"] === undefined ? false : d["optional"];
    if (typeof optional !== "boolean") c.fail(`${at}.optional`, "tiene que ser true o false");
    const enumerate = d["enumerate"] === null ? null : rule(c, d["enumerate"], `${at}.enumerate`, args, fields, foreign);
    if (d["enumerate"] === null && lifecycle === "debe-vivir") c.fail(`${at}.enumerate`, "una clase que debe vivir tiene que enumerarse");
    if (d["enumerate"] !== null && d["enumerate"] !== undefined && lifecycle !== undefined && lifecycle !== "debe-vivir") {
      c.fail(`${at}.enumerate`, NOT_ENUMERATED[lifecycle]);
    }
    const when = d["when"] === undefined ? undefined : whenOf(c, d["when"], `${at}.when`);
    if (when !== undefined && (lifecycle !== "debe-vivir" || durability !== "persistent")) {
      c.fail(`${at}.when`, "solo una clase persistente que debe vivir lleva when");
    }
    if (durability === "instance" && (enumerate?.rule !== "static" || enumerate.keys !== undefined || args.length > 0 || d["when"] !== undefined)) {
      c.fail(at, "una clase de instancia solo admite la regla static, sin argumentos ni when");
    } else if (enumerate?.rule === "static" && enumerate.keys === undefined && args.length > 0) {
      c.fail(at, "una clase static sin keys no lleva argumentos");
    }
    out.push({ variant, args, durability: durability ?? "persistent", lifecycle: lifecycle ?? "debe-vivir", enumerate, optional: optional === true, when });
  });
  return out;
}

function rule(c: Checker, raw: unknown, path: string, args: ArgType[], fields: string[], foreign: boolean): Enumerate | null {
  const d = c.object(raw, path, ["rule", "keys", "source", "counter", "list"], ["rule"]);
  if (d === undefined) return null;
  const name = c.oneOf(d["rule"], `${path}.rule`, RULES);
  if (name === undefined) return null;
  if (foreign && name !== "static") {
    c.fail(`${path}.rule`, "una clase ajena solo admite static");
    return null;
  }
  const own: Record<string, string> = { static: "keys", forEach: "source", range: "counter", list: "list" };
  for (const key of Object.keys(d)) if (key !== "rule" && key !== own[name]) c.fail(`${path}.${key}`, `no va con la regla ${name}`);
  if (name !== "static" && d[own[name] as string] === undefined) {
    c.fail(`${path}.${own[name]}`, "falta");
    return null;
  }
  switch (name) {
    case "static": {
      if (d["keys"] === undefined) return { rule: "static" };
      const keys: ArgValue[][] = [];
      (c.array(d["keys"], `${path}.keys`) ?? []).forEach((key, i) => {
        const at = `${path}.keys[${i}]`;
        const values = c.array(key, at);
        if (values === undefined) return;
        if (values.length !== args.length) {
          c.fail(at, `lleva ${values.length} argumentos y la clase tiene ${args.length}`);
          return;
        }
        const parsed: ArgValue[] = [];
        values.forEach((value, j) => {
          const type = args[j] as ArgType;
          if (typeof value === "string") {
            const problem = argProblem(type, value);
            if (problem !== undefined) c.fail(`${at}[${j}]`, problem);
            parsed.push(value);
          } else {
            const ref = c.object(value, `${at}[${j}]`, ["deployments"]);
            const target = ref?.["deployments"];
            if (typeof target !== "string" || !fields.includes(target)) c.fail(`${at}[${j}].deployments`, `${JSON.stringify(target)} no es un campo del archivo de despliegue`);
            else if (type !== "Address") c.fail(`${at}[${j}]`, `un campo del archivo de despliegue es una dirección y el argumento es ${type}`);
            else parsed.push({ deployments: target });
          }
        });
        keys.push(parsed);
      });
      if (keys.length === 0) c.fail(`${path}.keys`, "tiene que ser una lista no vacía");
      return { rule: "static", keys };
    }
    case "forEach": {
      if (args.length !== 1) c.fail(path, "una clase forEach lleva un argumento: el elemento de la lista");
      const source = classRef(c, d["source"], `${path}.source`);
      return source === undefined ? null : { rule: "forEach", source };
    }
    case "range": {
      if (args.length !== 1 || (args[0] !== "u32" && args[0] !== "u64")) c.fail(path, "una clase range lleva un argumento entero (u32 o u64)");
      const counter = classRef(c, d["counter"], `${path}.counter`);
      return counter === undefined ? null : { rule: "range", counter };
    }
    case "list": {
      if (args.length === 0) c.fail(path, "una clase list lleva argumentos: los de cada elemento de la lista");
      const list = d["list"];
      if (typeof list !== "string" || !LIST_NAME.test(list)) {
        c.fail(`${path}.list`, "el nombre de una lista va en minúsculas, con cifras y guiones");
        return null;
      }
      return { rule: "list", list };
    }
  }
  return null;
}

function classRef(c: Checker, raw: unknown, path: string): ClassRef | undefined {
  const d = c.object(raw, path, ["contract", "variant"]);
  const contract = c.string(d?.["contract"], `${path}.contract`);
  const variant = c.string(d?.["variant"], `${path}.variant`);
  return contract === undefined || variant === undefined ? undefined : { contract, variant };
}

function whenOf(c: Checker, raw: unknown, path: string): When | undefined {
  const d = c.object(raw, path, ["field", "in"]);
  if (d === undefined) return undefined;
  const field = c.string(d["field"], `${path}.field`);
  if (field !== undefined && !FIELD.test(field)) c.fail(`${path}.field`, "no es el nombre de un campo");
  const values = d["in"];
  if (!Array.isArray(values) || values.length === 0 || values.some((v) => typeof v !== "string" || v === "")) {
    c.fail(`${path}.in`, "tiene que ser una lista de valores no vacía");
    return undefined;
  }
  return field === undefined ? undefined : { field, in: values as string[] };
}

/** Las fuentes de forEach y los contadores de range existen, son de la forma debida y no hacen ciclos. */
function references(c: Checker, contracts: Record<string, ContractDecl>): void {
  const find = (ref: ClassRef): ClassDecl | undefined => contracts[ref.contract]?.classes.find((k) => k.variant === ref.variant);
  for (const [name, contract] of Object.entries(contracts)) {
    contract.classes.forEach((k, i) => {
      const at = `contracts.${name}.classes[${i}].enumerate`;
      const e = k.enumerate;
      if (e?.rule === "forEach") {
        const source = find(e.source);
        if (contracts[e.source.contract] === undefined) c.fail(`${at}.source`, `${e.source.contract} no es un contrato de RAÍZ del manifiesto`);
        else if (source === undefined) c.fail(`${at}.source`, `${e.source.contract} no tiene la clase ${e.source.variant}`);
        else if (source.durability !== "persistent" || source.enumerate === null) {
          c.fail(`${at}.source`, `${e.source.contract}.${e.source.variant} no puede ser fuente: tiene que ser una clase persistente que se enumera`);
        }
      }
      if (e?.rule === "range") {
        const counter = find(e.counter);
        if (contracts[e.counter.contract] === undefined) c.fail(`${at}.counter`, `${e.counter.contract} no es un contrato de RAÍZ del manifiesto`);
        else if (counter === undefined) c.fail(`${at}.counter`, `${e.counter.contract} no tiene la clase ${e.counter.variant}`);
        else if (counter.durability !== "persistent" || counter.enumerate?.rule !== "static" || counter.enumerate.keys !== undefined || counter.args.length > 0) {
          c.fail(
            `${at}.counter`,
            `${e.counter.contract}.${e.counter.variant} no es un contador: tiene que ser una clase persistente con la regla static y sin argumentos`,
          );
        }
      }
    });
  }
  // Ciclos de forEach, en el orden del manifiesto: se informa el primero que se encuentra.
  const done = new Set<string>();
  for (const [name, contract] of Object.entries(contracts)) {
    for (const k of contract.classes) {
      const path: string[] = [];
      let ref: ClassRef | undefined = { contract: name, variant: k.variant };
      while (ref !== undefined) {
        const id = `${ref.contract}.${ref.variant}`;
        if (done.has(id)) break;
        if (path.includes(id)) {
          c.fail("contracts", `forEach en ciclo: ${[...path.slice(path.indexOf(id)), id].join(" → ")}`);
          path.forEach((p) => done.add(p));
          return;
        }
        path.push(id);
        const e: Enumerate | null | undefined = find(ref)?.enumerate;
        ref = e?.rule === "forEach" ? e.source : undefined;
      }
      path.forEach((p) => done.add(p));
    }
  }
}

/** Los campos que aún llevan el relleno, en el orden del manifiesto. */
export function pendingFields(m: Manifest): string[] {
  const out: string[] = [];
  for (const [name, d] of Object.entries(m.contracts)) {
    if (d.id === PENDING) out.push(`contracts.${name}.id`);
    if (d.wasmHash === PENDING) out.push(`contracts.${name}.wasmHash`);
  }
  for (const [name, d] of Object.entries(m.foreign)) {
    if (d.id === PENDING) out.push(`foreign.${name}.id`);
    if (d.wasmHash === PENDING) out.push(`foreign.${name}.wasmHash`);
  }
  return out;
}

/** Lee y comprueba el manifiesto; `sha256` es la huella de su contenido JSON, para el plan. */
export async function readManifest(path: string): Promise<{ manifest: Manifest; sha256: string }> {
  let text: string;
  try {
    text = await readFile(path, "utf8");
  } catch (e) {
    throw new TtlError("MANIFEST", `${path}: no se puede leer (${(e as Error).message})`);
  }
  let raw: unknown;
  try {
    raw = JSON.parse(text);
  } catch (e) {
    throw new TtlError("MANIFEST", `${path}: no es JSON (${(e as Error).message})`);
  }
  return { manifest: parseManifest(raw, path), sha256: contentSha256(raw) };
}

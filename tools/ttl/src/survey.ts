/**
 * Validar, enumerar y leer el estado: lo que hacen `check` y `plan` antes de decidir nada.
 *
 * Validación (10.2, "Lo que valida antes de escribir nada"):
 *  - el manifiesto tiene la forma del esquema y ya no lleva relleno;
 *  - el manifiesto y el archivo de su despliegue (`deployments.json` o `deployments.pocket.json`)
 *    dicen la misma red, los mismos ID y los mismos hashes;
 *  - el RPC es de la red del manifiesto;
 *  - cada contrato existe y ejecuta el Wasm declarado (el ajeno, el contrato de un activo);
 *  - `config()` de cada contrato devuelve las referencias de ese archivo;
 *  - cada clave enumerada existe, o su clase es `optional`; las de instancia, dentro de la
 *    entrada de instancia de su contrato.
 *
 * Enumeración: de las reglas del manifiesto, del archivo de despliegue, de las listas de quien opera
 * y de las entradas índice, que se leen con `getLedgerEntries`, sin simular. Las clases se
 * resuelven por niveles: primero las que no dependen de otra (`static`, `list`), después las que
 * dependen de una ya leída (`forEach` de su fuente, `range` de su contador).
 *
 * Estado: viva (con su TTL en ledgers por encima del último), archivada (el TTL venció o la
 * entrada se desalojó: `liveUntilLedgerSeq` ausente, 0 o que no pasa del último ledger) o
 * ausente. El tamaño es el del XDR de su `LedgerEntryData`.
 */
import { basename } from "node:path";
import { Account, Address, contract, Contract, TimeoutInfinite, TransactionBuilder, xdr } from "@stellar/stellar-sdk";
import { deploymentsValue, readDeployments, type Deployments } from "./deployments.ts";
import { TtlError } from "./errors.ts";
import { checkClasses } from "./classes.ts";
import { argProblem, argText, classKey, codeKey, contractDataKey, encodeArg, instanceKey, scValTypeName } from "./keys.ts";
import { readLimits, type NetworkLimits } from "./limits.ts";
import { readList, type OperatorList } from "./lists.ts";
import { type ClassDecl, type Manifest, PENDING, pendingFields, readManifest } from "./manifest.ts";
import { call, readEntries, type LedgerEntryRead, type Reads, type TtlNetwork } from "./network.ts";

export interface SurveyInputs {
  manifestPath: string;
  deploymentsPath: string;
  /** Nombre de cada lista del manifiesto → su archivo. */
  lists: Record<string, string>;
  /** Con él, el manifiesto tiene que tener exactamente sus clases (completitud, primer nivel). */
  keyClassesPath?: string | undefined;
  net: TtlNetwork;
}

export type EntryStatus = "live" | "archived" | "absent";

export interface EntryState {
  /** El nombre del contrato en el manifiesto (`pool`…, o el de un ajeno, como `asset`). */
  contract: string;
  foreign: boolean;
  /** La variante de la clase, o `instance` y `wasm` para la instancia y el código. */
  class: string;
  /** Los argumentos de la clave, como texto. */
  args: string[];
  /** La clave (`LedgerKey`) en XDR base64. */
  key: string;
  status: EntryStatus;
  liveUntilLedgerSeq?: number | undefined;
  /** Ledgers de vida por encima del último ledger leído (solo las vivas). */
  ttl?: number | undefined;
  /** Bytes del XDR de su `LedgerEntryData` (las que existen). */
  size?: number | undefined;
  optional: boolean;
  /** Si la clase lleva `when`, si se cumple. */
  when?: boolean | undefined;
  /** Debe vivir: su clase debe vivir y, si lleva `when`, se cumple. */
  mustLive: boolean;
}

export interface Survey {
  manifest: Manifest;
  deployments: Deployments;
  latestLedger: number;
  limits: NetworkLimits;
  /** Huellas del contenido de las entradas, para el plan. */
  inputs: { manifest: string; deployments: string; lists: Record<string, { sha256: string; ledger?: number | undefined }> };
  entries: EntryState[];
}

export function entryLabel(e: Pick<EntryState, "contract" | "class" | "args">): string {
  return `${e.contract} ${e.class}${e.args.length > 0 ? `(${e.args.join(", ")})` : ""}`;
}

/** Una clase del manifiesto, con su contrato. */
interface Node {
  contract: string;
  id: string;
  foreign: boolean;
  decl: ClassDecl;
  order: number;
}

/** Una clave enumerada y leída, con su valor si la red lo dio. */
interface Read {
  state: EntryState;
  value?: xdr.ScVal | undefined;
}

export async function survey(inputs: SurveyInputs): Promise<Survey> {
  const { manifest, sha256: manifestSha } = await readManifest(inputs.manifestPath);
  if (inputs.keyClassesPath !== undefined) await checkClasses(manifest, inputs.keyClassesPath);
  const pending = pendingFields(manifest);
  if (pending.length > 0) {
    throw new TtlError(
      "MANIFEST",
      `el manifiesto aún lleva el relleno ${PENDING} en ${pending.join(", ")}: tras el despliegue, copia los ID y los hashes de ${basename(inputs.deploymentsPath)}`,
    );
  }
  const { deployments, sha256: deploymentsSha } = await readDeployments(inputs.deploymentsPath);
  agreement(manifest, deployments);
  const lists = await readLists(manifest, inputs.lists);

  const network = await call("getNetwork", () => inputs.net.getNetwork());
  if (network.passphrase !== manifest.networkPassphrase) {
    throw new TtlError("NETWORK", `el RPC es de la red "${network.passphrase}" y el manifiesto es de "${manifest.networkPassphrase}"`);
  }
  const limits = await readLimits(inputs.net);
  let latestLedger = 0;
  const read = async (keys: xdr.LedgerKey[]): Promise<Reads> => {
    const reads = await readEntries(inputs.net, keys);
    latestLedger = Math.max(latestLedger, reads.latestLedger);
    return reads;
  };

  // Contratos: instancia y código.
  const raiz = Object.entries(manifest.contracts);
  const foreign = Object.entries(manifest.foreign);
  const first = await read([
    ...raiz.flatMap(([, d]) => [instanceKey(d.id), codeKey(d.wasmHash)]),
    ...foreign.map(([, d]) => instanceKey(d.id)),
  ]);
  const problems: string[] = [];
  const missing: string[] = [];
  const reads: Read[] = [];
  for (const [name, d] of [...raiz, ...foreign]) {
    const isForeign = Object.hasOwn(manifest.foreign, name) && !Object.hasOwn(manifest.contracts, name);
    const entry = first.byKey.get(instanceKey(d.id).toXdr("base64"));
    if (entry === undefined) {
      problems.push(`${name}: el contrato ${d.id} no existe en la red`);
      continue;
    }
    const data = xdr.LedgerEntryData.fromXdr(entry.xdr, "base64");
    const val = data.type === "contractData" ? data.contractData.val : undefined;
    if (val?.type !== "scvContractInstance") {
      problems.push(`${name}: la entrada de instancia de ${d.id} no es una instancia de contrato`);
      continue;
    }
    const exe = val.instance.executable;
    const expected = isForeign ? manifest.foreign[name]?.executable : "wasm";
    if (expected === "stellar-asset") {
      if (exe.type !== "contractExecutableStellarAsset") {
        problems.push(`${name}: el contrato ${d.id} ejecuta un Wasm y el manifiesto declara el contrato de un activo (stellar-asset)`);
      }
    } else if (exe.type !== "contractExecutableWasm") {
      problems.push(`${name}: el contrato ${d.id} es el contrato de un activo y el manifiesto declara el Wasm ${d.wasmHash}`);
    } else if (Buffer.from(exe.wasmHash.value).toString("hex") !== d.wasmHash) {
      problems.push(`${name}: el contrato ejecuta el Wasm ${Buffer.from(exe.wasmHash.value).toString("hex")} y el manifiesto declara ${d.wasmHash}`);
    }
    const hash = isForeign ? undefined : d.wasmHash;
    if (hash === undefined) continue;
    reads.push(state({ contract: name, foreign: false, class: "instance", args: [], key: instanceKey(d.id), optional: false, mustLive: true }, entry));
    const code = first.byKey.get(codeKey(hash).toXdr("base64"));
    if (code === undefined) missing.push(`${name} wasm: el código ${hash} no está en la red`);
    else reads.push(state({ contract: name, foreign: false, class: "wasm", args: [], key: codeKey(hash), optional: false, mustLive: true }, code));
    // Las clases de instancia viven dentro de la instancia.
    const stored = new Set((val.instance.storage ?? []).map((m) => m.key.toXdr("base64")));
    for (const k of manifest.contracts[name]?.classes ?? []) {
      if (k.durability === "instance" && !k.optional && !stored.has(classKey(k.variant, []).toXdr("base64"))) {
        missing.push(`la instancia de ${name} no tiene la clave ${k.variant}, y su clase no es optional`);
      }
    }
  }
  if (problems.length > 0) throw new TtlError("CONTRACT", problems.join("\n"));
  await checkConfig(inputs.net, manifest, deployments);

  // Las clases persistentes, por niveles.
  const nodes: Node[] = [];
  let order = 0;
  for (const [name, d] of raiz) for (const k of d.classes) nodes.push({ contract: name, id: d.id, foreign: false, decl: k, order: order++ });
  for (const [name, d] of foreign) for (const k of d.classes) nodes.push({ contract: name, id: d.id, foreign: true, decl: k, order: order++ });
  const todo = nodes.filter((n) => n.decl.durability === "persistent" && n.decl.enumerate !== null);
  const done = new Map<string, Read[]>();
  const idOf = (contractName: string, variant: string): string => `${contractName}.${variant}`;
  while (todo.length > 0) {
    const level = todo.filter((n) => {
      const e = n.decl.enumerate;
      if (e?.rule === "forEach") return done.has(idOf(e.source.contract, e.source.variant));
      if (e?.rule === "range") return done.has(idOf(e.counter.contract, e.counter.variant));
      return true;
    });
    if (level.length === 0) throw new TtlError("MANIFEST", "las reglas forEach y range del manifiesto no se pueden resolver");
    const planned = level.map((n) => ({ node: n, args: argsOf(n, done, deployments, lists) }));
    const keys = planned.flatMap(({ node, args }) => args.map((a) => keyOf(node, a)));
    const got = await read(keys);
    for (const { node, args } of planned) {
      const out: Read[] = [];
      for (const a of args) {
        const key = keyOf(node, a);
        const entry = got.byKey.get(key.toXdr("base64"));
        const base = { contract: node.contract, foreign: node.foreign, class: node.decl.variant, args: a, key, optional: node.decl.optional, mustLive: node.decl.lifecycle === "debe-vivir" };
        const r = state(base, entry);
        if (r.state.status === "absent" && !node.decl.optional) missing.push(`${entryLabel(r.state)} no existe en la red y su clase no es optional`);
        if (node.decl.when !== undefined && r.value !== undefined) {
          r.state.when = holds(r.state, r.value, node.decl.when.field, node.decl.when.in);
          r.state.mustLive = r.state.mustLive && r.state.when;
        }
        out.push(r);
      }
      done.set(idOf(node.contract, node.decl.variant), out);
      reads.push(...out);
      todo.splice(todo.indexOf(node), 1);
    }
  }
  if (missing.length > 0) throw new TtlError("MISSING", missing.join("\n"));

  // El estado, con el último ledger que vio el RPC en todas las lecturas.
  const entries = reads.map((r) => classify(r.state, latestLedger));
  const rank = new Map(nodes.map((n) => [idOf(n.contract, n.decl.variant), n.order]));
  const contractRank = new Map([...raiz, ...foreign].map(([name], i) => [name, i]));
  const keyBytes = (e: EntryState): Buffer => Buffer.from(e.key, "base64");
  entries.sort(
    (a, b) =>
      (contractRank.get(a.contract) ?? 0) - (contractRank.get(b.contract) ?? 0) ||
      classRank(a, rank) - classRank(b, rank) ||
      Buffer.compare(keyBytes(a), keyBytes(b)),
  );
  return {
    manifest,
    deployments,
    latestLedger,
    limits,
    inputs: {
      manifest: manifestSha,
      deployments: deploymentsSha,
      lists: Object.fromEntries(Object.values(lists).map((l) => [l.name, { sha256: l.sha256, ledger: l.ledger }])),
    },
    entries,
  };
}

function classRank(e: EntryState, rank: Map<string, number>): number {
  if (e.class === "instance") return -2;
  if (e.class === "wasm") return -1;
  return rank.get(`${e.contract}.${e.class}`) ?? 0;
}

/** El manifiesto y el archivo de su despliegue dicen la misma red, los mismos ID y los mismos hashes. */
function agreement(m: Manifest, d: Deployments): void {
  const problems: string[] = [];
  const differ = (field: string, a: string, b: string, quote = false): void => {
    if (a !== b) problems.push(quote ? `${field}: el manifiesto dice "${a}" y ${d.file} dice "${b}"` : `${field}: el manifiesto dice ${a} y ${d.file} dice ${b}`);
  };
  differ("network", m.network, d.network, true);
  differ("networkPassphrase", m.networkPassphrase, d.networkPassphrase, true);
  for (const [name, c] of Object.entries(m.contracts)) {
    const deployed = d.contracts[name];
    if (deployed === undefined) {
      problems.push(`contracts.${name}: está en el manifiesto y no en ${d.file}`);
      continue;
    }
    differ(`contracts.${name}.id`, c.id, deployed.id);
    differ(`contracts.${name}.wasmHash`, c.wasmHash, deployed.wasmHash);
  }
  for (const [name, f] of Object.entries(m.foreign)) differ(`foreign.${name}.id`, f.id, deploymentsValue(d, f.deployments) ?? "(nada)");
  for (const { path, field } of namedFields(m)) {
    if (deploymentsValue(d, field) === undefined) problems.push(`${path}: ${d.file} no tiene ${field}`);
  }
  if (problems.length > 0) throw new TtlError("MISMATCH", problems.join("\n"));
}

/**
 * Los campos del archivo de despliegue que el manifiesto nombra en `config` y en los argumentos de
 * sus claves fijas. Su esquema admite los de los dos archivos, y cada uno trae los suyos.
 */
function namedFields(m: Manifest): { path: string; field: string }[] {
  const out: { path: string; field: string }[] = [];
  for (const [name, c] of Object.entries(m.contracts)) {
    for (const [field, target] of Object.entries(c.config)) out.push({ path: `contracts.${name}.config.${field}`, field: target });
  }
  for (const [group, all] of [["contracts", m.contracts], ["foreign", m.foreign]] as const) {
    for (const [name, c] of Object.entries(all)) {
      for (const { variant, enumerate } of c.classes) {
        if (enumerate?.rule !== "static") continue;
        for (const arg of (enumerate.keys ?? []).flat()) {
          if (typeof arg !== "string") out.push({ path: `${group}.${name}.classes.${variant}`, field: arg.deployments });
        }
      }
    }
  }
  return out;
}

async function readLists(m: Manifest, paths: Record<string, string>): Promise<Record<string, OperatorList>> {
  const used = new Map<string, { contract: string; decl: ClassDecl }>();
  for (const [name, c] of Object.entries(m.contracts)) {
    for (const k of c.classes) if (k.enumerate?.rule === "list") used.set(k.enumerate.list, { contract: name, decl: k });
  }
  for (const name of Object.keys(paths)) {
    if (!used.has(name)) throw new TtlError("USAGE", `--list ${name}: el manifiesto no tiene ninguna clase con esa lista`);
  }
  const out: Record<string, OperatorList> = {};
  for (const [name, { contract: contractName, decl }] of used) {
    const path = paths[name];
    if (path === undefined) throw new TtlError("USAGE", `falta --list ${name}=ARCHIVO: ${contractName}.${decl.variant} se enumera con esa lista`);
    const list = await readList(name, path);
    const id = m.contracts[contractName]?.id ?? "";
    const fail = (what: string): never => {
      throw new TtlError("LIST", `${path}: ${what}`);
    };
    if (list.contract !== id) fail(`la lista ${name} es del contrato ${list.contract} y ${contractName} es ${id}`);
    if (list.variant !== decl.variant) fail(`la lista ${name} es de la clase ${list.variant} y en el manifiesto es de ${decl.variant}`);
    const seen = new Set<string>();
    list.items.forEach((item, i) => {
      if (item.length !== decl.args.length) fail(`items[${i}]: lleva ${item.length} valores y ${decl.variant} tiene ${decl.args.length} argumentos`);
      item.forEach((value, j) => {
        const problem = argProblem(decl.args[j] as never, value);
        if (problem !== undefined) fail(`items[${i}][${j}]: ${problem}`);
      });
      const text = item.join(", ");
      if (seen.has(text)) fail(`items[${i}]: repite ${text}`);
      seen.add(text);
    });
    out[name] = list;
  }
  return out;
}

/** `config()` de cada contrato, simulado, devuelve las referencias del archivo de su despliegue. */
async function checkConfig(net: TtlNetwork, m: Manifest, d: Deployments): Promise<void> {
  const problems: string[] = [];
  for (const [name, c] of Object.entries(m.contracts)) {
    if (Object.keys(c.config).length === 0) continue;
    const tx = new TransactionBuilder(new Account(contract.NULL_ACCOUNT, "0"), { fee: "100", networkPassphrase: m.networkPassphrase })
      .addOperation(new Contract(c.id).call("config"))
      .setTimeout(TimeoutInfinite)
      .build();
    const sim = await call(`simulateTransaction de config() de ${name}`, () => net.simulateTransaction(tx));
    const result = sim.results?.[0]?.xdr;
    if (sim.error !== undefined || result === undefined) {
      problems.push(`${name}: config() falló en la simulación: ${sim.error ?? "sin resultado"}`);
      continue;
    }
    const value = xdr.ScVal.fromXdr(result, "base64");
    if (value.type !== "scvMap") {
      problems.push(`${name}: config() no devolvió un struct (devolvió un ${scValTypeName(value)})`);
      continue;
    }
    for (const [field, target] of Object.entries(c.config)) {
      const got = fieldOf(value, field);
      const want = deploymentsValue(d, target) ?? "";
      if (got === undefined) problems.push(`${name}: config() no tiene el campo ${field}`);
      else if (got.type !== "scvAddress") problems.push(`${name}: config().${field} no es una dirección (es un ${scValTypeName(got)})`);
      else {
        const text = Address.fromScAddress(got.address).toString();
        if (text !== want) problems.push(`${name}: config().${field} es ${text} y ${d.file} (${target}) dice ${want}`);
      }
    }
  }
  if (problems.length > 0) throw new TtlError("CONTRACT", problems.join("\n"));
}

function fieldOf(map: xdr.ScVal, field: string): xdr.ScVal | undefined {
  if (map.type !== "scvMap") return undefined;
  return (map.map ?? []).find((e) => e.key.type === "scvSymbol" && e.key.sym.toString() === field)?.val;
}

/** Los argumentos de las claves de una clase, ya resueltas las clases de las que depende. */
function argsOf(n: Node, done: Map<string, Read[]>, d: Deployments, lists: Record<string, OperatorList>): string[][] {
  const e = n.decl.enumerate;
  switch (e?.rule) {
    case "static":
      if (e.keys === undefined) return [[]];
      return e.keys.map((key) => key.map((v) => (typeof v === "string" ? v : (deploymentsValue(d, v.deployments) ?? ""))));
    case "list":
      return lists[e.list]?.items ?? [];
    case "range": {
      const counters = done.get(`${e.counter.contract}.${e.counter.variant}`) ?? [];
      const out: string[][] = [];
      for (const counter of counters) {
        if (counter.value === undefined) continue;
        const v = counter.value;
        if (v.type !== "scvU32" && v.type !== "scvU64") {
          throw new TtlError("INDEX", `${entryLabel(counter.state)}: es el contador de ${n.contract}.${n.decl.variant} y no es un u32 ni un u64 (es un ${scValTypeName(v)})`);
        }
        const count = v.type === "scvU32" ? BigInt(v.u32) : v.u64;
        for (let i = 0n; i < count; i += 1n) out.push([i.toString()]);
      }
      return out;
    }
    case "forEach": {
      const sources = done.get(`${e.source.contract}.${e.source.variant}`) ?? [];
      const type = n.decl.args[0] as never;
      const seen = new Set<string>();
      const out: string[][] = [];
      for (const source of sources) {
        if (source.value === undefined) continue;
        const v = source.value;
        if (v.type !== "scvVec") {
          throw new TtlError("INDEX", `${entryLabel(source.state)}: es la fuente de ${n.contract}.${n.decl.variant} y no es un vec (es un ${scValTypeName(v)})`);
        }
        (v.vec ?? []).forEach((item, i) => {
          const text = argText(type, item);
          if (text === undefined) throw new TtlError("INDEX", `${entryLabel(source.state)}[${i}]: no es un ${type} (es un ${scValTypeName(item)})`);
          if (!seen.has(text)) out.push([text]);
          seen.add(text);
        });
      }
      return out;
    }
    default:
      return [];
  }
}

function keyOf(n: Node, args: string[]): xdr.LedgerKey {
  return contractDataKey(
    n.id,
    classKey(
      n.decl.variant,
      args.map((a, i) => encodeArg(n.decl.args[i] as never, a)),
    ),
  );
}

/** El estado de una clave leída, sin clasificar aún por ledger. */
function state(base: Omit<EntryState, "status" | "key"> & { key: xdr.LedgerKey }, entry: LedgerEntryRead | undefined): Read {
  const s: EntryState = { ...base, key: base.key.toXdr("base64"), status: entry === undefined ? "absent" : "live" };
  if (entry === undefined) return { state: s };
  const data = xdr.LedgerEntryData.fromXdr(entry.xdr, "base64");
  s.size = Buffer.from(entry.xdr, "base64").length;
  s.liveUntilLedgerSeq = entry.liveUntilLedgerSeq;
  return { state: s, value: data.type === "contractData" ? data.contractData.val : undefined };
}

function classify(s: EntryState, latestLedger: number): EntryState {
  if (s.status === "absent") return s;
  const until = s.liveUntilLedgerSeq;
  // Una entrada que vive hasta el último ledger ya no vive en el siguiente, que es donde se aplicaría el plan.
  if (until === undefined || until <= latestLedger) return { ...s, status: "archived", ttl: undefined };
  return { ...s, status: "live", ttl: until - latestLedger };
}

/** ¿Vale el campo `field` del valor de la entrada uno de `values`? */
function holds(s: EntryState, value: xdr.ScVal, field: string, values: string[]): boolean {
  const fail = (why: string): never => {
    throw new TtlError("INDEX", `${entryLabel(s)}: when no se puede evaluar: ${why}`);
  };
  if (value.type !== "scvMap") return fail(`el valor no es un struct (es un ${scValTypeName(value)})`);
  const v = fieldOf(value, field) ?? fail(`el valor no tiene el campo ${field}`);
  let text: string;
  if (v.type === "scvVec" && v.vec?.length === 1 && v.vec[0]?.type === "scvSymbol") text = v.vec[0].sym.toString();
  else if (v.type === "scvSymbol") text = v.sym.toString();
  else if (v.type === "scvBool") text = String(v.b);
  else if (v.type === "scvU32") text = String(v.u32);
  else if (v.type === "scvU64") text = v.u64.toString();
  else if (v.type === "scvString") text = v.str.toString();
  else return fail(`el campo ${field} es un ${scValTypeName(v)}, y when compara enums sin datos, símbolos, booleanos, enteros y textos`);
  return values.includes(text);
}

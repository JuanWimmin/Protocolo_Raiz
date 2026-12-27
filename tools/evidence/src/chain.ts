// Lectura de transacciones guardadas: sobre, resultado y metadatos en XDR tal como los devuelve
// `getTransaction`. Sin red. Acepta los metadatos de hoy (TransactionMeta v4, Protocolo 23 en
// adelante: los eventos de contrato van en cada operación, los de la transacción, como las
// comisiones, aparte, y los diagnósticos en su lista) y los anteriores (v3: en sorobanMeta).
import {
  Address,
  Asset,
  FeeBumpTransaction,
  Keypair,
  StrKey,
  Transaction,
  TransactionBuilder,
  extractBaseAddress,
  scValToNative,
  xdr,
} from "@stellar/stellar-sdk";
import { toHex } from "./ids.ts";

/** Una dirección M… (muxed) es su cuenta base G… con un id: para la red, la misma cuenta. */
export function baseAccount(address: string): string {
  return StrKey.isValidMed25519PublicKey(address) ? extractBaseAddress(address) : address;
}

export interface DecodedTx {
  readonly tx: Transaction;
  readonly hash: string;
  readonly result: xdr.TransactionResult;
  readonly meta: xdr.TransactionMeta;
}

/** Decodifica sobre, resultado y metadatos y recalcula el hash del sobre con la passphrase. */
export function decodeTx(
  envelopeXdr: string,
  resultXdr: string,
  resultMetaXdr: string,
  networkPassphrase: string,
): DecodedTx {
  let parsed: Transaction | FeeBumpTransaction;
  try {
    parsed = TransactionBuilder.fromXdr(envelopeXdr, networkPassphrase);
  } catch (error) {
    throw new Error(`el sobre no se puede decodificar: ${(error as Error).message}`);
  }
  if (parsed instanceof FeeBumpTransaction) {
    throw new Error("el sobre es un fee bump: la herramienta no envía ninguno");
  }
  let result: xdr.TransactionResult;
  try {
    result = xdr.TransactionResult.fromXdr(resultXdr, "base64");
  } catch (error) {
    throw new Error(`el resultado no se puede decodificar: ${(error as Error).message}`);
  }
  let meta: xdr.TransactionMeta;
  try {
    meta = xdr.TransactionMeta.fromXdr(resultMetaXdr, "base64");
  } catch (error) {
    throw new Error(`los metadatos no se pueden decodificar: ${(error as Error).message}`);
  }
  return { tx: parsed, hash: toHex(parsed.hash()), result, meta };
}

/** Código de resultado legible: `txSuccess`, o `txFailed (operación 0: invokeHostFunctionTrapped)`. */
export function resultCode(result: xdr.TransactionResult): string {
  const outer = result.result;
  if (outer.type === "txSuccess" || outer.type === "txFailed") {
    const ops = outer.results.map((op, i) => {
      if (op.type !== "opInner") return `operación ${i}: ${op.type}`;
      const inner = op.tr.value as { type?: string } | null;
      return `operación ${i}: ${inner?.type ?? op.tr.type}`;
    });
    return !applied(result) && ops.length > 0 ? `${outer.type} (${ops.join(", ")})` : outer.type;
  }
  return outer.type;
}

/** Si se aplicó: lo dicen el código de la transacción y el de cada operación. */
export function applied(result: xdr.TransactionResult): boolean {
  const outer = result.result;
  return outer.type === "txSuccess" && outer.results.every((op) => op.type === "opInner" && (op.tr.value as { type?: string } | null)?.type?.endsWith("Success") === true);
}

/** El hash que lleva el resultado de una llamada: el de lo que devolvió y de sus eventos. Null si no es una llamada. */
export function callHash(result: xdr.TransactionResult): string | null {
  const op = result.result.type === "txSuccess" ? result.result.results[0] : undefined;
  if (op?.type !== "opInner" || op.tr.type !== "invokeHostFunction") return null;
  const call = op.tr.invokeHostFunctionResult;
  return call.type === "invokeHostFunctionSuccess" ? toHex(call.success.value) : null;
}

/** Lo que una transacción de Soroban declara, y firma, que va a leer o escribir. */
export function footprintOf(tx: Transaction): xdr.LedgerKey[] {
  const envelope = tx.toEnvelope();
  const ext = envelope.type === "envelopeTypeTx" ? envelope.v1.tx.ext : null;
  if (ext?.type !== "sorobanData") return [];
  const { readOnly, readWrite } = ext.sorobanData.resources.footprint;
  return [...readOnly, ...readWrite];
}

export interface MetaParts {
  /** Todos los cambios de entradas, en orden: antes de las operaciones, las operaciones y después. */
  readonly changes: readonly xdr.LedgerEntryChange[];
  /** Antes de aplicar las operaciones (el aumento de la secuencia de la cuenta origen). */
  readonly txChangesBefore: readonly xdr.LedgerEntryChange[];
  /** Los de las operaciones, seguidos. */
  readonly operationChanges: readonly xdr.LedgerEntryChange[];
  /** Los de cada operación, por separado: la red da una lista por operación (ver `shapeProblems`). */
  readonly operationChangeLists: ReadonlyArray<readonly xdr.LedgerEntryChange[]>;
  /** Después de las operaciones (devoluciones de comisión antes del Protocolo 23). */
  readonly txChangesAfter: readonly xdr.LedgerEntryChange[];
  /** Los eventos de contrato de las operaciones, seguidos. */
  readonly events: readonly xdr.ContractEvent[];
  /** Los eventos de la transacción, fuera de las operaciones (v4: los de comisión del contrato del XLM). */
  readonly txEvents: readonly xdr.TransactionEvent[];
  /** Los diagnósticos, si el nodo los guarda: la traza de llamadas y copias de los eventos. */
  readonly diagnosticEvents: readonly xdr.DiagnosticEvent[];
  readonly returnValue: xdr.ScVal | null;
  readonly rentFeeCharged: bigint | null;
}

const NO_EVENTS = { events: [], txEvents: [], diagnosticEvents: [], returnValue: null, rentFeeCharged: null } as const;

function parts(
  before: readonly xdr.LedgerEntryChange[],
  operations: ReadonlyArray<readonly xdr.LedgerEntryChange[]>,
  after: readonly xdr.LedgerEntryChange[],
  rest: Pick<MetaParts, "events" | "txEvents" | "diagnosticEvents" | "returnValue" | "rentFeeCharged">,
): MetaParts {
  const operationChanges = operations.flatMap((list) => list);
  return {
    changes: [...before, ...operationChanges, ...after],
    txChangesBefore: before,
    operationChanges,
    operationChangeLists: operations,
    txChangesAfter: after,
    ...rest,
  };
}

/** Cambios de entradas (en orden), eventos (de las operaciones, de la transacción y diagnósticos), valor devuelto y alquiler cobrado. */
export function metaParts(meta: xdr.TransactionMeta): MetaParts {
  switch (meta.type) {
    case "v4": {
      const m = meta.v4;
      const ext = m.sorobanMeta?.ext;
      return parts(m.txChangesBefore, m.operations.map((op) => op.changes), m.txChangesAfter, {
        events: m.operations.flatMap((op) => op.events),
        txEvents: m.events,
        diagnosticEvents: m.diagnosticEvents,
        returnValue: m.sorobanMeta?.returnValue ?? null,
        rentFeeCharged: ext?.type === "v1" ? ext.v1.rentFeeCharged : null,
      });
    }
    case "v3": {
      const m = meta.v3;
      const ext = m.sorobanMeta?.ext;
      return parts(m.txChangesBefore, m.operations.map((op) => op.changes), m.txChangesAfter, {
        events: m.sorobanMeta?.events ?? [],
        txEvents: [],
        diagnosticEvents: m.sorobanMeta?.diagnosticEvents ?? [],
        returnValue: m.sorobanMeta?.returnValue ?? null,
        rentFeeCharged: ext?.type === "v1" ? ext.v1.rentFeeCharged : null,
      });
    }
    case "v2": {
      const m = meta.v2;
      return parts(m.txChangesBefore, m.operations.map((op) => op.changes), m.txChangesAfter, NO_EVENTS);
    }
    case "v1": {
      const m = meta.v1;
      return parts(m.txChanges, m.operations.map((op) => op.changes), [], NO_EVENTS);
    }
    default:
      return parts([], meta.operations.map((op) => op.changes), [], NO_EVENTS);
  }
}

// ── Valores ──────────────────────────────────────────────────────────────────

export function addressOf(val: xdr.ScVal): string | null {
  return val.type === "scvAddress" ? Address.fromScAddress(val.address).toString() : null;
}

export function i128Of(val: xdr.ScVal): bigint | null {
  return val.type === "scvI128" ? (scValToNative(val) as bigint) : null;
}

export function symbolOf(val: xdr.ScVal): string | null {
  return val.type === "scvSymbol" ? val.sym.toString() : null;
}

export function bytesOf(val: xdr.ScVal): Uint8Array | null {
  return val.type === "scvBytes" ? val.bytes.value : null;
}

export function boolOf(val: xdr.ScVal): boolean | null {
  return val.type === "scvBool" ? val.b : null;
}

export function stringOf(val: xdr.ScVal): string | null {
  return val.type === "scvString" ? val.str.toString() : null;
}

/** Entradas de un mapa con claves símbolo, en el orden en que vienen. Null si no es un mapa así. */
export function symbolMap(val: xdr.ScVal): Array<[string, xdr.ScVal]> | null {
  if (val.type !== "scvMap" || val.map === null) return null;
  const out: Array<[string, xdr.ScVal]> = [];
  for (const entry of val.map) {
    const key = symbolOf(entry.key);
    if (key === null) return null;
    out.push([key, entry.val]);
  }
  return out;
}

/**
 * Un valor para leerlo: direcciones y textos, tal cual; bytes, en hexadecimal; los enteros de más de 32
 * bits, como texto; un struct, como objeto, y una variante sin datos, como su nombre.
 */
export function decoded(val: xdr.ScVal): unknown {
  switch (val.type) {
    case "scvAddress":
      return addressOf(val);
    case "scvBytes":
      return toHex(val.bytes.value);
    case "scvVec": {
      const items = val.vec ?? [];
      return items.length === 1 && items[0]!.type === "scvSymbol" ? symbolOf(items[0]!) : items.map(decoded);
    }
    case "scvMap":
      return Object.fromEntries((val.map ?? []).map((entry) => [String(decoded(entry.key)), decoded(entry.val)]));
    default: {
      const native: unknown = scValToNative(val);
      return typeof native === "bigint" ? native.toString() : native;
    }
  }
}

/** Longitud de una dirección M… (muxed). */
const MUXED_LENGTH = 69;

/** Dónde aparece la cuenta en un texto: su G… (en mayúsculas o no), una M… suya o su clave en hexadecimal. */
function mentionInText(text: string, account: string, hexKey: string, where: string): string | null {
  const upper = text.toUpperCase();
  if (upper.includes(account)) return `su dirección G… dentro de ${where}`;
  // Una M… es la misma clave con un id: se prueba cada M del texto como comienzo de una.
  for (let i = upper.indexOf("M"); i !== -1 && i + MUXED_LENGTH <= upper.length; i = upper.indexOf("M", i + 1)) {
    const candidate = upper.slice(i, i + MUXED_LENGTH);
    if (StrKey.isValidMed25519PublicKey(candidate) && extractBaseAddress(candidate) === account) return `una dirección M… suya dentro de ${where}`;
  }
  if (text.toLowerCase().includes(hexKey)) return `su clave en hexadecimal dentro de ${where}`;
  return null;
}

/**
 * Dónde aparece la cuenta `account` (G…) en `val`, o null si no aparece: como dirección (de
 * cuenta, muxed con su clave o cualquier otra que lleve sus 32 bytes), como su G… o una M… suya
 * dentro de un texto, un símbolo o unos bytes (en mayúsculas o en minúsculas), como su clave en
 * hexadecimal, o como los 32 bytes de su clave seguidos dentro de cualquier valor (unos bytes, un
 * texto, un número de 256 bits…). Recorre vectores y mapas (claves y valores).
 */
export function accountMention(val: xdr.ScVal, account: string): string | null {
  const raw = Buffer.from(StrKey.decodeEd25519PublicKey(account));
  const hexKey = raw.toString("hex");
  // Los 32 bytes seguidos en la codificación XDR del valor: así se ven también en un U256 o un I256.
  const rawIn = (v: xdr.ScVal): string | null => (Buffer.from(v.toXdr()).includes(raw) ? `los 32 bytes de su clave dentro de un valor ${v.type}` : null);
  const visit = (v: xdr.ScVal): string | null => {
    switch (v.type) {
      case "scvAddress": {
        if (!Buffer.from(v.address.toXdr()).includes(raw)) return null;
        if (v.address.type === "scAddressTypeAccount") return "su dirección G…";
        if (v.address.type === "scAddressTypeMuxedAccount") return "una dirección muxed (M…) con su clave";
        return "los 32 bytes de su clave en una dirección";
      }
      case "scvString":
        return mentionInText(v.str.toString(), account, hexKey, "un texto") ?? rawIn(v);
      case "scvSymbol":
        return mentionInText(v.sym.toString(), account, hexKey, "un símbolo") ?? rawIn(v);
      case "scvBytes": {
        const b = Buffer.from(v.bytes.value);
        if (b.includes(raw)) return "los bytes de su clave";
        return mentionInText(b.toString("latin1"), account, hexKey, "unos bytes");
      }
      case "scvVec":
        for (const item of v.vec ?? []) {
          const found = visit(item);
          if (found !== null) return found;
        }
        return null;
      case "scvMap":
        for (const entry of v.map ?? []) {
          const found = visit(entry.key) ?? visit(entry.val);
          if (found !== null) return found;
        }
        return null;
      default:
        return rawIn(v);
    }
  };
  return visit(val);
}

/** ¿Aparece la cuenta `account` en algún lugar de `val`? (ver `accountMention`). */
export function containsAccount(val: xdr.ScVal, account: string): boolean {
  return accountMention(val, account) !== null;
}

// ── Firmas ───────────────────────────────────────────────────────────────────

/** Las firmas del sobre con la pista de la clave de `account` (G…), y si valen para su hash. */
export function signaturesOf(tx: Transaction, account: string): Array<{ readonly index: number; readonly valid: boolean }> {
  const kp = Keypair.fromPublicKey(account);
  const hint = Buffer.from(kp.signatureHint());
  const hash = tx.hash();
  return tx.signatures.flatMap((sig, index) =>
    Buffer.from(sig.hint.value).equals(hint) ? [{ index, valid: kp.verify(hash, sig.signature.value) }] : [],
  );
}

/** ¿Lleva el sobre una firma válida de `account` sobre su hash? */
export function signedBy(tx: Transaction, account: string): boolean {
  return signaturesOf(tx, account).some((s) => s.valid);
}

// ── Saldos en los cambios de entradas ────────────────────────────────────────

export interface AssetRef {
  readonly contract: string;
  readonly code: string;
  readonly issuer: string;
}

/** El mayor saldo posible de una cuenta o de una línea de confianza (un int64). */
export const MAX_CLASSIC_BALANCE = 9_223_372_036_854_775_807n;

/**
 * Un saldo que aparece en los cambios de entradas: el XLM de una cuenta, una línea de confianza de
 * cualquier activo (o de un pool de liquidez) o una entrada `Balance(titular)` de cualquier
 * contrato (la forma en que un contrato de activo guarda el saldo de un contrato).
 */
export interface HoldingChange {
  readonly kind: "xlm" | "trustline" | "contract";
  /** La cuenta (G…) o el titular de la entrada `Balance` (C…, G…). */
  readonly holder: string;
  /** "XLM", "<código>:<emisor>", "pool:<hex>" o el contrato de la entrada `Balance`. */
  readonly asset: string;
  /** Saldo antes; null si la entrada no existía (se creó en la transacción). */
  readonly before: bigint | null;
  /** Saldo después; null si la entrada se borró. */
  readonly after: bigint | null;
  /** Todos los valores que se leyeron, para comprobar que son posibles. */
  readonly values: readonly bigint[];
  /** Una entrada `Balance` sin un campo amount i128: su saldo no se puede leer. */
  readonly unreadable: boolean;
}

/** Lo que necesita `balanceChanges`: el saldo de un titular en el activo del pago. */
export interface BalanceChange {
  /** Cuenta (línea de confianza) o contrato (entrada `Balance` del contrato del activo). */
  readonly holder: string;
  readonly kind: "trustline" | "contract";
  readonly before: bigint | null;
  readonly after: bigint | null;
}

export interface HoldingRef {
  readonly kind: HoldingChange["kind"];
  readonly holder: string;
  readonly asset: string;
}

/** Un saldo se identifica por su clase, su titular y su activo. */
export function holdingId(ref: HoldingRef): string {
  return `${ref.kind}|${ref.holder}|${ref.asset}`;
}

function trustAssetLabel(asset: xdr.TrustLineAsset): string {
  if (asset.type === "assetTypePoolShare") return `pool:${toHex(asset.liquidityPoolId.value)}`;
  try {
    const decoded = Asset.fromOperation(xdr.Asset.fromXdr(asset.toXdr()));
    return decoded.isNative() ? "XLM" : `${decoded.getCode()}:${decoded.getIssuer()}`;
  } catch {
    return `línea ${asset.toXdr("hex")}`;
  }
}

/** "XLM" o "<código>:<emisor>" de un activo clásico. */
export function assetLabel(asset: xdr.Asset): string {
  try {
    const decoded = Asset.fromOperation(asset);
    return decoded.isNative() ? "XLM" : `${decoded.getCode()}:${decoded.getIssuer()}`;
  } catch {
    return `activo ${asset.toXdr("hex")}`;
  }
}

function contractOf(address: xdr.ScAddress): string {
  try {
    return Address.fromScAddress(address).toString();
  } catch {
    return `dirección ${address.toXdr("hex")}`;
  }
}

/** Si la clave es `Balance(titular)`, de cualquier durabilidad: el titular (G…, M… o C…); si no, null. */
export function balanceKeyHolder(key: xdr.ScVal): string | null {
  if (key.type !== "scvVec" || key.vec === null || key.vec.length !== 2) return null;
  const [tag, who] = key.vec;
  if (tag === undefined || who === undefined || symbolOf(tag) !== "Balance" || who.type !== "scvAddress") return null;
  return contractOf(who.address);
}

/** Si la clave es `Balance(titular)` y persistente: el titular; si no, null. */
export function balanceHolder(key: xdr.ScVal, durability: string): string | null {
  return durability === "persistent" ? balanceKeyHolder(key) : null;
}

// ── Entradas del ledger en los cambios ───────────────────────────────────────

/**
 * Una entrada del ledger que aparece en los cambios: su tipo, una identidad (la misma para la
 * entrada y para su clave, porque un `removed` solo trae la clave) y lo que hace falta para
 * clasificarla. Los campos que no tocan a su tipo van a null.
 */
export interface EntryRef {
  /** account, trustline, offer, data, claimableBalance, liquidityPool, contractData, contractCode, configSetting o ttl. */
  readonly type: string;
  readonly id: string;
  /** account, trustline, offer y data: la cuenta G…. */
  readonly account: string | null;
  /** trustline: "XLM", "<código>:<emisor>" o "pool:<hex>". */
  readonly asset: string | null;
  /** contractData: el contrato, la clave y la durabilidad (persistent o temporary). */
  readonly contract: string | null;
  readonly key: xdr.ScVal | null;
  readonly durability: string | null;
}

const NO_REF = { account: null, asset: null, contract: null, key: null, durability: null } as const;

const accountIdOf = (pk: xdr.PublicKey): string => StrKey.encodeEd25519PublicKey(pk.ed25519.value);

function contractDataRef(contract: xdr.ScAddress, key: xdr.ScVal, durability: xdr.ContractDataDurability): EntryRef {
  const c = contractOf(contract);
  return { ...NO_REF, type: "contractData", id: `contractData|${c}|${durability.name}|${toHex(key.toXdr())}`, contract: c, key, durability: durability.name };
}

function claimableId(id: xdr.ClaimableBalanceId): string {
  return id.type === "claimableBalanceIdTypeV0" ? toHex(id.v0.value) : String(id.type);
}

export function entryRefOfData(data: xdr.LedgerEntryData): EntryRef {
  switch (data.type) {
    case "account": {
      const a = accountIdOf(data.account.accountId);
      return { ...NO_REF, type: "account", id: `account|${a}`, account: a };
    }
    case "trustline": {
      const a = accountIdOf(data.trustLine.accountId);
      const asset = trustAssetLabel(data.trustLine.asset);
      return { ...NO_REF, type: "trustline", id: `trustline|${a}|${asset}`, account: a, asset };
    }
    case "offer": {
      const a = accountIdOf(data.offer.sellerId);
      return { ...NO_REF, type: "offer", id: `offer|${a}|${data.offer.offerId}`, account: a };
    }
    case "data": {
      const a = accountIdOf(data.data.accountId);
      return { ...NO_REF, type: "data", id: `data|${a}|${toHex(Buffer.from(data.data.dataName.toString(), "utf8"))}`, account: a };
    }
    case "claimableBalance":
      return { ...NO_REF, type: "claimableBalance", id: `claimableBalance|${claimableId(data.claimableBalance.balanceId)}` };
    case "liquidityPool":
      return { ...NO_REF, type: "liquidityPool", id: `liquidityPool|${toHex(data.liquidityPool.liquidityPoolId.value)}` };
    case "contractData":
      return contractDataRef(data.contractData.contract, data.contractData.key, data.contractData.durability);
    case "contractCode":
      return { ...NO_REF, type: "contractCode", id: `contractCode|${toHex(data.contractCode.hash.value)}` };
    case "ttl":
      return { ...NO_REF, type: "ttl", id: `ttl|${toHex(data.ttl.keyHash.value)}` };
    default:
      return { ...NO_REF, type: String(data.type), id: `${String(data.type)}|${(data as xdr.LedgerEntryData).toXdr("hex")}` };
  }
}

export function entryRefOfKey(key: xdr.LedgerKey): EntryRef {
  switch (key.type) {
    case "account": {
      const a = accountIdOf(key.account.accountId);
      return { ...NO_REF, type: "account", id: `account|${a}`, account: a };
    }
    case "trustline": {
      const a = accountIdOf(key.trustLine.accountId);
      const asset = trustAssetLabel(key.trustLine.asset);
      return { ...NO_REF, type: "trustline", id: `trustline|${a}|${asset}`, account: a, asset };
    }
    case "offer": {
      const a = accountIdOf(key.offer.sellerId);
      return { ...NO_REF, type: "offer", id: `offer|${a}|${key.offer.offerId}`, account: a };
    }
    case "data": {
      const a = accountIdOf(key.data.accountId);
      return { ...NO_REF, type: "data", id: `data|${a}|${toHex(Buffer.from(key.data.dataName.toString(), "utf8"))}`, account: a };
    }
    case "claimableBalance":
      return { ...NO_REF, type: "claimableBalance", id: `claimableBalance|${claimableId(key.claimableBalance.balanceId)}` };
    case "liquidityPool":
      return { ...NO_REF, type: "liquidityPool", id: `liquidityPool|${toHex(key.liquidityPool.liquidityPoolId.value)}` };
    case "contractData":
      return contractDataRef(key.contractData.contract, key.contractData.key, key.contractData.durability);
    case "contractCode":
      return { ...NO_REF, type: "contractCode", id: `contractCode|${toHex(key.contractCode.hash.value)}` };
    case "ttl":
      return { ...NO_REF, type: "ttl", id: `ttl|${toHex(key.ttl.keyHash.value)}` };
    default:
      return { ...NO_REF, type: String(key.type), id: `${String(key.type)}|${(key as xdr.LedgerKey).toXdr("hex")}` };
  }
}

/** El saldo que guarda la entrada, si guarda uno: el XLM de una cuenta, una línea de confianza o un `Balance(titular)` persistente. */
export function holdingRefOf(ref: EntryRef): HoldingRef | null {
  if (ref.type === "account" && ref.account !== null) return { kind: "xlm", holder: ref.account, asset: "XLM" };
  if (ref.type === "trustline" && ref.account !== null && ref.asset !== null) return { kind: "trustline", holder: ref.account, asset: ref.asset };
  if (ref.type === "contractData" && ref.key !== null && ref.durability !== null && ref.contract !== null) {
    const holder = balanceHolder(ref.key, ref.durability);
    return holder === null ? null : { kind: "contract", holder, asset: ref.contract };
  }
  return null;
}

/** Lo que dice un cambio de una entrada, con el nombre de su tipo en el XDR (LEDGER_ENTRY_…). */
export type ChangeKind = "state" | "created" | "updated" | "restored" | "removed";

/** Un cambio leído: su tipo, la entrada a la que toca y su valor (un `removed` solo trae la clave). */
type ReadChange =
  | { readonly kind: "state" | "created" | "updated" | "restored"; readonly ref: EntryRef; readonly entry: xdr.LedgerEntry }
  | { readonly kind: "removed"; readonly ref: EntryRef; readonly entry: null };

function readChange(change: xdr.LedgerEntryChange): ReadChange {
  switch (change.type) {
    case "ledgerEntryState":
      return { kind: "state", ref: entryRefOfData(change.state.data), entry: change.state };
    case "ledgerEntryCreated":
      return { kind: "created", ref: entryRefOfData(change.created.data), entry: change.created };
    case "ledgerEntryUpdated":
      return { kind: "updated", ref: entryRefOfData(change.updated.data), entry: change.updated };
    case "ledgerEntryRestored":
      return { kind: "restored", ref: entryRefOfData(change.restored.data), entry: change.restored };
    case "ledgerEntryRemoved":
      return { kind: "removed", ref: entryRefOfKey(change.removed), entry: null };
  }
}

/**
 * Si `previous`, el cambio que va justo delante en la lista, es el valor del que parte `c` (un
 * `updated` o un `removed`): el `state` o el `restored` de esa misma entrada.
 */
function startsFrom(previous: ReadChange | null, c: ReadChange): previous is ReadChange & { readonly entry: xdr.LedgerEntry } {
  return previous !== null && (previous.kind === "state" || previous.kind === "restored") && previous.ref.id === c.ref.id;
}

/** Lo que vuelve del archivo (CAP-66): los datos persistentes y el código de un contrato, y sus entradas TTL. */
export function restorable(ref: EntryRef): boolean {
  return ref.type === "contractCode" || ref.type === "ttl" || (ref.type === "contractData" && ref.durability === "persistent");
}

/** Un cambio de una lista, para nombrarlo en un mensaje: su tipo y la entrada a la que toca. */
export interface ChangeAt {
  readonly kind: ChangeKind;
  readonly ref: EntryRef;
}

/** Cómo dejó una entrada una lista anterior: la lista, el cambio que la dejó y su valor (null si la borró). */
export interface LeftAt {
  readonly list: number;
  readonly index: number;
  readonly value: xdr.LedgerEntry | null;
}

/**
 * Algo que no tiene la forma que da stellar-core en las listas de cambios de unos metadatos. `list`
 * es la posición de la lista entre las que recibe `shapeProblems`, e `index`, la del cambio en ella.
 * - unpaired: un `updated` o un `removed` sin el `state` o el `restored` de su entrada justo delante.
 * - loneState: un `state` sin el `updated` o el `removed` de su entrada justo detrás.
 * - repeated: una entrada que aparece más de una vez en la lista (`indexes`: dónde empieza cada vez).
 * - notRestorable: un `restored` de algo que no vuelve del archivo.
 * - startsElsewhere: un `state` o un `restored` que no es el valor en que una lista anterior dejó
 *   su entrada (o que una lista anterior la borró).
 * - createdOverExisting: un `created` de una entrada que una lista anterior dejó existiendo.
 */
export type ShapeProblem =
  | { readonly kind: "unpaired"; readonly list: number; readonly index: number; readonly change: "updated" | "removed"; readonly ref: EntryRef; readonly previous: ChangeAt | null }
  | { readonly kind: "loneState"; readonly list: number; readonly index: number; readonly ref: EntryRef; readonly next: ChangeAt | null }
  | { readonly kind: "repeated"; readonly list: number; readonly ref: EntryRef; readonly indexes: readonly number[] }
  | { readonly kind: "notRestorable"; readonly list: number; readonly index: number; readonly ref: EntryRef }
  | {
      readonly kind: "startsElsewhere";
      readonly list: number;
      readonly index: number;
      readonly change: "state" | "restored";
      readonly ref: EntryRef;
      readonly value: xdr.LedgerEntry;
      readonly left: LeftAt;
    }
  | { readonly kind: "createdOverExisting"; readonly list: number; readonly index: number; readonly ref: EntryRef; readonly left: LeftAt };

/** Los cambios de una entrada en una lista, juntos: el valor del que parte y en el que la deja. */
interface Group {
  readonly ref: EntryRef;
  /** Su primer cambio y su posición; `lastIndex`, la del último. */
  readonly kind: ChangeKind;
  readonly index: number;
  readonly lastIndex: number;
  /** El valor del `state` o del `restored`; null si nace o si no se sabe (un `updated` o un `removed` sueltos). */
  readonly start: xdr.LedgerEntry | null;
  /** El valor en que la deja; null si la borra. */
  readonly end: xdr.LedgerEntry | null;
}

/** El valor de una entrada sin `lastModifiedLedgerSeq`: lo que pasa igual de una lista a la siguiente. */
function valueOf(entry: xdr.LedgerEntry): string {
  return toHex(new xdr.LedgerEntry({ lastModifiedLedgerSeq: 0, data: entry.data, ext: entry.ext }).toXdr());
}

/**
 * La forma que da stellar-core (v30.0.0) a los cambios de entradas de unos metadatos. `lists` van
 * en el orden en que la red los aplica: antes de las operaciones, la lista de cada operación y
 * después. En cada lista, cada entrada aparece una sola vez (`LedgerTxn::Impl::getChanges`):
 * - un `created`;
 * - un `state` (el valor del que parte) seguido justo detrás de su `updated` o su `removed`;
 * - desde el Protocolo 23, un `restored` solo o seguido de su `updated` o su `removed`, y solo de lo
 *   que vuelve del archivo: datos persistentes o código de un contrato y sus TTL (CAP-66).
 * Entre listas, el `state` o el `restored` de una entrada es el valor en que la dejó la última lista
 * anterior que la tocó (el del padre: `getNewestVersion`), sin `lastModifiedLedgerSeq`, y un
 * `created` no puede seguir a una lista que la dejó existiendo. Devuelve lo que no lo cumple, lista
 * por lista y en el orden de los cambios; las entradas repetidas, al final de su lista.
 */
export function shapeProblems(lists: ReadonlyArray<readonly xdr.LedgerEntryChange[]>): ShapeProblem[] {
  const out: ShapeProblem[] = [];
  const left = new Map<string, LeftAt>();
  lists.forEach((changes, list) => {
    const read = changes.map(readChange);
    const groups: Group[] = [];
    const found: Array<Exclude<ShapeProblem, { readonly kind: "repeated" }>> = [];
    for (let index = 0; index < read.length; ) {
      const c = read[index]!;
      const next = read[index + 1] ?? null;
      if (c.kind === "created") {
        groups.push({ ref: c.ref, kind: c.kind, index, lastIndex: index, start: null, end: c.entry });
        index += 1;
        continue;
      }
      if (c.kind === "state" || c.kind === "restored") {
        if (c.kind === "restored" && !restorable(c.ref)) found.push({ kind: "notRestorable", list, index, ref: c.ref });
        if (next !== null && (next.kind === "updated" || next.kind === "removed") && startsFrom(c, next)) {
          groups.push({ ref: c.ref, kind: c.kind, index, lastIndex: index + 1, start: c.entry, end: next.entry });
          index += 2;
          continue;
        }
        if (c.kind === "state") found.push({ kind: "loneState", list, index, ref: c.ref, next: next === null ? null : { kind: next.kind, ref: next.ref } });
        groups.push({ ref: c.ref, kind: c.kind, index, lastIndex: index, start: c.entry, end: c.entry });
        index += 1;
        continue;
      }
      const previous = read[index - 1] ?? null;
      found.push({ kind: "unpaired", list, index, change: c.kind, ref: c.ref, previous: previous === null ? null : { kind: previous.kind, ref: previous.ref } });
      groups.push({ ref: c.ref, kind: c.kind, index, lastIndex: index, start: null, end: c.entry });
      index += 1;
    }
    // Entre listas: la primera vez que aparece en esta, parte de donde la dejó una lista anterior.
    const starts = new Map<string, { ref: EntryRef; indexes: number[] }>();
    for (const g of groups) {
      const seen = starts.get(g.ref.id);
      if (seen !== undefined) {
        seen.indexes.push(g.index);
        continue;
      }
      starts.set(g.ref.id, { ref: g.ref, indexes: [g.index] });
      const before = left.get(g.ref.id);
      if (before === undefined) continue;
      if (g.kind === "created") {
        if (before.value !== null) found.push({ kind: "createdOverExisting", list, index: g.index, ref: g.ref, left: before });
      } else if ((g.kind === "state" || g.kind === "restored") && g.start !== null) {
        if (before.value === null || valueOf(before.value) !== valueOf(g.start)) {
          found.push({ kind: "startsElsewhere", list, index: g.index, change: g.kind, ref: g.ref, value: g.start, left: before });
        }
      }
    }
    out.push(...found.sort((a, b) => a.index - b.index));
    for (const s of starts.values()) if (s.indexes.length > 1) out.push({ kind: "repeated", list, ref: s.ref, indexes: s.indexes });
    for (const g of groups) left.set(g.ref.id, { list, index: g.lastIndex, value: g.end });
  });
  return out;
}

/** Un `updated` y el valor del que parte: el del `state` o el `restored` que lleva justo delante, o null si no lo lleva. */
export interface EntryUpdate {
  readonly previous: xdr.LedgerEntry | null;
  readonly value: xdr.LedgerEntry;
}

/** Una entrada que cambia en una o varias listas de cambios, con lo que se leyó de ella, en orden. */
export interface EntryChange {
  readonly ref: EntryRef;
  /** state, created, updated, restored o removed, en el orden de las listas. */
  readonly kinds: readonly ChangeKind[];
  /** Los valores leídos (todos salvo `removed`), en orden. */
  readonly entries: readonly xdr.LedgerEntry[];
  /** Cada `updated`, con el valor del que parte. */
  readonly updates: readonly EntryUpdate[];
}

/**
 * Las entradas que aparecen en una o varias listas de cambios, una vez cada una, en el orden en
 * que aparecen por primera vez. Cada lista se lee por separado: un `updated` parte del cambio que
 * lleva justo delante en su lista, si es el `state` o el `restored` de su entrada.
 */
export function entryChanges(...lists: ReadonlyArray<readonly xdr.LedgerEntryChange[]>): EntryChange[] {
  const order: string[] = [];
  const found = new Map<string, { ref: EntryRef; kinds: ChangeKind[]; entries: xdr.LedgerEntry[]; updates: EntryUpdate[] }>();
  for (const list of lists) {
    let previous: ReadChange | null = null;
    for (const change of list) {
      const c = readChange(change);
      let e = found.get(c.ref.id);
      if (e === undefined) {
        e = { ref: c.ref, kinds: [], entries: [], updates: [] };
        found.set(c.ref.id, e);
        order.push(c.ref.id);
      }
      e.kinds.push(c.kind);
      if (c.entry !== null) e.entries.push(c.entry);
      if (c.kind === "updated") e.updates.push({ previous: startsFrom(previous, c) ? previous.entry : null, value: c.entry });
      previous = c;
    }
  }
  return order.map((id) => found.get(id)!);
}

/**
 * Una cuenta sin su XLM ni su secuencia: lo demás tiene que seguir igual cuando solo se cobra la
 * comisión y se gasta la secuencia. La red sube la cuenta a la extensión v3 (seqLedger y seqTime,
 * que acompañan a la secuencia) al gastarla, así que las extensiones ausentes cuentan como vacías.
 */
export function accountShape(entry: xdr.LedgerEntry): string | null {
  const data = entry.data;
  if (data.type !== "account") return null;
  const a = data.account;
  let liabilities = ["0", "0"];
  let sponsored = 0;
  let sponsoring = 0;
  let sponsors: Array<string | null> = a.signers.map(() => null);
  if (a.ext.type === "v1") {
    const v1 = a.ext.v1;
    liabilities = [v1.liabilities.buying.toString(), v1.liabilities.selling.toString()];
    if (v1.ext.type === "v2") {
      const v2 = v1.ext.v2;
      sponsored = v2.numSponsored;
      sponsoring = v2.numSponsoring;
      sponsors = v2.signerSponsoringIDs.map((id) => (id === null ? null : accountIdOf(id)));
    }
  }
  const sponsor = entry.ext.type === "v1" && entry.ext.v1.sponsoringId !== null ? accountIdOf(entry.ext.v1.sponsoringId) : null;
  return JSON.stringify({
    account: accountIdOf(a.accountId),
    numSubEntries: a.numSubEntries,
    inflationDest: a.inflationDest === null ? null : accountIdOf(a.inflationDest),
    flags: a.flags,
    homeDomain: toHex(Buffer.from(a.homeDomain.toString(), "utf8")),
    thresholds: toHex(a.thresholds.value),
    signers: a.signers.map((s) => [s.key.toXdr("hex"), s.weight]),
    liabilities,
    sponsored,
    sponsoring,
    sponsors,
    sponsor,
  });
}

/** El saldo que guarda una entrada (`holdingRefOf`); null si no guarda uno o no se puede leer. */
export function entryAmount(entry: xdr.LedgerEntry): bigint | null {
  return holdingRefOf(entryRefOfData(entry.data)) === null ? null : amountOf(entry.data);
}

/** El saldo de la entrada; null si es una entrada `Balance` sin un campo amount i128. */
export function amountOf(data: xdr.LedgerEntryData): bigint | null {
  if (data.type === "account") return BigInt(data.account.balance.toString());
  if (data.type === "trustline") return BigInt(data.trustLine.balance.toString());
  if (data.type === "contractData") {
    const fields = symbolMap(data.contractData.val);
    const amount = fields?.find(([k]) => k === "amount")?.[1];
    return amount === undefined ? null : i128Of(amount);
  }
  return null;
}

/**
 * Los saldos que aparecen en una lista de cambios de entradas, con su valor antes y después. Un
 * `state` fija el antes; `created`, `updated`, `restored` y `removed`, el después. Cada saldo
 * aparece una vez, en el orden en que aparece por primera vez. Dos listas distintas (antes de las
 * operaciones, las operaciones, después) se leen por separado: cada una empieza con su `state`.
 */
export function holdingChanges(changes: readonly xdr.LedgerEntryChange[]): HoldingChange[] {
  const order: string[] = [];
  const found = new Map<string, { ref: HoldingRef; before: bigint | null | undefined; after: bigint | null | undefined; values: bigint[]; unreadable: boolean }>();
  const touch = (ref: HoldingRef) => {
    const id = holdingId(ref);
    let entry = found.get(id);
    if (entry === undefined) {
      entry = { ref, before: undefined, after: undefined, values: [], unreadable: false };
      found.set(id, entry);
      order.push(id);
    }
    return entry;
  };
  const read = (data: xdr.LedgerEntryData): { ref: HoldingRef; entry: ReturnType<typeof touch>; amount: bigint | null } | null => {
    const ref = holdingRefOf(entryRefOfData(data));
    if (ref === null) return null;
    const entry = touch(ref);
    const amount = amountOf(data);
    if (amount === null) entry.unreadable = true;
    else entry.values.push(amount);
    return { ref, entry, amount };
  };
  for (const change of changes) {
    switch (change.type) {
      case "ledgerEntryState": {
        const r = read(change.state.data);
        if (r === null) break;
        if (r.entry.before === undefined) r.entry.before = r.amount;
        if (r.entry.after === undefined) r.entry.after = r.amount;
        break;
      }
      case "ledgerEntryRestored": {
        const r = read(change.restored.data);
        if (r === null) break;
        if (r.entry.before === undefined) r.entry.before = r.amount;
        r.entry.after = r.amount;
        break;
      }
      case "ledgerEntryCreated": {
        const r = read(change.created.data);
        if (r === null) break;
        if (r.entry.before === undefined) r.entry.before = null;
        r.entry.after = r.amount;
        break;
      }
      case "ledgerEntryUpdated": {
        const r = read(change.updated.data);
        if (r === null) break;
        // Un `updated` sin su `state` (o su `restored`) justo delante no dice el antes: aquí se deja
        // sin saber, y verify rechaza la lista (`shapeProblems`).
        r.entry.after = r.amount;
        break;
      }
      case "ledgerEntryRemoved": {
        const ref = holdingRefOf(entryRefOfKey(change.removed));
        if (ref === null) break;
        touch(ref).after = null;
        break;
      }
    }
  }
  return order.map((id) => {
    const e = found.get(id)!;
    return {
      ...e.ref,
      before: e.before === undefined ? null : e.before,
      after: e.after === undefined ? null : e.after,
      values: e.values,
      unreadable: e.unreadable,
    };
  });
}

/**
 * Los saldos del activo del pago: las líneas de confianza del activo clásico (cuentas) y las
 * entradas `Balance` del contrato del activo (contratos), en el orden en que aparecen.
 */
export function balanceChanges(changes: readonly xdr.LedgerEntryChange[], asset: AssetRef): BalanceChange[] {
  const label = `${asset.code}:${asset.issuer}`;
  return holdingChanges(changes).flatMap((h): BalanceChange[] => {
    if (h.kind === "trustline" && h.asset === label) return [{ holder: h.holder, kind: "trustline", before: h.before, after: h.after }];
    if (h.kind === "contract" && h.asset === asset.contract) return [{ holder: h.holder, kind: "contract", before: h.before, after: h.after }];
    return [];
  });
}

/** Diferencia de un saldo (null cuenta como 0). */
export function delta(change: { readonly before: bigint | null; readonly after: bigint | null }): bigint {
  return (change.after ?? 0n) - (change.before ?? 0n);
}

/** Datos de la invocación de una operación invokeHostFunction de tipo "invocar contrato". */
export interface Invocation {
  readonly contract: string;
  readonly fn: string;
  readonly args: readonly xdr.ScVal[];
}

export function invocationOf(func: xdr.HostFunction): Invocation | null {
  if (func.type !== "hostFunctionTypeInvokeContract") return null;
  const call = func.invokeContract;
  return {
    contract: Address.fromScAddress(call.contractAddress).toString(),
    fn: call.functionName.toString(),
    args: call.args,
  };
}

// Las seis llamadas a `pocket` de la evidencia: abrir, cobrar un sobre, reembolsar y leer el estado
// después de cada una. De esta tabla sale lo que firma `deploy-pocket`, lo que exige `verify-pocket` y
// lo que cuenta el informe. test/pocket-vectors.test.ts la compara, byte a byte, con lo que hace el
// contrato de verdad (contracts/vectors/pocket/contract-v1.json).
import { createPublicKey, verify } from "node:crypto";
import { Address, nativeToScVal, xdr } from "@stellar/stellar-sdk";
import type { AssetRef } from "../chain.ts";
import { CONTRIBUTION_BPS, expectedContribution } from "../constants.ts";
import { fromHex, sha256, toHex } from "../ids.ts";
import type { ArgSpec } from "../interface.ts";

/** Las funciones de `pocket` que se usan, con sus argumentos en orden. */
export const POCKET_FUNCTIONS: Readonly<Record<string, readonly ArgSpec[]>> = {
  __constructor: [
    { name: "admin", type: "Address" },
    { name: "pool", type: "Address" },
  ],
  open: [
    { name: "payer", type: "Address" },
    { name: "pocket_id", type: "BytesN<32>" },
    { name: "public_keys", type: "Vec<BytesN<65>>" },
    { name: "cap", type: "i128" },
    { name: "valid_until", type: "u32" },
    { name: "redeem_until", type: "u32" },
    { name: "attestation_hash", type: "BytesN<32>" },
  ],
  redeem: [
    { name: "pocket_id", type: "BytesN<32>" },
    { name: "key_index", type: "u32" },
    { name: "merchant", type: "Address" },
    { name: "amount", type: "i128" },
    { name: "contribute", type: "bool" },
    { name: "signature", type: "BytesN<64>" },
  ],
  refund: [{ name: "pocket_id", type: "BytesN<32>" }],
  status: [{ name: "pocket_id", type: "BytesN<32>" }],
  config: [],
};

/** El nombre de cada transacción de la evidencia, en el orden en que se envían. */
export const POCKET_TX_NAMES = [
  "upload-pocket",
  "deploy-pocket",
  "faucet-payer",
  "open-pocket",
  "status-open",
  "redeem-envelope",
  "status-redeemed",
  "refund-pocket",
  "status-refunded",
] as const;
export type PocketTxName = (typeof POCKET_TX_NAMES)[number];

/** Los sobres que caben en un bolsillo y los ledgers que puede durar cada uno de sus dos plazos. */
export const MAX_KEYS = 16;
export const MAX_WINDOW = 120_960;

export const P256_ORDER = 0xffffffff00000000ffffffffffffffffbce6faada7179e84f3b9cac2fc632551n;
/** La mitad `s` de una firma, como número. */
export const sOf = (signature: string): bigint => BigInt(`0x${signature.slice(64)}`);

/** Un bolsillo, un sobre suyo y quién hace qué. Los bytes, en hexadecimal; los montos, como texto. */
export interface PocketRun {
  readonly networkPassphrase: string;
  readonly asset: AssetRef;
  readonly pool: string;
  /** El contrato de puntos del Pool: un cobro con aporte se los anota a `pocket`. */
  readonly rewards: string;
  readonly contract: { readonly id: string };
  readonly payer: string;
  /** Quien cobra el sobre y pide el reembolso: no es el pagador ni el comercio. */
  readonly collector: string;
  readonly merchant: { readonly address: string; readonly territory: string };
  readonly pocket: {
    readonly id: string;
    readonly publicKeys: readonly string[];
    readonly cap: string;
    readonly validUntil: number;
    readonly redeemUntil: number;
    readonly attestationHash: string;
  };
  readonly envelope: { readonly keyIndex: number; readonly amount: string; readonly contribute: boolean; readonly signature: string };
}

export interface Transfer {
  readonly from: string;
  readonly to: string;
  readonly amount: bigint;
}

export interface CallEvent {
  readonly contract: string;
  readonly topics: readonly xdr.ScVal[];
  readonly data: xdr.ScVal;
}

export interface PocketCall {
  readonly name: PocketTxName;
  /** Quien la origina, la firma y paga su comisión. */
  readonly source: string;
  readonly fn: string;
  readonly args: xdr.ScVal[];
  readonly returns: xdr.ScVal;
  /** Los contratos de RAÍZ cuyos datos puede cambiar. */
  readonly writes: readonly string[];
  readonly transfers: readonly Transfer[];
  /** Todos los de la llamada, en su orden: primero los de las transferencias. */
  readonly events: readonly CallEvent[];
}

const sym = (text: string): xdr.ScVal => xdr.ScVal.scvSymbol(text);
const addr = (address: string): xdr.ScVal => new Address(address).toScVal();
const bytes = (hex: string): xdr.ScVal => xdr.ScVal.scvBytes(Buffer.from(hex, "hex"));
const i128 = (value: bigint): xdr.ScVal => nativeToScVal(value, { type: "i128" });
const u32 = (value: number): xdr.ScVal => xdr.ScVal.scvU32(value);
const variant = (name: string, ...values: xdr.ScVal[]): xdr.ScVal => xdr.ScVal.scvVec([sym(name), ...values]);

/** Un struct del contrato o los datos de un evento: un mapa con las claves en orden. */
export function struct(fields: Readonly<Record<string, xdr.ScVal>>): xdr.ScVal {
  return xdr.ScVal.scvMap(
    Object.keys(fields)
      .sort()
      .map((name) => new xdr.ScMapEntry({ key: sym(name), val: fields[name]! })),
  );
}

/** Lo que devuelve `config()` de `pocket`. */
export const configValue = (c: { readonly admin: string; readonly pool: string; readonly asset: AssetRef }): xdr.ScVal =>
  struct({ admin: addr(c.admin), pool: addr(c.pool), asset: addr(c.asset.contract), contribution_bps: u32(Number(CONTRIBUTION_BPS)) });

/** La clave con la que el contrato del activo guarda el saldo de otro contrato. */
export const balanceKey = (holder: string): xdr.ScVal => variant("Balance", addr(holder));

/** Lo que bloquea un bolsillo de `keys` llaves con ese tope: cada una, con su aporte completo. */
export const lockedBy = (keys: number, cap: bigint): bigint => BigInt(keys) * (cap + expectedContribution(cap, true));

/** Lo que se bloquea al abrir, lo que mueve el sobre y lo que vuelve al reembolsar. */
export function amounts(run: PocketRun): { locked: bigint; amount: bigint; contribution: bigint; refunded: bigint } {
  const locked = lockedBy(run.pocket.publicKeys.length, BigInt(run.pocket.cap));
  const amount = BigInt(run.envelope.amount);
  const contribution = expectedContribution(amount, run.envelope.contribute);
  return { locked, amount, contribution, refunded: locked - amount - contribution };
}

type Unsigned = Pick<PocketRun, "networkPassphrase" | "contract" | "merchant" | "pocket"> & { readonly envelope: Omit<PocketRun["envelope"], "signature"> };

/** Los bytes que firma la llave (docs/protocol/pocket-envelope-v1.md, 4.1). */
export function envelopeMessage(run: Unsigned): Buffer {
  const { pocket, envelope } = run;
  const keyIndex = Buffer.alloc(4);
  keyIndex.writeUInt32BE(envelope.keyIndex);
  return Buffer.concat([
    Buffer.from("RAIZ/POCKET/ENVELOPE/v1"),
    sha256(run.networkPassphrase),
    addr(run.contract.id).toXdr(),
    fromHex(pocket.id),
    keyIndex,
    addr(run.merchant.address).toXdr(),
    fromHex(BigInt(envelope.amount).toString(16).padStart(32, "0")),
    Buffer.from([envelope.contribute ? 1 : 0]),
  ]);
}

export const envelopeDigest = (run: Unsigned): string => toHex(sha256(envelopeMessage(run)));

/** Si la firma del sobre es de la llave de su índice, con `s` en la mitad baja: la otra forma no la acepta la red. */
export function signatureHolds(run: PocketRun): boolean {
  const key = run.pocket.publicKeys[run.envelope.keyIndex];
  if (key === undefined || sOf(run.envelope.signature) > P256_ORDER / 2n) return false;
  const coordinate = (at: number): string => Buffer.from(fromHex(key).subarray(at, at + 32)).toString("base64url");
  const publicKey = createPublicKey({ key: { kty: "EC", crv: "P-256", x: coordinate(1), y: coordinate(33) }, format: "jwk" });
  return verify("sha256", envelopeMessage(run), { key: publicKey, dsaEncoding: "ieee-p1363" }, fromHex(run.envelope.signature));
}

/** Lo que devuelve `status`: recién abierto, con el sobre cobrado o ya reembolsado. */
function statusValue(run: PocketRun, stage: "open" | "redeemed" | "refunded"): xdr.ScVal {
  const { pocket, envelope } = run;
  const { locked, refunded } = amounts(run);
  const closed = stage === "refunded";
  return struct({
    state: variant(closed ? "Refunded" : "Open"),
    asset: addr(run.asset.contract),
    cap: i128(BigInt(pocket.cap)),
    remaining: i128(stage === "open" ? locked : closed ? 0n : refunded),
    valid_until: u32(pocket.validUntil),
    redeem_until: u32(pocket.redeemUntil),
    attestation_hash: bytes(pocket.attestationHash),
    keys: xdr.ScVal.scvVec(
      pocket.publicKeys.map((key, index) => {
        const paid = stage !== "open" && index === envelope.keyIndex;
        return struct({
          public_key: bytes(key),
          state: paid ? variant("Redeemed", bytes(envelopeDigest(run))) : variant(closed ? "Refunded" : "Unused"),
        });
      }),
    ),
  });
}

/** Las seis llamadas, en orden. */
export function pocketCalls(run: PocketRun): PocketCall[] {
  const { asset, contract, payer, collector, merchant, pocket, envelope } = run;
  const { locked, amount, contribution, refunded } = amounts(run);
  const id = bytes(pocket.id);
  const own = (name: string, topics: xdr.ScVal[], data: Record<string, xdr.ScVal>): CallEvent => ({
    contract: contract.id,
    topics: [sym(name), id, ...topics],
    data: struct(data),
  });
  const transferred = ({ from, to, amount: value }: Transfer): CallEvent => ({
    contract: asset.contract,
    topics: [sym("transfer"), addr(from), addr(to), xdr.ScVal.scvString(`${asset.code}:${asset.issuer}`)],
    data: i128(value),
  });
  const moves = (transfers: Transfer[], ...events: CallEvent[]) => ({ transfers, events: [...transfers.map(transferred), ...events] });
  const status = (name: PocketTxName, stage: Parameters<typeof statusValue>[1]): PocketCall => ({
    name,
    source: collector,
    fn: "status",
    args: [id],
    returns: statusValue(run, stage),
    writes: [],
    transfers: [],
    events: [],
  });

  const paid = [{ from: contract.id, to: merchant.address, amount }];
  if (contribution > 0n) paid.push({ from: contract.id, to: run.pool, amount: contribution });
  return [
    {
      name: "open-pocket",
      source: payer,
      fn: "open",
      args: [
        addr(payer),
        id,
        xdr.ScVal.scvVec(pocket.publicKeys.map(bytes)),
        i128(BigInt(pocket.cap)),
        u32(pocket.validUntil),
        u32(pocket.redeemUntil),
        bytes(pocket.attestationHash),
      ],
      returns: i128(locked),
      writes: [contract.id],
      ...moves(
        [{ from: payer, to: contract.id, amount: locked }],
        own("pocket_opened", [], {
          asset: addr(asset.contract),
          cap: i128(BigInt(pocket.cap)),
          keys: u32(pocket.publicKeys.length),
          locked: i128(locked),
          valid_until: u32(pocket.validUntil),
          redeem_until: u32(pocket.redeemUntil),
        }),
      ),
    },
    status("status-open", "open"),
    {
      name: "redeem-envelope",
      source: collector,
      fn: "redeem",
      args: [id, u32(envelope.keyIndex), addr(merchant.address), i128(amount), xdr.ScVal.scvBool(envelope.contribute), bytes(envelope.signature)],
      returns: i128(contribution),
      writes: [contract.id, run.pool, run.rewards],
      ...moves(
        paid,
        // El Pool v2 cuenta el pago como cualquier otro.
        {
          contract: run.pool,
          topics: [sym("payment_v2"), bytes(merchant.territory), addr(merchant.address)],
          data: struct({ asset: addr(asset.contract), price: i128(amount), contribution: i128(contribution), contribute: xdr.ScVal.scvBool(envelope.contribute) }),
        },
        own("pocket_redeemed", [addr(merchant.address)], {
          key_index: u32(envelope.keyIndex),
          amount: i128(amount),
          contribution: i128(contribution),
          digest: bytes(envelopeDigest(run)),
        }),
      ),
    },
    status("status-redeemed", "redeemed"),
    {
      name: "refund-pocket",
      source: collector,
      fn: "refund",
      args: [id],
      returns: i128(refunded),
      writes: [contract.id],
      ...moves([{ from: contract.id, to: payer, amount: refunded }], own("pocket_refunded", [], { amount: i128(refunded) })),
    },
    status("status-refunded", "refunded"),
  ];
}

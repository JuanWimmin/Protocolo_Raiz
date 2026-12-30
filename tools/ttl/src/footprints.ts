/**
 * `ttl footprints`: completitud por huellas (plan del SOW 2, 10.2, segundo nivel).
 *
 * Simula cada función pública de los contratos del manifiesto (los cinco de v2, o `pocket`), reúne
 * las claves de sus huellas y exige que toda clave de esos contratos que aparezca ahí esté en lo
 * que la CLI enumera, o tenga una razón declarada aquí para no estarlo. Simular no firma ni envía:
 * basta una cuenta de origen que exista (`--source`).
 *
 * La lista de funciones sale de la cadena: de la especificación (`contractspecv0`) del Wasm que
 * ejecuta cada contrato. Cada función tiene en `CASES` un caso con sus argumentos o una razón
 * declarada de por qué no se simula; una función sin ninguna de las dos, o con un caso que no
 * cuadra con su especificación, es un fallo. Los argumentos salen del estado real: los
 * territorios, comercios, credenciales, propuestas, ejecuciones, premios y canjes que la propia CLI
 * enumera, con el primero de cada cosa o el que mejor cuadra con la función (la propuesta aprobada
 * para ejecutarla, el territorio con más comercios para listarlos). Si no hay ninguno, el caso
 * pone un valor de relleno, la función se simula igual para que el informe traiga el error de la
 * simulación y queda sin comprobar, con lo que falta. Una simulación que falla también la deja
 * sin comprobar, con su error. Ninguna de las dos cuenta como comprobada.
 *
 * Cómo se clasifica cada clave de una huella (las tres decisiones del encargo; también en el README):
 *  1. Claves que la llamada crearía y que hoy no existen (la propuesta siguiente, un comercio
 *     nuevo): no pueden estar enumeradas porque aún no existen. Valen ("new") si son de una clase
 *     del manifiesto que se enumera y la misma llamada escribe el índice del que la CLI la sacará
 *     cuando exista: el contador de su `range` o una entrada de la fuente de su `forEach`; las de
 *     una `list` las trae la lista de quien opera. Si no lo escribe, es un hallazgo
 *     ("new-without-index"): la CLI no la encontraría. Una que no existe y la llamada solo lee no
 *     tiene nada que mantener ("absent").
 *  2. Clases con `enumerate: null` (Vote, Points y Redemption, que pueden archivarse, y en `pocket`
 *     Pocket y Key, que viven hasta el plazo de su bolsillo y después también): la CLI no las
 *     mantiene a propósito, así que valen sin estar enumeradas ("may-archive"), existan o no, si
 *     la clave es de la clase, con sus argumentos y sus tipos.
 *  3. Entradas de otros contratos (el activo, Blend) y de cuentas: no son del manifiesto. Se listan
 *     y no cuentan ("foreign", "account"); las que la CLI sí enumera, como los saldos del Pool y del
 *     adaptador en el activo, salen como enumeradas. Los nonce de una autorización ("auth") los
 *     crea cada firma y caducan solos: tampoco cuentan, aunque vayan bajo un contrato de RAÍZ
 *     (al simular sola una función que solo puede llamar otro contrato, la simulación graba la
 *     firma de ese contrato).
 * Lo demás de un contrato de RAÍZ es un hallazgo: una clave que existe y la CLI no enumera
 * ("not-enumerated"), y una que no es de ninguna clase persistente del manifiesto, o es temporal
 * ("unknown").
 */
import { createHash } from "node:crypto";
import { Account, Address, Contract, contract, Keypair, StrKey, TimeoutInfinite, TransactionBuilder, xdr } from "@stellar/stellar-sdk";
import type { Deployments } from "./deployments.ts";
import { describeError, TtlError } from "./errors.ts";
import { accountKey, argText, classKey, codeKey, contractDataKey, scValTypeName } from "./keys.ts";
import type { ClassDecl, Manifest } from "./manifest.ts";
import { call, readEntries, type TtlNetwork } from "./network.ts";
import { entryLabel, survey, type Survey, type SurveyInputs } from "./survey.ts";

export const FOOTPRINTS_SCHEMA = "raiz-ttl-footprints/1";

/**
 * checked: simulada con argumentos del estado real, y sus claves clasificadas. declared: no se
 * simula, por la razón declarada. no-case: sin caso ni razón, o con un caso que no cuadra con la
 * especificación de la cadena (un fallo). unchecked: tiene caso y no se pudo comprobar: falta
 * estado o la simulación falló.
 */
export type FunctionStatus = "checked" | "declared" | "no-case" | "unchecked";

export type KeyKind = "enumerated" | "new" | "may-archive" | "absent" | "auth" | "foreign" | "account" | "not-enumerated" | "new-without-index" | "unknown";

export const KEY_KINDS: readonly KeyKind[] = ["enumerated", "new", "may-archive", "absent", "auth", "foreign", "account", "not-enumerated", "new-without-index", "unknown"];

/** Las clases de clave que son un hallazgo. */
export const FINDING_KINDS: readonly KeyKind[] = ["not-enumerated", "new-without-index", "unknown"];

export interface FootprintKey {
  /** La clave (`LedgerKey`) en XDR base64. */
  key: string;
  label: string;
  access: "readOnly" | "readWrite";
  /** Si existía en la red al comprobar. */
  exists: boolean;
  kind: KeyKind;
}

export interface FunctionReport {
  contract: string;
  function: string;
  status: FunctionStatus;
  /** declared: su razón. no-case y unchecked: por qué. */
  reason?: string | undefined;
  /** unchecked: el error de la simulación, si falló (su primera línea). */
  error?: string | undefined;
  /** Los argumentos de la simulación, como `nombre=valor`. */
  args?: string[] | undefined;
  /** checked: las claves de su huella, las de lectura primero, en el orden de la simulación. */
  keys?: FootprintKey[] | undefined;
}

export interface Finding {
  contract: string;
  function: string;
  key: string;
  label: string;
  kind: KeyKind;
  problem: string;
}

/** complete: todo comprobado (o con su razón) y en regla. findings: algún hallazgo o función sin caso. incomplete: sin hallazgos, con funciones sin comprobar. */
export type FootprintsOutcome = "complete" | "findings" | "incomplete";

export interface FootprintsReport {
  schema: typeof FOOTPRINTS_SCHEMA;
  network: { name: string; passphrase: string };
  ledger: number;
  /** La cuenta de origen de las simulaciones. */
  source: string;
  /** Las huellas del manifiesto, del archivo de despliegue y de las listas: las mismas que las del plan. */
  inputs: Survey["inputs"];
  outcome: FootprintsOutcome;
  totals: {
    functions: number;
    checked: number;
    declared: number;
    noCase: number;
    unchecked: number;
    /** Claves distintas de todas las huellas comprobadas. */
    keys: number;
    /** Claves distintas de cada clase (una clave puede salir con dos clases en dos funciones). */
    byKind: Record<KeyKind, number>;
    findings: number;
  };
  functions: FunctionReport[];
  findings: Finding[];
}

// ── El estado que usan los casos ─────────────────────────────────────────────

/** Un territorio y una cantidad suya: su saldo líquido o sus porciones. */
export interface Holding {
  territory: string;
  amount: bigint;
}

export interface Resident {
  address: string;
  territory?: string | undefined;
}

export interface ProposalState {
  id: bigint;
  territory?: string | undefined;
  status?: string | undefined;
  closesAt?: bigint | undefined;
}

export interface RewardState {
  id: bigint;
  artisan?: string | undefined;
  stock?: bigint | undefined;
}

export interface RedemptionState {
  id: bigint;
  payer?: string | undefined;
  rewardId?: bigint | undefined;
  claimed?: boolean | undefined;
}

export interface CaseContext {
  deployments: Deployments;
  /** El hash del Wasm de cada contrato de RAÍZ. */
  hashes: Record<string, string>;
  /** Los territorios, el de más comercios primero (y a igualdad, por su hex). */
  territories: string[];
  /** Los comercios, los del primer territorio primero, en el orden de su índice. */
  merchants: string[];
  /** Los comercios que pueden cobrar el activo (un contrato, o una cuenta con su trustline), en el mismo orden. */
  payable: string[];
  /** Los territorios con fondo líquido, el de más saldo primero. */
  funded: Holding[];
  /** Los territorios con porciones en el adaptador, el de más porciones primero. */
  invested: Holding[];
  /** Los residentes de la lista de credenciales, por dirección. */
  residents: Resident[];
  proposals: ProposalState[];
  executions: bigint[];
  rewards: RewardState[];
  /** Los últimos canjes, hasta 20 (no se enumeran: se leen por su contador). */
  redemptions: RedemptionState[];
  /** La hora de esta máquina, en segundos: para elegir propuestas cerradas o abiertas. */
  now: bigint;
  /** El último ledger que vio el RPC: para los plazos de un bolsillo. */
  ledger: number;
  /** Una dirección G… que no existe: la misma para la misma etiqueta. */
  fresh(tag: string): string;
  /** 32 bytes nuevos: los mismos para la misma etiqueta. */
  freshBytes(tag: string): Buffer;
  /** El valor, o el de relleno si no lo hay: entonces apunta `why` y la función queda sin comprobar. */
  need<T>(value: T | undefined, why: string, placeholder: T): T;
}

export type Case = { reason: string } | { args: (ctx: CaseContext) => Record<string, unknown> };

const hex = (text: string): Buffer => Buffer.from(text, "hex");
const NO_RESIDENTS = "la lista de credenciales está vacía: no hay ningún residente con el que llamarla";
const territoryHex = (ctx: CaseContext): string => ctx.need(ctx.territories[0], "no hay ningún territorio", ctx.freshBytes("sin-territorio").toString("hex"));
const territory = (ctx: CaseContext): Buffer => hex(territoryHex(ctx));
const merchant = (ctx: CaseContext): string => ctx.need(ctx.merchants[0], "no hay ningún comercio", ctx.fresh("sin-comercio"));
/** El territorio con más saldo líquido; sin ninguno, el primero (la simulación dirá que no le alcanza). */
const funded = (ctx: CaseContext): Holding =>
  ctx.need(ctx.funded[0], "ningún territorio tiene fondo líquido (pool_balance)", { territory: territoryHex(ctx), amount: 0n });
/** El territorio con más porciones en el adaptador; sin ninguno, el primero. */
const invested = (ctx: CaseContext): Holding => ctx.need(ctx.invested[0], "ningún territorio tiene porciones en el adaptador", { territory: territoryHex(ctx), amount: 0n });
/** Una décima parte, y al menos 1: deja el colchón y no se queda en una cantidad que Blend redondee a cero. */
const tenth = (amount: bigint): bigint => (amount / 10n > 0n ? amount / 10n : 1n);
const resident = (ctx: CaseContext): Resident => ctx.need(ctx.residents[0], NO_RESIDENTS, { address: ctx.fresh("sin-residente") });
/** La primera propuesta que cumple la primera preferencia que se pueda, si no la primera que haya (la simulación dirá qué le falta), o el relleno. */
const proposal = (ctx: CaseContext, ...prefer: Array<(p: ProposalState) => boolean>): ProposalState => {
  const found = prefer.map((test) => ctx.proposals.find(test)).find((p) => p !== undefined);
  return ctx.need(found ?? ctx.proposals[0], "no hay ninguna propuesta", { id: 0n });
};
const isOpen = (ctx: CaseContext) => (p: ProposalState) => p.status === "Active" && (p.closesAt ?? 0n) > ctx.now;
const isClosedActive = (ctx: CaseContext) => (p: ProposalState) => p.status === "Active" && (p.closesAt ?? 0n) <= ctx.now;

/**
 * Una llave pública P-256 sin comprimir para abrir un bolsillo en la simulación: el punto generador
 * de la curva, que no es de ningún teléfono.
 */
const EXAMPLE_KEY = hex(
  "04" + "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296" + "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5",
);
/** Lo que falta para llamar a las funciones de `pocket` que piden un bolsillo ya abierto. */
const NEEDS_POCKET = "pide un bolsillo abierto, y la CLI no conoce ninguno: ningún índice de la cadena los lista";

/** Los casos que comparten todos los contratos. */
function common(name: string, operator: boolean): Record<string, Case> {
  return {
    __constructor: { reason: "solo corre al crear el contrato: después el host no deja llamarlo (lo ejercita el despliegue)" },
    config: { args: () => ({}) },
    version: { args: () => ({}) },
    upgrade: { args: (ctx) => ({ new_wasm_hash: hex(ctx.need(ctx.hashes[name], `no hay hash del Wasm de ${name}`, "00".repeat(32))) }) },
    ...(operator ? { set_operator: { args: (ctx: CaseContext) => ({ new_operator: ctx.deployments.operator }) } } : {}),
  };
}

/**
 * Un caso por función pública de cada contrato (o su razón). Los nombres de los argumentos son los
 * de la especificación; si no cuadran con la de la cadena, la función cuenta como sin caso.
 */
export const CASES: Record<string, Record<string, Case>> = {
  pool: {
    ...common("pool", true),
    set_cushion_bps: { args: () => ({ bps: 2_000 }) },
    register_territory: { args: (ctx) => ({ id: ctx.freshBytes("territorio"), name: "Huellas" }) },
    register_merchant: {
      args: (ctx) => ({
        merchant: ctx.fresh("comercio"),
        territory_id: territory(ctx),
        name: "Huellas",
        category: "artesania",
        lat_e3: 4_600,
        lng_e3: -74_080,
        consent: ctx.freshBytes("consentimiento"),
      }),
    },
    deregister_merchant: { args: (ctx) => ({ caller: ctx.deployments.operator, merchant: merchant(ctx) }) },
    // El emisor del activo paga: su transferencia no necesita saldo, y simular no firma. El comercio
    // tiene que poder cobrar: una cuenta sin trustline del activo no puede.
    pay_merchant: {
      args: (ctx) => ({
        payer: ctx.deployments.asset.issuer,
        merchant: ctx.need(ctx.payable[0], `ningún comercio puede cobrar ${ctx.deployments.asset.code} (ninguna cuenta con su trustline)`, merchant(ctx)),
        price: 10_000_000n,
        contribute: true,
      }),
    },
    // Lo llama el Treasury con el destinatario de una propuesta. Aquí, el propio Treasury: un
    // contrato siempre puede recibir el activo, y la entrada del destinatario es ajena igual.
    withdraw_to: {
      args: (ctx) => ({ territory_id: hex(funded(ctx).territory), recipient: ctx.deployments.contracts["treasury"]?.id ?? ctx.deployments.operator, amount: 1n }),
    },
    deposit_idle_to_vault: {
      args: (ctx) => {
        const t = funded(ctx);
        return { caller: ctx.deployments.operator, territory_id: hex(t.territory), amount: tenth(t.amount) };
      },
    },
    redeem_from_vault: {
      args: (ctx) => {
        const t = invested(ctx);
        return { caller: ctx.deployments.operator, territory_id: hex(t.territory), shares: tenth(t.amount) };
      },
    },
    get_pool_balance: { args: (ctx) => ({ territory_id: territory(ctx) }) },
    get_vault_shares: { args: (ctx) => ({ territory_id: territory(ctx) }) },
    get_vault_value: { args: (ctx) => ({ territory_id: territory(ctx) }) },
    get_territory: { args: (ctx) => ({ id: territory(ctx) }) },
    get_merchant: { args: (ctx) => ({ merchant: merchant(ctx) }) },
    list_merchants: { args: (ctx) => ({ territory_id: territory(ctx), start: 0, limit: 50 }) },
    list_territories: { args: () => ({}) },
  },
  governance: {
    ...common("governance", true),
    set_territory_admin: { args: (ctx) => ({ territory_id: territory(ctx), territory_admin: ctx.deployments.operator }) },
    issue_credential: { args: (ctx) => ({ issuer: ctx.deployments.operator, resident: ctx.fresh("residente"), territory_id: territory(ctx) }) },
    revoke_credential: { args: (ctx) => ({ issuer: ctx.deployments.operator, resident: resident(ctx).address }) },
    create_proposal: {
      args: (ctx) => {
        const r = resident(ctx);
        return {
          proposer: r.address,
          territory_id: r.territory !== undefined ? hex(r.territory) : territory(ctx),
          description: "Huellas",
          amount: 1n,
          recipient: ctx.deployments.operator,
          duration_days: 7,
        };
      },
    },
    vote: {
      args: (ctx) => {
        const p = proposal(ctx, isOpen(ctx));
        const r = ctx.residents.find((x) => x.territory === p.territory) ?? resident(ctx);
        return { resident: r.address, proposal_id: p.id, support: true };
      },
    },
    tally: { args: (ctx) => ({ proposal_id: proposal(ctx, isClosedActive(ctx)).id }) },
    mark_executed: { args: (ctx) => ({ proposal_id: proposal(ctx, (p) => p.status === "Passed").id }) },
    get_proposal: { args: (ctx) => ({ proposal_id: proposal(ctx).id }) },
    get_credential: { args: (ctx) => ({ resident: resident(ctx).address }) },
    get_census: { args: (ctx) => ({ territory_id: territory(ctx) }) },
    list_active_proposals: {
      args: (ctx) => {
        const active = ctx.proposals.find((p) => p.status === "Active" && p.territory !== undefined);
        return { territory_id: active?.territory !== undefined ? hex(active.territory) : territory(ctx) };
      },
    },
  },
  treasury: {
    ...common("treasury", false),
    execute_proposal: { args: (ctx) => ({ proposal_id: proposal(ctx, (p) => p.status === "Passed", isClosedActive(ctx)).id }) },
    get_execution: { args: (ctx) => ({ execution_id: ctx.need(ctx.executions[0], "no hay ninguna ejecución", 0n) }) },
    get_execution_log: { args: (ctx) => ({ territory_id: territory(ctx) }) },
    get_execution_count: { args: (ctx) => ({ territory_id: territory(ctx) }) },
  },
  rewards: {
    ...common("rewards", true),
    register_reward: {
      args: (ctx) => ({
        territory_id: territory(ctx),
        name: "Huellas",
        artisan: ctx.fresh("artesano"),
        points_cost: 10n,
        stock: 5,
        image_ref: "https://raizapp.xyz/huellas.png",
      }),
    },
    accrue_points: { args: (ctx) => ({ payer: ctx.fresh("pagador"), contribution: 100_000n }) },
    // Los puntos no se enumeran: el pagador del último canje es el único que se sabe que tuvo; la simulación dice si le alcanzan.
    redeem: {
      args: (ctx) => {
        const reward = ctx.need(ctx.rewards.find((r) => (r.stock ?? 0n) > 0n) ?? ctx.rewards[0], "no hay ningún premio", { id: 0n });
        const payer = ctx.need(
          [...ctx.redemptions].reverse().find((d) => d.payer !== undefined)?.payer,
          "no se sabe de ningún pagador con puntos (los puntos no se enumeran y no hay canjes)",
          ctx.fresh("pagador"),
        );
        return { payer, reward_id: reward.id };
      },
    },
    claim_redemption: {
      args: (ctx) => {
        const d = ctx.need(ctx.redemptions.find((x) => x.claimed === false) ?? ctx.redemptions[0], "no hay ningún canje", { id: 0n });
        const artisan = ctx.rewards.find((r) => r.id === d.rewardId)?.artisan;
        return { artisan: ctx.need(artisan, `no se sabe el artesano del premio del canje ${d.id}`, ctx.fresh("sin-artesano")), redemption_id: d.id };
      },
    },
    // Cualquier dirección sirve: los puntos son de una clase que no se enumera.
    get_points: { args: (ctx) => ({ payer: ctx.fresh("pagador") }) },
    get_reward: { args: (ctx) => ({ reward_id: ctx.need(ctx.rewards[0], "no hay ningún premio", { id: 0n }).id }) },
    get_redemption: { args: (ctx) => ({ redemption_id: ctx.need(ctx.redemptions[0], "no hay ningún canje", { id: 0n }).id }) },
    list_rewards: { args: (ctx) => ({ territory_id: territory(ctx) }) },
  },
  yield_adapter: {
    ...common("yield_adapter", false),
    deposit: {
      reason:
        "solo corre dentro de pool.deposit_idle_to_vault, que en la misma transacción le transfiere antes el activo que lleva a Blend: " +
        "sola, el adaptador no tiene ese saldo y la simulación falla siempre; su huella va dentro de la de pool.deposit_idle_to_vault",
    },
    withdraw: {
      args: (ctx) => {
        const t = invested(ctx);
        return { territory_id: hex(t.territory), shares: tenth(t.amount), to: ctx.deployments.contracts["pool"]?.id ?? ctx.deployments.operator };
      },
    },
    claim_blnd: { args: (ctx) => ({ to: ctx.deployments.admin }) },
    apy_hint: { args: () => ({}) },
    total_shares: { args: () => ({}) },
    value_of: { args: (ctx) => ({ territory_id: territory(ctx) }) },
    shares_of: { args: (ctx) => ({ territory_id: territory(ctx) }) },
  },
  pocket: {
    ...common("pocket", false),
    // Paga el emisor del activo, que no necesita saldo. Los plazos, los de la app: un día para pagar y dos más para cobrar.
    open: {
      args: (ctx) => ({
        payer: ctx.deployments.asset.issuer,
        pocket_id: ctx.freshBytes("bolsillo"),
        public_keys: [EXAMPLE_KEY],
        cap: 10_000_000n,
        valid_until: ctx.ledger + 17_280,
        redeem_until: ctx.ledger + 3 * 17_280,
        attestation_hash: ctx.freshBytes("atestacion"),
      }),
    },
    redeem: {
      reason:
        `${NEEDS_POCKET}; además, un sobre firmado por una de sus llaves. Escribe las dos clases de claves que crea open, y lo demás de su huella ` +
        "es la de pool.pay_merchant, que se comprueba con el manifiesto de los cinco contratos",
    },
    refund: { reason: `${NEEDS_POCKET}; además, que ya haya pasado su plazo. Escribe el registro del bolsillo, de una clase que crea open, y mueve el saldo` },
    status: { reason: `${NEEDS_POCKET}. Solo lee claves de las dos clases que crea open` },
  },
};

// ── Lectura de valores ───────────────────────────────────────────────────────

const fieldOf = (v: xdr.ScVal | undefined, name: string): xdr.ScVal | undefined =>
  v?.type === "scvMap" ? (v.map ?? []).find((e) => e.key.type === "scvSymbol" && e.key.sym.toString() === name)?.val : undefined;
const addressOf = (v: xdr.ScVal | undefined): string | undefined => (v?.type === "scvAddress" ? Address.fromScAddress(v.address).toString() : undefined);
const bytesOf = (v: xdr.ScVal | undefined): string | undefined => (v?.type === "scvBytes" ? Buffer.from(v.bytes.value).toString("hex") : undefined);
const integerOf = (v: xdr.ScVal | undefined): bigint | undefined => (v?.type === "scvU64" ? v.u64 : v?.type === "scvU32" ? BigInt(v.u32) : undefined);
const boolOf = (v: xdr.ScVal | undefined): boolean | undefined => (v?.type === "scvBool" ? v.b : undefined);
const enumOf = (v: xdr.ScVal | undefined): string | undefined => {
  if (v?.type === "scvSymbol") return v.sym.toString();
  const head = v?.type === "scvVec" ? v.vec?.[0] : undefined;
  return head?.type === "scvSymbol" ? head.sym.toString() : undefined;
};
const listOf = (v: xdr.ScVal | undefined): xdr.ScVal[] => (v?.type === "scvVec" ? [...(v.vec ?? [])] : []);
const i128Of = (v: xdr.ScVal | undefined): bigint | undefined =>
  v?.type === "scvI128" ? (BigInt.asIntN(64, BigInt(v.i128.hi)) << 64n) | BigInt.asUintN(64, BigInt(v.i128.lo)) : undefined;

/** La clave de la trustline de una cuenta para el activo `code:issuer`. */
function trustlineKey(account: string, code: string, issuer: string): xdr.LedgerKey {
  const id = (g: string) => xdr.PublicKey.publicKeyTypeEd25519(StrKey.decodeEd25519PublicKey(g));
  const asset =
    code.length <= 4
      ? xdr.TrustLineAsset.assetTypeCreditAlphanum4(new xdr.AlphaNum4({ assetCode: Buffer.from(code.padEnd(4, "\0"), "ascii"), issuer: id(issuer) }))
      : xdr.TrustLineAsset.assetTypeCreditAlphanum12(new xdr.AlphaNum12({ assetCode: Buffer.from(code.padEnd(12, "\0"), "ascii"), issuer: id(issuer) }));
  return xdr.LedgerKey.trustline(new xdr.LedgerKeyTrustLine({ accountId: id(account), asset }));
}

function seeded(tag: string): Buffer {
  return createHash("sha256").update(`raiz/ttl/footprints/${tag}`, "utf8").digest();
}

const byText = (a: string, b: string): number => (a < b ? -1 : a > b ? 1 : 0);
const byId = (a: { id: bigint }, b: { id: bigint }): number => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0);

/** El estado de los casos: lo que la CLI enumeró y sus valores en la red. */
async function caseContext(net: TtlNetwork, s: Survey): Promise<Omit<CaseContext, "need">> {
  const existing = (contractName: string, variant: string) => s.entries.filter((e) => e.contract === contractName && e.class === variant && e.status !== "absent");
  const wanted = [
    ...existing("pool", "Territory"),
    ...existing("pool", "TerritoryMerchants"),
    ...existing("yield_adapter", "Shares"),
    ...existing("governance", "Credential"),
    ...existing("governance", "Proposal"),
    ...existing("rewards", "Reward"),
    ...existing("rewards", "RedemptionCount"),
  ];
  const values = new Map<string, xdr.ScVal>();
  const read = async (keys: string[]): Promise<void> => {
    const got = await readEntries(net, keys.map((k) => xdr.LedgerKey.fromXdr(k, "base64")));
    for (const [key, entry] of got.byKey) {
      const data = xdr.LedgerEntryData.fromXdr(entry.xdr, "base64");
      if (data.type === "contractData") values.set(key, data.contractData.val);
    }
  };
  await read(wanted.map((e) => e.key));

  // Los canjes no se enumeran: los últimos, hasta 20, por su contador (los ID empiezan en 0).
  const rewardsId = s.manifest.contracts["rewards"]?.id;
  const count = existing("rewards", "RedemptionCount").map((e) => integerOf(values.get(e.key)))[0] ?? 0n;
  const redemptionKeys = new Map<bigint, string>();
  if (rewardsId !== undefined) {
    for (let i = count > 20n ? count - 20n : 0n; i < count; i += 1n) {
      redemptionKeys.set(i, contractDataKey(rewardsId, classKey("Redemption", [xdr.ScVal.scvU64(i)])).toXdr("base64"));
    }
    await read([...redemptionKeys.values()]);
  }

  // Los territorios, el de más comercios primero; sus comercios, en el orden de su índice.
  const merchantsOf = new Map(existing("pool", "TerritoryMerchants").map((e) => [e.args[0] as string, listOf(values.get(e.key)).map(addressOf)]));
  const territories = existing("pool", "Territory")
    .map((e) => e.args[0] as string)
    .sort((a, b) => (merchantsOf.get(b)?.length ?? 0) - (merchantsOf.get(a)?.length ?? 0) || byText(a, b));
  const known = new Set(existing("pool", "Merchant").map((e) => e.args[0] as string));
  const firsts = (merchantsOf.get(territories[0] ?? "") ?? []).filter((m): m is string => m !== undefined && known.has(m));
  const merchants = [...firsts, ...[...known].filter((m) => !firsts.includes(m)).sort(byText)];

  // Quién puede cobrar el activo: un contrato siempre; una cuenta, con su trustline.
  const { code, issuer } = s.deployments.asset;
  const accounts = merchants.filter((m) => StrKey.isValidEd25519PublicKey(m));
  const lines = await readEntries(net, accounts.map((m) => trustlineKey(m, code, issuer)));
  const payable = merchants.filter((m) => !StrKey.isValidEd25519PublicKey(m) || lines.byKey.has(trustlineKey(m, code, issuer).toXdr("base64")));

  // Los territorios con saldo líquido y con porciones, de más a menos.
  const holdings = (contractName: string, variant: string, amountOf: (v: xdr.ScVal | undefined) => bigint | undefined): Holding[] =>
    existing(contractName, variant)
      .map((e) => ({ territory: e.args[0] as string, amount: amountOf(values.get(e.key)) ?? 0n }))
      .filter((h) => h.amount > 0n)
      .sort((a, b) => (a.amount > b.amount ? -1 : a.amount < b.amount ? 1 : byText(a.territory, b.territory)));

  return {
    deployments: s.deployments,
    hashes: Object.fromEntries(Object.entries(s.manifest.contracts).map(([name, c]) => [name, c.wasmHash])),
    territories,
    merchants,
    payable,
    funded: holdings("pool", "Territory", (v) => i128Of(fieldOf(v, "pool_balance"))),
    invested: holdings("yield_adapter", "Shares", i128Of),
    residents: existing("governance", "Credential")
      .map((e) => ({ address: e.args[0] as string, territory: bytesOf(fieldOf(values.get(e.key), "territory_id")) }))
      .sort((a, b) => byText(a.address, b.address)),
    proposals: existing("governance", "Proposal")
      .map((e) => {
        const v = values.get(e.key);
        return { id: BigInt(e.args[0] as string), territory: bytesOf(fieldOf(v, "territory_id")), status: enumOf(fieldOf(v, "status")), closesAt: integerOf(fieldOf(v, "closes_at")) };
      })
      .sort(byId),
    executions: existing("treasury", "Execution")
      .map((e) => BigInt(e.args[0] as string))
      .sort((a, b) => (a < b ? -1 : a > b ? 1 : 0)),
    rewards: existing("rewards", "Reward")
      .map((e) => {
        const v = values.get(e.key);
        return { id: BigInt(e.args[0] as string), artisan: addressOf(fieldOf(v, "artisan")), stock: integerOf(fieldOf(v, "stock")) };
      })
      .sort(byId),
    redemptions: [...redemptionKeys]
      .filter(([, key]) => values.has(key))
      .map(([id, key]) => {
        const v = values.get(key);
        return { id, payer: addressOf(fieldOf(v, "payer")), rewardId: integerOf(fieldOf(v, "reward_id")), claimed: boolOf(fieldOf(v, "claimed")) };
      }),
    now: BigInt(Math.floor(Date.now() / 1000)),
    ledger: s.latestLedger,
    fresh: (tag) => Keypair.fromRawEd25519Seed(seeded(tag)).publicKey(),
    freshBytes: (tag) => seeded(`bytes/${tag}`),
  };
}

// ── Clasificación ────────────────────────────────────────────────────────────

/** Los bytes de un campo opaco del XDR, venga envuelto (`{ value }`) o no. */
function raw(field: unknown): Buffer {
  const inner = typeof field === "object" && field !== null && "value" in field ? (field as { value: Uint8Array }).value : field;
  return Buffer.from(inner as Uint8Array);
}

const accountOf = (id: xdr.PublicKey): string => StrKey.encodeEd25519PublicKey(raw(id.ed25519));

function assetText(asset: xdr.TrustLineAsset): string {
  const a = asset.type === "assetTypeCreditAlphanum4" ? asset.alphaNum4 : asset.type === "assetTypeCreditAlphanum12" ? asset.alphaNum12 : undefined;
  if (a === undefined) return asset.type;
  return `${raw(a.assetCode).toString("utf8").replace(/\0+$/, "")}:${accountOf(a.issuer)}`;
}

/** Un valor de una clave, como texto, para las etiquetas. */
function valueText(v: xdr.ScVal): string {
  return argText("Address", v) ?? argText("BytesN<32>", v) ?? argText("u64", v) ?? argText("u32", v) ?? (v.type === "scvSymbol" ? v.sym.toString() : scValTypeName(v));
}

/** La variante y los argumentos de la clave de un `#[contracttype] enum`, o nada. */
function variantOf(key: xdr.ScVal): { variant: string; args: xdr.ScVal[] } | undefined {
  if (key.type !== "scvVec") return undefined;
  const [head, ...args] = key.vec ?? [];
  return head?.type === "scvSymbol" ? { variant: head.sym.toString(), args } : undefined;
}

const labelOf = (owner: string, variant: string, args: string[]): string => `${owner} ${variant}${args.length > 0 ? `(${args.join(", ")})` : ""}`;

interface Classified {
  label: string;
  kind: KeyKind;
  problem?: string | undefined;
}

interface Context {
  manifest: Manifest;
  /** Contrato de RAÍZ por ID. */
  raizById: Map<string, string>;
  /** Contrato ajeno del manifiesto por ID. */
  foreignById: Map<string, string>;
  /** Lo que la CLI enumera: clave → etiqueta. */
  enumerated: Map<string, string>;
}

/** Lo que escribe una llamada: sus claves y, de las de datos, `contrato|variante`. */
interface Writes {
  keys: Set<string>;
  variants: Set<string>;
}

/** Si la llamada escribe el índice del que la CLI sacará una clave nueva de esa clase (decisión 1). */
function indexWritten(c: Context, decl: ClassDecl, writes: Writes): { ok: boolean; problem: string } {
  const e = decl.enumerate;
  if (e === null || e.rule === "list") return { ok: true, problem: "" };
  if (e.rule === "static") return { ok: false, problem: "la llamada la crea y su clase es static: la CLI solo enumera sus claves fijas" };
  const ref = e.rule === "range" ? e.counter : e.source;
  const id = c.manifest.contracts[ref.contract]?.id ?? "";
  const ok = e.rule === "range" ? writes.keys.has(contractDataKey(id, classKey(ref.variant, [])).toXdr("base64")) : writes.variants.has(`${id}|${ref.variant}`);
  return { ok, problem: `la llamada la crea y no escribe ${ref.contract}.${ref.variant}, de donde la CLI la sacaría (${e.rule})` };
}

function classify(c: Context, b64: string, access: "readOnly" | "readWrite", exists: boolean, writes: Writes): Classified {
  const known = c.enumerated.get(b64);
  if (known !== undefined) return { label: known, kind: "enumerated" };
  const key = xdr.LedgerKey.fromXdr(b64, "base64");
  if (key.type === "account") return { label: `cuenta ${accountOf(key.account.accountId)}`, kind: "account" };
  if (key.type === "trustline") return { label: `trustline de ${accountOf(key.trustLine.accountId)} (${assetText(key.trustLine.asset)})`, kind: "account" };
  if (key.type === "contractCode") return { label: `código ${raw(key.contractCode.hash).toString("hex")}`, kind: "foreign" };
  if (key.type !== "contractData") return { label: key.type, kind: "foreign" };

  const data = key.contractData;
  const owner = Address.fromScAddress(data.contract).toString();
  if (data.key.type === "scvLedgerKeyNonce") return { label: `nonce de ${owner}`, kind: "auth" };
  const parts = variantOf(data.key);
  const raiz = c.raizById.get(owner);
  if (raiz === undefined) {
    const who = owner.startsWith("G") ? `cuenta ${owner}` : (c.foreignById.get(owner) ?? `contrato ${owner}`);
    const kind: KeyKind = owner.startsWith("G") ? "account" : "foreign";
    if (data.key.type === "scvLedgerKeyContractInstance") return { label: `${who} instance`, kind };
    return { label: parts === undefined ? `${who} ${valueText(data.key)}` : labelOf(who, parts.variant, parts.args.map(valueText)), kind };
  }
  if (data.key.type === "scvLedgerKeyContractInstance") return { label: `${raiz} instance`, kind: "unknown", problem: "es la instancia de un contrato de RAÍZ y la CLI no la enumera" };
  if (parts === undefined) return { label: `${raiz} ${scValTypeName(data.key)}`, kind: "unknown", problem: `no es la clave de una variante de ${raiz}` };
  const text = labelOf(raiz, parts.variant, parts.args.map(valueText));
  if (data.durability === xdr.ContractDataDurability.temporary) return { label: `${text} (temporal)`, kind: "unknown", problem: "es temporal y RAÍZ no declara clases temporales" };
  const decl = c.manifest.contracts[raiz]?.classes.find(
    (k) => k.variant === parts.variant && k.durability === "persistent" && k.args.length === parts.args.length && k.args.every((type, i) => argText(type, parts.args[i] as xdr.ScVal) !== undefined),
  );
  if (decl === undefined) return { label: text, kind: "unknown", problem: `no es de ninguna clase persistente de ${raiz} en el manifiesto (variante, argumentos y tipos)` };
  if (decl.enumerate === null) return { label: text, kind: "may-archive" };
  if (exists) {
    const how = decl.enumerate.rule === "list" ? `la lista ${decl.enumerate.list} no la trae` : `su regla (${decl.enumerate.rule}) no la alcanza`;
    return { label: text, kind: "not-enumerated", problem: `existe y la CLI no la enumera: ${how}` };
  }
  if (access === "readOnly") return { label: text, kind: "absent" };
  const index = indexWritten(c, decl, writes);
  return index.ok ? { label: text, kind: "new" } : { label: text, kind: "new-without-index", problem: index.problem };
}

// ── La orden ─────────────────────────────────────────────────────────────────

export interface FootprintsInputs extends SurveyInputs {
  /** La cuenta de origen de las simulaciones: tiene que existir. */
  source: string;
}

const render = (v: unknown): string => {
  if (Array.isArray(v)) return `[${v.map(render).join(", ")}]`;
  return Buffer.isBuffer(v) || v instanceof Uint8Array ? Buffer.from(v).toString("hex") : String(v);
};

/** La primera línea del error de una simulación: el del host, sin el registro de eventos. */
const firstLine = (text: string): string => (text.split("\n").find((line) => line.trim() !== "") ?? text).trim().slice(0, 300);

interface Simulated {
  report: FunctionReport;
  readOnly: string[];
  readWrite: string[];
}

export async function footprints(inputs: FootprintsInputs): Promise<FootprintsReport> {
  if (!StrKey.isValidEd25519PublicKey(inputs.source)) throw new TtlError("USAGE", `--source tiene que ser una cuenta (G…) y llegó "${inputs.source}"`);
  const s = await survey(inputs);
  const { manifest } = s;
  const accounts = await readEntries(inputs.net, [accountKey(inputs.source)]);
  const account = [...accounts.byKey.values()][0];
  if (account === undefined) throw new TtlError("SOURCE", `la cuenta ${inputs.source} (--source) no existe en la red: créala y fondéala antes de simular`);
  const accountData = xdr.LedgerEntryData.fromXdr(account.xdr, "base64");
  const sequence = accountData.type === "account" ? accountData.account.seqNum.toString() : "0";

  // La especificación de cada contrato, del Wasm que ejecuta (survey ya lo comprobó contra el manifiesto).
  const raiz = Object.entries(manifest.contracts);
  const codes = await readEntries(inputs.net, raiz.map(([, c]) => codeKey(c.wasmHash)));
  const specs = new Map<string, contract.Spec>();
  const problems: string[] = [];
  for (const [name, c] of raiz) {
    const entry = codes.byKey.get(codeKey(c.wasmHash).toXdr("base64"));
    const data = entry === undefined ? undefined : xdr.LedgerEntryData.fromXdr(entry.xdr, "base64");
    if (data?.type !== "contractCode") {
      problems.push(`${name}: el código ${c.wasmHash} no está en la red`);
      continue;
    }
    try {
      specs.set(name, contract.Spec.fromWasm(Buffer.from(data.contractCode.code)));
    } catch (e) {
      problems.push(`${name}: el Wasm ${c.wasmHash} no trae su especificación (contractspecv0), de donde salen sus funciones: ${describeError(e)}`);
    }
  }
  if (problems.length > 0) throw new TtlError("CONTRACT", problems.join("\n"));

  const base = await caseContext(inputs.net, s);
  const simulated: Simulated[] = [];
  for (const [name, c] of raiz) {
    const spec = specs.get(name) as contract.Spec;
    const funcs = [...spec.funcs()].sort((a, b) => byText(a.name.toString(), b.name.toString()));
    for (const f of funcs) {
      const fn = f.name.toString();
      const head = { contract: name, function: fn };
      const found = CASES[name]?.[fn];
      if (found === undefined) {
        simulated.push({ report: { ...head, status: "no-case", reason: "sin caso ni razón" }, readOnly: [], readWrite: [] });
        continue;
      }
      if ("reason" in found) {
        simulated.push({ report: { ...head, status: "declared", reason: found.reason }, readOnly: [], readWrite: [] });
        continue;
      }
      const lacking: string[] = [];
      const ctx: CaseContext = {
        ...base,
        need: (value, why, placeholder) => {
          if (value !== undefined) return value;
          lacking.push(why);
          return placeholder;
        },
      };
      const args = found.args(ctx);
      let scArgs: xdr.ScVal[];
      try {
        scArgs = spec.funcArgsToScVals(fn, args);
      } catch (e) {
        simulated.push({ report: { ...head, status: "no-case", reason: `su caso no cuadra con la especificación de la cadena: ${describeError(e)}` }, readOnly: [], readWrite: [] });
        continue;
      }
      const argsText = f.inputs.map((input) => `${input.name.toString()}=${render(args[input.name.toString()])}`);
      const tx = new TransactionBuilder(new Account(inputs.source, sequence), { fee: "100", networkPassphrase: manifest.networkPassphrase })
        .addOperation(new Contract(c.id).call(fn, ...scArgs))
        .setTimeout(TimeoutInfinite)
        .build();
      const sim = await call(`simulateTransaction de ${name}.${fn}`, () => inputs.net.simulateTransaction(tx));
      const error = sim.error !== undefined ? firstLine(sim.error) : sim.transactionData === undefined ? "la simulación no devolvió huella" : undefined;
      if (lacking.length > 0 || error !== undefined) {
        const missing = `falta estado: ${lacking.join("; ")}`;
        const reason =
          lacking.length === 0
            ? `la simulación falló: ${error}`
            : error !== undefined
              ? `${missing}; con valores de relleno, la simulación falló: ${error}`
              : `${missing}; con valores de relleno, la simulación no falla, pero no cuenta`;
        simulated.push({ report: { ...head, status: "unchecked", reason, error, args: argsText }, readOnly: [], readWrite: [] });
        continue;
      }
      const footprint = xdr.SorobanTransactionData.fromXdr(sim.transactionData as string, "base64").resources.footprint;
      simulated.push({
        report: { ...head, status: "checked", args: argsText },
        readOnly: footprint.readOnly.map((k) => k.toXdr("base64")),
        readWrite: footprint.readWrite.map((k) => k.toXdr("base64")),
      });
    }
  }

  // Si existe cada clave, al terminar, y su clase.
  const all = [...new Set(simulated.flatMap((x) => [...x.readOnly, ...x.readWrite]))];
  const reads = await readEntries(
    inputs.net,
    all.map((k) => xdr.LedgerKey.fromXdr(k, "base64")),
  );
  const c: Context = {
    manifest,
    raizById: new Map(raiz.map(([name, d]) => [d.id, name])),
    foreignById: new Map(Object.entries(manifest.foreign).map(([name, d]) => [d.id, name])),
    enumerated: new Map(s.entries.map((e) => [e.key, entryLabel(e)])),
  };
  const findings: Finding[] = [];
  const byKind = new Map<KeyKind, Set<string>>(KEY_KINDS.map((k) => [k, new Set<string>()]));
  for (const x of simulated) {
    if (x.report.status !== "checked") continue;
    const variants = new Set<string>();
    for (const k of x.readWrite) {
      const key = xdr.LedgerKey.fromXdr(k, "base64");
      if (key.type !== "contractData") continue;
      const parts = variantOf(key.contractData.key);
      if (parts !== undefined) variants.add(`${Address.fromScAddress(key.contractData.contract).toString()}|${parts.variant}`);
    }
    const writes: Writes = { keys: new Set(x.readWrite), variants };
    const keys: FootprintKey[] = [];
    for (const [access, list] of [
      ["readOnly", x.readOnly],
      ["readWrite", x.readWrite],
    ] as const) {
      for (const k of list) {
        const exists = reads.byKey.has(k);
        const r = classify(c, k, access, exists, writes);
        keys.push({ key: k, label: r.label, access, exists, kind: r.kind });
        byKind.get(r.kind)?.add(k);
        if (FINDING_KINDS.includes(r.kind)) findings.push({ contract: x.report.contract, function: x.report.function, key: k, label: r.label, kind: r.kind, problem: r.problem ?? "" });
      }
    }
    x.report.keys = keys;
  }

  const functions = simulated.map((x) => x.report);
  const count = (status: FunctionStatus): number => functions.filter((f) => f.status === status).length;
  const totals = {
    functions: functions.length,
    checked: count("checked"),
    declared: count("declared"),
    noCase: count("no-case"),
    unchecked: count("unchecked"),
    keys: all.length,
    byKind: Object.fromEntries(KEY_KINDS.map((k) => [k, byKind.get(k)?.size ?? 0])) as Record<KeyKind, number>,
    findings: findings.length,
  };
  const outcome: FootprintsOutcome = totals.findings > 0 || totals.noCase > 0 ? "findings" : totals.unchecked > 0 ? "incomplete" : "complete";
  return {
    schema: FOOTPRINTS_SCHEMA,
    network: { name: manifest.network, passphrase: manifest.networkPassphrase },
    ledger: Math.max(s.latestLedger, reads.latestLedger),
    source: inputs.source,
    inputs: s.inputs,
    outcome,
    totals,
    functions,
    findings,
  };
}

// ── El resumen para la terminal ──────────────────────────────────────────────

const KIND_TEXT: Record<KeyKind, string> = {
  enumerated: "enumeradas",
  new: "nuevas con su índice",
  "may-archive": "pueden archivarse",
  absent: "ausentes",
  auth: "de autorización",
  foreign: "ajenas",
  account: "de cuentas",
  "not-enumerated": "sin enumerar",
  "new-without-index": "nuevas sin índice",
  unknown: "desconocidas",
};

const STATUS_TEXT: Record<FunctionStatus, string> = { checked: "comprobada", declared: "no se simula", "no-case": "sin caso", unchecked: "sin comprobar" };

function kindCounts(kinds: KeyKind[]): string {
  return KEY_KINDS.filter((k) => kinds.includes(k))
    .map((k) => `${kinds.filter((x) => x === k).length} ${KIND_TEXT[k]}`)
    .join(", ");
}

/** Lo que la orden escribe: el resumen y una línea por función a la salida; los problemas, al error. */
export function renderFootprints(r: FootprintsReport): { out: string[]; err: string[] } {
  const t = r.totals;
  const kinds = KEY_KINDS.filter((k) => t.byKind[k] > 0).map((k) => `${t.byKind[k]} ${KIND_TEXT[k]}`);
  const out = [
    `Huellas de ${t.functions} funciones de los contratos de RAÍZ en el ledger ${r.ledger}, simuladas desde ${r.source}: ` +
      `${t.checked} comprobadas, ${t.declared} que no se simulan, ${t.unchecked} sin comprobar y ${t.noCase} sin caso.`,
    `  ${t.keys} claves distintas${kinds.length > 0 ? `: ${kinds.join(", ")}` : ""}.`,
  ];
  for (const f of r.functions) {
    const label = `${f.contract}.${f.function}`;
    if (f.status === "checked") {
      const keys = f.keys ?? [];
      out.push(`  ${label}: comprobada, ${keys.length} claves${keys.length > 0 ? ` (${kindCounts(keys.map((k) => k.kind))})` : ""}`);
    } else {
      out.push(`  ${label}: ${STATUS_TEXT[f.status]}: ${f.reason ?? ""}`);
    }
  }
  const err: string[] = [];
  if (r.findings.length > 0) {
    err.push(`Hallazgos: ${r.findings.length} claves de RAÍZ en las huellas que la CLI no mantiene y no tienen razón para no hacerlo:`);
    for (const x of r.findings) err.push(`  ${x.contract}.${x.function} → ${x.label}: ${x.problem}`);
  }
  const noCase = r.functions.filter((f) => f.status === "no-case");
  if (noCase.length > 0) {
    err.push(`Funciones sin caso: ${noCase.length} (cada función de la cadena necesita un caso o una razón en src/footprints.ts):`);
    for (const f of noCase) err.push(`  ${f.contract}.${f.function}: ${f.reason ?? ""}`);
  }
  const unchecked = r.functions.filter((f) => f.status === "unchecked");
  if (unchecked.length > 0) {
    err.push(`Sin comprobar: ${unchecked.length} (no cuentan como comprobadas):`);
    for (const f of unchecked) err.push(`  ${f.contract}.${f.function}: sin comprobar: ${f.reason ?? ""}`);
  }
  return { out, err };
}

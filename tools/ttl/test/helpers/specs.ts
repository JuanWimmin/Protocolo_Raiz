/**
 * Las funciones públicas de los contratos y un Wasm que las declara, para la red falsa.
 *
 * `FUNCTIONS` copia las firmas de la especificación (`contractspecv0`) que trae en la cadena el
 * Wasm de cada contrato del despliegue de ensayo de testnet (16-dic), y `POCKET_FUNCTIONS`, las
 * del Wasm de `pocket` que dice `deployments.pocket.json` (leídas el 29-dic). `wasmWithSpec` arma
 * un módulo Wasm mínimo con esa sección, que el SDK lee igual que la de un contrato compilado.
 */
import { xdr } from "@stellar/stellar-sdk";
import type { Name } from "./scenario.ts";

export const FUNCTIONS: Record<Name, string[]> = {
  pool: [
    "config()",
    "upgrade(new_wasm_hash: BytesN<32>)",
    "version()",
    "withdraw_to(territory_id: BytesN<32>, recipient: Address, amount: I128)",
    "get_merchant(merchant: Address)",
    "pay_merchant(payer: Address, merchant: Address, price: I128, contribute: Bool)",
    "set_operator(new_operator: Address)",
    "__constructor(admin: Address, operator: Address, asset: Address, treasury: Address, rewards: Address, yield_adapter: Address)",
    "get_territory(id: BytesN<32>)",
    "list_merchants(territory_id: BytesN<32>, start: U32, limit: U32)",
    "get_vault_value(territory_id: BytesN<32>)",
    "set_cushion_bps(bps: U32)",
    "get_pool_balance(territory_id: BytesN<32>)",
    "get_vault_shares(territory_id: BytesN<32>)",
    "list_territories()",
    "redeem_from_vault(caller: Address, territory_id: BytesN<32>, shares: I128)",
    "register_merchant(merchant: Address, territory_id: BytesN<32>, name: String, category: Symbol, lat_e3: I32, lng_e3: I32, consent: BytesN<32>)",
    "register_territory(id: BytesN<32>, name: String)",
    "deregister_merchant(caller: Address, merchant: Address)",
    "deposit_idle_to_vault(caller: Address, territory_id: BytesN<32>, amount: I128)",
  ],
  governance: [
    "vote(resident: Address, proposal_id: U64, support: Bool)",
    "tally(proposal_id: U64)",
    "config()",
    "upgrade(new_wasm_hash: BytesN<32>)",
    "version()",
    "get_census(territory_id: BytesN<32>)",
    "get_proposal(proposal_id: U64)",
    "set_operator(new_operator: Address)",
    "__constructor(admin: Address, operator: Address, treasury: Address)",
    "mark_executed(proposal_id: U64)",
    "get_credential(resident: Address)",
    "create_proposal(proposer: Address, territory_id: BytesN<32>, description: String, amount: I128, recipient: Address, duration_days: U32)",
    "issue_credential(issuer: Address, resident: Address, territory_id: BytesN<32>)",
    "revoke_credential(issuer: Address, resident: Address)",
    "set_territory_admin(territory_id: BytesN<32>, territory_admin: Address)",
    "list_active_proposals(territory_id: BytesN<32>)",
  ],
  treasury: [
    "config()",
    "upgrade(new_wasm_hash: BytesN<32>)",
    "version()",
    "__constructor(admin: Address, pool: Address, governance: Address)",
    "get_execution(execution_id: U64)",
    "execute_proposal(proposal_id: U64)",
    "get_execution_log(territory_id: BytesN<32>)",
    "get_execution_count(territory_id: BytesN<32>)",
  ],
  rewards: [
    "config()",
    "redeem(payer: Address, reward_id: U64)",
    "upgrade(new_wasm_hash: BytesN<32>)",
    "version()",
    "get_points(payer: Address)",
    "get_reward(reward_id: U64)",
    "list_rewards(territory_id: BytesN<32>)",
    "set_operator(new_operator: Address)",
    "__constructor(admin: Address, operator: Address, pool: Address)",
    "accrue_points(payer: Address, contribution: I128)",
    "get_redemption(redemption_id: U64)",
    "register_reward(territory_id: BytesN<32>, name: String, artisan: Address, points_cost: U64, stock: U32, image_ref: String)",
    "claim_redemption(artisan: Address, redemption_id: U64)",
  ],
  yield_adapter: [
    "config()",
    "deposit(territory_id: BytesN<32>, amount: I128)",
    "upgrade(new_wasm_hash: BytesN<32>)",
    "version()",
    "apy_hint()",
    "value_of(territory_id: BytesN<32>)",
    "withdraw(territory_id: BytesN<32>, shares: I128, to: Address)",
    "shares_of(territory_id: BytesN<32>)",
    "claim_blnd(to: Address)",
    "total_shares()",
    "__constructor(admin: Address, pool: Address, blend_pool: Address, asset: Address)",
  ],
};

export const POCKET_FUNCTIONS: string[] = [
  "open(payer: Address, pocket_id: BytesN<32>, public_keys: Vec<BytesN<65>>, cap: I128, valid_until: U32, redeem_until: U32, attestation_hash: BytesN<32>)",
  "config()",
  "redeem(pocket_id: BytesN<32>, key_index: U32, merchant: Address, amount: I128, contribute: Bool, signature: BytesN<64>)",
  "refund(pocket_id: BytesN<32>)",
  "status(pocket_id: BytesN<32>)",
  "upgrade(new_wasm_hash: BytesN<32>)",
  "version()",
  "__constructor(admin: Address, pool: Address)",
];

function typeOf(text: string): xdr.ScSpecTypeDef {
  const list = /^Vec<(.+)>$/.exec(text);
  if (list !== null) return xdr.ScSpecTypeDef.scSpecTypeVec(new xdr.ScSpecTypeVec({ elementType: typeOf(list[1] as string) }));
  const bytes = /^BytesN<(\d+)>$/.exec(text);
  if (bytes !== null) return xdr.ScSpecTypeDef.scSpecTypeBytesN(new xdr.ScSpecTypeBytesN({ n: Number(bytes[1]) }));
  const simple: Record<string, () => xdr.ScSpecTypeDef> = {
    Address: () => xdr.ScSpecTypeDef.scSpecTypeAddress(),
    Bool: () => xdr.ScSpecTypeDef.scSpecTypeBool(),
    I32: () => xdr.ScSpecTypeDef.scSpecTypeI32(),
    I128: () => xdr.ScSpecTypeDef.scSpecTypeI128(),
    String: () => xdr.ScSpecTypeDef.scSpecTypeString(),
    Symbol: () => xdr.ScSpecTypeDef.scSpecTypeSymbol(),
    U32: () => xdr.ScSpecTypeDef.scSpecTypeU32(),
    U64: () => xdr.ScSpecTypeDef.scSpecTypeU64(),
  };
  const make = simple[text];
  if (make === undefined) throw new Error(`tipo no previsto en las firmas de los tests: ${text}`);
  return make();
}

/** La entrada de la especificación de una función, desde su firma (`nombre(arg: Tipo, …)`). */
export function specEntry(signature: string): xdr.ScSpecEntry {
  const match = /^([a-z_][a-z0-9_]*)\((.*)\)$/.exec(signature);
  if (match === null) throw new Error(`firma mal escrita: ${signature}`);
  const [, name, list] = match as unknown as [string, string, string];
  const inputs = list === "" ? [] : list.split(", ").map((arg) => {
    const [argName, type] = arg.split(": ") as [string, string];
    return new xdr.ScSpecFunctionInputV0({ doc: "", name: argName, type: typeOf(type) });
  });
  return xdr.ScSpecEntry.scSpecEntryFunctionV0(new xdr.ScSpecFunctionV0({ doc: "", name, inputs, outputs: [] }));
}

function leb128(n: number): Buffer {
  const out: number[] = [];
  let rest = n;
  do {
    let byte = rest & 0x7f;
    rest >>>= 7;
    if (rest !== 0) byte |= 0x80;
    out.push(byte);
  } while (rest !== 0);
  return Buffer.from(out);
}

/** Un módulo Wasm con solo la sección `contractspecv0` que declara esas funciones (o ninguna sección). */
export function wasmWithSpec(signatures: string[] | undefined): Buffer {
  const header = Buffer.from([0x00, 0x61, 0x73, 0x6d, 0x01, 0x00, 0x00, 0x00]);
  if (signatures === undefined) return header;
  const name = Buffer.from("contractspecv0", "utf8");
  const payload = Buffer.concat(signatures.map((s) => specEntry(s).toXdr()));
  const body = Buffer.concat([leb128(name.length), name, payload]);
  return Buffer.concat([header, Buffer.from([0x00]), leb128(body.length), body]);
}

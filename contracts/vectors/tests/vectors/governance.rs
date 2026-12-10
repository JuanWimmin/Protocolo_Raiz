//! Vectores de Governance: sus errores y un ejemplo de cada evento que emite (4.3), sacados del
//! ciclo de vida de una propuesta en un mismo despliegue: credenciales, propuesta, voto,
//! recuento, ejecución y revocación. La ejecución la hace el Treasury, así que su
//! `execution_v2` (4.4) sale aquí, en su sitio.
//!
//! Como en el Pool, cada evento se compara antes con el de la sección 4, escrito aquí a mano: si
//! el contrato emitiera otra cosa, el test falla en vez de exportarla.

use crate::json::{self, Json};
use crate::pool;
use crate::stage;
use governance::{GovernanceContract, GovernanceContractClient, ProposalStatus};
use raiz_common::testutils::{wire_event, WireEvent};
use soroban_sdk::{testutils::Ledger, Address, BytesN, Env, IntoVal, Symbol};
use treasury::{TreasuryContract, TreasuryContractClient};

/// La hora del ledger al emitir las credenciales (15 de enero de 2027): una fecha cualquiera,
/// fija para que los vectores no cambien.
const T0: u64 = 1_800_000_000;
const DAY: u64 = 86_400;

/// La propuesta: 0,3 USDC del fondo para un destinatario, con tres días de votación.
const DESCRIPTION: &str = "Pintura para el mural de la plaza";
const AMOUNT: i128 = 3_000_000;
const DURATION_DAYS: u32 = 3;

/// Los roles de este escenario que no salen en el del Pool.
pub fn roles(env: &Env) -> [(&'static str, Address); 5] {
    [
        ("governance", stage::contract(env, "governance")),
        ("resident_a", stage::account(env, "resident-a")),
        ("resident_b", stage::account(env, "resident-b")),
        ("resident_c", stage::account(env, "resident-c")),
        ("recipient", stage::account(env, "recipient")),
    ]
}

// ─────────────────────────────────────────────────────────────────────────────
// Los eventos de las secciones 4.3 y 4.4, escritos a mano
// ─────────────────────────────────────────────────────────────────────────────

/// `credential_issued` o `credential_revoked`: los dos llevan la fecha de emisión.
fn credential(
    env: &Env,
    name: &str,
    territory: &BytesN<32>,
    resident: &Address,
    issued_at: u64,
) -> WireEvent {
    wire_event(
        env,
        (Symbol::new(env, name), territory.clone(), resident.clone()),
        pool::data(env, &[("issued_at", issued_at.into_val(env))]),
    )
}

fn proposal_created(
    env: &Env,
    territory: &BytesN<32>,
    proposal_id: u64,
    proposer: &Address,
    recipient: &Address,
    closes_at: u64,
    census: u32,
) -> WireEvent {
    wire_event(
        env,
        (Symbol::new(env, "proposal_created"), territory.clone()),
        pool::data(
            env,
            &[
                ("proposal_id", proposal_id.into_val(env)),
                ("proposer", proposer.into_val(env)),
                ("amount", AMOUNT.into_val(env)),
                ("recipient", recipient.into_val(env)),
                ("closes_at", closes_at.into_val(env)),
                ("census", census.into_val(env)),
            ],
        ),
    )
}

fn vote_cast(
    env: &Env,
    territory: &BytesN<32>,
    proposal_id: u64,
    resident: &Address,
    support: bool,
) -> WireEvent {
    wire_event(
        env,
        (Symbol::new(env, "vote_cast"), territory.clone()),
        pool::data(
            env,
            &[
                ("proposal_id", proposal_id.into_val(env)),
                ("resident", resident.into_val(env)),
                ("support", support.into_val(env)),
            ],
        ),
    )
}

fn proposal_tallied(
    env: &Env,
    territory: &BytesN<32>,
    proposal_id: u64,
    status: ProposalStatus,
) -> WireEvent {
    wire_event(
        env,
        (Symbol::new(env, "proposal_tallied"), territory.clone()),
        pool::data(
            env,
            &[
                ("proposal_id", proposal_id.into_val(env)),
                ("status", status.into_val(env)),
            ],
        ),
    )
}

/// El `execution_v2` del Treasury (4.4).
fn execution(
    env: &Env,
    territory: &BytesN<32>,
    proposal_id: u64,
    recipient: &Address,
) -> WireEvent {
    wire_event(
        env,
        (Symbol::new(env, "execution_v2"), territory.clone()),
        pool::data(
            env,
            &[
                ("proposal_id", proposal_id.into_val(env)),
                ("amount", AMOUNT.into_val(env)),
                ("recipient", recipient.into_val(env)),
            ],
        ),
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// El ciclo de vida de una propuesta
// ─────────────────────────────────────────────────────────────────────────────

/// Un ejemplo de cada evento de Governance y el `execution_v2` del Treasury, en un mismo
/// despliegue y en este orden.
pub fn events() -> Vec<Json> {
    let st = pool::deploy();
    let env = &st.env;
    let [(_, governance), (_, resident_a), (_, resident_b), (_, resident_c), (_, recipient)] =
        roles(env);
    let [_, (_, new_operator)] = pool::event_roles(env);
    env.register_at(
        &governance,
        GovernanceContract,
        (&st.admin, &st.operator, &st.treasury),
    );
    env.register_at(
        &st.treasury,
        TreasuryContract,
        (&st.admin, &st.pool.address, &governance),
    );
    let gov = GovernanceContractClient::new(env, &governance);
    let treasury = TreasuryContractClient::new(env, &st.treasury);
    let example = |function: &str, topics: &[&str], expected: WireEvent| {
        pool::example_of(env, "governance", &governance, function, topics, expected)
    };
    let mut out = Vec::new();

    // El fondo del territorio: un pago de 25 USDC con aporte le deja 0,5 USDC. El destinatario
    // de la propuesta es una cuenta `G…` con su línea de confianza.
    st.register_territory();
    st.register_merchant(&st.merchant, &pool::SHOP);
    st.fund_payer();
    st.pool
        .pay_merchant(&st.payer, &st.merchant, &250_000_000, &true);
    stage::open_account(env, &recipient);
    stage::open_trustline(env, &recipient, &st.asset_xdr);

    // Tres residentes con credencial: el censo del territorio queda en 3.
    env.ledger().set_timestamp(T0);
    gov.issue_credential(&st.operator, &resident_a, &st.territory);
    out.push(example(
        "issue_credential",
        &["territory", "resident"],
        credential(env, "credential_issued", &st.territory, &resident_a, T0),
    ));
    gov.issue_credential(&st.operator, &resident_b, &st.territory);
    gov.issue_credential(&st.operator, &resident_c, &st.territory);

    // Un segundo después, la propuesta. El censo del territorio en ese momento viaja en el
    // evento.
    let created_at = T0 + 1;
    env.ledger().set_timestamp(created_at);
    let id = gov.create_proposal(
        &resident_a,
        &st.territory,
        &soroban_sdk::String::from_str(env, DESCRIPTION),
        &AMOUNT,
        &recipient,
        &DURATION_DAYS,
    );
    let closes_at = created_at + DURATION_DAYS as u64 * DAY;
    out.push(example(
        "create_proposal",
        &["territory"],
        proposal_created(env, &st.territory, id, &resident_a, &recipient, closes_at, 3),
    ));

    // Dos votos a favor de tres residentes: hay quórum (30 %) y mayoría.
    gov.vote(&resident_a, &id, &true);
    out.push(example(
        "vote",
        &["territory"],
        vote_cast(env, &st.territory, id, &resident_a, true),
    ));
    gov.vote(&resident_b, &id, &true);

    // Al cierre, el recuento.
    env.ledger().set_timestamp(closes_at);
    gov.tally(&id);
    out.push(example(
        "tally",
        &["territory"],
        proposal_tallied(env, &st.territory, id, ProposalStatus::Passed),
    ));

    // Cualquiera ejecuta la aprobada: el Treasury saca el monto del fondo para el destinatario.
    treasury.execute_proposal(&id);
    out.push(pool::example_of(
        env,
        "treasury",
        &st.treasury,
        "execute_proposal",
        &["territory"],
        execution(env, &st.territory, id, &recipient),
    ));

    // El operador retira una credencial: el evento lleva la fecha en que se emitió.
    gov.revoke_credential(&st.operator, &resident_c);
    out.push(example(
        "revoke_credential",
        &["territory", "resident"],
        credential(env, "credential_revoked", &st.territory, &resident_c, T0),
    ));

    // El admin nombra otro operador y cambia el código: los mismos eventos que en el Pool.
    gov.set_operator(&new_operator);
    out.push(example(
        "set_operator",
        &[],
        pool::operator_set(&st, &new_operator),
    ));
    let wasm_hash = stage::upload(env, "governance", GovernanceContract);
    gov.upgrade(&wasm_hash);
    out.push(example("upgrade", &[], pool::upgraded(env, &wasm_hash)));
    out
}

pub fn errors() -> Json {
    json::errors(&governance::Error::spec_xdr())
}

//! TTL del Treasury (D-24 y sección 7.2.7 del plan del SOW 2), con los parámetros de testnet
//! y saltos de ledger, sobre la pila entera de contratos: el constructor, CT-TTL-USER, una
//! prueba por clase de clave (`ct_ttl_treasury_<clave>`) y una llamada que termina en error.
//!
//! El Treasury no tiene funciones de nivel operador: no hay CT-TTL-OP para él. Los saltos
//! mueven el número de ledger y no la hora; lo que archivan en los otros contratos lo restaura
//! la llamada que lo toca, como en la red.

use super::*;
use core::cell::Cell;
use raiz_common::{
    keys::{INSTANCE, MUST_LIVE},
    testutils::{
        assert_entry_level, assert_entry_step, assert_shared_untouched, assert_user_level,
        entry_ttl, jump, max_ttl, new_entry_ttl, operator_step, raise_entry_ttl, set_shared_ttl,
        shared_ttl, testnet_ttl, user_step, LOW_TTL,
    },
    Role,
};

/// La pila con los parámetros de testnet.
fn ttl_stack<'a>(env: &'a Env) -> Stack<'a> {
    testnet_ttl(env);
    build_stack(env)
}

/// El TTL con que nace una entrada que debe seguir viva: el mínimo y un paso.
fn born(env: &Env) -> u32 {
    new_entry_ttl(env) + operator_step(env)
}

/// Un territorio con fondos y diez residentes, y `n` propuestas de 0,1 USDC aprobadas y ya
/// cerradas, sin contar: las cuenta `execute_proposal`.
fn passed_proposals(env: &Env, s: &Stack, n: usize) -> (BytesN<32>, std::vec::Vec<u64>) {
    let (territory, residents) = setup_territory(env, s, 10);
    let recipient = Address::generate(env);
    let proposals = (0..n)
        .map(|_| create_and_vote(env, s, &territory, &residents, &recipient, 1_000_000, 4, 0))
        .collect();
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    (territory, proposals)
}

// ─────────────────────────────────────────────────────────────────────────────
// Instancia y Wasm
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_ttl_treasury_constructor_leaves_instance_and_wasm_at_the_max() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let max = max_ttl(&env);
    assert_eq!(shared_ttl(&env, &s.treasury.address), (max, max));
    for class in [
        Role::Admin.class(),
        DataKey::Pool.class(),
        DataKey::Governance.class(),
    ] {
        assert_eq!(class, INSTANCE);
    }
}

#[test]
fn ct_ttl_user_treasury_execute_proposal_raises_one_day_with_29_days_or_less() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let (_, proposals) = passed_proposals(&env, &s, 4);
    let next = Cell::new(0);
    assert_user_level(&env, &s.treasury.address, "execute_proposal", &|| {
        s.treasury.execute_proposal(&proposals[next.get()]);
        next.set(next.get() + 1);
    });
}

/// Una `execute_proposal` extiende instancia y Wasm de cada contrato una vez por cada llamada
/// suya que cambia estado, todas a nivel de usuario:
/// - Governance, dos veces: `tally`, que cierra la propuesta, y `mark_executed`.
/// - El Pool, una (`withdraw_to`), o dos si antes rescata del adapter (`redeem_from_vault`, que
///   extiende también el adapter).
/// - El Treasury, una.
///
/// La cota de D-24 es por llamada. En la transacción entera son hasta dos días en Governance y
/// en el Pool.
#[test]
fn ct_ttl_treasury_execute_proposal_extends_each_contract_once_per_call() {
    for invested in [false, true] {
        let env = Env::default();
        let s = ttl_stack(&env);
        let (territory, residents) = setup_territory(&env, &s, 10);
        if invested {
            // 16 de los 20 millones: el 20 % que queda líquido es justo el colchón.
            s.pool
                .deposit_idle_to_vault(&s.operator, &territory, &16_000_000i128);
        }
        let recipient = Address::generate(&env);
        let proposal = create_and_vote(
            &env, &s, &territory, &residents, &recipient, 10_000_000, 4, 0,
        );
        env.ledger().with_mut(|l| l.timestamp += 4 * DAY);

        let adapter = s.pool.config().yield_adapter;
        let calls: [(&Address, u32); 4] = [
            (&s.treasury.address, 1),
            (&s.governance.address, 2),
            (&s.pool.address, if invested { 2 } else { 1 }),
            (&adapter, if invested { 1 } else { 0 }),
        ];
        for (contract, _) in &calls {
            set_shared_ttl(&env, contract, LOW_TTL);
        }
        s.treasury.execute_proposal(&proposal);

        let step = user_step(&env);
        for (contract, n) in &calls {
            let expected = LOW_TTL + n * step;
            assert_eq!(
                shared_ttl(&env, contract),
                (expected, expected),
                "{contract:?} con invested = {invested}"
            );
        }
    }
}

#[test]
fn ct_ttl_treasury_reads_leave_instance_and_wasm_alone() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let id = &s.treasury.address;
    let (territory, proposals) = passed_proposals(&env, &s, 1);
    s.treasury.execute_proposal(&proposals[0]);

    assert_shared_untouched(&env, id, "config", &|| {
        s.treasury.config();
    });
    assert_shared_untouched(&env, id, "get_execution_log", &|| {
        s.treasury.get_execution_log(&territory);
    });
    assert_shared_untouched(&env, id, "get_execution", &|| {
        s.treasury.get_execution(&0);
    });
    assert_shared_untouched(&env, id, "get_execution_count", &|| {
        s.treasury.get_execution_count(&territory);
    });
}

#[test]
fn ct_ttl_treasury_a_call_that_ends_in_error_extends_nothing_in_any_contract() {
    // Una propuesta con poco quórum, cerrada y sin contar: `execute_proposal` la cuenta en
    // Governance (que la lee, la cierra como rechazada y extendería su propia instancia) y
    // después falla. El host deshace todo lo de la llamada, también en Governance.
    let env = Env::default();
    let s = ttl_stack(&env);
    let (territory, residents) = setup_territory(&env, &s, 10);
    let recipient = Address::generate(&env);
    let proposal = create_and_vote(
        &env, &s, &territory, &residents, &recipient, 1_000_000, 2, 0,
    );
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);

    // Todo en el máximo y después abajo a la vez, para que se notara cualquier extensión.
    let treasury = &s.treasury.address;
    let governance = &s.governance.address;
    let key = governance::DataKey::Proposal(proposal);
    let max = max_ttl(&env);
    raise_entry_ttl(&env, governance, &key, max);
    assert_eq!(shared_ttl(&env, treasury), (max, max));
    assert_eq!(shared_ttl(&env, governance), (max, max));
    jump(&env, max - LOW_TTL);

    assert_eq!(
        s.treasury.try_execute_proposal(&proposal),
        Err(Ok(Error::ProposalNotPassed))
    );
    assert_eq!(shared_ttl(&env, treasury), (LOW_TTL, LOW_TTL));
    assert_eq!(shared_ttl(&env, governance), (LOW_TTL, LOW_TTL));
    assert_eq!(entry_ttl(&env, governance, &key), LOW_TTL);
    assert_eq!(
        s.governance.get_proposal(&proposal).status,
        governance::ProposalStatus::Active
    );
}

// ─────────────────────────────────────────────────────────────────────────────
// Una prueba por clase de clave
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_ttl_treasury_total_executions() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let id = &s.treasury.address;
    let key = DataKey::TotalExecutions;
    assert_eq!(key.class(), MUST_LIVE);

    // La crea el constructor.
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    let (_, proposals) = passed_proposals(&env, &s, 3);
    let next = Cell::new(0);
    assert_entry_level(&env, id, &key, "execute_proposal", &|| {
        s.treasury.execute_proposal(&proposals[next.get()]);
        next.set(next.get() + 1);
    });
}

#[test]
fn ct_ttl_treasury_execution() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let id = &s.treasury.address;
    let (territory, proposals) = passed_proposals(&env, &s, 1);
    let key = DataKey::Execution(0);
    assert_eq!(key.class(), MUST_LIVE);

    s.treasury.execute_proposal(&proposals[0]);
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    assert_entry_level(&env, id, &key, "get_execution", &|| {
        s.treasury.get_execution(&0).unwrap();
    });
    assert_entry_step(&env, id, &key, "get_execution_log", &|| {
        assert_eq!(s.treasury.get_execution_log(&territory).len(), 1);
    });
}

#[test]
fn ct_ttl_treasury_execution_count() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let id = &s.treasury.address;
    let (territory, proposals) = passed_proposals(&env, &s, 2);
    let key = DataKey::ExecutionCount(territory.clone());
    assert_eq!(key.class(), MUST_LIVE);

    s.treasury.execute_proposal(&proposals[0]);
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    assert_entry_level(&env, id, &key, "get_execution_count", &|| {
        s.treasury.get_execution_count(&territory);
    });
    assert_entry_step(&env, id, &key, "execute_proposal", &|| {
        s.treasury.execute_proposal(&proposals[1])
    });
}

#[test]
fn ct_ttl_treasury_territory_executions() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let id = &s.treasury.address;
    let (territory, proposals) = passed_proposals(&env, &s, 2);
    let key = DataKey::TerritoryExecutions(territory.clone());
    assert_eq!(key.class(), MUST_LIVE);

    s.treasury.execute_proposal(&proposals[0]);
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    assert_entry_level(&env, id, &key, "get_execution_log", &|| {
        s.treasury.get_execution_log(&territory);
    });
    assert_entry_step(&env, id, &key, "execute_proposal", &|| {
        s.treasury.execute_proposal(&proposals[1])
    });
}

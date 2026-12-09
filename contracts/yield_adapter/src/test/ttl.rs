//! TTL del adapter (D-24 y sección 7.2.7 del plan del SOW 2), con los parámetros de testnet y
//! saltos de ledger: el constructor, CT-TTL-OP, una prueba por clase de clave
//! (`ct_ttl_yield_adapter_<clave>`) y una llamada que termina en error.
//!
//! `deposit` y `withdraw` solo los llama el Pool, y el adapter no sabe quién empezó el flujo:
//! el operador (nivel operador) o el Treasury dentro de `execute_proposal` (nivel de usuario).
//! Por eso no extienden su instancia ni su Wasm: lo hace el Pool al terminar, al nivel de quien
//! lo llamó a él. Esos CT-TTL-OP y CT-TTL-USER están en las pruebas de TTL del Pool.

use super::*;
use raiz_common::{
    keys::{INSTANCE, MUST_LIVE},
    testutils::{
        assert_entry_level, assert_entry_step, assert_operator_level, assert_shared_untouched,
        entry_ttl, jump, max_ttl, new_entry_ttl, operator_step, raise_entry_ttl, shared_ttl,
        testnet_ttl, LOW_TTL,
    },
    Role,
};

/// El adapter con los parámetros de testnet y todas las autorizaciones simuladas.
fn ttl_setup<'a>(env: &'a Env) -> Stack<'a> {
    testnet_ttl(env);
    setup(env)
}

/// El TTL con que nace una entrada que debe seguir viva: el mínimo y un paso.
fn born(env: &Env) -> u32 {
    new_entry_ttl(env) + operator_step(env)
}

/// Un territorio con 10 USDC invertidos; el adapter guarda otros 10 sin invertir, como si el
/// Pool se los hubiera transferido para depósitos siguientes.
fn invested(env: &Env, s: &Stack) -> BytesN<32> {
    let territory = territory_id(env);
    s.usdc_admin.mint(&s.client.address, &200_000_000);
    s.client.deposit(&territory, &100_000_000);
    territory
}

#[test]
fn ct_ttl_yield_adapter_constructor_leaves_instance_and_wasm_at_the_max() {
    let env = Env::default();
    let s = ttl_setup(&env);
    let max = max_ttl(&env);
    assert_eq!(shared_ttl(&env, &s.client.address), (max, max));
    for class in [
        Role::Admin.class(),
        DataKey::Pool.class(),
        DataKey::BlendPool.class(),
        DataKey::Asset.class(),
        DataKey::TotalShares.class(),
    ] {
        assert_eq!(class, INSTANCE);
    }
}

#[test]
fn ct_ttl_op_yield_adapter_claim_blnd_raises_one_step_at_most() {
    let env = Env::default();
    let s = ttl_setup(&env);
    let to = Address::generate(&env);
    assert_operator_level(&env, &s.client.address, "claim_blnd", &|| {
        s.client.claim_blnd(&to);
    });
}

#[test]
fn ct_ttl_yield_adapter_deposit_withdraw_and_reads_leave_instance_and_wasm_to_the_pool() {
    let env = Env::default();
    let s = ttl_setup(&env);
    let id = &s.client.address;
    let territory = invested(&env, &s);
    let to = Address::generate(&env);

    assert_shared_untouched(&env, id, "deposit", &|| {
        s.client.deposit(&territory, &1_000_000);
    });
    assert_shared_untouched(&env, id, "withdraw", &|| {
        s.client.withdraw(&territory, &1_000_000, &to);
    });
    assert_shared_untouched(&env, id, "config", &|| {
        s.client.config();
    });
    assert_shared_untouched(&env, id, "shares_of", &|| {
        s.client.shares_of(&territory);
    });
    assert_shared_untouched(&env, id, "total_shares", &|| {
        s.client.total_shares();
    });
    assert_shared_untouched(&env, id, "value_of", &|| {
        s.client.value_of(&territory);
    });
    assert_shared_untouched(&env, id, "apy_hint", &|| {
        s.client.apy_hint();
    });
}

#[test]
fn ct_ttl_yield_adapter_a_call_that_ends_in_error_extends_nothing() {
    let env = Env::default();
    let s = ttl_setup(&env);
    let id = &s.client.address;
    let territory = invested(&env, &s);

    // `withdraw` lee las shares del territorio antes de ver que no le alcanzan. Las shares con
    // el TTL de la instancia, y todo abajo, para que se notara cualquier extensión.
    let key = DataKey::Shares(territory.clone());
    let max = max_ttl(&env);
    raise_entry_ttl(&env, id, &key, max);
    assert_eq!(shared_ttl(&env, id), (max, max));
    jump(&env, max - LOW_TTL);

    assert_eq!(
        s.client
            .try_withdraw(&territory, &100_000_001, &Address::generate(&env)),
        Err(Ok(Error::InsufficientShares))
    );
    assert_eq!(entry_ttl(&env, id, &key), LOW_TTL);
    assert_eq!(shared_ttl(&env, id), (LOW_TTL, LOW_TTL));
}

#[test]
fn ct_ttl_yield_adapter_shares() {
    let env = Env::default();
    let s = ttl_setup(&env);
    let id = &s.client.address;
    let territory = invested(&env, &s);
    let key = DataKey::Shares(territory.clone());
    assert_eq!(key.class(), MUST_LIVE);

    // Nace con el primer depósito del territorio.
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    assert_entry_level(&env, id, &key, "shares_of", &|| {
        s.client.shares_of(&territory);
    });
    assert_entry_step(&env, id, &key, "value_of", &|| {
        s.client.value_of(&territory);
    });
    assert_entry_step(&env, id, &key, "deposit", &|| {
        s.client.deposit(&territory, &1_000_000);
    });
    let to = Address::generate(&env);
    assert_entry_step(&env, id, &key, "withdraw", &|| {
        s.client.withdraw(&territory, &1_000_000, &to);
    });
}

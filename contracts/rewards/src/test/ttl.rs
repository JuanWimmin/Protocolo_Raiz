//! TTL de Rewards (D-24 y sección 7.2.7 del plan del SOW 2), con los parámetros de testnet y
//! saltos de ledger: el constructor, CT-TTL-OP, CT-TTL-USER, una prueba por clase de clave
//! (`ct_ttl_rewards_<clave>`) y una llamada que termina en error.

use super::*;
use core::cell::Cell;
use raiz_common::{
    keys::{INSTANCE, MAY_ARCHIVE, MUST_LIVE},
    testutils::{
        assert_entry_level, assert_entry_step, assert_entry_untouched, assert_operator_level,
        assert_shared_untouched, assert_user_level, entry_ttl, jump, max_ttl, new_entry_ttl,
        operator_step, raise_entry_ttl, shared_ttl, testnet_ttl, LOW_TTL,
    },
    Role,
};

/// Rewards con los parámetros de testnet y todas las autorizaciones simuladas.
fn ttl_setup<'a>(env: &Env) -> Ctx<'a> {
    testnet_ttl(env);
    let ctx = setup(env);
    env.mock_all_auths();
    ctx
}

/// El TTL con que nace una entrada que debe seguir viva: el mínimo y un paso.
fn born(env: &Env) -> u32 {
    new_entry_ttl(env) + operator_step(env)
}

/// Registra un premio de 100 puntos en `territory`, del artesano `artisan`.
fn reward_in(env: &Env, ctx: &Ctx, territory: &BytesN<32>, artisan: &Address, stock: u32) -> u64 {
    ctx.client.register_reward(
        territory,
        &String::from_str(env, "Mochila wayuu"),
        artisan,
        &100,
        &stock,
        &String::from_str(env, "https://images.test/mochila.png"),
    )
}

/// Un premio con stock para `n` canjes y un pagador con puntos para todos.
fn reward_and_payer(env: &Env, ctx: &Ctx, n: u32) -> (u64, Address, Address) {
    let artisan = Address::generate(env);
    let reward = reward_in(env, ctx, &territory_id(env), &artisan, n);
    let payer = Address::generate(env);
    ctx.client.accrue_points(&payer, &(n as i128 * 10_000_000));
    (reward, artisan, payer)
}

// ─────────────────────────────────────────────────────────────────────────────
// Instancia y Wasm
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_ttl_rewards_constructor_leaves_instance_and_wasm_at_the_max() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let max = max_ttl(&env);
    assert_eq!(shared_ttl(&env, &ctx.client.address), (max, max));
    for class in [
        Role::Admin.class(),
        Role::Operator.class(),
        DataKey::Pool.class(),
    ] {
        assert_eq!(class, INSTANCE);
    }
}

#[test]
fn ct_ttl_op_rewards_an_operator_call_raises_one_step_at_most() {
    {
        let env = Env::default();
        let ctx = ttl_setup(&env);
        let new_operator = Address::generate(&env);
        assert_operator_level(&env, &ctx.client.address, "set_operator", &|| {
            ctx.client.set_operator(&new_operator)
        });
    }
    {
        let env = Env::default();
        let ctx = ttl_setup(&env);
        assert_operator_level(&env, &ctx.client.address, "register_reward", &|| {
            make_reward(&env, &ctx, 100, 3);
        });
    }
}

#[test]
fn ct_ttl_user_rewards_a_user_call_raises_one_day_with_29_days_or_less() {
    {
        // `accrue_points` lo llama el Pool dentro de un pago: nivel de usuario.
        let env = Env::default();
        let ctx = ttl_setup(&env);
        let payer = Address::generate(&env);
        assert_user_level(&env, &ctx.client.address, "accrue_points", &|| {
            ctx.client.accrue_points(&payer, &2_000_000)
        });
    }
    {
        let env = Env::default();
        let ctx = ttl_setup(&env);
        let (reward, _, payer) = reward_and_payer(&env, &ctx, 4);
        assert_user_level(&env, &ctx.client.address, "redeem", &|| {
            ctx.client.redeem(&payer, &reward);
        });
    }
    {
        let env = Env::default();
        let ctx = ttl_setup(&env);
        let (reward, artisan, payer) = reward_and_payer(&env, &ctx, 4);
        let redemptions: std::vec::Vec<u64> =
            (0..4).map(|_| ctx.client.redeem(&payer, &reward)).collect();
        let next = Cell::new(0);
        assert_user_level(&env, &ctx.client.address, "claim_redemption", &|| {
            ctx.client
                .claim_redemption(&artisan, &redemptions[next.get()]);
            next.set(next.get() + 1);
        });
    }
}

#[test]
fn ct_ttl_rewards_reads_and_calls_that_change_nothing_leave_instance_and_wasm_alone() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let artisan = Address::generate(&env);
    let territory = territory_id(&env);
    let reward = reward_in(&env, &ctx, &territory, &artisan, 3);
    let payer = Address::generate(&env);
    ctx.client.accrue_points(&payer, &10_000_000);
    let redemption = ctx.client.redeem(&payer, &reward);

    assert_shared_untouched(&env, id, "config", &|| {
        ctx.client.config();
    });
    assert_shared_untouched(&env, id, "get_points", &|| {
        ctx.client.get_points(&payer);
    });
    assert_shared_untouched(&env, id, "get_reward", &|| {
        ctx.client.get_reward(&reward);
    });
    assert_shared_untouched(&env, id, "get_redemption", &|| {
        ctx.client.get_redemption(&redemption);
    });
    assert_shared_untouched(&env, id, "list_rewards", &|| {
        ctx.client.list_rewards(&territory);
    });
    // Un aporte de cero no cambia nada: el Pool ni siquiera llama así.
    assert_shared_untouched(&env, id, "accrue_points de cero", &|| {
        ctx.client.accrue_points(&payer, &0)
    });
}

#[test]
fn ct_ttl_rewards_a_call_that_ends_in_error_extends_nothing() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let (reward, _, payer) = reward_and_payer(&env, &ctx, 1);
    let redemption = ctx.client.redeem(&payer, &reward);

    // `claim_redemption` lee el premio antes de ver que quien entrega no es su artesano. El
    // premio con el TTL de la instancia, y todo abajo, para que se notara cualquier extensión.
    let key = DataKey::Reward(reward);
    let max = max_ttl(&env);
    raise_entry_ttl(&env, id, &key, max);
    assert_eq!(shared_ttl(&env, id), (max, max));
    jump(&env, max - LOW_TTL);

    assert_eq!(
        ctx.client
            .try_claim_redemption(&Address::generate(&env), &redemption),
        Err(Ok(Error::Unauthorized))
    );
    assert_eq!(entry_ttl(&env, id, &key), LOW_TTL);
    assert_eq!(shared_ttl(&env, id), (LOW_TTL, LOW_TTL));
}

// ─────────────────────────────────────────────────────────────────────────────
// Una prueba por clase de clave
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_ttl_rewards_points() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let (reward, _, payer) = reward_and_payer(&env, &ctx, 3);
    let key = DataKey::Points(payer.clone());
    assert_eq!(key.class(), MAY_ARCHIVE);

    // Nace con el mínimo, y nada lo extiende.
    assert_eq!(entry_ttl(&env, id, &key), new_entry_ttl(&env));
    assert_entry_untouched(&env, id, &key, "accrue_points", &|| {
        ctx.client.accrue_points(&payer, &2_000_000)
    });
    assert_entry_untouched(&env, id, &key, "get_points", &|| {
        ctx.client.get_points(&payer);
    });
    assert_entry_untouched(&env, id, &key, "redeem", &|| {
        ctx.client.redeem(&payer, &reward);
    });
}

#[test]
fn ct_ttl_rewards_reward() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let artisan = Address::generate(&env);
    let territory = territory_id(&env);
    let reward = reward_in(&env, &ctx, &territory, &artisan, 3);
    let key = DataKey::Reward(reward);
    assert_eq!(key.class(), MUST_LIVE);
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    assert_entry_level(&env, id, &key, "get_reward", &|| {
        ctx.client.get_reward(&reward);
    });
    assert_entry_step(&env, id, &key, "list_rewards", &|| {
        assert_eq!(ctx.client.list_rewards(&territory).len(), 1);
    });
    let payer = Address::generate(&env);
    ctx.client.accrue_points(&payer, &10_000_000);
    let redemption = Cell::new(0);
    assert_entry_step(&env, id, &key, "redeem", &|| {
        redemption.set(ctx.client.redeem(&payer, &reward))
    });
    assert_entry_step(&env, id, &key, "claim_redemption", &|| {
        ctx.client.claim_redemption(&artisan, &redemption.get())
    });
}

#[test]
fn ct_ttl_rewards_reward_count() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let key = DataKey::RewardCount;
    assert_eq!(key.class(), MUST_LIVE);

    // La crea el constructor.
    assert_eq!(entry_ttl(&env, id, &key), born(&env));
    assert_entry_level(&env, id, &key, "register_reward", &|| {
        make_reward(&env, &ctx, 100, 3);
    });
}

#[test]
fn ct_ttl_rewards_redemption() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let (reward, artisan, payer) = reward_and_payer(&env, &ctx, 1);
    let redemption = ctx.client.redeem(&payer, &reward);
    let key = DataKey::Redemption(redemption);
    assert_eq!(key.class(), MAY_ARCHIVE);

    // Nace con el mínimo, y nada lo extiende.
    assert_eq!(entry_ttl(&env, id, &key), new_entry_ttl(&env));
    assert_entry_untouched(&env, id, &key, "get_redemption", &|| {
        ctx.client.get_redemption(&redemption);
    });
    assert_entry_untouched(&env, id, &key, "claim_redemption", &|| {
        ctx.client.claim_redemption(&artisan, &redemption)
    });
}

#[test]
fn ct_ttl_rewards_redemption_count() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let key = DataKey::RedemptionCount;
    assert_eq!(key.class(), MUST_LIVE);

    // La crea el constructor.
    assert_eq!(entry_ttl(&env, id, &key), born(&env));
    let (reward, _, payer) = reward_and_payer(&env, &ctx, 3);
    assert_entry_level(&env, id, &key, "redeem", &|| {
        ctx.client.redeem(&payer, &reward);
    });
}

#[test]
fn ct_ttl_rewards_territory_rewards() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let artisan = Address::generate(&env);
    let territory = territory_id(&env);
    let key = DataKey::TerritoryRewards(territory.clone());
    assert_eq!(key.class(), MUST_LIVE);

    reward_in(&env, &ctx, &territory, &artisan, 3);
    assert_eq!(entry_ttl(&env, id, &key), born(&env));

    assert_entry_level(&env, id, &key, "list_rewards", &|| {
        ctx.client.list_rewards(&territory);
    });
    assert_entry_step(&env, id, &key, "register_reward", &|| {
        reward_in(&env, &ctx, &territory, &artisan, 3);
    });
}

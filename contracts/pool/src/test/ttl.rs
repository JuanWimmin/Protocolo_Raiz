//! TTL del Pool (D-24 y sección 7.2.7 del plan del SOW 2), con los parámetros de testnet y
//! saltos de ledger: el constructor, CT-TTL-OP, CT-TTL-USER, una prueba por clase de clave
//! (`ct_ttl_pool_<clave>`) y llamadas que terminan en error.
//!
//! Aquí van también CT-TTL-OP y CT-TTL-USER del adapter: `deposit` y `withdraw` no saben
//! quién empezó el flujo, así que su instancia y su Wasm los extiende el Pool, al nivel de quien
//! llamó a `deposit_idle_to_vault` o a `redeem_from_vault`. Cada comprobación de nivel corre en
//! un entorno propio: los saltos de ledger de una no se mezclan con los de otra.

use super::*;
use core::cell::Cell;
use raiz_common::{
    keys::{INSTANCE, MUST_LIVE},
    testutils::{
        assert_entry_level, assert_entry_step, assert_operator_level, assert_shared_untouched,
        assert_user_level, entry_ttl, has_entry, jump, max_ttl, new_entry_ttl, operator_step,
        raise_entry_ttl, shared_ttl, testnet_ttl, LOW_TTL,
    },
    Role,
};

/// 0,1 USDC: lo que mueve cada llamada repetida.
const AMOUNT: i128 = 1_000_000;

/// El Pool, Rewards y el adapter con los parámetros de testnet y todas las autorizaciones
/// simuladas.
fn ttl_stack<'a>(env: &'a Env) -> Stack<'a> {
    testnet_ttl(env);
    setup(env)
}

/// El TTL con que nace una entrada que debe seguir viva: el mínimo y un paso.
fn born(env: &Env) -> u32 {
    new_entry_ttl(env) + operator_step(env)
}

/// Un territorio con un comercio, 10 USDC en el fondo (un pago de 500 USDC con aporte) y un
/// pagador con fondos para muchos pagos más. Sin colchón: todo el fondo se puede invertir.
fn funded(env: &Env, s: &Stack) -> (BytesN<32>, Address, Address) {
    let (territory, merchant) = territory_with_merchant(env, &s.client);
    let payer = Address::generate(env);
    s.usdc_admin.mint(&payer, &100_000_000_000);
    s.client
        .pay_merchant(&payer, &merchant, &5_000_000_000, &true);
    s.client.set_cushion_bps(&0);
    (territory, merchant, payer)
}

// ─────────────────────────────────────────────────────────────────────────────
// Instancia y Wasm
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_ttl_pool_constructor_leaves_instance_and_wasm_at_the_max() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let max = max_ttl(&env);
    assert_eq!(shared_ttl(&env, &s.client.address), (max, max));
    for class in [
        Role::Admin.class(),
        Role::Operator.class(),
        DataKey::Asset.class(),
        DataKey::Treasury.class(),
        DataKey::Rewards.class(),
        DataKey::YieldAdapter.class(),
        DataKey::CushionBps.class(),
    ] {
        assert_eq!(class, INSTANCE);
    }
}

#[test]
fn ct_ttl_op_pool_an_operator_call_raises_one_step_at_most() {
    {
        let env = Env::default();
        let s = ttl_stack(&env);
        let new_operator = Address::generate(&env);
        assert_operator_level(&env, &s.client.address, "set_operator", &|| {
            s.client.set_operator(&new_operator)
        });
    }
    {
        let env = Env::default();
        let s = ttl_stack(&env);
        assert_operator_level(&env, &s.client.address, "set_cushion_bps", &|| {
            s.client.set_cushion_bps(&1_000)
        });
    }
    {
        let env = Env::default();
        let s = ttl_stack(&env);
        assert_operator_level(&env, &s.client.address, "register_territory", &|| {
            s.client
                .register_territory(&territory_id(&env), &text(&env, "Centro"))
        });
    }
    {
        let env = Env::default();
        let s = ttl_stack(&env);
        let territory = territory_id(&env);
        s.client
            .register_territory(&territory, &text(&env, "Centro"));
        assert_operator_level(&env, &s.client.address, "register_merchant", &|| {
            merchant_in(&env, &s.client, &territory);
        });
    }
    {
        let env = Env::default();
        let s = ttl_stack(&env);
        let territory = territory_id(&env);
        s.client
            .register_territory(&territory, &text(&env, "Centro"));
        let merchants: std::vec::Vec<Address> = (0..3)
            .map(|_| merchant_in(&env, &s.client, &territory))
            .collect();
        let next = Cell::new(0);
        assert_operator_level(
            &env,
            &s.client.address,
            "deregister_merchant del operador",
            &|| {
                s.client
                    .deregister_merchant(&s.operator, &merchants[next.get()]);
                next.set(next.get() + 1);
            },
        );
    }
    // Invertir y rescatar a pedido del operador: el Pool y el adapter, al nivel del operador.
    for adapter in [false, true] {
        let env = Env::default();
        let s = ttl_stack(&env);
        let (territory, _, _) = funded(&env, &s);
        let contract = if adapter {
            &s.adapter_addr
        } else {
            &s.client.address
        };
        assert_operator_level(
            &env,
            contract,
            "deposit_idle_to_vault del operador",
            &|| {
                s.client
                    .deposit_idle_to_vault(&s.operator, &territory, &AMOUNT)
            },
        );
    }
    for adapter in [false, true] {
        let env = Env::default();
        let s = ttl_stack(&env);
        let (territory, _, _) = funded(&env, &s);
        s.client
            .deposit_idle_to_vault(&s.operator, &territory, &(50 * AMOUNT));
        let contract = if adapter {
            &s.adapter_addr
        } else {
            &s.client.address
        };
        assert_operator_level(&env, contract, "redeem_from_vault del operador", &|| {
            s.client.redeem_from_vault(&s.operator, &territory, &AMOUNT)
        });
    }
}

#[test]
fn ct_ttl_user_pool_a_user_call_raises_one_day_with_29_days_or_less() {
    {
        let env = Env::default();
        let s = ttl_stack(&env);
        let (_, merchant, payer) = funded(&env, &s);
        assert_user_level(&env, &s.client.address, "pay_merchant", &|| {
            s.client.pay_merchant(&payer, &merchant, &AMOUNT, &true);
        });
    }
    {
        // `withdraw_to` lo llama el Treasury dentro de `execute_proposal`: nivel de usuario.
        let env = Env::default();
        let s = ttl_stack(&env);
        let (territory, _, _) = funded(&env, &s);
        let recipient = Address::generate(&env);
        assert_user_level(&env, &s.client.address, "withdraw_to", &|| {
            s.client.withdraw_to(&territory, &recipient, &AMOUNT)
        });
    }
    {
        let env = Env::default();
        let s = ttl_stack(&env);
        let territory = territory_id(&env);
        s.client
            .register_territory(&territory, &text(&env, "Centro"));
        let merchants: std::vec::Vec<Address> = (0..4)
            .map(|_| merchant_in(&env, &s.client, &territory))
            .collect();
        let next = Cell::new(0);
        assert_user_level(
            &env,
            &s.client.address,
            "deregister_merchant del comercio",
            &|| {
                let merchant = &merchants[next.get()];
                s.client.deregister_merchant(merchant, merchant);
                next.set(next.get() + 1);
            },
        );
    }
    // Invertir y rescatar a pedido del Treasury, dentro de `execute_proposal`: el Pool y el
    // adapter, al nivel de usuario.
    for adapter in [false, true] {
        let env = Env::default();
        let s = ttl_stack(&env);
        let (territory, _, _) = funded(&env, &s);
        let contract = if adapter {
            &s.adapter_addr
        } else {
            &s.client.address
        };
        assert_user_level(
            &env,
            contract,
            "deposit_idle_to_vault del Treasury",
            &|| {
                s.client
                    .deposit_idle_to_vault(&s.treasury, &territory, &AMOUNT)
            },
        );
    }
    for adapter in [false, true] {
        let env = Env::default();
        let s = ttl_stack(&env);
        let (territory, _, _) = funded(&env, &s);
        s.client
            .deposit_idle_to_vault(&s.operator, &territory, &(50 * AMOUNT));
        let contract = if adapter {
            &s.adapter_addr
        } else {
            &s.client.address
        };
        assert_user_level(&env, contract, "redeem_from_vault del Treasury", &|| {
            s.client.redeem_from_vault(&s.treasury, &territory, &AMOUNT)
        });
    }
}

#[test]
fn ct_ttl_pool_reads_leave_instance_and_wasm_alone_in_the_pool_and_in_the_adapter() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let (territory, merchant, _) = funded(&env, &s);
    s.client
        .deposit_idle_to_vault(&s.operator, &territory, &AMOUNT);

    for contract in [&s.client.address, &s.adapter_addr] {
        assert_shared_untouched(&env, contract, "config", &|| {
            s.client.config();
        });
        assert_shared_untouched(&env, contract, "get_pool_balance", &|| {
            s.client.get_pool_balance(&territory);
        });
        assert_shared_untouched(&env, contract, "get_vault_shares", &|| {
            s.client.get_vault_shares(&territory);
        });
        assert_shared_untouched(&env, contract, "get_vault_value", &|| {
            s.client.get_vault_value(&territory);
        });
        assert_shared_untouched(&env, contract, "get_territory", &|| {
            s.client.get_territory(&territory);
        });
        assert_shared_untouched(&env, contract, "get_merchant", &|| {
            s.client.get_merchant(&merchant);
        });
        assert_shared_untouched(&env, contract, "list_merchants", &|| {
            s.client.list_merchants(&territory, &0, &50);
        });
        assert_shared_untouched(&env, contract, "list_territories", &|| {
            s.client.list_territories();
        });
    }
}

#[test]
fn ct_ttl_pool_a_call_that_ends_in_error_extends_nothing() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let pool = &s.client.address;
    let (territory, merchant, payer) = funded(&env, &s);

    // `pay_merchant` lee el comercio y el territorio antes de ver que el precio desborda. Las
    // dos entradas con el TTL de la instancia, y todo abajo, para que se notara cualquier
    // extensión.
    let keys = [
        DataKey::Merchant(merchant.clone()),
        DataKey::Territory(territory.clone()),
    ];
    let max = max_ttl(&env);
    for key in &keys {
        raise_entry_ttl(&env, pool, key, max);
    }
    assert_eq!(shared_ttl(&env, pool), (max, max));
    jump(&env, max - LOW_TTL);

    assert_eq!(
        s.client
            .try_pay_merchant(&payer, &merchant, &i128::MAX, &true),
        Err(Ok(Error::InvalidAmount))
    );
    for key in &keys {
        assert_eq!(entry_ttl(&env, pool, key), LOW_TTL);
    }
    assert_eq!(shared_ttl(&env, pool), (LOW_TTL, LOW_TTL));
}

#[test]
fn ct_ttl_pool_an_investment_that_ends_in_error_extends_nothing_in_the_adapter() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let (territory, _, _) = funded(&env, &s);
    s.client
        .deposit_idle_to_vault(&s.operator, &territory, &(50 * AMOUNT));
    // Todo el fondo es colchón: ninguna inversión cabe.
    s.client.set_cushion_bps(&10_000);

    // `deposit_idle_to_vault` lee el territorio y, con `value_of`, las shares del adapter, y
    // después ve que el colchón no lo permite.
    let territory_key = DataKey::Territory(territory.clone());
    let shares_key = yield_adapter::DataKey::Shares(territory.clone());
    let max = max_ttl(&env);
    raise_entry_ttl(&env, &s.client.address, &territory_key, max);
    raise_entry_ttl(&env, &s.adapter_addr, &shares_key, max);
    assert_eq!(shared_ttl(&env, &s.client.address), (max, max));
    assert_eq!(shared_ttl(&env, &s.adapter_addr), (max, max));
    jump(&env, max - LOW_TTL);

    assert_eq!(
        s.client
            .try_deposit_idle_to_vault(&s.operator, &territory, &AMOUNT),
        Err(Ok(Error::InsufficientLiquidity))
    );
    assert_eq!(entry_ttl(&env, &s.client.address, &territory_key), LOW_TTL);
    assert_eq!(entry_ttl(&env, &s.adapter_addr, &shares_key), LOW_TTL);
    assert_eq!(shared_ttl(&env, &s.client.address), (LOW_TTL, LOW_TTL));
    assert_eq!(shared_ttl(&env, &s.adapter_addr), (LOW_TTL, LOW_TTL));
}

// ─────────────────────────────────────────────────────────────────────────────
// Una prueba por clase de clave
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_ttl_pool_territory() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let pool = &s.client.address;
    let territory = territory_id(&env);
    let key = DataKey::Territory(territory.clone());
    assert_eq!(key.class(), MUST_LIVE);

    s.client
        .register_territory(&territory, &text(&env, "Centro"));
    assert_eq!(entry_ttl(&env, pool, &key), born(&env));

    assert_entry_level(&env, pool, &key, "get_territory", &|| {
        s.client.get_territory(&territory);
    });
    assert_entry_step(&env, pool, &key, "get_pool_balance", &|| {
        s.client.get_pool_balance(&territory);
    });
    assert_entry_step(&env, pool, &key, "register_merchant", &|| {
        merchant_in(&env, &s.client, &territory);
    });
    let merchant = merchant_in(&env, &s.client, &territory);
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &100_000_000_000);
    assert_entry_step(&env, pool, &key, "pay_merchant", &|| {
        s.client
            .pay_merchant(&payer, &merchant, &5_000_000_000, &true);
    });
    assert_entry_step(&env, pool, &key, "withdraw_to", &|| {
        s.client.withdraw_to(&territory, &payer, &AMOUNT)
    });
    s.client.set_cushion_bps(&0);
    assert_entry_step(&env, pool, &key, "deposit_idle_to_vault", &|| {
        s.client
            .deposit_idle_to_vault(&s.operator, &territory, &(10 * AMOUNT))
    });
    assert_entry_step(&env, pool, &key, "redeem_from_vault", &|| {
        s.client.redeem_from_vault(&s.operator, &territory, &AMOUNT)
    });
}

#[test]
fn ct_ttl_pool_merchant() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let pool = &s.client.address;
    let (territory, merchant) = territory_with_merchant(&env, &s.client);
    let key = DataKey::Merchant(merchant.clone());
    assert_eq!(key.class(), MUST_LIVE);
    assert_eq!(entry_ttl(&env, pool, &key), born(&env));

    assert_entry_level(&env, pool, &key, "get_merchant", &|| {
        s.client.get_merchant(&merchant);
    });
    assert_entry_step(&env, pool, &key, "list_merchants", &|| {
        assert_eq!(s.client.list_merchants(&territory, &0, &50).len(), 1);
    });
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &100_000_000_000);
    assert_entry_step(&env, pool, &key, "pay_merchant", &|| {
        s.client.pay_merchant(&payer, &merchant, &AMOUNT, &true);
    });

    // Dado de baja, ya no existe: no queda nada que extender.
    s.client.deregister_merchant(&merchant, &merchant);
    assert!(!has_entry(&env, pool, &key));
}

#[test]
fn ct_ttl_pool_territory_merchants() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let pool = &s.client.address;
    let territory = territory_id(&env);
    let key = DataKey::TerritoryMerchants(territory.clone());
    assert_eq!(key.class(), MUST_LIVE);

    // Nace vacío con el territorio.
    s.client
        .register_territory(&territory, &text(&env, "Centro"));
    assert_eq!(entry_ttl(&env, pool, &key), born(&env));

    assert_entry_level(&env, pool, &key, "list_merchants", &|| {
        s.client.list_merchants(&territory, &0, &50);
    });
    assert_entry_step(&env, pool, &key, "register_merchant", &|| {
        merchant_in(&env, &s.client, &territory);
    });
    let merchant = merchant_in(&env, &s.client, &territory);
    assert_entry_step(&env, pool, &key, "deregister_merchant", &|| {
        s.client.deregister_merchant(&s.operator, &merchant)
    });
}

#[test]
fn ct_ttl_pool_all_territories() {
    let env = Env::default();
    let s = ttl_stack(&env);
    let pool = &s.client.address;
    let key = DataKey::AllTerritories;
    assert_eq!(key.class(), MUST_LIVE);

    // Nace con el primer territorio.
    s.client
        .register_territory(&territory_id(&env), &text(&env, "Centro"));
    assert_eq!(entry_ttl(&env, pool, &key), born(&env));

    assert_entry_level(&env, pool, &key, "list_territories", &|| {
        s.client.list_territories();
    });
    assert_entry_step(&env, pool, &key, "register_territory", &|| {
        s.client
            .register_territory(&territory_id(&env), &text(&env, "Norte"))
    });
}

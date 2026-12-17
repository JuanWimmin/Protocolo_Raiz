#![cfg(test)]

//! Tests del contrato Rewards.
//! Cubre: constructor, roles (admin, operador y Pool), register_reward, accrue_points,
//! redeem (puntos, stock, atomicidad), claim_redemption (solo artesano).
//!
//! Los tests de comportamiento simulan todas las autorizaciones (`mock_all_auths`). Los de
//! roles (`ct_role_…`) no: cada llamada lleva la autorización de una sola dirección.

extern crate std;

use super::*;
use raiz_common::{
    testutils::{account, events_of, sign, wire_event},
    OperatorSet,
};
use soroban_sdk::{
    symbol_short,
    testutils::{Address as _, BytesN as _, Events as _},
    Address, BytesN, Env, Event as _, IntoVal, InvokeError, String, Symbol, Val,
};

struct Ctx<'a> {
    client: RewardsContractClient<'a>,
    admin: Address,
    operator: Address,
    /// Hace de Pool: una dirección de contrato en la que no hay ningún contrato. El camino
    /// real, con el Pool llamando, lo cubren los tests del Pool.
    pool: Address,
    stranger: Address,
}

fn setup<'a>(env: &Env) -> Ctx<'a> {
    let admin = Address::generate(env);
    let operator = Address::generate(env);
    let pool = Address::generate(env);
    let stranger = Address::generate(env);

    let contract_id = env.register(RewardsContract, (&admin, &operator, &pool));
    let client = RewardsContractClient::new(env, &contract_id);

    Ctx {
        client,
        admin,
        operator,
        pool,
        stranger,
    }
}

fn territory_id(env: &Env) -> BytesN<32> {
    BytesN::random(env)
}

fn make_reward<'a>(
    env: &Env,
    ctx: &Ctx<'a>,
    points_cost: u64,
    stock: u32,
) -> (u64, Address, BytesN<32>) {
    let bid = territory_id(env);
    let artisan = Address::generate(env);
    let id = ctx.client.register_reward(
        &bid,
        &String::from_str(env, "Mochila wayuu"),
        &artisan,
        &points_cost,
        &stock,
        &String::from_str(env, "https://images.test/mochila.png"),
    );
    (id, artisan, bid)
}

// ─────────────────────────────────────────────────────────────────────────────
// Constructor
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_ctor_01_config_returns_what_the_constructor_received() {
    let env = Env::default();
    let ctx = setup(&env);
    assert_eq!(
        ctx.client.config(),
        RewardsConfig {
            admin: ctx.admin.clone(),
            operator: ctx.operator.clone(),
            pool: ctx.pool.clone(),
        }
    );
}

#[test]
#[should_panic(expected = "Error(Contract, #408)")] // InvalidOperator
fn ct_ctor_02_rejects_an_operator_that_is_the_admin() {
    let env = Env::default();
    let admin = Address::generate(&env);
    let pool = Address::generate(&env);
    env.register(RewardsContract, (&admin, &admin, &pool));
}

#[test]
#[should_panic(expected = "Error(Contract, #409)")] // NotAContract
fn ct_ctor_03_rejects_a_pool_that_is_not_a_contract() {
    let env = Env::default();
    let admin = Address::generate(&env);
    let operator = Address::generate(&env);
    env.register(RewardsContract, (&admin, &operator, &account(&env, 1)));
}

#[test]
fn ct_ctor_03_admin_and_operator_can_be_accounts() {
    let env = Env::default();
    let admin = account(&env, 1);
    let operator = account(&env, 2);
    let pool = Address::generate(&env);
    let id = env.register(RewardsContract, (&admin, &operator, &pool));
    let config = RewardsContractClient::new(&env, &id).config();
    assert_eq!((config.admin, config.operator), (admin, operator));
}

#[test]
fn ct_ctor_04_there_is_no_initialize() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    // Control: así se llama a una función que sí existe.
    let config = env.try_invoke_contract::<RewardsConfig, Error>(
        &ctx.client.address,
        &Symbol::new(&env, "config"),
        ().into_val(&env),
    );
    assert_eq!(config, Ok(Ok(ctx.client.config())));

    // Los argumentos de v1. Con el contrato de v1 esta llamada llega a `initialize`.
    let result = env.try_invoke_contract::<Val, Error>(
        &ctx.client.address,
        &Symbol::new(&env, "initialize"),
        (&ctx.stranger, &ctx.stranger).into_val(&env),
    );
    assert_eq!(result.unwrap_err(), Err(InvokeError::Abort));
    assert_eq!(ctx.client.config().admin, ctx.admin);
}

// ─────────────────────────────────────────────────────────────────────────────
// Roles
// ─────────────────────────────────────────────────────────────────────────────

#[derive(Clone, Copy, Debug, PartialEq)]
enum Who {
    Admin,
    Operator,
    Pool,
    Stranger,
}

const EVERYONE: [Who; 4] = [Who::Admin, Who::Operator, Who::Pool, Who::Stranger];

fn address_of(ctx: &Ctx, who: Who) -> Address {
    match who {
        Who::Admin => ctx.admin.clone(),
        Who::Operator => ctx.operator.clone(),
        Who::Pool => ctx.pool.clone(),
        Who::Stranger => ctx.stranger.clone(),
    }
}

/// Lo que devuelve un intento: `Ok(())` si la llamada pasó; si no, su error.
type Attempt = Result<(), Result<Error, InvokeError>>;

/// Repite `attempt` con cada dirección de `EVERYONE` como única firmante, cada vez en un
/// entorno nuevo, y exige que pase con `allowed` y que con las demás la corte el host.
fn assert_only(allowed: Who, attempt: impl Fn(&Env, &Ctx, &Address) -> Attempt) {
    for who in EVERYONE {
        let env = Env::default();
        let ctx = setup(&env);
        let result = attempt(&env, &ctx, &address_of(&ctx, who));
        if who == allowed {
            assert_eq!(result, Ok(()), "{who:?} tiene que poder");
        } else {
            assert_eq!(result, Err(Err(InvokeError::Abort)), "{who:?} no puede");
        }
    }
}

#[test]
fn ct_role_01_only_the_admin_sets_the_operator() {
    assert_only(Who::Admin, |env, ctx, signer| {
        let new_operator = Address::generate(env);
        sign(
            env,
            signer,
            &ctx.client.address,
            "set_operator",
            (&new_operator,).into_val(env),
        );
        ctx.client
            .try_set_operator(&new_operator)
            .map(|r| r.unwrap())
    });
}

#[test]
fn ct_role_01_only_the_operator_registers_rewards() {
    assert_only(Who::Operator, |env, ctx, signer| {
        let territory = territory_id(env);
        let name = String::from_str(env, "Mochila wayuu");
        let artisan = Address::generate(env);
        let image = String::from_str(env, "https://images.test/mochila.png");
        sign(
            env,
            signer,
            &ctx.client.address,
            "register_reward",
            (&territory, &name, &artisan, 100u64, 5u32, &image).into_val(env),
        );
        ctx.client
            .try_register_reward(&territory, &name, &artisan, &100u64, &5u32, &image)
            .map(|r| assert_eq!(r.unwrap(), 0))
    });
}

#[test]
fn ct_role_01_only_the_pool_accrues_points() {
    assert_only(Who::Pool, |env, ctx, signer| {
        let payer = Address::generate(env);
        sign(
            env,
            signer,
            &ctx.client.address,
            "accrue_points",
            (&payer, 2_000_000i128).into_val(env),
        );
        let result = ctx.client.try_accrue_points(&payer, &2_000_000i128);
        let expected = if result.is_ok() { 20 } else { 0 };
        assert_eq!(ctx.client.get_points(&payer), expected);
        result.map(|r| r.unwrap())
    });
}

#[test]
fn ct_role_02_the_payer_cannot_credit_their_own_points() {
    let env = Env::default();
    let ctx = setup(&env);
    let payer = Address::generate(&env);
    sign(
        &env,
        &payer,
        &ctx.client.address,
        "accrue_points",
        (&payer, 2_000_000i128).into_val(&env),
    );
    assert_eq!(
        ctx.client.try_accrue_points(&payer, &2_000_000i128),
        Err(Err(InvokeError::Abort))
    );
    assert_eq!(ctx.client.get_points(&payer), 0);
}

#[test]
fn ct_role_03_set_operator_moves_the_role_and_says_so() {
    let env = Env::default();
    let ctx = setup(&env);
    let new_operator = Address::generate(&env);
    sign(
        &env,
        &ctx.admin,
        &ctx.client.address,
        "set_operator",
        (&new_operator,).into_val(&env),
    );
    ctx.client.set_operator(&new_operator);
    assert_eq!(
        env.events().all(),
        std::vec![OperatorSet {
            operator: new_operator.clone()
        }
        .to_xdr(&env, &ctx.client.address)]
    );
    assert_eq!(ctx.client.config().operator, new_operator);
    assert_eq!(ctx.client.config().admin, ctx.admin);

    // El operador anterior ya no registra premios; el nuevo sí.
    let territory = territory_id(&env);
    let name = String::from_str(&env, "Mochila wayuu");
    let artisan = Address::generate(&env);
    let image = String::from_str(&env, "https://images.test/mochila.png");
    for (signer, passes) in [(&ctx.operator, false), (&new_operator, true)] {
        sign(
            &env,
            signer,
            &ctx.client.address,
            "register_reward",
            (&territory, &name, &artisan, 100u64, 5u32, &image).into_val(&env),
        );
        let result = ctx
            .client
            .try_register_reward(&territory, &name, &artisan, &100u64, &5u32, &image);
        assert_eq!(result.is_ok(), passes);
    }
}

#[test]
fn ct_role_04_the_admin_cannot_be_named_operator() {
    let env = Env::default();
    let ctx = setup(&env);
    sign(
        &env,
        &ctx.admin,
        &ctx.client.address,
        "set_operator",
        (&ctx.admin,).into_val(&env),
    );
    assert_eq!(
        ctx.client.try_set_operator(&ctx.admin),
        Err(Ok(Error::InvalidOperator))
    );
    assert_eq!(ctx.client.config().operator, ctx.operator);
}

// ─────────────────────────────────────────────────────────────────────────────
// Errores
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_err_01_error_numbers_are_in_the_400_series() {
    let numbers = [
        (Error::Unauthorized, 401),
        (Error::RewardNotFound, 402),
        (Error::InsufficientPoints, 403),
        (Error::OutOfStock, 404),
        (Error::RedemptionNotFound, 405),
        (Error::AlreadyClaimed, 406),
        (Error::InvalidParams, 407),
        (Error::InvalidOperator, 408),
        (Error::NotAContract, 409),
    ];
    for (error, number) in numbers {
        assert_eq!(error as u32, number, "{error:?}");
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// register_reward
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_register_reward_invalid_params() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let bid = territory_id(&env);
    let artisan = Address::generate(&env);

    // points_cost = 0
    let r1 = ctx.client.try_register_reward(
        &bid,
        &String::from_str(&env, "x"),
        &artisan,
        &0u64,
        &10u32,
        &String::from_str(&env, "url"),
    );
    assert!(r1.is_err());

    // stock = 0
    let r2 = ctx.client.try_register_reward(
        &bid,
        &String::from_str(&env, "x"),
        &artisan,
        &100u64,
        &0u32,
        &String::from_str(&env, "url"),
    );
    assert!(r2.is_err());
}

#[test]
fn test_list_rewards_per_territory() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);

    let (_id_a, _, bid_a) = make_reward(&env, &ctx, 100, 5);
    let (_id_b, artisan_b, _) = make_reward(&env, &ctx, 200, 3);
    // Reward B en mismo territorio que A — hacemos manual con la misma bid_a
    ctx.client.register_reward(
        &bid_a,
        &String::from_str(&env, "Otro"),
        &artisan_b,
        &150u64,
        &2u32,
        &String::from_str(&env, "url"),
    );

    let list_a = ctx.client.list_rewards(&bid_a);
    // A + el segundo registrado con bid_a = 2 rewards
    assert_eq!(list_a.len(), 2);
}

// ─────────────────────────────────────────────────────────────────────────────
// accrue_points
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_accrue_points_from_pool() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);

    let payer = Address::generate(&env);
    // aporte = 2_000_000 stroops (0.2 USDC) → 20 puntos
    ctx.client.accrue_points(&payer, &2_000_000i128);
    assert_eq!(ctx.client.get_points(&payer), 20);

    // Acumulación: otro aporte de 5_000_000 stroops (0.5 USDC) → 50 puntos más = 70
    ctx.client.accrue_points(&payer, &5_000_000i128);
    assert_eq!(ctx.client.get_points(&payer), 70);
}

#[test]
fn test_accrue_points_zero_contribution_is_noop() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);

    let payer = Address::generate(&env);
    // aporte = 0 no debe errar, simplemente no añade puntos
    ctx.client.accrue_points(&payer, &0i128);
    assert_eq!(ctx.client.get_points(&payer), 0);
}

// ─────────────────────────────────────────────────────────────────────────────
// redeem
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_redeem_happy_path() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);

    let (reward_id, _artisan, _bid) = make_reward(&env, &ctx, 100, 3);
    let payer = Address::generate(&env);
    // Acumula 150 puntos (necesita 100)
    ctx.client.accrue_points(&payer, &15_000_000i128);
    assert_eq!(ctx.client.get_points(&payer), 150);

    let red_id = ctx.client.redeem(&payer, &reward_id);
    assert_eq!(red_id, 0);

    // Puntos quemados, stock decrementado
    assert_eq!(ctx.client.get_points(&payer), 50);
    assert_eq!(ctx.client.get_reward(&reward_id).stock, 2);

    let redemption = ctx.client.get_redemption(&red_id);
    assert_eq!(redemption.payer, payer);
    assert_eq!(redemption.reward_id, reward_id);
    assert!(!redemption.claimed);
}

#[test]
fn test_redeem_insufficient_points() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);

    let (reward_id, _, _) = make_reward(&env, &ctx, 100, 3);
    let payer = Address::generate(&env);
    // Solo 50 puntos, necesita 100
    ctx.client.accrue_points(&payer, &5_000_000i128);

    let result = ctx.client.try_redeem(&payer, &reward_id);
    assert!(result.is_err());
    // Estado no cambia
    assert_eq!(ctx.client.get_points(&payer), 50);
    assert_eq!(ctx.client.get_reward(&reward_id).stock, 3);
}

#[test]
fn test_redeem_out_of_stock() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);

    let (reward_id, _, _) = make_reward(&env, &ctx, 100, 1);
    let alice = Address::generate(&env);
    let bob = Address::generate(&env);
    ctx.client.accrue_points(&alice, &10_000_000i128);
    ctx.client.accrue_points(&bob, &10_000_000i128);

    // Alice canjea el único stock
    ctx.client.redeem(&alice, &reward_id);
    assert_eq!(ctx.client.get_reward(&reward_id).stock, 0);

    // Bob intenta canjear → out of stock
    let result = ctx.client.try_redeem(&bob, &reward_id);
    assert!(result.is_err());
    // Bob no perdió puntos
    assert_eq!(ctx.client.get_points(&bob), 100);
}

// ─────────────────────────────────────────────────────────────────────────────
// claim_redemption
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_claim_redemption_by_artisan() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);

    let (reward_id, artisan, _) = make_reward(&env, &ctx, 100, 3);
    let payer = Address::generate(&env);
    ctx.client.accrue_points(&payer, &10_000_000i128);
    let red_id = ctx.client.redeem(&payer, &reward_id);

    ctx.client.claim_redemption(&artisan, &red_id);
    assert!(ctx.client.get_redemption(&red_id).claimed);
}

// ─────────────────────────────────────────────────────────────────────────────
// Eventos
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_evt_10_redeem_and_claim_travel_as_in_v1_without_the_payer() {
    // Los eventos se emiten con `#[contractevent]`, pero en cadena tienen la forma de v1: el
    // nombre y el territorio como temas, y los datos en una lista. `redeem` ya no lleva al
    // pagador: ningún evento de los contratos de RAÍZ lo lleva (D-21).
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    // Dos premios, y se canjea el segundo: así el premio (1) y el canje (0) llevan números
    // distintos y el test fija en qué orden viajan.
    make_reward(&env, &ctx, 100, 3);
    let (reward_id, artisan, territory) = make_reward(&env, &ctx, 100, 3);
    let payer = Address::generate(&env);

    // Acumular puntos no emite nada: en un pago, Rewards no publica la dirección del pagador.
    ctx.client.accrue_points(&payer, &15_000_000i128);
    assert_eq!(events_of(&env, &ctx.client.address), std::vec![]);

    let redemption_id = ctx.client.redeem(&payer, &reward_id);
    assert_eq!((reward_id, redemption_id), (1, 0));
    assert_eq!(
        events_of(&env, &ctx.client.address),
        std::vec![wire_event(
            &env,
            (symbol_short!("redeem"), territory.clone()),
            (reward_id, redemption_id),
        )]
    );
    // Quien tiene el número del canje sí puede leer de quién es.
    assert_eq!(ctx.client.get_redemption(&redemption_id).payer, payer);

    ctx.client.claim_redemption(&artisan, &redemption_id);
    assert_eq!(
        events_of(&env, &ctx.client.address),
        std::vec![wire_event(
            &env,
            (symbol_short!("claim"), territory),
            (artisan, redemption_id),
        )]
    );
}

#[test]
fn test_claim_redemption_rejects_non_artisan() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);

    let (reward_id, _artisan, _) = make_reward(&env, &ctx, 100, 3);
    let payer = Address::generate(&env);
    ctx.client.accrue_points(&payer, &10_000_000i128);
    let red_id = ctx.client.redeem(&payer, &reward_id);

    let attacker = Address::generate(&env);
    let result = ctx.client.try_claim_redemption(&attacker, &red_id);
    assert!(result.is_err());
    assert!(!ctx.client.get_redemption(&red_id).claimed);
}

#[test]
fn test_claim_redemption_no_double_claim() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);

    let (reward_id, artisan, _) = make_reward(&env, &ctx, 100, 3);
    let payer = Address::generate(&env);
    ctx.client.accrue_points(&payer, &10_000_000i128);
    let red_id = ctx.client.redeem(&payer, &reward_id);

    ctx.client.claim_redemption(&artisan, &red_id);
    let result = ctx.client.try_claim_redemption(&artisan, &red_id);
    assert!(result.is_err());
}

// TTL (sección 7.2.7 del plan), en su propio archivo: `test/ttl.rs`.
mod ttl;

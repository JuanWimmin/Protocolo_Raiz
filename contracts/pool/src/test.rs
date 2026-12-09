#![cfg(test)]

//! Tests del contrato Pool.
//! Cubre: constructor, roles (admin, operador y Treasury), registro de
//! territorio/comercio, pago con aporte, actualización de estadísticas, retiro
//! autorizado por el treasury, y el flujo completo de yield (F1: Pool ->
//! yield_adapter real (`BlendAdapter`) -> `MockBlendPool` local (Blend v2 no
//! tiene testutils compatibles con este SDK — se mockea el pool de Blend, NO
//! el adapter, que es nuestro código real).
//!
//! Los tests de comportamiento simulan todas las autorizaciones
//! (`mock_all_auths`). Los de roles (`ct_role_…`) preparan el estado así y
//! hacen la llamada que prueban con la autorización de una sola dirección: ahí
//! el Pool, Rewards y el adapter se llaman entre sí sin nada simulado.
//!
//! Cross-contract a Rewards: el `setup()` registra el contrato Rewards real
//! (crate `rewards`, declarado como dev-dependency) en el env de test, con el
//! Pool como su único llamador. Así `pay_merchant` puede llamar
//! `accrue_points` sin panic.
//!
//! Cross-contract al yield_adapter: se registra el crate `yield_adapter` REAL
//! (`BlendAdapter`, dev-dependency) — NO un mock del adapter. El adapter a su
//! vez habla con `MockBlendPool` (definido aquí abajo, mismo patrón que
//! `yield_adapter/src/test.rs`). Los fondos depositados terminan custodiados
//! por `MockBlendPool` (blend_addr), no por el adapter (que solo los retiene
//! transitoriamente entre `usdc.transfer` y `submit`).

extern crate std;

use super::*;
use raiz_common::{
    testutils::{account, sign},
    OperatorSet,
};
use rewards::{RewardsContract, RewardsContractClient};
use soroban_sdk::{
    contract, contractimpl, contracttype,
    testutils::{Address as _, BytesN as _, Events, MockAuth, MockAuthInvoke},
    token, Address, BytesN, Env, Event as _, IntoVal, InvokeError, Map, String, Symbol, Val, Vec,
};
use yield_adapter::BlendAdapter;

// ─────────────────────────────────────────────────────────────────────────────
// MockBlendPool — simula el pool de Blend v2 que consume el BlendAdapter real.
// Copia local (duplicado intencional, mismo patrón que el resto del repo con
// mocks compartidos entre crates): `yield_adapter::test` es `#[cfg(test)]` y
// no es accesible desde este crate externo.
// ─────────────────────────────────────────────────────────────────────────────

const MOCK_SCALAR_12: i128 = 1_000_000_000_000;
const MOCK_IDX: u32 = 3; // mimetiza TestnetV2 (USDC = índice de reserva 3)

#[contracttype]
#[derive(Clone)]
pub struct Request {
    pub request_type: u32,
    pub address: Address,
    pub amount: i128,
}

#[contracttype]
#[derive(Clone)]
pub struct Positions {
    pub liabilities: Map<u32, i128>,
    pub collateral: Map<u32, i128>,
    pub supply: Map<u32, i128>,
}

#[contracttype]
#[derive(Clone)]
pub struct ReserveConfig {
    pub index: u32,
    pub decimals: u32,
    pub c_factor: u32,
    pub l_factor: u32,
    pub util: u32,
    pub max_util: u32,
    pub r_base: u32,
    pub r_one: u32,
    pub r_two: u32,
    pub r_three: u32,
    pub reactivity: u32,
    pub supply_cap: i128,
    pub enabled: bool,
}

#[contracttype]
#[derive(Clone)]
pub struct ReserveData {
    pub d_rate: i128,
    pub b_rate: i128,
    pub ir_mod: i128,
    pub b_supply: i128,
    pub d_supply: i128,
    pub backstop_credit: i128,
    pub last_time: u64,
}

#[contracttype]
#[derive(Clone)]
pub struct Reserve {
    pub asset: Address,
    pub config: ReserveConfig,
    pub data: ReserveData,
    pub scalar: i128,
}

// En Blend se llama `PoolConfig`; aquí lleva otro nombre para no tapar el `PoolConfig` de
// este contrato. En cadena es un mapa por nombre de campo: el nombre del tipo no viaja.
#[contracttype]
#[derive(Clone)]
pub struct BlendPoolConfig {
    pub oracle: Address,
    pub min_collateral: i128,
    pub bstop_rate: u32,
    pub status: u32,
    pub max_positions: u32,
}

#[contracttype]
#[derive(Clone)]
pub enum MBKey {
    Usdc,
    Blnd,
    BRate,
    IrMod,
    BSupply,
    DSupply,
    BstopRate,
    BTokens(Address),
    BlndAmount,
}

#[contract]
pub struct MockBlendPool;

#[contractimpl]
impl MockBlendPool {
    pub fn initialize(env: Env, usdc: Address, blnd: Address) {
        env.storage().instance().set(&MBKey::Usdc, &usdc);
        env.storage().instance().set(&MBKey::Blnd, &blnd);
        env.storage().instance().set(&MBKey::BRate, &MOCK_SCALAR_12);
        env.storage().instance().set(&MBKey::IrMod, &10_000_000i128);
        env.storage().instance().set(&MBKey::BSupply, &0i128);
        env.storage().instance().set(&MBKey::DSupply, &0i128);
        env.storage().instance().set(&MBKey::BstopRate, &2_000_000u32);
        env.storage().instance().set(&MBKey::BlndAmount, &0i128);
    }

    /// Simula yield: sube el b_rate (1e12 = 1:1, 1.1e12 = +10%).
    pub fn set_b_rate(env: Env, rate: i128) {
        env.storage().instance().set(&MBKey::BRate, &rate);
    }

    pub fn submit(
        env: Env,
        from: Address,
        spender: Address,
        to: Address,
        requests: Vec<Request>,
    ) -> Positions {
        spender.require_auth();
        if from != spender {
            from.require_auth();
        }
        let usdc_addr: Address = env.storage().instance().get(&MBKey::Usdc).unwrap();
        let usdc = token::Client::new(&env, &usdc_addr);
        let b_rate: i128 = env
            .storage()
            .instance()
            .get(&MBKey::BRate)
            .unwrap_or(MOCK_SCALAR_12);
        let me = env.current_contract_address();

        for req in requests.iter() {
            if req.request_type == 0 {
                // Supply
                usdc.transfer(&spender, &me, &req.amount);
                let b_tokens = req.amount * MOCK_SCALAR_12 / b_rate; // floor
                let key = MBKey::BTokens(from.clone());
                let current: i128 = env.storage().persistent().get(&key).unwrap_or(0);
                env.storage().persistent().set(&key, &(current + b_tokens));
                let bs: i128 = env.storage().instance().get(&MBKey::BSupply).unwrap_or(0);
                env.storage().instance().set(&MBKey::BSupply, &(bs + b_tokens));
            } else if req.request_type == 1 {
                // Withdraw: capea al balance disponible (como Blend real).
                let key = MBKey::BTokens(from.clone());
                let current: i128 = env.storage().persistent().get(&key).unwrap_or(0);
                let b_needed = (req.amount * MOCK_SCALAR_12 + b_rate - 1) / b_rate; // ceil
                let (b_burn, transfer_amount) = if b_needed >= current {
                    (current, current * b_rate / MOCK_SCALAR_12)
                } else {
                    (b_needed, req.amount)
                };
                usdc.transfer(&me, &to, &transfer_amount);
                env.storage().persistent().set(&key, &(current - b_burn));
                let bs: i128 = env.storage().instance().get(&MBKey::BSupply).unwrap_or(0);
                env.storage().instance().set(&MBKey::BSupply, &(bs - b_burn));
            }
        }

        Self::get_positions(env.clone(), from)
    }

    pub fn get_positions(env: Env, address: Address) -> Positions {
        let b_tokens: i128 = env
            .storage()
            .persistent()
            .get(&MBKey::BTokens(address))
            .unwrap_or(0);
        let mut supply = Map::new(&env);
        supply.set(MOCK_IDX, b_tokens);
        Positions {
            liabilities: Map::new(&env),
            collateral: Map::new(&env),
            supply,
        }
    }

    pub fn get_reserve(env: Env, asset: Address) -> Reserve {
        let b_rate: i128 = env
            .storage()
            .instance()
            .get(&MBKey::BRate)
            .unwrap_or(MOCK_SCALAR_12);
        let ir_mod: i128 = env
            .storage()
            .instance()
            .get(&MBKey::IrMod)
            .unwrap_or(10_000_000);
        let b_supply: i128 = env.storage().instance().get(&MBKey::BSupply).unwrap_or(0);
        let d_supply: i128 = env.storage().instance().get(&MBKey::DSupply).unwrap_or(0);
        Reserve {
            asset,
            config: ReserveConfig {
                index: MOCK_IDX,
                decimals: 7,
                c_factor: 0,
                l_factor: 0,
                util: 7_500_000,
                max_util: 9_500_000,
                r_base: 100_000,
                r_one: 500_000,
                r_two: 5_000_000,
                r_three: 15_000_000,
                reactivity: 20,
                supply_cap: i128::MAX,
                enabled: true,
            },
            data: ReserveData {
                d_rate: MOCK_SCALAR_12,
                b_rate,
                ir_mod,
                b_supply,
                d_supply,
                backstop_credit: 0,
                last_time: env.ledger().timestamp(),
            },
            scalar: 10_000_000,
        }
    }

    pub fn get_config(env: Env) -> BlendPoolConfig {
        let bstop_rate: u32 = env.storage().instance().get(&MBKey::BstopRate).unwrap_or(0);
        BlendPoolConfig {
            oracle: env.current_contract_address(),
            min_collateral: 0,
            bstop_rate,
            status: 6,
            max_positions: 4,
        }
    }

    pub fn claim(env: Env, from: Address, reserve_token_ids: Vec<u32>, to: Address) -> i128 {
        from.require_auth();
        let _ = reserve_token_ids;
        let amount: i128 = env.storage().instance().get(&MBKey::BlndAmount).unwrap_or(0);
        if amount > 0 {
            let blnd_addr: Address = env.storage().instance().get(&MBKey::Blnd).unwrap();
            let blnd = token::Client::new(&env, &blnd_addr);
            blnd.transfer(&env.current_contract_address(), &to, &amount);
        }
        amount
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Helpers de test
// ─────────────────────────────────────────────────────────────────────────────

fn create_usdc<'a>(env: &Env, admin: &Address) -> (Address, token::StellarAssetClient<'a>) {
    let sac = env.register_stellar_asset_contract_v2(admin.clone());
    let addr = sac.address();
    let admin_client = token::StellarAssetClient::new(env, &addr);
    (addr, admin_client)
}

struct Stack<'a> {
    client: PoolContractClient<'a>,
    admin: Address,
    operator: Address,
    /// Hace de Treasury: una dirección de contrato en la que no hay ningún contrato. El
    /// camino real, con el Treasury llamando, lo cubren los tests del Treasury.
    treasury: Address,
    stranger: Address,
    usdc_addr: Address,
    usdc_admin: token::StellarAssetClient<'a>,
    rewards_addr: Address,
    /// yield_adapter (BlendAdapter)
    adapter_addr: Address,
    /// MockBlendPool (donde termina custodiado el USDC invertido)
    blend_addr: Address,
}

/// Setup completo: registra MockBlendPool, el yield_adapter REAL (BlendAdapter), Rewards y
/// Pool, cada uno con su constructor.
///
/// El Pool, Rewards y el adapter se referencian en círculo, así que sus direcciones se
/// eligen antes de registrar ninguno, igual que en el despliegue los IDs se calculan antes
/// de desplegar.
fn setup<'a>(env: &'a Env) -> Stack<'a> {
    let admin = Address::generate(env);
    let operator = Address::generate(env);
    let treasury = Address::generate(env);
    let stranger = Address::generate(env);
    let (usdc_addr, usdc_admin) = create_usdc(env, &admin);
    let (blnd_addr, _blnd_admin) = create_usdc(env, &admin);

    let blend_addr = env.register(MockBlendPool, ());
    let blend_client = MockBlendPoolClient::new(env, &blend_addr);

    let pool_addr = Address::generate(env);
    let rewards_addr = Address::generate(env);
    let adapter_addr = Address::generate(env);
    env.register_at(
        &adapter_addr,
        BlendAdapter,
        (&admin, &pool_addr, &blend_addr, &usdc_addr),
    );
    env.register_at(
        &rewards_addr,
        RewardsContract,
        (&admin, &operator, &pool_addr),
    );
    env.register_at(
        &pool_addr,
        PoolContract,
        (
            &admin,
            &operator,
            &usdc_addr,
            &treasury,
            &rewards_addr,
            &adapter_addr,
        ),
    );
    let client = PoolContractClient::new(env, &pool_addr);

    env.mock_all_auths();
    blend_client.initialize(&usdc_addr, &blnd_addr);

    Stack {
        client,
        admin,
        operator,
        treasury,
        stranger,
        usdc_addr,
        usdc_admin,
        rewards_addr,
        adapter_addr,
        blend_addr,
    }
}

fn territory_id(env: &Env) -> BytesN<32> {
    BytesN::random(env)
}

fn merchant_in(env: &Env, territory: &BytesN<32>) -> MerchantData {
    MerchantData {
        address: Address::generate(env),
        name: String::from_str(env, "Cafe"),
        territory_id: territory.clone(),
        verified: true,
        lat_e6: 0,
        lng_e6: 0,
        category: Symbol::new(env, "cafe"),
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Constructor
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_ctor_01_config_returns_what_the_constructor_received() {
    let env = Env::default();
    let s = setup(&env);
    assert_eq!(
        s.client.config(),
        PoolConfig {
            admin: s.admin.clone(),
            operator: s.operator.clone(),
            asset: s.usdc_addr.clone(),
            treasury: s.treasury.clone(),
            rewards: s.rewards_addr.clone(),
            yield_adapter: s.adapter_addr.clone(),
            cushion_bps: 2_000,
        }
    );
}

/// Los seis argumentos del constructor, todos válidos y en su orden: admin, operador,
/// activo, Treasury, Rewards y adapter.
fn constructor_args(env: &Env) -> [Address; 6] {
    core::array::from_fn(|_| Address::generate(env))
}

fn register_pool(env: &Env, args: &[Address; 6]) -> Address {
    let [admin, operator, asset, treasury, rewards, yield_adapter] = args;
    env.register(
        PoolContract,
        (admin, operator, asset, treasury, rewards, yield_adapter),
    )
}

#[test]
#[should_panic(expected = "Error(Contract, #113)")] // InvalidOperator
fn ct_ctor_02_rejects_an_operator_that_is_the_admin() {
    let env = Env::default();
    let mut args = constructor_args(&env);
    args[1] = args[0].clone();
    register_pool(&env, &args);
}

#[test]
#[should_panic(expected = "Error(Contract, #114)")] // NotAContract
fn ct_ctor_03_rejects_an_asset_that_is_not_a_contract() {
    let env = Env::default();
    let mut args = constructor_args(&env);
    args[2] = account(&env, 1);
    register_pool(&env, &args);
}

#[test]
#[should_panic(expected = "Error(Contract, #114)")] // NotAContract
fn ct_ctor_03_rejects_a_treasury_that_is_not_a_contract() {
    let env = Env::default();
    let mut args = constructor_args(&env);
    args[3] = account(&env, 1);
    register_pool(&env, &args);
}

#[test]
#[should_panic(expected = "Error(Contract, #114)")] // NotAContract
fn ct_ctor_03_rejects_a_rewards_that_is_not_a_contract() {
    let env = Env::default();
    let mut args = constructor_args(&env);
    args[4] = account(&env, 1);
    register_pool(&env, &args);
}

#[test]
#[should_panic(expected = "Error(Contract, #114)")] // NotAContract
fn ct_ctor_03_rejects_a_yield_adapter_that_is_not_a_contract() {
    let env = Env::default();
    let mut args = constructor_args(&env);
    args[5] = account(&env, 1);
    register_pool(&env, &args);
}

#[test]
fn ct_ctor_03_admin_and_operator_can_be_accounts() {
    let env = Env::default();
    let mut args = constructor_args(&env);
    args[0] = account(&env, 1);
    args[1] = account(&env, 2);
    let config = PoolContractClient::new(&env, &register_pool(&env, &args)).config();
    assert_eq!(
        (config.admin, config.operator),
        (args[0].clone(), args[1].clone())
    );
}

#[test]
fn ct_ctor_04_there_is_no_initialize_and_no_set_yield_adapter() {
    let env = Env::default();
    let s = setup(&env);
    // Control: así se llama a una función que sí existe.
    let config = env.try_invoke_contract::<PoolConfig, Error>(
        &s.client.address,
        &Symbol::new(&env, "config"),
        ().into_val(&env),
    );
    assert_eq!(config, Ok(Ok(s.client.config())));

    // Los argumentos de v1. Con el contrato de v1 estas llamadas llegan a su función.
    let initialize = env.try_invoke_contract::<Val, Error>(
        &s.client.address,
        &Symbol::new(&env, "initialize"),
        (
            &s.stranger,
            &s.usdc_addr,
            &s.rewards_addr,
            50u32,
            &s.adapter_addr,
        )
            .into_val(&env),
    );
    assert_eq!(initialize.unwrap_err(), Err(InvokeError::Abort));
    let set_yield_adapter = env.try_invoke_contract::<Val, Error>(
        &s.client.address,
        &Symbol::new(&env, "set_yield_adapter"),
        (&s.admin, &s.stranger).into_val(&env),
    );
    assert_eq!(set_yield_adapter.unwrap_err(), Err(InvokeError::Abort));

    assert_eq!(s.client.config().admin, s.admin);
    assert_eq!(s.client.config().yield_adapter, s.adapter_addr);
}

// ─────────────────────────────────────────────────────────────────────────────
// Roles
// ─────────────────────────────────────────────────────────────────────────────

#[derive(Clone, Copy, Debug, PartialEq)]
enum Who {
    Admin,
    Operator,
    Treasury,
    Stranger,
}

const EVERYONE: [Who; 4] = [Who::Admin, Who::Operator, Who::Treasury, Who::Stranger];

fn address_of(s: &Stack, who: Who) -> Address {
    match who {
        Who::Admin => s.admin.clone(),
        Who::Operator => s.operator.clone(),
        Who::Treasury => s.treasury.clone(),
        Who::Stranger => s.stranger.clone(),
    }
}

/// Lo que devuelve un intento: `Ok(())` si la llamada pasó; si no, su error.
type Attempt = Result<(), Result<Error, InvokeError>>;

/// Así falla una llamada sin la autorización que el contrato pide: la corta el host.
const NO_AUTH: Result<Error, InvokeError> = Err(InvokeError::Abort);

/// Repite `attempt` con cada dirección de `EVERYONE` como única firmante, cada vez en un
/// entorno nuevo, y exige que pase con las de `allowed` y que con las demás falle con
/// `denied`.
fn assert_only(
    allowed: &[Who],
    denied: Result<Error, InvokeError>,
    attempt: impl Fn(&Env, &Stack, &Address) -> Attempt,
) {
    for who in EVERYONE {
        let env = Env::default();
        let s = setup(&env);
        let result = attempt(&env, &s, &address_of(&s, who));
        if allowed.contains(&who) {
            assert_eq!(result, Ok(()), "{who:?} tiene que poder");
        } else {
            assert_eq!(result, Err(denied), "{who:?} no puede");
        }
    }
}

#[test]
fn ct_role_01_only_the_admin_sets_the_operator() {
    assert_only(&[Who::Admin], NO_AUTH, |env, s, signer| {
        let new_operator = Address::generate(env);
        sign(
            env,
            signer,
            &s.client.address,
            "set_operator",
            (&new_operator,).into_val(env),
        );
        s.client.try_set_operator(&new_operator).map(|r| r.unwrap())
    });
}

#[test]
fn ct_role_01_only_the_admin_sets_the_cushion() {
    assert_only(&[Who::Admin], NO_AUTH, |env, s, signer| {
        sign(
            env,
            signer,
            &s.client.address,
            "set_cushion_bps",
            (1_000u32,).into_val(env),
        );
        let result = s.client.try_set_cushion_bps(&1_000u32);
        let expected = if result.is_ok() { 1_000 } else { 2_000 };
        assert_eq!(s.client.config().cushion_bps, expected);
        result.map(|r| r.unwrap())
    });
}

#[test]
fn ct_role_01_only_the_operator_registers_territories() {
    assert_only(&[Who::Operator], NO_AUTH, |env, s, signer| {
        let id = territory_id(env);
        let name = String::from_str(env, "Centro");
        sign(
            env,
            signer,
            &s.client.address,
            "register_territory",
            (&id, &name).into_val(env),
        );
        let result = s.client.try_register_territory(&id, &name);
        let expected = if result.is_ok() { 1 } else { 0 };
        assert_eq!(s.client.list_territories().len(), expected);
        result.map(|r| r.unwrap())
    });
}

#[test]
fn ct_role_01_only_the_operator_registers_merchants() {
    assert_only(&[Who::Operator], NO_AUTH, |env, s, signer| {
        let id = territory_id(env);
        s.client
            .register_territory(&id, &String::from_str(env, "Centro"));
        let merchant = merchant_in(env, &id);
        sign(
            env,
            signer,
            &s.client.address,
            "register_merchant",
            (merchant.clone(),).into_val(env),
        );
        let result = s.client.try_register_merchant(&merchant);
        let expected = if result.is_ok() { 1 } else { 0 };
        assert_eq!(s.client.list_merchants(&id).len(), expected);
        result.map(|r| r.unwrap())
    });
}

#[test]
fn ct_role_01_only_the_treasury_withdraws() {
    assert_only(&[Who::Treasury], NO_AUTH, |env, s, signer| {
        let (id, _) = setup_territory_with_balance(env, &s.client, &s.usdc_admin);
        let recipient = Address::generate(env);
        sign(
            env,
            signer,
            &s.client.address,
            "withdraw_to",
            (&id, &recipient, 1_000_000i128).into_val(env),
        );
        let result = s.client.try_withdraw_to(&id, &recipient, &1_000_000i128);
        let expected = if result.is_ok() { 1_000_000 } else { 0 };
        assert_eq!(
            token::Client::new(env, &s.usdc_addr).balance(&recipient),
            expected
        );
        assert_eq!(s.client.get_pool_balance(&id), 100_000_000 - expected);
        result.map(|r| r.unwrap())
    });
}

#[test]
fn ct_role_01_only_operator_or_treasury_deposit_idle_funds() {
    // Aquí quien llama se nombra a sí mismo en `caller`: a quien no tiene el rol lo rechaza
    // el contrato, con su error.
    assert_only(
        &[Who::Operator, Who::Treasury],
        Ok(Error::Unauthorized),
        |env, s, signer| {
            let (id, _) = setup_territory_with_balance(env, &s.client, &s.usdc_admin);
            sign(
                env,
                signer,
                &s.client.address,
                "deposit_idle_to_vault",
                (signer, &id, 30_000_000i128).into_val(env),
            );
            let result = s
                .client
                .try_deposit_idle_to_vault(signer, &id, &30_000_000i128);
            let expected = if result.is_ok() { 30_000_000 } else { 0 };
            assert_eq!(s.client.get_vault_shares(&id), expected);
            result.map(|r| r.unwrap())
        },
    );
}

#[test]
fn ct_role_01_only_operator_or_treasury_redeem_from_the_vault() {
    assert_only(
        &[Who::Operator, Who::Treasury],
        Ok(Error::Unauthorized),
        |env, s, signer| {
            let (id, _) = setup_territory_with_balance(env, &s.client, &s.usdc_admin);
            s.client
                .deposit_idle_to_vault(&s.operator, &id, &30_000_000i128);
            sign(
                env,
                signer,
                &s.client.address,
                "redeem_from_vault",
                (signer, &id, 30_000_000i128).into_val(env),
            );
            let result = s.client.try_redeem_from_vault(signer, &id, &30_000_000i128);
            let expected = if result.is_ok() { 0 } else { 30_000_000 };
            assert_eq!(s.client.get_vault_shares(&id), expected);
            result.map(|r| r.unwrap())
        },
    );
}

#[test]
fn ct_role_02_naming_another_caller_does_not_lend_their_role() {
    for named in [Who::Operator, Who::Treasury] {
        let env = Env::default();
        let s = setup(&env);
        let (id, _) = setup_territory_with_balance(&env, &s.client, &s.usdc_admin);
        s.client
            .deposit_idle_to_vault(&s.operator, &id, &30_000_000i128);
        let caller = address_of(&s, named);

        // Firma un extraño, pero dice que quien llama es el operador (o el Treasury).
        sign(
            &env,
            &s.stranger,
            &s.client.address,
            "deposit_idle_to_vault",
            (&caller, &id, 10_000_000i128).into_val(&env),
        );
        assert_eq!(
            s.client
                .try_deposit_idle_to_vault(&caller, &id, &10_000_000i128),
            Err(NO_AUTH),
            "{named:?}"
        );
        sign(
            &env,
            &s.stranger,
            &s.client.address,
            "redeem_from_vault",
            (&caller, &id, 30_000_000i128).into_val(&env),
        );
        assert_eq!(
            s.client
                .try_redeem_from_vault(&caller, &id, &30_000_000i128),
            Err(NO_AUTH),
            "{named:?}"
        );
        assert_eq!(s.client.get_vault_shares(&id), 30_000_000);
    }
}

#[test]
fn ct_role_03_set_operator_moves_the_role_and_says_so() {
    let env = Env::default();
    let s = setup(&env);
    let new_operator = Address::generate(&env);
    sign(
        &env,
        &s.admin,
        &s.client.address,
        "set_operator",
        (&new_operator,).into_val(&env),
    );
    s.client.set_operator(&new_operator);
    assert_eq!(
        env.events().all(),
        std::vec![OperatorSet {
            operator: new_operator.clone()
        }
        .to_xdr(&env, &s.client.address)]
    );
    assert_eq!(s.client.config().operator, new_operator);
    assert_eq!(s.client.config().admin, s.admin);

    // El operador anterior ya no registra territorios; el nuevo sí.
    let id = territory_id(&env);
    let name = String::from_str(&env, "Centro");
    for (signer, passes) in [(&s.operator, false), (&new_operator, true)] {
        sign(
            &env,
            signer,
            &s.client.address,
            "register_territory",
            (&id, &name).into_val(&env),
        );
        assert_eq!(s.client.try_register_territory(&id, &name).is_ok(), passes);
    }
}

#[test]
fn ct_role_04_the_admin_cannot_be_named_operator() {
    let env = Env::default();
    let s = setup(&env);
    sign(
        &env,
        &s.admin,
        &s.client.address,
        "set_operator",
        (&s.admin,).into_val(&env),
    );
    assert_eq!(
        s.client.try_set_operator(&s.admin),
        Err(Ok(Error::InvalidOperator))
    );
    assert_eq!(s.client.config().operator, s.operator);
}

#[test]
fn ct_role_05_a_payment_needs_only_the_payer_and_reaches_rewards() {
    let env = Env::default();
    let s = setup(&env);
    let id = territory_id(&env);
    s.client
        .register_territory(&id, &String::from_str(&env, "Centro"));
    let merchant = merchant_in(&env, &id);
    s.client.register_merchant(&merchant);
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &1_000_000_000i128);

    // 42_000_000 con aporte del 2 %: 41_790_000 al comercio, 840_000 al Pool y 210_000 de
    // comisión de v1. Lo único que hay firmado es el pago del pagador con sus tres
    // transferencias.
    let transfer_args =
        |to: &Address, amount: i128| -> Vec<Val> { (&payer, to, amount).into_val(&env) };
    let transfers = [
        MockAuthInvoke {
            contract: &s.usdc_addr,
            fn_name: "transfer",
            args: transfer_args(&merchant.address, 41_790_000),
            sub_invokes: &[],
        },
        MockAuthInvoke {
            contract: &s.usdc_addr,
            fn_name: "transfer",
            args: transfer_args(&s.client.address, 840_000),
            sub_invokes: &[],
        },
        MockAuthInvoke {
            contract: &s.usdc_addr,
            fn_name: "transfer",
            args: transfer_args(&s.admin, 210_000),
            sub_invokes: &[],
        },
    ];
    env.mock_auths(&[MockAuth {
        address: &payer,
        invoke: &MockAuthInvoke {
            contract: &s.client.address,
            fn_name: "pay_merchant",
            args: (&payer, &merchant.address, 42_000_000i128, 200u32).into_val(&env),
            sub_invokes: &transfers,
        },
    }]);
    s.client
        .pay_merchant(&payer, &merchant.address, &42_000_000i128, &200u32);

    // 840_000 de aporte son 8 puntos: Rewards aceptó al Pool por ser quien lo llama, sin
    // ninguna autorización más.
    let rewards = RewardsContractClient::new(&env, &s.rewards_addr);
    assert_eq!(rewards.get_points(&payer), 8);
    assert_eq!(s.client.get_pool_balance(&id), 840_000);
}

// ─────────────────────────────────────────────────────────────────────────────
// Errores
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_err_01_error_numbers_are_in_the_100_series() {
    let numbers = [
        (Error::Unauthorized, 101),
        (Error::TerritoryNotFound, 102),
        (Error::MerchantNotFound, 104),
        (Error::InvalidAmount, 106),
        (Error::InsufficientLiquidity, 110),
        (Error::InvalidBps, 111),
        (Error::InvalidOperator, 113),
        (Error::NotAContract, 114),
        (Error::MerchantNotVerified, 115),
        (Error::InvalidContributionBps, 116),
    ];
    for (error, number) in numbers {
        assert_eq!(error as u32, number, "{error:?}");
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tests base (pago, registro, retiro) — sin cambios funcionales
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_register_territory() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack { client, .. } = setup(&env);

    let bid = territory_id(&env);
    client.register_territory(&bid, &String::from_str(&env, "Centro Historico"));

    let territory = client.get_territory(&bid);
    assert_eq!(territory.pool_balance, 0);
    assert_eq!(territory.tx_count, 0);
    assert_eq!(territory.unique_payers, 0);
}

#[test]
fn test_register_merchant_and_list() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack { client, .. } = setup(&env);

    let bid = territory_id(&env);
    client.register_territory(&bid, &String::from_str(&env, "Centro Historico"));

    let merchant_addr = Address::generate(&env);
    let merchant = MerchantData {
        address: merchant_addr.clone(),
        name: String::from_str(&env, "Cafe Don Aurelio"),
        territory_id: bid.clone(),
        verified: true,
        lat_e6: 4_598_000,
        lng_e6: -74_075_000,
        category: Symbol::new(&env, "cafe"),
    };
    client.register_merchant(&merchant);

    let list = client.list_merchants(&bid);
    assert_eq!(list.len(), 1);
    assert_eq!(list.get(0).unwrap().address, merchant_addr);
    assert_eq!(list.get(0).unwrap().lat_e6, 4_598_000);
}

#[test]
fn test_pay_merchant_splits_correctly() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        usdc_addr,
        usdc_admin,
        ..
    } = setup(&env);
    let usdc = token::Client::new(&env, &usdc_addr);

    let bid = territory_id(&env);
    client.register_territory(&bid, &String::from_str(&env, "Centro Historico"));

    let merchant_addr = Address::generate(&env);
    client.register_merchant(&MerchantData {
        address: merchant_addr.clone(),
        name: String::from_str(&env, "Cafe"),
        territory_id: bid.clone(),
        verified: true,
        lat_e6: 0,
        lng_e6: 0,
        category: Symbol::new(&env, "cafe"),
    });

    let payer = Address::generate(&env);
    usdc_admin.mint(&payer, &1_000_000_000i128);

    // 42_000_000 stroops (4.2 USDC) con aporte 2% (200 bps)
    // aporte = 840_000 | fee = 210_000 | al comercio = 41_790_000
    let amount = 42_000_000i128;
    client.pay_merchant(&payer, &merchant_addr, &amount, &200u32);

    assert_eq!(usdc.balance(&merchant_addr), 41_790_000);
    let territory = client.get_territory(&bid);
    assert_eq!(territory.pool_balance, 840_000);
    assert_eq!(territory.tx_count, 1);
    assert_eq!(territory.unique_payers, 1);
    assert_eq!(usdc.balance(&client.address), 840_000);
}

#[test]
fn test_unique_payers_counts_once() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client, usdc_admin, ..
    } = setup(&env);

    let bid = territory_id(&env);
    client.register_territory(&bid, &String::from_str(&env, "B"));

    let merchant_addr = Address::generate(&env);
    client.register_merchant(&MerchantData {
        address: merchant_addr.clone(),
        name: String::from_str(&env, "M"),
        territory_id: bid.clone(),
        verified: true,
        lat_e6: 0,
        lng_e6: 0,
        category: Symbol::new(&env, "cafe"),
    });

    let payer = Address::generate(&env);
    usdc_admin.mint(&payer, &1_000_000_000i128);

    client.pay_merchant(&payer, &merchant_addr, &10_000_000i128, &200u32);
    client.pay_merchant(&payer, &merchant_addr, &10_000_000i128, &200u32);

    let territory = client.get_territory(&bid);
    assert_eq!(territory.tx_count, 2);
    assert_eq!(territory.unique_payers, 1);
}

#[test]
fn test_withdraw_only_by_treasury() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        usdc_addr,
        usdc_admin,
        ..
    } = setup(&env);
    let usdc = token::Client::new(&env, &usdc_addr);

    let bid = territory_id(&env);
    client.register_territory(&bid, &String::from_str(&env, "B"));

    let merchant_addr = Address::generate(&env);
    client.register_merchant(&MerchantData {
        address: merchant_addr.clone(),
        name: String::from_str(&env, "M"),
        territory_id: bid.clone(),
        verified: true,
        lat_e6: 0,
        lng_e6: 0,
        category: Symbol::new(&env, "cafe"),
    });

    let payer = Address::generate(&env);
    usdc_admin.mint(&payer, &1_000_000_000i128);
    client.pay_merchant(&payer, &merchant_addr, &100_000_000i128, &200u32);

    let recipient = Address::generate(&env);
    client.withdraw_to(&bid, &recipient, &1_000_000i128);

    assert_eq!(usdc.balance(&recipient), 1_000_000);
    assert_eq!(client.get_pool_balance(&bid), 1_000_000);
}

#[test]
fn test_payment_emits_event() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client, usdc_admin, ..
    } = setup(&env);

    let bid = territory_id(&env);
    client.register_territory(&bid, &String::from_str(&env, "B"));
    let merchant_addr = Address::generate(&env);
    client.register_merchant(&MerchantData {
        address: merchant_addr.clone(),
        name: String::from_str(&env, "M"),
        territory_id: bid.clone(),
        verified: true,
        lat_e6: 0,
        lng_e6: 0,
        category: Symbol::new(&env, "cafe"),
    });
    let payer = Address::generate(&env);
    usdc_admin.mint(&payer, &1_000_000_000i128);
    client.pay_merchant(&payer, &merchant_addr, &10_000_000i128, &200u32);

    let events = env.events().all();
    assert!(!events.events().is_empty());
}

// ─────────────────────────────────────────────────────────────────────────────
// Tests del yield sobre fondos ociosos (F1: Pool -> yield_adapter -> Blend)
// ─────────────────────────────────────────────────────────────────────────────

/// Helper: prepara territorio con saldo en el pool vía un pago con aporte.
fn setup_territory_with_balance<'a>(
    env: &'a Env,
    client: &PoolContractClient<'a>,
    usdc_admin: &token::StellarAssetClient<'a>,
) -> (BytesN<32>, i128) {
    let bid = territory_id(env);
    client.register_territory(&bid, &String::from_str(env, "Centro"));

    let merchant_addr = Address::generate(env);
    client.register_merchant(&MerchantData {
        address: merchant_addr.clone(),
        name: String::from_str(env, "Tienda"),
        territory_id: bid.clone(),
        verified: true,
        lat_e6: 0,
        lng_e6: 0,
        category: Symbol::new(env, "tienda"),
    });

    let payer = Address::generate(env);
    // Funde con 1000 USDC. Pago 100 USDC con aporte 10% → 10 USDC (100_000_000) al pool.
    usdc_admin.mint(&payer, &10_000_000_000i128);
    client.pay_merchant(&payer, &merchant_addr, &1_000_000_000i128, &1_000u32); // 10% aporte

    let balance = client.get_pool_balance(&bid);
    // aporte = 1_000_000_000 * 1_000 / 10_000 = 100_000_000
    assert_eq!(balance, 100_000_000);
    (bid, balance)
}

#[test]
fn test_deposit_to_vault_reduces_pool_balance_and_tracks_shares() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        operator,
        usdc_addr,
        usdc_admin,
        adapter_addr,
        blend_addr,
        ..
    } = setup(&env);
    let usdc = token::Client::new(&env, &usdc_addr);

    let (bid, pool_initial) = setup_territory_with_balance(&env, &client, &usdc_admin);
    assert_eq!(pool_initial, 100_000_000);

    // Deposita la mitad (dentro del colchón por defecto de 20%: remaining=50% >= 20%).
    let to_deposit = 50_000_000i128;
    client.deposit_idle_to_vault(&operator, &bid, &to_deposit);

    // Pool balance baja por `to_deposit`
    assert_eq!(client.get_pool_balance(&bid), 50_000_000);

    // El adapter tiene shares (1:1 al b_rate inicial de Blend)
    let shares = client.get_vault_shares(&bid);
    assert_eq!(shares, 50_000_000);

    // El USDC termina custodiado por el pool de Blend (mock), NO por el adapter
    // (el adapter solo lo retiene transitoriamente entre transfer y submit).
    assert_eq!(usdc.balance(&blend_addr), 50_000_000);
    assert_eq!(usdc.balance(&adapter_addr), 0);

    // Pool (contrato) todavía custodia el otro 50%
    assert_eq!(usdc.balance(&client.address), 50_000_000);

    // get_vault_value refleja 1:1
    assert_eq!(client.get_vault_value(&bid), 50_000_000);
}

#[test]
fn test_redeem_from_vault_restores_pool_balance() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        operator,
        usdc_addr,
        usdc_admin,
        ..
    } = setup(&env);
    let usdc = token::Client::new(&env, &usdc_addr);

    let (bid, _pool_initial) = setup_territory_with_balance(&env, &client, &usdc_admin);

    // Deposita 80% (justo en el borde del colchón de 20%: remaining=20% == mínimo, permitido).
    let to_deposit = 80_000_000i128;
    client.deposit_idle_to_vault(&operator, &bid, &to_deposit);
    assert_eq!(client.get_pool_balance(&bid), 20_000_000);

    // Rescata todas las shares
    let shares = client.get_vault_shares(&bid);
    client.redeem_from_vault(&operator, &bid, &shares);

    // Pool recupera el USDC (1:1 ya que b_rate no cambió)
    assert_eq!(client.get_pool_balance(&bid), 100_000_000);
    assert_eq!(client.get_vault_shares(&bid), 0);

    // Pool contrato custodia todo el USDC de nuevo
    assert_eq!(usdc.balance(&client.address), 100_000_000);
}

#[test]
fn test_get_vault_value_reflects_yield() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        operator,
        usdc_addr,
        usdc_admin,
        blend_addr,
        ..
    } = setup(&env);
    let usdc = token::Client::new(&env, &usdc_addr);
    let blend_client = MockBlendPoolClient::new(&env, &blend_addr);

    let (bid, _pool_initial) = setup_territory_with_balance(&env, &client, &usdc_admin);

    // Deposita 50 USDC al adapter (dentro del colchón).
    client.deposit_idle_to_vault(&operator, &bid, &50_000_000i128);
    let shares = client.get_vault_shares(&bid);
    assert_eq!(shares, 50_000_000); // 1:1 al b_rate inicial

    // Simula yield del 10%: b_rate sube a 1.1e12 y el pool de Blend necesita
    // el USDC extra para poder pagarlo al retirar.
    blend_client.set_b_rate(&1_100_000_000_000i128);
    usdc_admin.mint(&blend_addr, &5_000_000i128); // 5 USDC de yield simulado

    // get_vault_value debe reflejar el nuevo b_rate
    let vault_value = client.get_vault_value(&bid);
    // 50_000_000 shares * 1.1e12 / 1e12 = 55_000_000
    assert_eq!(vault_value, 55_000_000);

    // Rescata y verifica que pool_balance sube por el yield
    client.redeem_from_vault(&operator, &bid, &shares);
    // pool_balance = 50_000_000 (idle) + 55_000_000 (rescate con yield) = 105_000_000
    assert_eq!(client.get_pool_balance(&bid), 105_000_000);

    // El pool de Blend ya no tiene USDC de este territorio
    assert_eq!(usdc.balance(&blend_addr), 0);
}

#[test]
fn test_deposit_by_treasury_also_allowed() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        treasury,
        usdc_admin,
        ..
    } = setup(&env);

    let (bid, _pool_initial) = setup_territory_with_balance(&env, &client, &usdc_admin);

    // El treasury puede depositar al adapter, no solo el operador
    client.deposit_idle_to_vault(&treasury, &bid, &30_000_000i128);
    assert_eq!(client.get_pool_balance(&bid), 70_000_000);
    assert_eq!(client.get_vault_shares(&bid), 30_000_000);
}

#[test]
#[should_panic(expected = "Error(Contract, #106)")] // InvalidAmount
fn test_deposit_rejects_amount_exceeding_balance() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        operator,
        usdc_admin,
        ..
    } = setup(&env);

    let (bid, pool_balance) = setup_territory_with_balance(&env, &client, &usdc_admin);

    // Intenta depositar más de lo que hay en el pool
    client.deposit_idle_to_vault(&operator, &bid, &(pool_balance + 1));
}

#[test]
fn test_vault_shares_zero_before_deposit() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack { client, .. } = setup(&env);

    let bid = territory_id(&env);
    client.register_territory(&bid, &String::from_str(&env, "B"));

    assert_eq!(client.get_vault_shares(&bid), 0);
    assert_eq!(client.get_vault_value(&bid), 0);
}

/// Nota: en soroban-sdk, `env.events().all()` devuelve solo los eventos de la
/// ÚLTIMA invocación top-level (se resetean entre llamadas). Por eso verificamos
/// events después de CADA llamada por separado.
#[test]
fn test_vault_deposit_emits_event() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        operator,
        usdc_admin,
        ..
    } = setup(&env);

    let (bid, _balance) = setup_territory_with_balance(&env, &client, &usdc_admin);

    // Llama deposit y comprueba eventos de esa invocación
    client.deposit_idle_to_vault(&operator, &bid, &10_000_000i128);
    let events = env.events().all();
    // Mínimo: vault_dep del pool + transfers del SAC + eventos del adapter
    assert!(!events.events().is_empty());
    assert!(events.events().len() >= 2);
}

#[test]
fn test_vault_redeem_emits_event() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        operator,
        usdc_admin,
        ..
    } = setup(&env);

    let (bid, _balance) = setup_territory_with_balance(&env, &client, &usdc_admin);
    client.deposit_idle_to_vault(&operator, &bid, &10_000_000i128);

    let shares = client.get_vault_shares(&bid);
    // Llama redeem y comprueba eventos de esa invocación
    client.redeem_from_vault(&operator, &bid, &shares);
    let events = env.events().all();
    // Mínimo: vault_red del pool + transfer del SAC + evento del adapter
    assert!(!events.events().is_empty());
    assert!(events.events().len() >= 2);
}

// ─────────────────────────────────────────────────────────────────────────────
// Tests del colchón líquido (CushionBps, F1)
// ─────────────────────────────────────────────────────────────────────────────

#[test]
#[should_panic(expected = "Error(Contract, #110)")] // InsufficientLiquidity
fn test_deposit_idle_to_vault_rejects_when_cushion_violated() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        operator,
        usdc_admin,
        ..
    } = setup(&env);

    let (bid, _pool_initial) = setup_territory_with_balance(&env, &client, &usdc_admin);

    // Total = 100_000_000. Depositar 81_000_000 deja 19_000_000 líquidos
    // (19% < 20% de colchón por defecto) — debe rechazarse.
    client.deposit_idle_to_vault(&operator, &bid, &81_000_000i128);
}

#[test]
fn test_deposit_idle_to_vault_exactly_at_cushion_boundary_ok() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        operator,
        usdc_admin,
        ..
    } = setup(&env);

    let (bid, _pool_initial) = setup_territory_with_balance(&env, &client, &usdc_admin);

    // Depositar 80_000_000 deja exactamente 20_000_000 (20%) — el borde
    // permitido (`>=`), no debe fallar.
    client.deposit_idle_to_vault(&operator, &bid, &80_000_000i128);
    assert_eq!(client.get_pool_balance(&bid), 20_000_000);
}

#[test]
fn test_set_cushion_bps_changes_threshold() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        operator,
        usdc_admin,
        ..
    } = setup(&env);

    let (bid, _pool_initial) = setup_territory_with_balance(&env, &client, &usdc_admin);

    // Con colchón 0, se puede depositar el 100% del fondo.
    client.set_cushion_bps(&0u32);
    assert_eq!(client.config().cushion_bps, 0);
    client.deposit_idle_to_vault(&operator, &bid, &100_000_000i128);
    assert_eq!(client.get_pool_balance(&bid), 0);
    assert_eq!(client.get_vault_shares(&bid), 100_000_000);
}

#[test]
#[should_panic(expected = "Error(Contract, #111)")] // InvalidBps
fn test_set_cushion_bps_rejects_over_10000() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack { client, .. } = setup(&env);
    client.set_cushion_bps(&10_001u32);
}

// ─────────────────────────────────────────────────────────────────────────────
// Test crítico: InsufficientShares cross-territorio a través de Pool (F1 corrige
// el bug pre-F1 donde VaultShares podía quedar negativo).
// ─────────────────────────────────────────────────────────────────────────────

#[test]
#[should_panic(expected = "Error(Contract, #502)")] // InsufficientShares (del adapter)
fn test_redeem_from_vault_rejects_cross_territory_raid_through_pool() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack {
        client,
        operator,
        usdc_admin,
        ..
    } = setup(&env);

    // Territorio A deposita; Territorio B (sin fondos invertidos) intenta rescatar
    // shares que en realidad pertenecen a A. El adapter debe rechazarlo
    // aunque la posición conjunta en Blend sí tenga fondos suficientes.
    let (bid_a, _bal_a) = setup_territory_with_balance(&env, &client, &usdc_admin);
    client.deposit_idle_to_vault(&operator, &bid_a, &50_000_000i128);

    let bid_b = territory_id(&env);
    client.register_territory(&bid_b, &String::from_str(&env, "Otro Territorio"));
    assert_eq!(client.get_vault_shares(&bid_b), 0);

    client.redeem_from_vault(&operator, &bid_b, &10_000_000i128);
}

// ─────────────────────────────────────────────────────────────────────────────
// Tests del índice global de territorios (DataKey::AllTerritories / list_territories)
// ─────────────────────────────────────────────────────────────────────────────

/// Sin registrar ningún territorio, list_territories debe devolver un Vec vacío.
#[test]
fn test_list_territories_empty_before_register() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack { client, .. } = setup(&env);

    let territories = client.list_territories();
    assert_eq!(territories.len(), 0);
}

/// Al registrar N territorios, list_territories los devuelve todos en orden de inserción.
#[test]
fn test_list_territories_returns_all_in_order() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack { client, .. } = setup(&env);

    let bid1 = territory_id(&env);
    let bid2 = territory_id(&env);
    let bid3 = territory_id(&env);

    client.register_territory(&bid1, &String::from_str(&env, "Centro"));
    client.register_territory(&bid2, &String::from_str(&env, "Candelaria"));
    client.register_territory(&bid3, &String::from_str(&env, "Usaquen"));

    let territories = client.list_territories();
    assert_eq!(territories.len(), 3);
    assert_eq!(territories.get(0).unwrap(), bid1);
    assert_eq!(territories.get(1).unwrap(), bid2);
    assert_eq!(territories.get(2).unwrap(), bid3);
}

/// Re-registrar el mismo territory_id (sobreescritura de datos) no debe duplicarlo en el índice.
#[test]
fn test_list_territories_no_duplicates_on_re_register() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack { client, .. } = setup(&env);

    let bid = territory_id(&env);

    // Primer registro
    client.register_territory(&bid, &String::from_str(&env, "Centro"));
    // Re-registro del mismo id (sobreescribe nombre)
    client.register_territory(&bid, &String::from_str(&env, "Centro v2"));

    // El índice no debe tener duplicados
    let territories = client.list_territories();
    assert_eq!(territories.len(), 1);
    assert_eq!(territories.get(0).unwrap(), bid);
}

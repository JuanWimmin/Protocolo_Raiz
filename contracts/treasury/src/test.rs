#![cfg(test)]

//! Tests integrados de Treasury.
//! Levanta los 4 contratos juntos (Rewards, Governance, Pool, Treasury) + USDC
//! SAC + el yield_adapter REAL (BlendAdapter) + MockBlendPool, los wirea como
//! en producción y ejercita el flujo completo:
//!
//!   pago con aporte → pool tiene balance → propuesta → voto → tally → execute → cobro.
//!
//! Aquí el Treasury es un contrato de verdad, así que es donde se prueba que el Pool y
//! Governance lo aceptan por ser quien los llama: los tests `ct_role_…` ejecutan sin
//! ninguna autorización simulada.

extern crate std;

use super::*;
use governance::{GovernanceContract, GovernanceContractClient};
use pool::{PoolContract, PoolContractClient};
use raiz_common::testutils::{account, events_of, sign, sign_nothing, wire_event};
use rewards::RewardsContract;
use soroban_sdk::{
    contract, contractimpl, contracttype,
    testutils::{Address as _, BytesN as _, Ledger},
    token, Address, BytesN, Env, IntoVal, InvokeError, Map, String, Symbol, Val, Vec,
};
use yield_adapter::BlendAdapter;

// ─────────────────────────────────────────────────────────────────────────────
// MockBlendPool (duplicado de pool/src/test.rs; `yield_adapter::test` y
// `pool::test` son `#[cfg(test)]` y no son accesibles desde este crate externo).
// ─────────────────────────────────────────────────────────────────────────────

const MOCK_SCALAR_12: i128 = 1_000_000_000_000;
const MOCK_IDX: u32 = 3;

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

#[contracttype]
#[derive(Clone)]
pub struct PoolConfig {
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
                usdc.transfer(&spender, &me, &req.amount);
                let b_tokens = req.amount * MOCK_SCALAR_12 / b_rate;
                let key = MBKey::BTokens(from.clone());
                let current: i128 = env.storage().persistent().get(&key).unwrap_or(0);
                env.storage().persistent().set(&key, &(current + b_tokens));
                let bs: i128 = env.storage().instance().get(&MBKey::BSupply).unwrap_or(0);
                env.storage().instance().set(&MBKey::BSupply, &(bs + b_tokens));
            } else if req.request_type == 1 {
                let key = MBKey::BTokens(from.clone());
                let current: i128 = env.storage().persistent().get(&key).unwrap_or(0);
                let b_needed = (req.amount * MOCK_SCALAR_12 + b_rate - 1) / b_rate;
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

    pub fn get_config(env: Env) -> PoolConfig {
        let bstop_rate: u32 = env.storage().instance().get(&MBKey::BstopRate).unwrap_or(0);
        PoolConfig {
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

const DAY: u64 = 86_400;

struct Stack<'a> {
    treasury: TreasuryContractClient<'a>,
    pool: PoolContractClient<'a>,
    governance: GovernanceContractClient<'a>,
    usdc: token::Client<'a>,
    usdc_admin: token::StellarAssetClient<'a>,
    admin: Address,
    operator: Address,
    stranger: Address,
    blend_addr: Address,
}

/// Registra los seis contratos (los cinco de RAÍZ y MockBlendPool), cada uno con su
/// constructor, y simula todas las autorizaciones: los tests de roles las quitan después.
///
/// Los de RAÍZ se referencian en círculo (el Pool con Rewards, con el adapter y con el
/// Treasury; el Treasury con Governance), así que sus direcciones se eligen antes de
/// registrar ninguno, igual que en el despliegue los IDs se calculan antes de desplegar.
fn build_stack<'a>(env: &'a Env) -> Stack<'a> {
    env.mock_all_auths();

    let admin = Address::generate(env);
    let operator = Address::generate(env);
    let stranger = Address::generate(env);

    // USDC SAC
    let sac = env.register_stellar_asset_contract_v2(admin.clone());
    let usdc_addr = sac.address();
    let usdc = token::Client::new(env, &usdc_addr);
    let usdc_admin = token::StellarAssetClient::new(env, &usdc_addr);
    // BLND SAC (solo lo necesita MockBlendPool.initialize; no se usa en estos tests).
    let blnd_sac = env.register_stellar_asset_contract_v2(admin.clone());
    let blnd_addr_token = blnd_sac.address();

    let blend_addr = env.register(MockBlendPool, ());
    MockBlendPoolClient::new(env, &blend_addr).initialize(&usdc_addr, &blnd_addr_token);

    let rewards_addr = Address::generate(env);
    let governance_addr = Address::generate(env);
    let adapter_addr = Address::generate(env);
    let pool_addr = Address::generate(env);
    let treasury_addr = Address::generate(env);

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
            &treasury_addr,
            &rewards_addr,
            &adapter_addr,
        ),
    );
    env.register_at(
        &governance_addr,
        GovernanceContract,
        (&admin, &operator, &treasury_addr),
    );
    env.register_at(
        &treasury_addr,
        TreasuryContract,
        (&admin, &pool_addr, &governance_addr),
    );

    Stack {
        treasury: TreasuryContractClient::new(env, &treasury_addr),
        pool: PoolContractClient::new(env, &pool_addr),
        governance: GovernanceContractClient::new(env, &governance_addr),
        usdc,
        usdc_admin,
        admin,
        operator,
        stranger,
        blend_addr,
    }
}

fn territory_id(env: &Env) -> BytesN<32> {
    BytesN::random(env)
}

/// Setup completo de un territorio: registra territorio en Pool y Governance,
/// añade un comercio, emite la credencial de N residentes, y simula un pago con aporte que llena
/// el pool del territorio. Devuelve territory_id, residentes, recipient candidato.
fn setup_territory<'a>(
    env: &Env,
    s: &Stack<'a>,
    n_residents: u32,
) -> (BytesN<32>, std::vec::Vec<Address>) {
    let bid = territory_id(env);

    // Pool: registra el territorio.
    s.pool
        .register_territory(&bid, &String::from_str(env, "Centro Historico"));

    // Pool: registra un comercio, con su consentimiento (el hash del texto que aceptó).
    let merchant_addr = Address::generate(env);
    s.pool.register_merchant(
        &merchant_addr,
        &bid,
        &String::from_str(env, "Cafe Don Aurelio"),
        &Symbol::new(env, "cafe"),
        &4_598,
        &-74_075,
        &BytesN::from_array(env, &[7u8; 32]),
    );

    // Governance: registra admin del territorio + emite la credencial de N residentes.
    let territory_admin = Address::generate(env);
    s.governance.set_territory_admin(&bid, &territory_admin);
    let mut residents = std::vec::Vec::new();
    for _ in 0..n_residents {
        let r = Address::generate(env);
        s.governance.issue_credential(&territory_admin, &r, &bid);
        residents.push(r);
    }

    // Pago con aporte: fondea el pool del territorio con un buen monto.
    let payer = Address::generate(env);
    s.usdc_admin.mint(&payer, &10_000_000_000i128); // 1000 USDC
    // 1_000_000_000 stroops (100 USDC) con aporte 2% → 20_000_000 stroops (2 USDC) al pool.
    let contribution = s
        .pool
        .pay_merchant(&payer, &merchant_addr, &1_000_000_000i128, &true);
    assert_eq!(contribution, 20_000_000);

    (bid, residents)
}

/// Crea una propuesta y vota la cantidad de a favor / en contra indicada.
fn create_and_vote<'a>(
    env: &Env,
    s: &Stack<'a>,
    bid: &BytesN<32>,
    residents: &[Address],
    recipient: &Address,
    amount: i128,
    votes_for: usize,
    votes_against: usize,
) -> u64 {
    let id = s.governance.create_proposal(
        &residents[0],
        bid,
        &String::from_str(env, "Pintura para la plaza"),
        &amount,
        recipient,
        &3u32,
    );
    let mut i = 0;
    for _ in 0..votes_for {
        s.governance.vote(&residents[i], &id, &true);
        i += 1;
    }
    for _ in 0..votes_against {
        s.governance.vote(&residents[i], &id, &false);
        i += 1;
    }
    id
}

// ─────────────────────────────────────────────────────────────────────────────
// Constructor
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_ctor_01_config_returns_what_the_constructor_received() {
    let env = Env::default();
    let s = build_stack(&env);
    assert_eq!(
        s.treasury.config(),
        TreasuryConfig {
            admin: s.admin.clone(),
            pool: s.pool.address.clone(),
            governance: s.governance.address.clone(),
        }
    );
}

#[test]
#[should_panic(expected = "Error(Contract, #302)")] // NotAContract
fn ct_ctor_03_rejects_a_pool_that_is_not_a_contract() {
    let env = Env::default();
    let admin = Address::generate(&env);
    let governance = Address::generate(&env);
    env.register(TreasuryContract, (&admin, &account(&env, 1), &governance));
}

#[test]
#[should_panic(expected = "Error(Contract, #302)")] // NotAContract
fn ct_ctor_03_rejects_a_governance_that_is_not_a_contract() {
    let env = Env::default();
    let admin = Address::generate(&env);
    let pool = Address::generate(&env);
    env.register(TreasuryContract, (&admin, &pool, &account(&env, 1)));
}

#[test]
fn ct_ctor_03_the_admin_can_be_an_account() {
    let env = Env::default();
    let admin = account(&env, 1);
    let pool = Address::generate(&env);
    let governance = Address::generate(&env);
    let id = env.register(TreasuryContract, (&admin, &pool, &governance));
    assert_eq!(TreasuryContractClient::new(&env, &id).config().admin, admin);
}

#[test]
fn ct_ctor_04_there_is_no_initialize() {
    let env = Env::default();
    let s = build_stack(&env);
    // Control: así se llama a una función que sí existe.
    let config = env.try_invoke_contract::<TreasuryConfig, Error>(
        &s.treasury.address,
        &Symbol::new(&env, "config"),
        ().into_val(&env),
    );
    assert_eq!(config, Ok(Ok(s.treasury.config())));

    // Los argumentos de v1. Con el contrato de v1 esta llamada llega a su función, que no
    // pedía la autorización de nadie.
    let initialize = env.try_invoke_contract::<Val, Error>(
        &s.treasury.address,
        &Symbol::new(&env, "initialize"),
        (&s.stranger, &s.stranger).into_val(&env),
    );
    assert_eq!(initialize.unwrap_err(), Err(InvokeError::Abort));
    assert_eq!(s.treasury.config().pool, s.pool.address);
    assert_eq!(s.treasury.config().governance, s.governance.address);
}

// ─────────────────────────────────────────────────────────────────────────────
// Roles
// ─────────────────────────────────────────────────────────────────────────────

/// `execute_proposal` no pide la autorización de nadie, y lo que el Treasury hace en el
/// Pool y en Governance tampoco necesita ninguna: los dos lo aceptan por ser quien los
/// llama. Con parte del fondo invertida la cadena es más larga: Treasury → Pool → adapter
/// → Blend.
#[test]
fn ct_role_01_executing_needs_nobodys_authorization() {
    for invested in [false, true] {
        let env = Env::default();
        let s = build_stack(&env);
        let (bid, residents) = setup_territory(&env, &s, 10);
        if invested {
            // 16 de los 20 millones: el 20 % que queda líquido es justo el colchón.
            s.pool
                .deposit_idle_to_vault(&s.operator, &bid, &16_000_000i128);
        }
        let recipient = Address::generate(&env);
        let id = create_and_vote(&env, &s, &bid, &residents, &recipient, 10_000_000, 4, 0);
        env.ledger().with_mut(|l| l.timestamp += 4 * DAY);

        sign_nothing(&env);
        s.treasury.execute_proposal(&id);

        assert_eq!(s.usdc.balance(&recipient), 10_000_000, "{invested}");
        assert_eq!(s.pool.get_pool_balance(&bid), 10_000_000, "{invested}");
        assert_eq!(s.pool.get_vault_shares(&bid), 0, "{invested}");
        assert_eq!(
            s.governance.get_proposal(&id).status,
            governance::ProposalStatus::Executed,
            "{invested}"
        );
    }
}

/// Lo que el Treasury hace en el Pool y en Governance no lo puede hacer nadie más
/// llamándolos directamente, tampoco el admin ni el operador.
#[test]
fn ct_role_02_nobody_takes_the_place_of_the_treasury() {
    let env = Env::default();
    let s = build_stack(&env);
    let (bid, residents) = setup_territory(&env, &s, 10);
    let recipient = Address::generate(&env);
    let id = create_and_vote(&env, &s, &bid, &residents, &recipient, 10_000_000, 4, 0);
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_eq!(s.governance.tally(&id), governance::ProposalStatus::Passed);

    for signer in [&s.admin, &s.operator, &s.stranger, &recipient] {
        sign(
            &env,
            signer,
            &s.pool.address,
            "withdraw_to",
            (&bid, &recipient, 10_000_000i128).into_val(&env),
        );
        assert_eq!(
            s.pool.try_withdraw_to(&bid, &recipient, &10_000_000i128),
            Err(Err(InvokeError::Abort))
        );
        sign(
            &env,
            signer,
            &s.governance.address,
            "mark_executed",
            (id,).into_val(&env),
        );
        assert_eq!(
            s.governance.try_mark_executed(&id),
            Err(Err(InvokeError::Abort))
        );
    }
    assert_eq!(s.usdc.balance(&recipient), 0);
    assert_eq!(s.pool.get_pool_balance(&bid), 20_000_000);
    assert_eq!(
        s.governance.get_proposal(&id).status,
        governance::ProposalStatus::Passed
    );
}

// ─────────────────────────────────────────────────────────────────────────────
// Errores
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_err_01_error_numbers_are_in_the_300_series() {
    assert_eq!(Error::ProposalNotPassed as u32, 301);
    assert_eq!(Error::NotAContract as u32, 302);
}

/// Un error de otro contrato atraviesa el Treasury con el número de quien lo dio. Los cinco
/// contratos numeran en centenas distintas para que ese número diga de quién es: con la
/// numeración de v1 este era el 7 del Pool, y el 3 del Pool (`Unauthorized`) se leía aquí
/// como `ProposalNotPassed`.
#[test]
fn ct_err_02_an_error_from_the_pool_arrives_with_the_number_of_the_pool() {
    let env = Env::default();
    let s = build_stack(&env);
    let (bid, residents) = setup_territory(&env, &s, 10);
    let recipient = Address::generate(&env);
    // Se aprueba pagar 30 millones de un fondo que tiene 20.
    let id = create_and_vote(&env, &s, &bid, &residents, &recipient, 30_000_000, 4, 0);
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);

    assert_eq!(
        s.treasury.try_execute_proposal(&id),
        Err(Err(InvokeError::Contract(
            pool::Error::InvalidAmount as u32
        )))
    );
    assert_eq!(pool::Error::InvalidAmount as u32, 106);

    // Y no cambió nada: ni el fondo, ni la propuesta, ni el registro de ejecuciones.
    assert_eq!(s.usdc.balance(&recipient), 0);
    assert_eq!(s.pool.get_pool_balance(&bid), 20_000_000);
    assert_eq!(
        s.governance.get_proposal(&id).status,
        governance::ProposalStatus::Active
    );
    assert_eq!(s.treasury.get_execution_count(&bid), 0);
}

// ─────────────────────────────────────────────────────────────────────────────
// Tests
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_evt_12_execution_v2_has_the_topics_and_data_of_section_4() {
    let env = Env::default();
    let s = build_stack(&env);
    let (bid, residents) = setup_territory(&env, &s, 10);
    let recipient = Address::generate(&env);
    let id = create_and_vote(&env, &s, &bid, &residents, &recipient, 10_000_000, 4, 1);
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    s.governance.tally(&id);

    s.treasury.execute_proposal(&id);

    // Temas: el nombre y el territorio. Datos: un mapa con los tres campos, por nombre.
    let mut data: Map<Symbol, Val> = Map::new(&env);
    data.set(Symbol::new(&env, "proposal_id"), id.into_val(&env));
    data.set(Symbol::new(&env, "amount"), 10_000_000i128.into_val(&env));
    data.set(Symbol::new(&env, "recipient"), recipient.into_val(&env));
    assert_eq!(
        events_of(&env, &s.treasury.address),
        std::vec![wire_event(
            &env,
            (Symbol::new(&env, "execution_v2"), bid),
            data,
        )]
    );
}

#[test]
fn test_execute_proposal_end_to_end() {
    let env = Env::default();
    let s = build_stack(&env);
    let (bid, residents) = setup_territory(&env, &s, 10);

    // Pool del territorio tiene 20_000_000 stroops (2 USDC) tras el pago con aporte.
    assert_eq!(s.pool.get_pool_balance(&bid), 20_000_000);

    // Propuesta: 1 USDC (10_000_000 stroops) para un recipient.
    let recipient = Address::generate(&env);
    let id = create_and_vote(&env, &s, &bid, &residents, &recipient, 10_000_000, 4, 1);

    // Cierra: adelanta el ledger más allá de los 3 días + tally para sellar Passed.
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_eq!(
        s.governance.tally(&id),
        governance::ProposalStatus::Passed
    );

    // Ejecuta — cualquiera puede llamar.
    s.treasury.execute_proposal(&id);

    // Recipient recibió 1 USDC
    assert_eq!(s.usdc.balance(&recipient), 10_000_000);
    // Pool bajó de 20M a 10M
    assert_eq!(s.pool.get_pool_balance(&bid), 10_000_000);
    // Proposal marcada Executed
    assert_eq!(
        s.governance.get_proposal(&id).status,
        governance::ProposalStatus::Executed
    );
    // Execution registrada
    assert_eq!(s.treasury.get_execution_count(&bid), 1);
    let log = s.treasury.get_execution_log(&bid);
    assert_eq!(log.len(), 1);
    let exec = log.get(0).unwrap();
    assert_eq!(exec.proposal_id, id);
    assert_eq!(exec.amount, 10_000_000);
    assert_eq!(exec.recipient, recipient);
}

#[test]
fn the_treasury_copy_of_a_proposal_reads_every_field_of_governance() {
    // El Treasury lee las propuestas con su propia copia del struct de Governance
    // (`governance_client::Proposal`), y el SDK decodifica los structs de forma dispersa: si a
    // la copia le faltara un campo, se saltaría sin error y nada más lo notaría. Este test lee
    // una propuesta por la copia y la compara campo a campo con la de Governance.
    let env = Env::default();
    let s = build_stack(&env);
    let (bid, residents) = setup_territory(&env, &s, 10);
    let recipient = Address::generate(&env);
    let id = create_and_vote(&env, &s, &bid, &residents, &recipient, 10_000_000, 4, 1);

    let copy =
        governance_client::GovernanceClient::new(&env, &s.governance.address).get_proposal(&id);
    let original = s.governance.get_proposal(&id);
    assert_eq!(copy.id, original.id);
    assert_eq!(copy.territory_id, original.territory_id);
    assert_eq!(copy.proposer, original.proposer);
    assert_eq!(copy.description, original.description);
    assert_eq!(copy.amount, original.amount);
    assert_eq!(copy.recipient, original.recipient);
    assert_eq!((copy.votes_for, copy.votes_against), (4, 1));
    assert_eq!((original.votes_for, original.votes_against), (4, 1));
    assert_eq!(copy.created_at, original.created_at);
    assert_eq!(copy.closes_at, original.closes_at);
    assert_eq!(copy.status, governance_client::ProposalStatus::Active);
    assert_eq!(original.status, governance::ProposalStatus::Active);
    assert_eq!(copy.census, 10);
    assert_eq!(original.census, 10);
}

#[test]
fn test_execute_rejects_unpassed_proposal() {
    let env = Env::default();
    let s = build_stack(&env);
    let (bid, residents) = setup_territory(&env, &s, 10);
    let recipient = Address::generate(&env);

    // Solo 2 votos a favor → 2/10 = 20% < 30% → Rejected.
    let id = create_and_vote(&env, &s, &bid, &residents, &recipient, 1_000_000, 2, 0);
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_eq!(
        s.governance.tally(&id),
        governance::ProposalStatus::Rejected
    );

    // Treasury debe rechazar la ejecución.
    let result = s.treasury.try_execute_proposal(&id);
    assert_eq!(result, Err(Ok(Error::ProposalNotPassed)));
    // Pool intacto
    assert_eq!(s.pool.get_pool_balance(&bid), 20_000_000);
}

#[test]
fn test_double_execute_fails() {
    let env = Env::default();
    let s = build_stack(&env);
    let (bid, residents) = setup_territory(&env, &s, 10);
    let recipient = Address::generate(&env);
    let id = create_and_vote(&env, &s, &bid, &residents, &recipient, 5_000_000, 4, 0);
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);

    // Primera ejecución OK
    s.treasury.execute_proposal(&id);
    assert_eq!(s.usdc.balance(&recipient), 5_000_000);

    // Segunda ejecución: el status ya es Executed (no Passed) → falla.
    let result = s.treasury.try_execute_proposal(&id);
    assert_eq!(result, Err(Ok(Error::ProposalNotPassed)));
    // Recipient no recibió más
    assert_eq!(s.usdc.balance(&recipient), 5_000_000);
}

/// Flujo completo con yield del yield_adapter (F1):
///   pago → aporte al pool → deposit al adapter → propuesta → voto → execute
/// Treasury debe rescatar shares del adapter antes de ejecutar el pago.
/// Con yield simulado (10%), el pool recupera más USDC del que depositó.
///
/// DECISIÓN: este test deposita el 100% del fondo idle del territorio al adapter
/// (para ejercitar el rescate TOTAL que hace Treasury). Eso viola el colchón
/// líquido por defecto de Pool (20%, F1) — se setea `cushion_bps = 0` en el
/// setup de este test para preservar el escenario original ("todo invertido,
/// Treasury debe rescatarlo todo antes de pagar").
#[test]
fn test_execute_proposal_with_vault_shares_and_yield() {
    let env = Env::default();
    let s = build_stack(&env);
    let (bid, residents) = setup_territory(&env, &s, 10);

    // Pool del territorio tiene 20_000_000 stroops (2 USDC) tras el pago con aporte.
    let pool_initial = s.pool.get_pool_balance(&bid);
    assert_eq!(pool_initial, 20_000_000);

    // Sin colchón para este test (ver DECISIÓN en el doc del test).
    s.pool.set_cushion_bps(&0u32);

    // El operador deposita TODO el idle al adapter (pool_balance queda en 0).
    s.pool
        .deposit_idle_to_vault(&s.operator, &bid, &pool_initial);
    assert_eq!(s.pool.get_pool_balance(&bid), 0);
    let shares = s.pool.get_vault_shares(&bid);
    assert_eq!(shares, 20_000_000); // 1:1 al b_rate inicial

    // Simula yield del 10%: MockBlendPool.set_b_rate(1.1e12) + mint extra al
    // pool de Blend (mock) para cubrir el yield.
    let blend = MockBlendPoolClient::new(&env, &s.blend_addr);
    blend.set_b_rate(&1_100_000_000_000i128);
    // El pool de Blend necesita USDC extra para cubrir el yield (10% de 20M = 2M).
    s.usdc_admin.mint(&s.blend_addr, &2_000_000i128);

    // Crea propuesta: quiere 1 USDC (10_000_000 stroops) del pool.
    // Como todo está en el adapter, Treasury deberá rescatar antes de pagar.
    let recipient = Address::generate(&env);
    let id = create_and_vote(&env, &s, &bid, &residents, &recipient, 10_000_000, 4, 0);

    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_eq!(s.governance.tally(&id), governance::ProposalStatus::Passed);

    // execute_proposal debe:
    //  1. Detectar shares > 0 → llamar pool.redeem_from_vault
    //     pool_balance += 22_000_000 (20M shares * 1.1 = 22M)
    //  2. pool.withdraw_to 10_000_000 al recipient
    s.treasury.execute_proposal(&id);

    // Recipient recibió exactamente 1 USDC (10_000_000 stroops)
    assert_eq!(s.usdc.balance(&recipient), 10_000_000);

    // pool_balance = 22_000_000 (rescatado con yield) - 10_000_000 (propuesta) = 12_000_000
    assert_eq!(s.pool.get_pool_balance(&bid), 12_000_000);

    // Shares del adapter ya son 0 (todo rescatado)
    assert_eq!(s.pool.get_vault_shares(&bid), 0);

    // Proposal marcada Executed
    assert_eq!(
        s.governance.get_proposal(&id).status,
        governance::ProposalStatus::Executed
    );
    // Treasury tiene 1 execution registrada
    assert_eq!(s.treasury.get_execution_count(&bid), 1);
}

// TTL (sección 7.2.7 del plan), en su propio archivo: `test/ttl.rs`.
mod ttl;

// Revisión adversarial del E2, en `test/adv.rs`: lo que comprobó y los límites conocidos que
// documentan docs/contracts/limits.md y roles.md. Si una corrección cambia uno de esos límites,
// su test cambia con ella.
mod adv;

#![cfg(test)]

//! Tests del contrato Pool.
//! Cubre: constructor, roles (admin, operador, Treasury y comercio), territorios, registro y
//! baja de comercios, el pago de v2 (aritmética, conservación, lo que firma el pagador,
//! eventos), retiro autorizado por el treasury, y el flujo completo de yield (F1: Pool ->
//! yield_adapter real (`BlendAdapter`) -> `MockBlendPool` local (Blend v2 no
//! tiene testutils compatibles con este SDK — se mockea el pool de Blend, NO
//! el adapter, que es nuestro código real).
//!
//! Los tests de comportamiento simulan todas las autorizaciones
//! (`mock_all_auths`). Los de roles (`ct_role_…`) y los de lo que firma el pagador
//! (`ct_pay_05`, `ct_pay_06`) preparan el estado así y hacen la llamada que prueban con la
//! autorización de una sola dirección: ahí el Pool, Rewards y el adapter se llaman entre sí
//! sin nada simulado.
//!
//! Los eventos se comparan contra temas y datos escritos a mano (`wire_event`), no contra
//! el tipo que los emite: lo que se fija es lo que viaja en cadena.
//!
//! Cross-contract a Rewards: el `setup()` registra el contrato Rewards real
//! (crate `rewards`, declarado como dev-dependency) en el env de test, con el
//! Pool como su único llamador. Así `pay_merchant` puede llamar
//! `accrue_points` sin panic. Los tests que tienen que saber si el Pool llamó a Rewards, y
//! con qué, lo cambian por `RewardsSpy` (`spy_on_rewards`).
//!
//! Cross-contract al yield_adapter: se registra el crate `yield_adapter` REAL
//! (`BlendAdapter`, dev-dependency) — NO un mock del adapter. El adapter a su
//! vez habla con `MockBlendPool` (definido aquí abajo, mismo patrón que
//! `yield_adapter/src/test.rs`). Los fondos depositados terminan custodiados
//! por `MockBlendPool` (blend_addr), no por el adapter (que solo los retiene
//! transitoriamente entre `usdc.transfer` y `submit`).

extern crate std;

use super::*;
use raiz_common::testutils::{account, events_of, sign, sign_nothing, wire_event, WireEvent};
use rewards::{RewardsContract, RewardsContractClient};
use soroban_sdk::{
    auth::{Context, CustomAccountInterface},
    contract, contracterror, contractimpl, contracttype,
    crypto::Hash,
    symbol_short,
    testutils::{
        storage::Instance as _, Address as _, AuthorizedFunction, AuthorizedInvocation,
        BytesN as _, EnvTestConfig, Events as _, Ledger as _, MockAuth, MockAuthInvoke,
    },
    token,
    xdr::{self, Limits, ScVal, WriteXdr},
    Address, BytesN, Env, IntoVal, InvokeError, Map, String, Symbol, TryFromVal, Val, Vec,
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
// RewardsSpy — ocupa el sitio de Rewards y apunta las llamadas que recibe.
// ─────────────────────────────────────────────────────────────────────────────

#[contract]
pub struct RewardsSpy;

#[contractimpl]
impl RewardsSpy {
    /// La misma firma que `Rewards.accrue_points`.
    pub fn accrue_points(env: Env, payer: Address, contribution: i128) {
        let storage = env.storage().instance();
        let calls: u32 = storage.get(&symbol_short!("calls")).unwrap_or(0);
        storage.set(&symbol_short!("calls"), &(calls + 1));
        storage.set(&symbol_short!("last"), &(payer, contribution));
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// PayerAccount — una cuenta-contrato que paga. Su «firma» es un booleano: aprueba
// o se niega. Guarda lo que le pidieron aprobar, para que el test lo mire.
// ─────────────────────────────────────────────────────────────────────────────

#[contracterror]
#[derive(Copy, Clone, Debug, Eq, PartialEq, PartialOrd, Ord)]
#[repr(u32)]
pub enum PayerAccountError {
    Refused = 1,
}

#[contract]
pub struct PayerAccount;

#[contractimpl]
impl CustomAccountInterface for PayerAccount {
    type Signature = bool;
    type Error = PayerAccountError;

    fn __check_auth(
        env: Env,
        _signature_payload: Hash<32>,
        approve: bool,
        auth_contexts: Vec<Context>,
    ) -> Result<(), PayerAccountError> {
        if !approve {
            return Err(PayerAccountError::Refused);
        }
        env.storage()
            .instance()
            .set(&symbol_short!("approved"), &auth_contexts);
        Ok(())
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
    /// El comercio de los tests de rol. `setup` no lo registra: lo hace `assert_only`.
    merchant: Address,
    stranger: Address,
    usdc_addr: Address,
    usdc_admin: token::StellarAssetClient<'a>,
    usdc: token::Client<'a>,
    /// El nombre del activo: el cuarto tema de los eventos del token.
    usdc_name: String,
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
    let merchant = Address::generate(env);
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
    let usdc = token::Client::new(env, &usdc_addr);
    let usdc_name = usdc.name();

    env.mock_all_auths();
    blend_client.initialize(&usdc_addr, &blnd_addr);

    Stack {
        client,
        admin,
        operator,
        treasury,
        merchant,
        stranger,
        usdc_addr,
        usdc_admin,
        usdc,
        usdc_name,
        rewards_addr,
        adapter_addr,
        blend_addr,
    }
}

/// Cambia el Rewards de verdad por el espía, en la dirección que el Pool tiene guardada.
fn spy_on_rewards(env: &Env, s: &Stack) {
    env.register_at(&s.rewards_addr, RewardsSpy, ());
}

/// Cuántas veces llamó el Pool al espía, y con qué la última.
fn spied(env: &Env, s: &Stack) -> (u32, Option<(Address, i128)>) {
    env.as_contract(&s.rewards_addr, || {
        let storage = env.storage().instance();
        (
            storage.get(&symbol_short!("calls")).unwrap_or(0),
            storage.get(&symbol_short!("last")),
        )
    })
}

fn territory_id(env: &Env) -> BytesN<32> {
    BytesN::random(env)
}

fn text(env: &Env, value: &str) -> String {
    String::from_str(env, value)
}

/// Un consentimiento válido cualquiera: el hash del texto que aceptó el comercio.
fn consent(env: &Env) -> BytesN<32> {
    BytesN::from_array(env, &[7u8; 32])
}

/// Registra `merchant` en `territory` con datos válidos cualesquiera.
fn register_in(env: &Env, client: &PoolContractClient, merchant: &Address, territory: &BytesN<32>) {
    client.register_merchant(
        merchant,
        territory,
        &text(env, "Cafe"),
        &Symbol::new(env, "cafe"),
        &0,
        &0,
        &consent(env),
    );
}

/// Registra en `territory` un comercio nuevo y devuelve su dirección.
fn merchant_in(env: &Env, client: &PoolContractClient, territory: &BytesN<32>) -> Address {
    let merchant = Address::generate(env);
    register_in(env, client, &merchant, territory);
    merchant
}

/// Registra un territorio nuevo con un comercio y devuelve los dos.
fn territory_with_merchant(env: &Env, client: &PoolContractClient) -> (BytesN<32>, Address) {
    let id = territory_id(env);
    client.register_territory(&id, &text(env, "Centro"));
    let merchant = merchant_in(env, client, &id);
    (id, merchant)
}

/// Las direcciones de una página de `list_merchants`, en su orden.
fn addresses_of(page: &Vec<MerchantData>) -> std::vec::Vec<Address> {
    page.iter().map(|merchant| merchant.address).collect()
}

/// Un mapa escrito a mano, campo por campo: los datos de un evento o un tipo del contrato,
/// tal como viajan.
fn fields(env: &Env, fields: &[(&str, Val)]) -> Map<Symbol, Val> {
    let mut map = Map::new(env);
    for (name, value) in fields {
        map.set(Symbol::new(env, name), *value);
    }
    map
}

/// El evento `payment_v2` de la sección 4.2, escrito a mano: temas `payment_v2`, territorio
/// y comercio; datos en un mapa con el activo, el precio, el aporte y la bandera.
fn payment_v2_wire(
    env: &Env,
    s: &Stack,
    territory: &BytesN<32>,
    merchant: &Address,
    price: i128,
    contribution: i128,
    contribute: bool,
) -> WireEvent {
    wire_event(
        env,
        (
            Symbol::new(env, "payment_v2"),
            territory.clone(),
            merchant.clone(),
        ),
        fields(
            env,
            &[
                ("asset", s.usdc_addr.to_val()),
                ("price", price.into_val(env)),
                ("contribution", contribution.into_val(env)),
                ("contribute", contribute.into_val(env)),
            ],
        ),
    )
}

/// El evento `transfer` del token, escrito a mano: temas `transfer`, origen, destino y
/// nombre del activo; el dato es el monto.
fn transfer_wire(env: &Env, s: &Stack, from: &Address, to: &Address, amount: i128) -> WireEvent {
    wire_event(
        env,
        (
            symbol_short!("transfer"),
            from.clone(),
            to.clone(),
            s.usdc_name.clone(),
        ),
        amount,
    )
}

/// Los 32 bytes de una dirección: el ID del contrato o la clave pública de la cuenta.
fn raw_id(address: &Address) -> [u8; 32] {
    match xdr::ScAddress::try_from(address).unwrap() {
        xdr::ScAddress::Contract(xdr::ContractId(xdr::Hash(bytes))) => bytes,
        xdr::ScAddress::Account(xdr::AccountId(xdr::PublicKey::PublicKeyTypeEd25519(
            xdr::Uint256(bytes),
        ))) => bytes,
        other => panic!("dirección inesperada: {other:?}"),
    }
}

/// Una dirección como texto (`C…` o `G…`), en bytes.
fn strkey(address: &Address) -> [u8; 56] {
    let mut bytes = [0u8; 56];
    address.to_string().copy_into_slice(&mut bytes);
    bytes
}

fn contains(haystack: &[u8], needle: &[u8]) -> bool {
    haystack
        .windows(needle.len())
        .any(|window| window == needle)
}

/// ¿Aparece la dirección, en binario o como texto, en esos bytes?
fn names(bytes: &[u8], address: &Address) -> bool {
    contains(bytes, &raw_id(address)) || contains(bytes, &strkey(address))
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
            contribution_bps: 200,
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
    Merchant,
    Stranger,
}

const EVERYONE: [Who; 5] = [
    Who::Admin,
    Who::Operator,
    Who::Treasury,
    Who::Merchant,
    Who::Stranger,
];

fn address_of(s: &Stack, who: Who) -> Address {
    match who {
        Who::Admin => s.admin.clone(),
        Who::Operator => s.operator.clone(),
        Who::Treasury => s.treasury.clone(),
        Who::Merchant => s.merchant.clone(),
        Who::Stranger => s.stranger.clone(),
    }
}

/// Lo que devuelve un intento: `Ok(())` si la llamada pasó; si no, su error.
type Attempt = Result<(), Result<Error, InvokeError>>;

/// Así falla una llamada sin la autorización que el contrato pide: la corta el host.
const NO_AUTH: Result<Error, InvokeError> = Err(InvokeError::Abort);

/// Repite `attempt` con cada dirección de `EVERYONE` como única firmante, cada vez en un
/// entorno nuevo, y exige que pase con las de `allowed` y que con las demás falle con
/// `denied`. En cada entorno `s.merchant` es un comercio registrado, en un territorio propio:
/// lo que el comercio no puede, no lo puede siendo comercio.
fn assert_only(
    allowed: &[Who],
    denied: Result<Error, InvokeError>,
    attempt: impl Fn(&Env, &Stack, &Address) -> Attempt,
) {
    for who in EVERYONE {
        let env = Env::default();
        let s = setup(&env);
        let market = territory_id(&env);
        s.client.register_territory(&market, &text(&env, "Mercado"));
        register_in(&env, &s.client, &s.merchant, &market);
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
        // El territorio del comercio de la matriz ya estaba.
        let expected = if result.is_ok() { 2 } else { 1 };
        assert_eq!(s.client.list_territories().len(), expected);
        assert_eq!(s.client.try_get_territory(&id).is_ok(), result.is_ok());
        result.map(|r| r.unwrap())
    });
}

#[test]
fn ct_role_01_only_the_operator_registers_merchants() {
    assert_only(&[Who::Operator], NO_AUTH, |env, s, signer| {
        let id = territory_id(env);
        s.client
            .register_territory(&id, &String::from_str(env, "Centro"));
        let merchant = Address::generate(env);
        let (name, category, consent) = (text(env, "Cafe"), Symbol::new(env, "cafe"), consent(env));
        sign(
            env,
            signer,
            &s.client.address,
            "register_merchant",
            (&merchant, &id, &name, &category, 0i32, 0i32, &consent).into_val(env),
        );
        let result = s
            .client
            .try_register_merchant(&merchant, &id, &name, &category, &0, &0, &consent);
        let expected = if result.is_ok() { 1 } else { 0 };
        assert_eq!(s.client.list_merchants(&id, &0, &50).len(), expected);
        assert_eq!(s.client.try_get_merchant(&merchant).is_ok(), result.is_ok());
        result.map(|r| r.unwrap())
    });
}

#[test]
fn ct_role_01_only_the_merchant_or_the_operator_deregister_a_merchant() {
    // Quien llama se nombra a sí mismo en `caller`: a quien no es ni el comercio ni el
    // operador lo rechaza el contrato, con su error.
    assert_only(
        &[Who::Operator, Who::Merchant],
        Ok(Error::Unauthorized),
        |env, s, signer| {
            let market = s.client.get_merchant(&s.merchant).territory_id;
            sign(
                env,
                signer,
                &s.client.address,
                "deregister_merchant",
                (signer, &s.merchant).into_val(env),
            );
            let result = s.client.try_deregister_merchant(signer, &s.merchant);
            let expected = if result.is_ok() { 0 } else { 1 };
            assert_eq!(s.client.list_merchants(&market, &0, &50).len(), expected);
            assert_eq!(
                s.client.try_get_merchant(&s.merchant).is_ok(),
                result.is_err()
            );
            result.map(|r| r.unwrap())
        },
    );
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
fn ct_role_02_naming_the_merchant_or_the_operator_does_not_deregister() {
    for named in [Who::Merchant, Who::Operator] {
        let env = Env::default();
        let s = setup(&env);
        let id = territory_id(&env);
        s.client.register_territory(&id, &text(&env, "Mercado"));
        register_in(&env, &s.client, &s.merchant, &id);
        let caller = address_of(&s, named);

        // Firma un extraño, pero dice que quien llama es el comercio (o el operador).
        sign(
            &env,
            &s.stranger,
            &s.client.address,
            "deregister_merchant",
            (&caller, &s.merchant).into_val(&env),
        );
        assert_eq!(
            s.client.try_deregister_merchant(&caller, &s.merchant),
            Err(NO_AUTH),
            "{named:?}"
        );
        // Y sin firma de nadie, igual.
        sign_nothing(&env);
        assert_eq!(
            s.client.try_deregister_merchant(&caller, &s.merchant),
            Err(NO_AUTH),
            "{named:?}"
        );
        assert_eq!(
            addresses_of(&s.client.list_merchants(&id, &0, &50)),
            std::vec![s.merchant.clone()]
        );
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
    // `operator_set` de la sección 4.2: sin más temas que el nombre, y el operador en el mapa.
    assert_eq!(
        events_of(&env, &s.client.address),
        std::vec![wire_event(
            &env,
            (Symbol::new(&env, "operator_set"),),
            fields(&env, &[("operator", new_operator.to_val())]),
        )]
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
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &1_000_000_000i128);

    // 42_000_000 con aporte: 42_000_000 al comercio y 840_000 al Pool. Lo único que hay
    // firmado es el pago del pagador con sus dos transferencias.
    sign_payment(
        &env,
        &s,
        &payer,
        (&merchant, 42_000_000, true),
        &[
            (merchant.clone(), 42_000_000),
            (s.client.address.clone(), 840_000),
        ],
    );
    s.client
        .pay_merchant(&payer, &merchant, &42_000_000i128, &true);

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
        (Error::TerritoryExists, 103),
        (Error::MerchantNotFound, 104),
        (Error::MerchantExists, 105),
        (Error::InvalidAmount, 106),
        (Error::InvalidName, 107),
        (Error::InvalidCoordinates, 108),
        (Error::ConsentRequired, 109),
        (Error::InsufficientLiquidity, 110),
        (Error::InvalidBps, 111),
        (Error::InvalidPage, 112),
        (Error::InvalidOperator, 113),
        (Error::NotAContract, 114),
    ];
    for (error, number) in numbers {
        assert_eq!(error as u32, number, "{error:?}");
    }
    // No hay más: del 101 al 114, y nada fuera. El 115 y el 116 eran `MerchantNotVerified` e
    // `InvalidContributionBps` de v1: se fueron y sus números no se reutilizan.
    for number in 0..1_000u32 {
        let known = Error::try_from(soroban_sdk::Error::from_contract_error(number)).is_ok();
        assert_eq!(known, (101..=114).contains(&number), "{number}");
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Territorios
// ─────────────────────────────────────────────────────────────────────────────

/// `count` veces `unit`: un nombre de una longitud exacta.
fn repeated(env: &Env, unit: &str, count: usize) -> String {
    text(env, &unit.repeat(count))
}

#[test]
fn ct_ter_01_a_territory_name_has_two_to_forty_characters() {
    let env = Env::default();
    let s = setup(&env);
    // Se cuentan caracteres, no bytes: «ñ» ocupa dos bytes y «𝄞», cuatro.
    let rejected = [
        text(&env, ""),
        text(&env, "A"),
        text(&env, "Ñ"),
        repeated(&env, "a", 41),
        repeated(&env, "ñ", 41),
        repeated(&env, "a", 161),
    ];
    for name in rejected {
        let id = territory_id(&env);
        assert_eq!(
            s.client.try_register_territory(&id, &name),
            Err(Ok(Error::InvalidName)),
            "{name:?}"
        );
        assert!(events_of(&env, &s.client.address).is_empty());
        assert_eq!(
            s.client.try_get_territory(&id),
            Err(Ok(Error::TerritoryNotFound))
        );
    }
    assert_eq!(s.client.list_territories().len(), 0);

    let accepted = [
        text(&env, "Ab"),
        text(&env, "Ñu"),
        text(&env, "La Candelaria"),
        repeated(&env, "a", 40),
        repeated(&env, "ñ", 40),
        repeated(&env, "𝄞", 40),
    ];
    let mut registered = std::vec::Vec::new();
    for name in accepted {
        let id = territory_id(&env);
        s.client.register_territory(&id, &name);
        assert_eq!(
            s.client.get_territory(&id),
            TerritoryData {
                id: id.clone(),
                name,
                pool_balance: 0,
                total_collected: 0,
                payment_count: 0,
            }
        );
        // El índice de comercios nace con el territorio, vacío pero presente: la
        // renovación de TTL lo busca para cada territorio de AllTerritories.
        assert!(env.as_contract(&s.client.address, || {
            env.storage()
                .persistent()
                .has(&DataKey::TerritoryMerchants(id.clone()))
        }));
        assert_eq!(s.client.list_merchants(&id, &0, &50).len(), 0);
        registered.push(id);
    }
    assert_eq!(
        s.client.list_territories(),
        Vec::from_slice(&env, &registered)
    );
}

// ─────────────────────────────────────────────────────────────────────────────
// Comercios (sección 7.2.4 del plan)
// ─────────────────────────────────────────────────────────────────────────────

/// Lo que se valida al registrar un comercio. Cada caso cambia un campo de uno válido.
#[derive(Clone)]
struct MerchantArgs {
    name: String,
    lat_e3: i32,
    lng_e3: i32,
    consent: BytesN<32>,
}

fn try_register(
    env: &Env,
    s: &Stack,
    merchant: &Address,
    territory: &BytesN<32>,
    args: &MerchantArgs,
) -> Attempt {
    s.client
        .try_register_merchant(
            merchant,
            territory,
            &args.name,
            &Symbol::new(env, "cafe"),
            &args.lat_e3,
            &args.lng_e3,
            &args.consent,
        )
        .map(|r| r.unwrap())
}

#[test]
fn ct_mer_01_rejects_zero_consent_bad_coordinates_and_bad_names() {
    let env = Env::default();
    let s = setup(&env);
    let id = territory_id(&env);
    s.client.register_territory(&id, &text(&env, "Centro"));

    let valid = MerchantArgs {
        name: text(&env, "Cafe Don Aurelio"),
        lat_e3: 4_598,
        lng_e3: -74_075,
        consent: consent(&env),
    };
    let with_name = |name: String| MerchantArgs {
        name,
        ..valid.clone()
    };
    let with_lat = |lat_e3: i32| MerchantArgs {
        lat_e3,
        ..valid.clone()
    };
    let with_lng = |lng_e3: i32| MerchantArgs {
        lng_e3,
        ..valid.clone()
    };
    let with_consent = |bytes: [u8; 32]| MerchantArgs {
        consent: BytesN::from_array(&env, &bytes),
        ..valid.clone()
    };

    let rejected = [
        (with_consent([0; 32]), Error::ConsentRequired),
        (with_lat(90_001), Error::InvalidCoordinates),
        (with_lat(-90_001), Error::InvalidCoordinates),
        (with_lat(i32::MAX), Error::InvalidCoordinates),
        (with_lat(i32::MIN), Error::InvalidCoordinates),
        (with_lng(180_001), Error::InvalidCoordinates),
        (with_lng(-180_001), Error::InvalidCoordinates),
        (with_lng(i32::MAX), Error::InvalidCoordinates),
        (with_lng(i32::MIN), Error::InvalidCoordinates),
        // Una latitud válida no vale como longitud fuera de rango, ni al revés.
        (
            MerchantArgs {
                lat_e3: 180_000,
                lng_e3: 90_000,
                ..valid.clone()
            },
            Error::InvalidCoordinates,
        ),
        // Un carácter: en un byte y en dos.
        (with_name(text(&env, "A")), Error::InvalidName),
        (with_name(text(&env, "Ñ")), Error::InvalidName),
        // 41 caracteres: en 41 bytes y en 82.
        (with_name(repeated(&env, "a", 41)), Error::InvalidName),
        (with_name(repeated(&env, "ñ", 41)), Error::InvalidName),
        // Más bytes de los que ocupan 40 caracteres cualesquiera.
        (with_name(repeated(&env, "a", 161)), Error::InvalidName),
        (with_name(repeated(&env, "𝄞", 41)), Error::InvalidName),
    ];
    for (args, error) in rejected {
        let merchant = Address::generate(&env);
        assert_eq!(
            try_register(&env, &s, &merchant, &id, &args),
            Err(Ok(error)),
            "{:?} {} {}",
            args.name,
            args.lat_e3,
            args.lng_e3
        );
        assert!(events_of(&env, &s.client.address).is_empty());
        assert_eq!(
            s.client.try_get_merchant(&merchant),
            Err(Ok(Error::MerchantNotFound))
        );
    }
    assert_eq!(s.client.list_merchants(&id, &0, &50).len(), 0);

    // Los bordes sí valen, y el nombre puede ir vacío.
    let (mut lowest, mut highest) = ([0u8; 32], [0u8; 32]);
    lowest[31] = 1;
    highest[0] = 0x80;
    let accepted = [
        valid.clone(),
        with_name(text(&env, "")),
        with_name(text(&env, "Ab")),
        with_name(text(&env, "Ñu")),
        with_name(repeated(&env, "a", 40)),
        with_name(repeated(&env, "ñ", 40)),
        with_name(repeated(&env, "𝄞", 40)),
        with_lat(90_000),
        with_lat(-90_000),
        with_lng(180_000),
        with_lng(-180_000),
        MerchantArgs {
            lat_e3: 0,
            lng_e3: 0,
            ..valid.clone()
        },
        with_consent(lowest),
        with_consent(highest),
    ];
    let mut registered = std::vec::Vec::new();
    for args in accepted {
        let merchant = Address::generate(&env);
        assert_eq!(
            try_register(&env, &s, &merchant, &id, &args),
            Ok(()),
            "{:?} {} {}",
            args.name,
            args.lat_e3,
            args.lng_e3
        );
        let stored = s.client.get_merchant(&merchant);
        assert_eq!(
            (stored.name, stored.lat_e3, stored.lng_e3, stored.consent),
            (args.name, args.lat_e3, args.lng_e3, args.consent)
        );
        registered.push(merchant);
    }
    assert_eq!(
        addresses_of(&s.client.list_merchants(&id, &0, &50)),
        registered
    );

    // Y no se registra en un territorio que no existe.
    let merchant = Address::generate(&env);
    assert_eq!(
        try_register(&env, &s, &merchant, &territory_id(&env), &valid),
        Err(Ok(Error::TerritoryNotFound))
    );
    assert_eq!(
        s.client.try_get_merchant(&merchant),
        Err(Ok(Error::MerchantNotFound))
    );
}

#[test]
fn ct_mer_02_registering_twice_is_an_error_and_changes_nothing() {
    let env = Env::default();
    let s = setup(&env);
    env.ledger().set_timestamp(1_765_000_000);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    let second = merchant_in(&env, &s.client, &id);
    let other = territory_id(&env);
    s.client.register_territory(&other, &text(&env, "Usaquen"));

    // El territorio ya tiene fondo y pagos: es lo que v1 ponía a cero al registrarlo de nuevo.
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &1_000_000_000);
    s.client
        .pay_merchant(&payer, &merchant, &100_000_000, &true);

    let territory = s.client.get_territory(&id);
    assert_eq!(
        (
            territory.pool_balance,
            territory.total_collected,
            territory.payment_count
        ),
        (2_000_000, 2_000_000, 1)
    );
    let stored = s.client.get_merchant(&merchant);
    assert_eq!(stored.registered_at, 1_765_000_000);
    let territories = s.client.list_territories();
    let merchants = s.client.list_merchants(&id, &0, &50);

    env.ledger().set_timestamp(1_765_999_999);
    assert_eq!(
        s.client
            .try_register_territory(&id, &text(&env, "Centro v2")),
        Err(Ok(Error::TerritoryExists))
    );
    assert!(events_of(&env, &s.client.address).is_empty());

    // El mismo comercio con otros datos, en su territorio y en otro.
    for target in [&id, &other] {
        assert_eq!(
            s.client.try_register_merchant(
                &merchant,
                target,
                &text(&env, "Otro nombre"),
                &Symbol::new(&env, "tienda"),
                &1,
                &2,
                &BytesN::from_array(&env, &[9u8; 32]),
            ),
            Err(Ok(Error::MerchantExists))
        );
        assert!(events_of(&env, &s.client.address).is_empty());
    }

    // Nada cambió: ni el fondo, ni los datos, ni la fecha de registro, ni las listas.
    assert_eq!(s.client.get_territory(&id), territory);
    assert_eq!(s.client.get_merchant(&merchant), stored);
    assert_eq!(s.client.list_territories(), territories);
    assert_eq!(s.client.list_merchants(&id, &0, &50), merchants);
    assert_eq!(
        addresses_of(&merchants),
        std::vec![merchant.clone(), second.clone()]
    );
    assert_eq!(s.client.list_merchants(&other, &0, &50).len(), 0);
    assert_eq!(s.usdc.balance(&s.client.address), 2_000_000);
}

#[test]
fn ct_mer_03_the_merchant_or_the_operator_deregister_and_then_it_cannot_be_paid() {
    for by_merchant in [true, false] {
        let env = Env::default();
        let s = setup(&env);
        env.ledger().set_timestamp(1_765_000_000);
        let id = territory_id(&env);
        s.client.register_territory(&id, &text(&env, "Centro"));
        let first = merchant_in(&env, &s.client, &id);
        let leaving = merchant_in(&env, &s.client, &id);
        let last = merchant_in(&env, &s.client, &id);
        let payer = Address::generate(&env);
        s.usdc_admin.mint(&payer, &1_000_000_000);
        s.client.pay_merchant(&payer, &leaving, &100_000_000, &true);
        let territory = s.client.get_territory(&id);
        let pool = s.client.address.clone();

        // Otro comercio del mismo territorio no puede darlo de baja.
        sign(
            &env,
            &first,
            &pool,
            "deregister_merchant",
            (&first, &leaving).into_val(&env),
        );
        assert_eq!(
            s.client.try_deregister_merchant(&first, &leaving),
            Err(Ok(Error::Unauthorized))
        );

        // El propio comercio o el operador, sí. El evento dice cuál de los dos fue.
        let caller = if by_merchant { &leaving } else { &s.operator };
        sign(
            &env,
            caller,
            &pool,
            "deregister_merchant",
            (caller, &leaving).into_val(&env),
        );
        s.client.deregister_merchant(caller, &leaving);
        assert_eq!(
            events_of(&env, &pool),
            std::vec![wire_event(
                &env,
                (
                    Symbol::new(&env, "merchant_removed"),
                    id.clone(),
                    leaving.clone()
                ),
                fields(&env, &[("by_merchant", by_merchant.into_val(&env))]),
            )]
        );

        // Ya no existe: ni se lee, ni aparece en la lista (los demás conservan su orden), ni
        // se lo puede dar de baja otra vez.
        assert_eq!(
            s.client.try_get_merchant(&leaving),
            Err(Ok(Error::MerchantNotFound))
        );
        assert_eq!(
            addresses_of(&s.client.list_merchants(&id, &0, &50)),
            std::vec![first.clone(), last.clone()]
        );
        env.mock_all_auths();
        assert_eq!(
            s.client.try_deregister_merchant(&s.operator, &leaving),
            Err(Ok(Error::MerchantNotFound))
        );
        assert_eq!(
            s.client.try_deregister_merchant(&leaving, &leaving),
            Err(Ok(Error::MerchantNotFound))
        );

        // No se le puede pagar, y el intento no mueve nada. El fondo del territorio sigue igual.
        let watched = watched(&s, &payer, &leaving);
        let before = balances(&s, &watched);
        for contribute in [true, false] {
            assert_eq!(
                s.client
                    .try_pay_merchant(&payer, &leaving, &10_000_000, &contribute),
                Err(Ok(Error::MerchantNotFound))
            );
        }
        assert_eq!(balances(&s, &watched), before);
        assert_eq!(s.client.get_territory(&id), territory);

        // Se puede volver a registrar: es un comercio nuevo, al final de la lista.
        env.ledger().set_timestamp(1_766_000_000);
        register_in(&env, &s.client, &leaving, &id);
        assert_eq!(s.client.get_merchant(&leaving).registered_at, 1_766_000_000);
        assert_eq!(
            addresses_of(&s.client.list_merchants(&id, &0, &50)),
            std::vec![first.clone(), last.clone(), leaving.clone()]
        );
        assert_eq!(
            s.client.pay_merchant(&payer, &leaving, &10_000_000, &true),
            200_000
        );
    }
}

#[test]
fn ct_mer_04_list_merchants_pages_without_gaps_or_repeats() {
    let env = Env::default();
    let s = setup(&env);
    let id = territory_id(&env);
    s.client.register_territory(&id, &text(&env, "Centro"));
    // Otro territorio con sus comercios, que no tienen que colarse en las páginas del primero.
    let (other, other_merchant) = territory_with_merchant(&env, &s.client);

    let mut registered = std::vec::Vec::new();
    for _ in 0..120 {
        registered.push(merchant_in(&env, &s.client, &id));
    }

    // Recorre la lista entera pidiendo páginas de `limit`; una más corta que `limit` es la
    // última.
    let walk = |limit: u32| {
        let mut seen = std::vec::Vec::new();
        loop {
            let page = s.client.list_merchants(&id, &(seen.len() as u32), &limit);
            assert!(page.len() <= limit);
            for merchant in page.iter() {
                // Cada elemento es el comercio entero, el mismo que devuelve `get_merchant`.
                assert_eq!(merchant, s.client.get_merchant(&merchant.address));
                assert_eq!(merchant.territory_id, id);
                seen.push(merchant.address);
            }
            if page.len() < limit {
                return seen;
            }
        }
    };
    for limit in [1, 7, 49, 50] {
        assert_eq!(walk(limit), registered, "páginas de {limit}");
    }
    // 120 comercios en páginas de 50: 50, 50, 20 y nada más.
    for (start, length) in [(0, 50), (50, 50), (100, 20), (119, 1), (120, 0), (121, 0)] {
        assert_eq!(s.client.list_merchants(&id, &start, &50).len(), length);
    }
    assert_eq!(s.client.list_merchants(&id, &u32::MAX, &50).len(), 0);
    assert_eq!(s.client.list_merchants(&id, &0, &0).len(), 0);
    assert_eq!(
        addresses_of(&s.client.list_merchants(&id, &118, &50)),
        registered[118..].to_vec()
    );
    assert_eq!(
        addresses_of(&s.client.list_merchants(&other, &0, &50)),
        std::vec![other_merchant]
    );
    // Un territorio que no existe no tiene comercios.
    assert_eq!(
        s.client.list_merchants(&territory_id(&env), &0, &50).len(),
        0
    );

    // Más de 50 por página se rechaza con el error 112 (`InvalidPage`), sea cual sea el resto.
    let invalid_page = Err(Ok(soroban_sdk::Error::from_contract_error(112)));
    assert_eq!(Error::InvalidPage as u32, 112);
    assert_eq!(s.client.try_list_merchants(&id, &0, &51), invalid_page);
    assert_eq!(
        s.client.try_list_merchants(&id, &0, &u32::MAX),
        invalid_page
    );
    assert_eq!(s.client.try_list_merchants(&id, &500, &51), invalid_page);
    assert_eq!(
        s.client.try_list_merchants(&territory_id(&env), &0, &51),
        invalid_page
    );

    // Tras una baja, el recorrido sigue sin huecos ni repetidos y en el orden de registro.
    let removed = registered.remove(60);
    s.client.deregister_merchant(&s.operator, &removed);
    for limit in [1, 7, 50] {
        assert_eq!(walk(limit), registered, "páginas de {limit} tras la baja");
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tipos
// ─────────────────────────────────────────────────────────────────────────────

/// Lo que devuelve una lectura del contrato, tal como viaja.
fn read(env: &Env, s: &Stack, function: &str, args: Vec<Val>) -> ScVal {
    let value: Val = env.invoke_contract(&s.client.address, &Symbol::new(env, function), args);
    ScVal::try_from_val(env, &value).unwrap()
}

#[test]
fn ct_typ_01_the_types_travel_with_exactly_the_fields_of_section_4() {
    let env = Env::default();
    let s = setup(&env);
    env.ledger().set_timestamp(1_765_000_000);
    let id = BytesN::from_array(&env, &[9u8; 32]);
    let territory_name = text(&env, "La Candelaria");
    s.client.register_territory(&id, &territory_name);
    let merchant = Address::generate(&env);
    let name = text(&env, "Café Ñandú");
    let category = Symbol::new(&env, "cafe");
    let consent = BytesN::from_array(&env, &[3u8; 32]);
    s.client
        .register_merchant(&merchant, &id, &name, &category, &4_598, &-74_075, &consent);
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &1_000_000_000);
    s.client
        .pay_merchant(&payer, &merchant, &100_000_000, &true);

    let expected =
        |map: &[(&str, Val)]| ScVal::try_from_val(&env, &fields(&env, map).to_val()).unwrap();

    // Sin `verified`: registrado es verificado. Coordenadas en milésimas de grado.
    assert_eq!(
        read(&env, &s, "get_merchant", (&merchant,).into_val(&env)),
        expected(&[
            ("address", merchant.to_val()),
            ("territory_id", id.to_val()),
            ("name", name.to_val()),
            ("category", category.to_val()),
            ("lat_e3", 4_598i32.into_val(&env)),
            ("lng_e3", (-74_075i32).into_val(&env)),
            ("consent", consent.to_val()),
            ("registered_at", 1_765_000_000u64.into_val(&env)),
        ])
    );
    // Sin `unique_payers`: se cuentan pagos (`payment_count`), no pagadores.
    assert_eq!(
        read(&env, &s, "get_territory", (&id,).into_val(&env)),
        expected(&[
            ("id", id.to_val()),
            ("name", territory_name.to_val()),
            ("pool_balance", 2_000_000i128.into_val(&env)),
            ("total_collected", 2_000_000i128.into_val(&env)),
            ("payment_count", 1u64.into_val(&env)),
        ])
    );
    assert_eq!(
        read(&env, &s, "config", ().into_val(&env)),
        expected(&[
            ("admin", s.admin.to_val()),
            ("operator", s.operator.to_val()),
            ("asset", s.usdc_addr.to_val()),
            ("treasury", s.treasury.to_val()),
            ("rewards", s.rewards_addr.to_val()),
            ("yield_adapter", s.adapter_addr.to_val()),
            ("contribution_bps", 200u32.into_val(&env)),
            ("cushion_bps", 2_000u32.into_val(&env)),
        ])
    );
    // `list_merchants` devuelve una lista de esos mismos mapas.
    assert_eq!(
        read(
            &env,
            &s,
            "list_merchants",
            (&id, 0u32, 50u32).into_val(&env)
        ),
        ScVal::Vec(Some(xdr::ScVec(
            std::vec![read(&env, &s, "get_merchant", (&merchant,).into_val(&env))]
                .try_into()
                .unwrap()
        )))
    );
}

// ─────────────────────────────────────────────────────────────────────────────
// Pago (sección 7.2.4 del plan)
// ─────────────────────────────────────────────────────────────────────────────

/// Las direcciones cuyo saldo vigila un test de pago. Las tres primeras son el pagador, el
/// comercio y el Pool; las demás no tienen por qué cambiar nunca: los roles, los otros
/// contratos, otro comercio y alguien que pasaba por ahí.
fn watched(s: &Stack, payer: &Address, merchant: &Address) -> std::vec::Vec<Address> {
    std::vec![
        payer.clone(),
        merchant.clone(),
        s.client.address.clone(),
        s.admin.clone(),
        s.operator.clone(),
        s.treasury.clone(),
        s.rewards_addr.clone(),
        s.adapter_addr.clone(),
        s.blend_addr.clone(),
        s.usdc_addr.clone(),
        s.merchant.clone(),
        s.stranger.clone(),
    ]
}

/// El saldo en el token de cada dirección, en su orden.
fn balances(s: &Stack, addresses: &[Address]) -> std::vec::Vec<i128> {
    addresses
        .iter()
        .map(|address| s.usdc.balance(address))
        .collect()
}

/// Cuánto varió cada saldo entre dos lecturas.
fn deltas(before: &[i128], after: &[i128]) -> std::vec::Vec<i128> {
    before.iter().zip(after).map(|(b, a)| a - b).collect()
}

/// Lo que un pago tiene que mover en las direcciones de `watched`: el pagador pierde el
/// precio y el aporte, el comercio gana el precio entero, el Pool gana el aporte y nadie más
/// cambia de saldo. La suma es 0.
fn payment_deltas(len: usize, price: i128, contribution: i128) -> std::vec::Vec<i128> {
    let mut expected = std::vec![0i128; len];
    expected[0] = -(price + contribution);
    expected[1] = price;
    expected[2] = contribution;
    expected
}

/// Saldo y acumulado del fondo de un territorio, y cuántos pagos lleva.
fn fund(s: &Stack, territory: &BytesN<32>) -> (i128, i128, u64) {
    let territory = s.client.get_territory(territory);
    (
        territory.pool_balance,
        territory.total_collected,
        territory.payment_count,
    )
}

/// El árbol que firma el pagador, como lo devuelve `env.auths()`: `pay_merchant` con sus
/// cuatro argumentos y, dentro, las transferencias del token `transfers` (destino y monto).
fn payment_auth(
    env: &Env,
    s: &Stack,
    payer: &Address,
    (merchant, price, contribute): (&Address, i128, bool),
    transfers: &[(Address, i128)],
) -> AuthorizedInvocation {
    AuthorizedInvocation {
        function: AuthorizedFunction::Contract((
            s.client.address.clone(),
            Symbol::new(env, "pay_merchant"),
            (payer, merchant, price, contribute).into_val(env),
        )),
        sub_invocations: transfers
            .iter()
            .map(|(to, amount)| AuthorizedInvocation {
                function: AuthorizedFunction::Contract((
                    s.usdc_addr.clone(),
                    symbol_short!("transfer"),
                    (payer, to, *amount).into_val(env),
                )),
                sub_invocations: std::vec![],
            })
            .collect(),
    }
}

/// Deja como única autorización disponible la del pagador para `pay_merchant` con esos
/// argumentos y con las transferencias del token `transfers` (destino y monto) dentro.
fn sign_payment(
    env: &Env,
    s: &Stack,
    payer: &Address,
    (merchant, price, contribute): (&Address, i128, bool),
    transfers: &[(Address, i128)],
) {
    let sub_invokes: std::vec::Vec<MockAuthInvoke> = transfers
        .iter()
        .map(|(to, amount)| MockAuthInvoke {
            contract: &s.usdc_addr,
            fn_name: "transfer",
            args: (payer, to, *amount).into_val(env),
            sub_invokes: &[],
        })
        .collect();
    env.mock_auths(&[MockAuth {
        address: payer,
        invoke: &MockAuthInvoke {
            contract: &s.client.address,
            fn_name: "pay_merchant",
            args: (payer, merchant, price, contribute).into_val(env),
            sub_invokes: &sub_invokes,
        },
    }]);
}

#[test]
fn ct_pay_01_with_the_contribution_off_only_the_price_moves() {
    let env = Env::default();
    let s = setup(&env);
    spy_on_rewards(&env, &s);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    let payer = Address::generate(&env);
    let watched = watched(&s, &payer, &merchant);

    let prices = [1i128, 49, 50, 42_000_000, i64::MAX as i128 + 1];
    for (paid, price) in prices.into_iter().enumerate() {
        s.usdc_admin.mint(&payer, &price);
        let before = balances(&s, &watched);
        let returned = s.client.pay_merchant(&payer, &merchant, &price, &false);
        // La única transferencia del token: el precio entero, del pagador al comercio.
        assert_eq!(
            events_of(&env, &s.usdc_addr),
            std::vec![transfer_wire(&env, &s, &payer, &merchant, price)]
        );
        assert_eq!(returned, 0, "{price}");
        assert_eq!(
            deltas(&before, &balances(&s, &watched)),
            payment_deltas(watched.len(), price, 0),
            "{price}"
        );
        // El fondo no recibe nada; el pago se cuenta.
        assert_eq!(fund(&s, &id), (0, 0, paid as u64 + 1));
        assert_eq!(s.client.get_pool_balance(&id), 0);
    }
    assert_eq!(s.usdc.balance(&payer), 0);
    // Ni una llamada a Rewards.
    assert_eq!(spied(&env, &s), (0, None));
}

/// Precio y aporte, calculado a mano: piso(P × 200 / 10 000).
const CONTRIBUTIONS: [(i128, i128); 10] = [
    (50, 1),
    (99, 1),
    (100, 2),
    (149, 2),
    (150, 3),
    (1_234_567, 24_691),
    (10_000_000, 200_000),
    (42_000_000, 840_000),
    (999_999_999, 19_999_999),
    (9_223_372_036_854_775_807, 184_467_440_737_095_516),
];

#[test]
fn ct_pay_02_with_the_contribution_on_two_percent_goes_to_the_fund() {
    // Una vez con el espía, para ver con qué llama el Pool a Rewards, y otra con el Rewards
    // de verdad, para ver que los puntos llegan.
    for spy in [true, false] {
        let env = Env::default();
        let s = setup(&env);
        if spy {
            spy_on_rewards(&env, &s);
        }
        let (id, merchant) = territory_with_merchant(&env, &s.client);
        let payer = Address::generate(&env);
        let watched = watched(&s, &payer, &merchant);
        let rewards = RewardsContractClient::new(&env, &s.rewards_addr);

        let (mut collected, mut points) = (0i128, 0u64);
        for (paid, (price, contribution)) in CONTRIBUTIONS.into_iter().enumerate() {
            // El pagador tiene justo lo que va a gastar: el precio y el aporte.
            s.usdc_admin.mint(&payer, &(price + contribution));
            let before = balances(&s, &watched);
            let returned = s.client.pay_merchant(&payer, &merchant, &price, &true);
            assert_eq!(
                events_of(&env, &s.usdc_addr),
                std::vec![
                    transfer_wire(&env, &s, &payer, &merchant, price),
                    transfer_wire(&env, &s, &payer, &s.client.address, contribution),
                ]
            );
            assert_eq!(returned, contribution, "{price}");
            assert_eq!(
                deltas(&before, &balances(&s, &watched)),
                payment_deltas(watched.len(), price, contribution),
                "{price}"
            );

            // El aporte se suma al saldo y al acumulado del territorio, y el pago se cuenta.
            collected += contribution;
            assert_eq!(fund(&s, &id), (collected, collected, paid as u64 + 1));
            assert_eq!(s.client.get_pool_balance(&id), collected);
            if spy {
                // Rewards recibe al pagador y el aporte, una vez por pago.
                assert_eq!(
                    spied(&env, &s),
                    (paid as u32 + 1, Some((payer.clone(), contribution)))
                );
            } else {
                // Un punto por cada 100 000 stroops de aporte.
                points += (contribution / 100_000) as u64;
                assert_eq!(rewards.get_points(&payer), points, "{price}");
            }
        }
        assert_eq!(s.usdc.balance(&payer), 0);
        assert_eq!(s.usdc.balance(&s.client.address), collected);
    }
}

#[test]
fn ct_pay_03_below_fifty_stroops_the_contribution_rounds_to_zero() {
    let env = Env::default();
    let s = setup(&env);
    spy_on_rewards(&env, &s);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &10_000);
    let watched = watched(&s, &payer, &merchant);

    for price in 1..=49i128 {
        let before = balances(&s, &watched);
        let returned = s.client.pay_merchant(&payer, &merchant, &price, &true);
        let signed = env.auths();
        let from_pool = events_of(&env, &s.client.address);
        let from_token = events_of(&env, &s.usdc_addr);

        assert_eq!(returned, 0, "{price}");
        // El evento dice que el pagador eligió aportar y que el aporte fue 0.
        assert_eq!(
            from_pool,
            std::vec![payment_v2_wire(&env, &s, &id, &merchant, price, 0, true)]
        );
        // No hay segunda transferencia: ni en el token ni en lo que el pagador autorizó.
        assert_eq!(
            from_token,
            std::vec![transfer_wire(&env, &s, &payer, &merchant, price)]
        );
        assert_eq!(
            signed,
            std::vec![(
                payer.clone(),
                payment_auth(
                    &env,
                    &s,
                    &payer,
                    (&merchant, price, true),
                    &[(merchant.clone(), price)]
                )
            )]
        );
        assert_eq!(
            deltas(&before, &balances(&s, &watched)),
            payment_deltas(watched.len(), price, 0),
            "{price}"
        );
    }
    assert_eq!(fund(&s, &id), (0, 0, 49));
    assert_eq!(spied(&env, &s), (0, None));

    // Al otro lado del borde: con 50 stroops el aporte es 1 y sí hay segunda transferencia.
    assert_eq!(s.client.pay_merchant(&payer, &merchant, &50, &true), 1);
    assert_eq!(
        events_of(&env, &s.usdc_addr),
        std::vec![
            transfer_wire(&env, &s, &payer, &merchant, 50),
            transfer_wire(&env, &s, &payer, &s.client.address, 1),
        ]
    );
    assert_eq!(fund(&s, &id), (1, 1, 50));
    assert_eq!(spied(&env, &s), (1, Some((payer.clone(), 1))));
}

/// SplitMix64: un generador determinista. La misma semilla da siempre los mismos casos.
struct Generator(u64);

impl Generator {
    fn next(&mut self) -> u64 {
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    fn below(&mut self, bound: usize) -> usize {
        (self.next() % bound as u64) as usize
    }

    /// Un precio positivo con un número de bits al azar entre 1 y `max_bits`: salen tantos
    /// precios de pocos stroops, donde el aporte redondea, como enormes.
    fn price(&mut self, max_bits: u32) -> i128 {
        let bits = 1 + self.below(max_bits as usize) as u32;
        let wide = ((self.next() as u128) << 64) | self.next() as u128;
        ((wide >> (128 - bits)) as i128).max(1)
    }
}

#[test]
fn ct_pay_04_generated_prices_conserve_every_balance() {
    const ROUNDS: usize = 42;
    const CASES_PER_ROUND: usize = 250;
    let mut generator = Generator(0x5241_495A_2D43_3304);
    let (mut cases, mut with_contribution, mut rounded_to_zero) = (0u32, 0u32, 0u32);

    for round in 0..ROUNDS {
        // Miles de llamadas por entorno: sin guardar su foto al terminar.
        let env = Env::new_with_config(EnvTestConfig {
            capture_snapshot_at_drop: false,
        });
        let s = setup(&env);
        // Rondas pares: con el Rewards de verdad y precios de hasta 62 bits, más de lo que
        // cabe en una cuenta clásica. Rewards lleva los puntos en un `u64`, y aquí no se
        // prueba su aritmética. Rondas impares: con el espía en su sitio y precios de hasta
        // 118 bits, que sumados 250 veces todavía caben en un saldo.
        let spy = round % 2 == 1;
        if spy {
            spy_on_rewards(&env, &s);
        }
        let max_bits = if spy { 118 } else { 62 };

        // Dos territorios y tres comercios; el tercero además paga, a otros y a sí mismo.
        let territories = [territory_id(&env), territory_id(&env)];
        for id in &territories {
            s.client.register_territory(id, &text(&env, "Centro"));
        }
        let merchants = [
            merchant_in(&env, &s.client, &territories[0]),
            merchant_in(&env, &s.client, &territories[0]),
            merchant_in(&env, &s.client, &territories[1]),
        ];
        let territory_of = [0usize, 0, 1];
        let payers = [
            Address::generate(&env),
            Address::generate(&env),
            merchants[2].clone(),
        ];
        let pool = s.client.address.clone();

        // Todas las direcciones a las que se les mira el saldo en cada caso: las que
        // intervienen y las que no tienen por qué cambiar nunca.
        let watched = std::vec![
            payers[0].clone(),
            payers[1].clone(),
            merchants[0].clone(),
            merchants[1].clone(),
            merchants[2].clone(),
            pool.clone(),
            s.admin.clone(),
            s.operator.clone(),
            s.treasury.clone(),
            s.rewards_addr.clone(),
            s.adapter_addr.clone(),
            s.blend_addr.clone(),
            s.usdc_addr.clone(),
            s.merchant.clone(),
            s.stranger.clone(),
        ];
        let index_of = |address: &Address| watched.iter().position(|w| w == address).unwrap();
        let pool_index = index_of(&pool);

        let mut current = balances(&s, &watched);
        let mut collected = [0i128; 2];
        let mut counted = [0u64; 2];
        let mut spy_calls = 0u32;

        for _ in 0..CASES_PER_ROUND {
            let payer = &payers[generator.below(payers.len())];
            let chosen = generator.below(merchants.len());
            let merchant = &merchants[chosen];
            let contribute = generator.next() & 1 == 1;
            let price = generator.price(max_bits);
            // El aporte, por un camino que no es el del contrato: P × 200 / 10 000 = P / 50.
            let contribution = if contribute { price / 50 } else { 0 };
            let (from, to) = (index_of(payer), index_of(merchant));
            let case = std::format!("caso {cases}: precio {price}, aporte {contribute}");

            // El pagador recibe justo lo que va a gastar.
            s.usdc_admin.mint(payer, &(price + contribution));
            current[from] += price + contribution;

            let returned = s.client.pay_merchant(payer, merchant, &price, &contribute);
            let from_token = events_of(&env, &s.usdc_addr);
            assert_eq!(returned, contribution, "{case}");

            // Lo que tiene que haber variado cada saldo: el pagador pierde el precio y el
            // aporte, el comercio gana el precio, el Pool gana el aporte, y nadie más cambia.
            let mut expected = std::vec![0i128; watched.len()];
            expected[from] -= price + contribution;
            expected[to] += price;
            expected[pool_index] += contribution;
            // En cada caso se leen los saldos de los que intervienen (el pagador puede ser el
            // propio comercio); los de los demás, al final de la ronda, y entretanto responde
            // por ellos el token, que no emite más que las transferencias del pago.
            let mut involved = std::vec![from, to, pool_index];
            involved.sort_unstable();
            involved.dedup();
            let mut moved = std::vec![0i128; watched.len()];
            for &i in &involved {
                let after = s.usdc.balance(&watched[i]);
                moved[i] = after - current[i];
                current[i] = after;
            }
            assert_eq!(moved, expected, "{case}");
            // Conservación: lo que varían pagador, comercio y Pool suma 0.
            assert_eq!(moved.iter().sum::<i128>(), 0, "{case}");

            // Y el token no movió nada más: una transferencia por el precio y, si hay aporte,
            // otra por el aporte.
            let mut transfers = std::vec![transfer_wire(&env, &s, payer, merchant, price)];
            if contribution > 0 {
                transfers.push(transfer_wire(&env, &s, payer, &pool, contribution));
            }
            assert_eq!(from_token, transfers, "{case}");

            if spy {
                if contribution > 0 {
                    spy_calls += 1;
                    assert_eq!(
                        spied(&env, &s),
                        (spy_calls, Some((payer.clone(), contribution))),
                        "{case}"
                    );
                } else {
                    assert_eq!(spied(&env, &s).0, spy_calls, "{case}");
                }
            }

            collected[territory_of[chosen]] += contribution;
            counted[territory_of[chosen]] += 1;
            cases += 1;
            if contribute {
                with_contribution += 1;
                if contribution == 0 {
                    rounded_to_zero += 1;
                }
            }
        }

        // La contabilidad de cada territorio cuadra con lo pagado, y el Pool custodia justo
        // la suma de los fondos.
        for (territory, id) in territories.iter().enumerate() {
            assert_eq!(
                fund(&s, id),
                (
                    collected[territory],
                    collected[territory],
                    counted[territory]
                )
            );
        }
        assert_eq!(s.usdc.balance(&pool), collected[0] + collected[1]);
        // Y ningún saldo vigilado se movió más que por los pagos de la ronda.
        assert_eq!(balances(&s, &watched), current, "ronda {round}");
    }

    // Los casos que el plan pide, y de las dos clases que importan.
    assert!(cases >= 10_000, "{cases}");
    assert!(with_contribution >= 4_000, "{with_contribution}");
    assert!(cases - with_contribution >= 4_000, "{cases}");
    assert!(rounded_to_zero >= 200, "{rounded_to_zero}");
}

/// Un borde de `i128`: de qué saldos se parte, qué se paga y qué tiene que pasar.
struct Edge {
    what: &'static str,
    /// Saldo de partida del pagador, del comercio y del Pool.
    funded: [i128; 3],
    /// Saldo y acumulado de partida del territorio.
    collected: (i128, i128),
    price: i128,
    contribute: bool,
    /// El aporte devuelto o, si el pago falla, su error.
    expected: Result<i128, Result<Error, InvokeError>>,
}

#[test]
fn ct_pay_04_conservation_holds_at_the_edges_of_i128() {
    const TOP: i128 = i128::MAX;
    // El mayor precio cuyo aporte se puede calcular: P × 200 todavía cabe en un i128.
    const TOP_WITH_CONTRIBUTION: i128 = 850_705_917_302_346_158_658_436_518_579_420_528;
    assert_eq!(TOP_WITH_CONTRIBUTION, TOP / 200);
    // Los errores del token: al que paga no le alcanza, y al que recibe no le cabe.
    let balance_error: Result<Error, InvokeError> = Err(InvokeError::Contract(10));
    let overflow_error: Result<Error, InvokeError> = Err(InvokeError::Contract(12));

    let edges = [
        Edge {
            what: "el mayor precio que existe, sin aporte",
            funded: [TOP, 0, 0],
            collected: (0, 0),
            price: TOP,
            contribute: false,
            expected: Ok(0),
        },
        Edge {
            what: "el mayor precio con aporte",
            funded: [TOP, 0, 0],
            collected: (0, 0),
            price: TOP_WITH_CONTRIBUTION,
            contribute: true,
            expected: Ok(17_014_118_346_046_923_173_168_730_371_588_410),
        },
        Edge {
            what: "un stroop más: P × 200 ya no cabe",
            funded: [TOP, 0, 0],
            collected: (0, 0),
            price: TOP_WITH_CONTRIBUTION + 1,
            contribute: true,
            expected: Err(Ok(Error::InvalidAmount)),
        },
        Edge {
            what: "ese mismo precio, sin aporte",
            funded: [TOP, 0, 0],
            collected: (0, 0),
            price: TOP_WITH_CONTRIBUTION + 1,
            contribute: false,
            expected: Ok(0),
        },
        Edge {
            what: "el mayor precio que existe, con aporte",
            funded: [TOP, 0, 0],
            collected: (0, 0),
            price: TOP,
            contribute: true,
            expected: Err(Ok(Error::InvalidAmount)),
        },
        Edge {
            what: "al pagador le falta un stroop para el precio",
            funded: [41_999_999, 0, 0],
            collected: (0, 0),
            price: 42_000_000,
            contribute: false,
            expected: Err(balance_error),
        },
        Edge {
            what: "al pagador le falta un stroop para el aporte",
            funded: [42_839_999, 0, 0],
            collected: (0, 0),
            price: 42_000_000,
            contribute: true,
            expected: Err(balance_error),
        },
        Edge {
            what: "al comercio no le cabe el precio",
            funded: [50, TOP, 0],
            collected: (0, 0),
            price: 1,
            contribute: false,
            expected: Err(overflow_error),
        },
        Edge {
            what: "al Pool no le cabe el aporte",
            funded: [51, 0, TOP],
            collected: (0, 0),
            price: 50,
            contribute: true,
            expected: Err(overflow_error),
        },
        Edge {
            what: "al acumulado del territorio no le cabe el aporte",
            funded: [51, 0, 0],
            collected: (0, TOP),
            price: 50,
            contribute: true,
            expected: Err(Ok(Error::InvalidAmount)),
        },
        Edge {
            what: "al saldo del territorio no le cabe el aporte",
            funded: [51, 0, 0],
            collected: (TOP, 0),
            price: 50,
            contribute: true,
            expected: Err(Ok(Error::InvalidAmount)),
        },
        Edge {
            what: "con el fondo lleno, un pago sin aporte pasa",
            funded: [50, 0, 0],
            collected: (TOP, TOP),
            price: 50,
            contribute: false,
            expected: Ok(0),
        },
        Edge {
            what: "con el fondo lleno, un aporte que redondea a 0 pasa",
            funded: [49, 0, 0],
            collected: (TOP, TOP),
            price: 49,
            contribute: true,
            expected: Ok(0),
        },
    ];

    for edge in edges {
        let env = Env::default();
        let s = setup(&env);
        spy_on_rewards(&env, &s);
        let (id, merchant) = territory_with_merchant(&env, &s.client);
        let payer = Address::generate(&env);
        let pool = s.client.address.clone();
        for (address, amount) in [&payer, &merchant, &pool].into_iter().zip(edge.funded) {
            if amount > 0 {
                s.usdc_admin.mint(address, &amount);
            }
        }
        // Un fondo así de lleno no se alcanza pagando: se escribe a mano.
        env.as_contract(&pool, || {
            let key = DataKey::Territory(id.clone());
            let mut territory: TerritoryData = env.storage().persistent().get(&key).unwrap();
            (territory.pool_balance, territory.total_collected) = edge.collected;
            env.storage().persistent().set(&key, &territory);
        });
        let watched = watched(&s, &payer, &merchant);
        let before = balances(&s, &watched);

        let result = s
            .client
            .try_pay_merchant(&payer, &merchant, &edge.price, &edge.contribute)
            .map(|r| r.unwrap());
        assert_eq!(result, edge.expected, "{}", edge.what);
        let moved = deltas(&before, &balances(&s, &watched));
        match edge.expected {
            Ok(contribution) => {
                assert_eq!(
                    moved,
                    payment_deltas(watched.len(), edge.price, contribution),
                    "{}",
                    edge.what
                );
                assert_eq!(
                    fund(&s, &id),
                    (
                        edge.collected.0 + contribution,
                        edge.collected.1 + contribution,
                        1
                    ),
                    "{}",
                    edge.what
                );
                let calls = if contribution > 0 { 1 } else { 0 };
                assert_eq!(spied(&env, &s).0, calls, "{}", edge.what);
            }
            Err(_) => {
                // Nada se movió: tampoco el precio cuando lo que falla viene después.
                assert_eq!(moved, std::vec![0i128; watched.len()], "{}", edge.what);
                assert_eq!(
                    fund(&s, &id),
                    (edge.collected.0, edge.collected.1, 0),
                    "{}",
                    edge.what
                );
                assert_eq!(spied(&env, &s), (0, None), "{}", edge.what);
            }
        }
    }
}

#[test]
fn ct_pay_05_the_payer_signs_the_merchant_the_price_and_the_flag() {
    let env = Env::default();
    let s = setup(&env);
    let (_, merchant) = territory_with_merchant(&env, &s.client);
    let (_, other_merchant) = territory_with_merchant(&env, &s.client);
    let payer = Address::generate(&env);
    let other_payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &1_000_000_000);
    s.usdc_admin.mint(&other_payer, &1_000_000_000);
    let pool = s.client.address.clone();
    let (price, contribution) = (42_000_000i128, 840_000i128);
    let both = [(merchant.clone(), price), (pool.clone(), contribution)];

    // Lo que el entorno registra que el pagador autorizó: la llamada con el comercio, el
    // precio y la bandera, y debajo las transferencias. Con el aporte apagado, una sola.
    s.client.pay_merchant(&payer, &merchant, &price, &true);
    assert_eq!(
        env.auths(),
        std::vec![(
            payer.clone(),
            payment_auth(&env, &s, &payer, (&merchant, price, true), &both)
        )]
    );
    s.client.pay_merchant(&payer, &merchant, &price, &false);
    assert_eq!(
        env.auths(),
        std::vec![(
            payer.clone(),
            payment_auth(
                &env,
                &s,
                &payer,
                (&merchant, price, false),
                &[(merchant.clone(), price)]
            )
        )]
    );

    // Una firma para (comercio, precio, bandera) no sirve para otra llamada. En cada intento
    // las transferencias firmadas son las que la llamada alterada necesitaría: lo único que
    // no coincide con lo firmado es el argumento que cambia.
    let watched = [
        watched(&s, &payer, &merchant),
        std::vec![other_merchant.clone(), other_payer.clone()],
    ]
    .concat();
    let altered = [
        // Otro comercio.
        (
            (&other_merchant, price, true),
            std::vec![
                (other_merchant.clone(), price),
                (pool.clone(), contribution)
            ],
        ),
        // Otro precio: un stroop más y un stroop menos.
        (
            (&merchant, price + 1, true),
            std::vec![(merchant.clone(), price + 1), (pool.clone(), contribution)],
        ),
        (
            (&merchant, price - 1, true),
            std::vec![(merchant.clone(), price - 1), (pool.clone(), 839_999)],
        ),
        // Otra bandera.
        (
            (&merchant, price, false),
            std::vec![(merchant.clone(), price)],
        ),
    ];
    for (call, transfers) in altered {
        let before = balances(&s, &watched);
        sign_payment(&env, &s, &payer, (&merchant, price, true), &transfers);
        assert_eq!(
            s.client.try_pay_merchant(&payer, call.0, &call.1, &call.2),
            Err(NO_AUTH),
            "{call:?}"
        );
        assert_eq!(balances(&s, &watched), before, "{call:?}");
    }

    // La bandera sola: con 49 stroops el aporte es 0 con ella encendida o apagada, y las
    // transferencias son idénticas. Aun así, firmar una no autoriza la otra.
    let before = balances(&s, &watched);
    for (signed, called) in [(true, false), (false, true)] {
        sign_payment(
            &env,
            &s,
            &payer,
            (&merchant, 49, signed),
            &[(merchant.clone(), 49)],
        );
        assert_eq!(
            s.client.try_pay_merchant(&payer, &merchant, &49, &called),
            Err(NO_AUTH)
        );
    }
    // Y la firma de un pagador no paga por otro.
    sign_payment(&env, &s, &payer, (&merchant, price, true), &both);
    assert_eq!(
        s.client
            .try_pay_merchant(&other_payer, &merchant, &price, &true),
        Err(NO_AUTH)
    );
    assert_eq!(balances(&s, &watched), before);

    // Control: esa misma firma sí sirve para la llamada que firma.
    sign_payment(&env, &s, &payer, (&merchant, price, true), &both);
    assert_eq!(
        s.client.try_pay_merchant(&payer, &merchant, &price, &true),
        Ok(Ok(contribution))
    );
    assert_eq!(
        env.auths(),
        std::vec![(
            payer.clone(),
            payment_auth(&env, &s, &payer, (&merchant, price, true), &both)
        )]
    );
}

#[test]
fn ct_pay_06_the_signature_covers_the_price_to_the_merchant_and_the_contribution_to_the_pool() {
    let env = Env::default();
    let s = setup(&env);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &1_000_000_000);
    let pool = s.client.address.clone();
    let (price, contribution) = (42_000_000i128, 840_000i128);
    let watched = watched(&s, &payer, &merchant);
    let exact = [(merchant.clone(), price), (pool.clone(), contribution)];

    // Con una firma que autorice otra cantidad u otro destino, el pago no pasa y nada se
    // mueve.
    let wrong = [
        // Otra cantidad al comercio. La primera es la de v1: el precio menos la comisión.
        std::vec![(merchant.clone(), price - 210_000), exact[1].clone()],
        std::vec![(merchant.clone(), price + 1), exact[1].clone()],
        // Otra cantidad al Pool.
        std::vec![exact[0].clone(), (pool.clone(), contribution + 1)],
        std::vec![exact[0].clone(), (pool.clone(), contribution - 1)],
        // El aporte, a otro destino.
        std::vec![exact[0].clone(), (s.admin.clone(), contribution)],
        std::vec![exact[0].clone(), (s.operator.clone(), contribution)],
        // El precio, a otro destino.
        std::vec![(s.stranger.clone(), price), exact[1].clone()],
        std::vec![(pool.clone(), price), exact[1].clone()],
        // Falta una de las dos, o las dos.
        std::vec![exact[0].clone()],
        std::vec![exact[1].clone()],
        std::vec![],
    ];
    for transfers in wrong {
        let before = balances(&s, &watched);
        sign_payment(&env, &s, &payer, (&merchant, price, true), &transfers);
        assert_eq!(
            s.client.try_pay_merchant(&payer, &merchant, &price, &true),
            Err(NO_AUTH),
            "{transfers:?}"
        );
        assert_eq!(balances(&s, &watched), before, "{transfers:?}");
    }
    assert_eq!(fund(&s, &id), (0, 0, 0));

    // Con transferencias de más firmadas (la comisión de v1 al admin, otra al operador), el
    // contrato hace las dos suyas y no toca las otras.
    let generous = [
        exact[0].clone(),
        exact[1].clone(),
        (s.admin.clone(), 210_000),
        (s.operator.clone(), 210_000),
    ];
    let before = balances(&s, &watched);
    sign_payment(&env, &s, &payer, (&merchant, price, true), &generous);
    assert_eq!(
        s.client.pay_merchant(&payer, &merchant, &price, &true),
        contribution
    );
    let signed = env.auths();
    let from_token = events_of(&env, &s.usdc_addr);
    // De lo firmado, lo que el pago usó: exactamente el precio al comercio y el aporte al Pool.
    assert_eq!(
        signed,
        std::vec![(
            payer.clone(),
            payment_auth(&env, &s, &payer, (&merchant, price, true), &exact)
        )]
    );
    assert_eq!(
        from_token,
        std::vec![
            transfer_wire(&env, &s, &payer, &merchant, price),
            transfer_wire(&env, &s, &payer, &pool, contribution),
        ]
    );
    assert_eq!(
        deltas(&before, &balances(&s, &watched)),
        payment_deltas(watched.len(), price, contribution)
    );
}

#[test]
fn ct_pay_07_a_contract_account_pays_like_any_payer() {
    let env = Env::default();
    let s = setup(&env);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    let pool = s.client.address.clone();
    let payer = env.register(PayerAccount, ());
    s.usdc_admin.mint(&payer, &100_000_000);
    let (price, contribution) = (42_000_000i128, 840_000i128);
    let watched = watched(&s, &payer, &merchant);
    let before = balances(&s, &watched);

    // Lo que la cuenta-contrato recibe para aprobar: la llamada y sus dos transferencias.
    // Su «firma» es la respuesta: aprueba o se niega.
    let entry = |approve: bool| {
        let transfer = |to: &Address, amount: i128| MockAuthInvoke {
            contract: &s.usdc_addr,
            fn_name: "transfer",
            args: (&payer, to, amount).into_val(&env),
            sub_invokes: &[],
        };
        let mut entry = xdr::SorobanAuthorizationEntry::from(&MockAuth {
            address: &payer,
            invoke: &MockAuthInvoke {
                contract: &pool,
                fn_name: "pay_merchant",
                args: (&payer, &merchant, price, true).into_val(&env),
                sub_invokes: &[transfer(&merchant, price), transfer(&pool, contribution)],
            },
        });
        let xdr::SorobanCredentials::Address(credentials) = &mut entry.credentials else {
            unreachable!()
        };
        credentials.signature = ScVal::Bool(approve);
        entry
    };

    // Se niega: no hay pago.
    env.set_auths(&[entry(false)]);
    assert_eq!(
        s.client.try_pay_merchant(&payer, &merchant, &price, &true),
        Err(NO_AUTH)
    );
    assert_eq!(balances(&s, &watched), before);
    assert_eq!(fund(&s, &id), (0, 0, 0));

    // Aprueba: paga igual que cualquier pagador.
    env.set_auths(&[entry(true)]);
    assert_eq!(
        s.client.pay_merchant(&payer, &merchant, &price, &true),
        contribution
    );
    let signed = env.auths();
    let from_pool = events_of(&env, &pool);
    assert_eq!(
        from_pool,
        std::vec![payment_v2_wire(
            &env,
            &s,
            &id,
            &merchant,
            price,
            contribution,
            true
        )]
    );
    let both = [(merchant.clone(), price), (pool.clone(), contribution)];
    assert_eq!(
        signed,
        std::vec![(
            payer.clone(),
            payment_auth(&env, &s, &payer, (&merchant, price, true), &both)
        )]
    );
    assert_eq!(
        deltas(&before, &balances(&s, &watched)),
        payment_deltas(watched.len(), price, contribution)
    );
    assert_eq!(fund(&s, &id), (contribution, contribution, 1));
    let rewards = RewardsContractClient::new(&env, &s.rewards_addr);
    assert_eq!(rewards.get_points(&payer), 8);

    // Lo que la cuenta tuvo delante para decidir: el pago, con el comercio, el precio y la
    // bandera, y las dos transferencias con su destino y su monto.
    let approved: Vec<Context> = env.as_contract(&payer, || {
        env.storage()
            .instance()
            .get(&symbol_short!("approved"))
            .unwrap()
    });
    let seen: std::vec::Vec<(Address, Symbol, Vec<Val>)> = approved
        .iter()
        .map(|context| match context {
            Context::Contract(call) => (call.contract, call.fn_name, call.args),
            _ => panic!("la cuenta solo autoriza llamadas a contratos"),
        })
        .collect();
    assert_eq!(
        seen,
        std::vec![
            (
                pool.clone(),
                Symbol::new(&env, "pay_merchant"),
                (&payer, &merchant, price, true).into_val(&env)
            ),
            (
                s.usdc_addr.clone(),
                symbol_short!("transfer"),
                (&payer, &merchant, price).into_val(&env)
            ),
            (
                s.usdc_addr.clone(),
                symbol_short!("transfer"),
                (&payer, &pool, contribution).into_val(&env)
            ),
        ]
    );
}

#[test]
fn ct_pay_08_rejects_a_bad_price_a_removed_merchant_and_a_missing_territory() {
    let env = Env::default();
    let s = setup(&env);
    spy_on_rewards(&env, &s);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    // Un comercio dado de baja y otro que nunca se registró.
    let removed = merchant_in(&env, &s.client, &id);
    s.client.deregister_merchant(&s.operator, &removed);
    let never = Address::generate(&env);
    // Un comercio cuyo territorio no existe: la interfaz no deja llegar ahí, así que se
    // borra el territorio a mano.
    let (gone, orphan) = territory_with_merchant(&env, &s.client);
    env.as_contract(&s.client.address, || {
        env.storage()
            .persistent()
            .remove(&DataKey::Territory(gone.clone()))
    });
    assert_eq!(
        s.client.try_get_territory(&gone),
        Err(Ok(Error::TerritoryNotFound))
    );

    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &1_000_000_000);
    let watched = [
        watched(&s, &payer, &merchant),
        std::vec![removed.clone(), never.clone(), orphan.clone()],
    ]
    .concat();
    let before = balances(&s, &watched);
    let territory = s.client.get_territory(&id);

    let rejected = [
        (&merchant, 0i128, Error::InvalidAmount),
        (&merchant, -1, Error::InvalidAmount),
        (&merchant, -42_000_000, Error::InvalidAmount),
        (&merchant, i128::MIN, Error::InvalidAmount),
        (&removed, 10_000_000, Error::MerchantNotFound),
        (&never, 10_000_000, Error::MerchantNotFound),
        (&orphan, 10_000_000, Error::TerritoryNotFound),
        // El precio se valida antes de leer el comercio y el territorio (orden de 7.2.4).
        (&never, 0, Error::InvalidAmount),
        (&orphan, -1, Error::InvalidAmount),
        // Y se leen antes de calcular c: con un precio cuyo aporte no cabría en un i128,
        // el error es el del comercio o el del territorio, no InvalidAmount.
        (&never, i128::MAX, Error::MerchantNotFound),
        (&orphan, i128::MAX, Error::TerritoryNotFound),
    ];
    for (to, price, error) in rejected {
        for contribute in [true, false] {
            assert_eq!(
                s.client.try_pay_merchant(&payer, to, &price, &contribute),
                Err(Ok(error)),
                "{price} {contribute}"
            );
            assert!(env.events().all().events().is_empty());
        }
    }
    // Sin mover saldo, sin tocar el fondo y sin llamar a Rewards.
    assert_eq!(balances(&s, &watched), before);
    assert_eq!(s.client.get_territory(&id), territory);
    assert_eq!(spied(&env, &s), (0, None));

    // Antes que nada va la autorización del pagador: sin ella ni se mira el precio.
    sign_nothing(&env);
    for price in [0i128, 10_000_000] {
        assert_eq!(
            s.client.try_pay_merchant(&payer, &merchant, &price, &true),
            Err(NO_AUTH)
        );
    }
    assert_eq!(balances(&s, &watched), before);
}

#[test]
fn ct_pay_09_there_is_no_fee() {
    let env = Env::default();
    let s = setup(&env);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &10_000_000_000);
    let watched = watched(&s, &payer, &merchant);
    let start = balances(&s, &watched);
    let pool = s.client.address.clone();

    // Ningún pago transfiere a admin ni a operador: el token solo mueve del pagador al
    // comercio y del pagador al Pool.
    let payments = [
        (42_000_000i128, true, 840_000i128),
        (42_000_000, false, 0),
        (1, true, 0),
        (199, true, 3),
        (1_000_000_000, true, 20_000_000),
    ];
    let (mut paid, mut contributed) = (0i128, 0i128);
    for (price, contribute, contribution) in payments {
        assert_eq!(
            s.client
                .pay_merchant(&payer, &merchant, &price, &contribute),
            contribution
        );
        let mut transfers = std::vec![transfer_wire(&env, &s, &payer, &merchant, price)];
        if contribution > 0 {
            transfers.push(transfer_wire(&env, &s, &payer, &pool, contribution));
        }
        assert_eq!(events_of(&env, &s.usdc_addr), transfers, "{price}");
        paid += price;
        contributed += contribution;
    }
    // El comercio tiene los precios enteros, el fondo los aportes, y admin y operador, lo
    // mismo que antes: nada.
    let moved = deltas(&start, &balances(&s, &watched));
    assert_eq!(moved, payment_deltas(watched.len(), paid, contributed));
    assert_eq!((moved[3], moved[4]), (0, 0));
    assert_eq!(
        (s.usdc.balance(&s.admin), s.usdc.balance(&s.operator)),
        (0, 0)
    );
    assert_eq!(fund(&s, &id), (contributed, contributed, 5));

    // Ninguna función fija una comisión ni cambia el aporte. `initialize` era la única de
    // v1 que lo hacía (ct_ctor_04); las demás son los nombres que cabría esperar.
    let missing = [
        "set_protocol_fee_bps",
        "set_protocol_fee",
        "set_fee_bps",
        "set_fee",
        "set_contribution_bps",
        "set_tip_bps",
        "protocol_fee_bps",
    ];
    for name in missing {
        for args in [().into_val(&env), (50u32,).into_val(&env)] {
            let result =
                env.try_invoke_contract::<Val, Error>(&pool, &Symbol::new(&env, name), args);
            assert_eq!(result.unwrap_err(), Err(InvokeError::Abort), "{name}");
        }
    }
    // El contrato no guarda ninguna: en su instancia están los dos roles, las cuatro
    // referencias y el colchón, y nada más.
    let instance = env.as_contract(&pool, || env.storage().instance().all());
    let stored: std::vec::Vec<ScVal> = instance
        .keys()
        .iter()
        .map(|key| ScVal::try_from_val(&env, &key).unwrap())
        .collect();
    let expected: std::vec::Vec<ScVal> = [
        "Admin",
        "Asset",
        "CushionBps",
        "Operator",
        "Rewards",
        "Treasury",
        "YieldAdapter",
    ]
    .into_iter()
    .map(|name| {
        let key: Vec<Val> = (Symbol::new(&env, name),).into_val(&env);
        ScVal::try_from_val(&env, &key.to_val()).unwrap()
    })
    .collect();
    assert_eq!(stored, expected);
    // El aporte es el 2 % y lo único en bps que se puede cambiar es el colchón.
    s.client.set_cushion_bps(&5_000);
    let config = s.client.config();
    assert_eq!((config.contribution_bps, config.cushion_bps), (200, 5_000));
}

// ─────────────────────────────────────────────────────────────────────────────
// Eventos (sección 4.2 del plan)
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_evt_01_payment_v2_has_the_topics_and_data_of_section_4() {
    let env = Env::default();
    let s = setup(&env);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &1_000_000_000);

    // Con aporte. Escrito a mano, sin el tipo del contrato: tres temas (el nombre, el
    // territorio y el comercio) y un mapa con cuatro datos. El pagador no está.
    s.client.pay_merchant(&payer, &merchant, &42_000_000, &true);
    assert_eq!(
        events_of(&env, &s.client.address),
        std::vec![wire_event(
            &env,
            (
                Symbol::new(&env, "payment_v2"),
                id.clone(),
                merchant.clone()
            ),
            fields(
                &env,
                &[
                    ("asset", s.usdc_addr.to_val()),
                    ("price", 42_000_000i128.into_val(&env)),
                    ("contribution", 840_000i128.into_val(&env)),
                    ("contribute", true.into_val(&env)),
                ]
            ),
        )]
    );

    // Sin aporte: los mismos cuatro datos, con el aporte en 0 y la bandera en falso. Ningún
    // campo es opcional.
    s.client
        .pay_merchant(&payer, &merchant, &42_000_000, &false);
    assert_eq!(
        events_of(&env, &s.client.address),
        std::vec![wire_event(
            &env,
            (
                Symbol::new(&env, "payment_v2"),
                id.clone(),
                merchant.clone()
            ),
            fields(
                &env,
                &[
                    ("asset", s.usdc_addr.to_val()),
                    ("price", 42_000_000i128.into_val(&env)),
                    ("contribution", 0i128.into_val(&env)),
                    ("contribute", false.into_val(&env)),
                ]
            ),
        )]
    );
}

#[test]
fn ct_evt_02_no_raiz_event_of_a_payment_names_the_payer_but_the_token_ones_do() {
    let env = Env::default();
    let s = setup(&env);
    let (_, merchant) = territory_with_merchant(&env, &s.client);
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &1_000_000_000);
    let token = Some(xdr::ContractId(xdr::Hash(raw_id(&s.usdc_addr))));
    // Los contratos de RAÍZ que hay desplegados en este entorno.
    let raiz = [&s.client.address, &s.rewards_addr, &s.adapter_addr]
        .map(|address| Some(xdr::ContractId(xdr::Hash(raw_id(address)))));

    for contribute in [true, false] {
        s.client
            .pay_merchant(&payer, &merchant, &42_000_000, &contribute);
        let (mut from_raiz, mut from_token) = (0, 0);
        for event in env.events().all().events() {
            // El evento entero como viaja: quién lo emite, sus temas y sus datos.
            let bytes = event.to_xdr(Limits::none()).unwrap();
            if event.contract_id == token {
                // Los eventos del token sí llevan al pagador: el pago no es privado.
                assert!(names(&bytes, &payer));
                from_token += 1;
            } else {
                assert!(raiz.contains(&event.contract_id));
                assert!(!names(&bytes, &payer), "{event:?}");
                // Control: la búsqueda encuentra al comercio, que sí viaja.
                assert!(names(&bytes, &merchant));
                from_raiz += 1;
            }
        }
        // Lo que emite un pago: el evento del Pool y una transferencia del token por
        // cada movimiento.
        assert_eq!((from_raiz, from_token), (1, if contribute { 2 } else { 1 }));
    }
}

#[test]
fn ct_evt_03_territory_registered_has_the_topics_and_data_of_section_4() {
    let env = Env::default();
    let s = setup(&env);
    let id = territory_id(&env);
    let name = text(&env, "La Candelaria");
    s.client.register_territory(&id, &name);
    assert_eq!(
        events_of(&env, &s.client.address),
        std::vec![wire_event(
            &env,
            (Symbol::new(&env, "territory_registered"), id.clone()),
            fields(&env, &[("name", name.to_val())]),
        )]
    );
}

#[test]
fn ct_evt_04_merchant_registered_has_the_topics_and_data_of_section_4() {
    let env = Env::default();
    let s = setup(&env);
    let id = territory_id(&env);
    s.client.register_territory(&id, &text(&env, "Centro"));
    let merchant = Address::generate(&env);
    let category = Symbol::new(&env, "artesania");
    let consent = BytesN::from_array(&env, &[3u8; 32]);
    s.client.register_merchant(
        &merchant,
        &id,
        &text(&env, "Taller Ñandú"),
        &category,
        &4_598,
        &-74_075,
        &consent,
    );
    // El nombre del comercio no viaja en el evento.
    assert_eq!(
        events_of(&env, &s.client.address),
        std::vec![wire_event(
            &env,
            (
                Symbol::new(&env, "merchant_registered"),
                id.clone(),
                merchant.clone()
            ),
            fields(
                &env,
                &[
                    ("category", category.to_val()),
                    ("lat_e3", 4_598i32.into_val(&env)),
                    ("lng_e3", (-74_075i32).into_val(&env)),
                    ("consent", consent.to_val()),
                ]
            ),
        )]
    );
}

#[test]
fn ct_evt_05_merchant_removed_has_the_topics_and_data_of_section_4() {
    let env = Env::default();
    let s = setup(&env);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    let other = merchant_in(&env, &s.client, &id);
    // Lo da de baja el operador, y el otro se da de baja él mismo.
    for (caller, removed, by_merchant) in [(&s.operator, &merchant, false), (&other, &other, true)]
    {
        s.client.deregister_merchant(caller, removed);
        assert_eq!(
            events_of(&env, &s.client.address),
            std::vec![wire_event(
                &env,
                (
                    Symbol::new(&env, "merchant_removed"),
                    id.clone(),
                    removed.clone()
                ),
                fields(&env, &[("by_merchant", by_merchant.into_val(&env))]),
            )]
        );
    }
}

#[test]
fn ct_evt_06_vault_deposit_has_the_topics_and_data_of_section_4() {
    let env = Env::default();
    let s = setup(&env);
    let (id, _) = setup_territory_with_balance(&env, &s.client, &s.usdc_admin);
    // Con el b_rate en 1,25 cada share vale más de un stroop: monto y shares no coinciden, y
    // se ve cuál es cuál.
    MockBlendPoolClient::new(&env, &s.blend_addr).set_b_rate(&1_250_000_000_000);
    s.client
        .deposit_idle_to_vault(&s.operator, &id, &30_000_000);
    let all = env.events().all();
    assert_eq!(
        events_of(&env, &s.client.address),
        std::vec![wire_event(
            &env,
            (Symbol::new(&env, "vault_deposit"), id.clone()),
            fields(
                &env,
                &[
                    ("amount", 30_000_000i128.into_val(&env)),
                    ("shares", 24_000_000i128.into_val(&env)),
                ]
            ),
        )]
    );
    // En la misma llamada emiten también el token (las transferencias) y el adapter.
    assert!(all.events().len() >= 3);
    assert_eq!(events_of(&env, &s.adapter_addr).len(), 1);
    assert_eq!(s.client.get_vault_shares(&id), 24_000_000);
}

#[test]
fn ct_evt_07_vault_redeem_has_the_topics_and_data_of_section_4() {
    let env = Env::default();
    let s = setup(&env);
    let (id, _) = setup_territory_with_balance(&env, &s.client, &s.usdc_admin);
    let blend = MockBlendPoolClient::new(&env, &s.blend_addr);
    blend.set_b_rate(&1_250_000_000_000);
    s.client
        .deposit_idle_to_vault(&s.operator, &id, &30_000_000);
    // El b_rate sube a 1,5: las 24 000 000 shares valen ahora 36 000 000. El pool de Blend
    // necesita el rendimiento para poder pagarlo.
    blend.set_b_rate(&1_500_000_000_000);
    s.usdc_admin.mint(&s.blend_addr, &6_000_000);

    s.client.redeem_from_vault(&s.operator, &id, &24_000_000);
    let all = env.events().all();
    // `shares` es lo que se rescató y `amount` lo que volvió al fondo.
    assert_eq!(
        events_of(&env, &s.client.address),
        std::vec![wire_event(
            &env,
            (Symbol::new(&env, "vault_redeem"), id.clone()),
            fields(
                &env,
                &[
                    ("amount", 36_000_000i128.into_val(&env)),
                    ("shares", 24_000_000i128.into_val(&env)),
                ]
            ),
        )]
    );
    assert!(all.events().len() >= 3);
    assert_eq!(events_of(&env, &s.adapter_addr).len(), 1);
    assert_eq!(s.client.get_pool_balance(&id), 106_000_000);
}

// ─────────────────────────────────────────────────────────────────────────────
// Lo que se quita de v1 (sección 7.2.8 del plan)
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_rem_01_the_pool_keeps_no_record_of_who_paid() {
    let env = Env::default();
    let s = setup(&env);
    let (id, merchant) = territory_with_merchant(&env, &s.client);
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &1_000_000_000);
    s.client.pay_merchant(&payer, &merchant, &10_000_000, &true);
    s.client.pay_merchant(&payer, &merchant, &10_000_000, &true);
    s.client
        .pay_merchant(&payer, &merchant, &10_000_000, &false);
    // Se cuentan pagos, no pagadores: tres pagos de la misma dirección son tres.
    assert_eq!(fund(&s, &id), (400_000, 400_000, 3));

    // Todo lo que el Pool tiene en el ledger: su instancia y sus entradas de datos. (El
    // `all()` de `storage().persistent()` del SDK no sirve aquí: devuelve las entradas de
    // todos los contratos del entorno, también los saldos del token.)
    let pool = xdr::ScAddress::try_from(&s.client.address).unwrap();
    let stored: std::vec::Vec<xdr::ContractDataEntry> = env
        .to_ledger_snapshot()
        .entries()
        .into_iter()
        .filter_map(|(_, (entry, _))| match &entry.data {
            xdr::LedgerEntryData::ContractData(data) if data.contract == pool => Some(data.clone()),
            _ => None,
        })
        .collect();

    // La instancia y una entrada por clase de clave del territorio y del comercio, todas
    // persistentes. No hay una marca por pagador (`PayerSeen` en v1) ni nada temporal.
    let mut classes: std::vec::Vec<std::string::String> = stored
        .iter()
        .map(|entry| {
            assert_eq!(entry.durability, xdr::ContractDataDurability::Persistent);
            match &entry.key {
                ScVal::LedgerKeyContractInstance => "(instancia)".into(),
                ScVal::Vec(Some(key)) => match &key[0] {
                    ScVal::Symbol(class) => class.to_utf8_string().unwrap(),
                    other => panic!("clave inesperada: {other:?}"),
                },
                other => panic!("clave inesperada: {other:?}"),
            }
        })
        .collect();
    classes.sort();
    assert_eq!(
        classes,
        [
            "(instancia)",
            "AllTerritories",
            "Merchant",
            "Territory",
            "TerritoryMerchants"
        ]
    );

    // Y en nada de lo que el Pool guarda, ni en las claves ni en los valores, aparece la
    // dirección del pagador.
    let bytes: std::vec::Vec<u8> = stored
        .iter()
        .flat_map(|entry| entry.to_xdr(Limits::none()).unwrap())
        .collect();
    assert!(!names(&bytes, &payer));
    // Control: la búsqueda encuentra al comercio, que sí está guardado.
    assert!(names(&bytes, &merchant));
}

// ─────────────────────────────────────────────────────────────────────────────
// Tests base (pago, registro, retiro)
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_register_territory() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack { client, .. } = setup(&env);

    let bid = territory_id(&env);
    client.register_territory(&bid, &String::from_str(&env, "Centro Historico"));

    let territory = client.get_territory(&bid);
    assert_eq!(territory.id, bid);
    assert_eq!(territory.name, String::from_str(&env, "Centro Historico"));
    assert_eq!(territory.pool_balance, 0);
    assert_eq!(territory.total_collected, 0);
    assert_eq!(territory.payment_count, 0);
}

#[test]
fn test_register_merchant_and_list() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack { client, .. } = setup(&env);
    env.ledger().set_timestamp(1_765_000_000);

    let bid = territory_id(&env);
    client.register_territory(&bid, &String::from_str(&env, "Centro Historico"));

    let merchant_addr = Address::generate(&env);
    client.register_merchant(
        &merchant_addr,
        &bid,
        &String::from_str(&env, "Cafe Don Aurelio"),
        &Symbol::new(&env, "cafe"),
        &4_598,
        &-74_075,
        &consent(&env),
    );

    // Lo guardado es lo registrado, con la hora del ledger como fecha de registro.
    let merchant = MerchantData {
        address: merchant_addr.clone(),
        territory_id: bid.clone(),
        name: String::from_str(&env, "Cafe Don Aurelio"),
        category: Symbol::new(&env, "cafe"),
        lat_e3: 4_598,
        lng_e3: -74_075,
        consent: consent(&env),
        registered_at: 1_765_000_000,
    };
    assert_eq!(client.get_merchant(&merchant_addr), merchant);

    let list = client.list_merchants(&bid, &0, &50);
    assert_eq!(list.len(), 1);
    assert_eq!(list.get(0).unwrap(), merchant);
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
    let merchant_addr = merchant_in(&env, &client, &bid);

    let payer = Address::generate(&env);
    usdc_admin.mint(&payer, &1_000_000_000i128);

    // 42_000_000 stroops (4.2 USDC) con aporte (2 %)
    // aporte = 840_000 | al comercio = 42_000_000, el precio entero | sin comisión
    let price = 42_000_000i128;
    assert_eq!(
        client.pay_merchant(&payer, &merchant_addr, &price, &true),
        840_000
    );

    assert_eq!(usdc.balance(&merchant_addr), 42_000_000);
    assert_eq!(usdc.balance(&payer), 1_000_000_000 - 42_840_000);
    let territory = client.get_territory(&bid);
    assert_eq!(territory.pool_balance, 840_000);
    assert_eq!(territory.total_collected, 840_000);
    assert_eq!(territory.payment_count, 1);
    assert_eq!(usdc.balance(&client.address), 840_000);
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
    client.register_territory(&bid, &String::from_str(&env, "Barrio"));
    let merchant_addr = merchant_in(&env, &client, &bid);

    let payer = Address::generate(&env);
    usdc_admin.mint(&payer, &1_000_000_000i128);
    client.pay_merchant(&payer, &merchant_addr, &100_000_000i128, &true);

    let recipient = Address::generate(&env);
    client.withdraw_to(&bid, &recipient, &1_000_000i128);

    assert_eq!(usdc.balance(&recipient), 1_000_000);
    assert_eq!(client.get_pool_balance(&bid), 1_000_000);
    // Retirar baja el saldo del fondo, no lo que lleva recaudado.
    assert_eq!(client.get_territory(&bid).total_collected, 2_000_000);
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
    let merchant_addr = merchant_in(env, client, &bid);

    let payer = Address::generate(env);
    // Funde con 1000 USDC. Pago de 500 USDC con aporte (2 %) → 10 USDC (100_000_000) al pool.
    usdc_admin.mint(&payer, &10_000_000_000i128);
    client.pay_merchant(&payer, &merchant_addr, &5_000_000_000i128, &true);

    let balance = client.get_pool_balance(&bid);
    // aporte = 5_000_000_000 * 200 / 10_000 = 100_000_000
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
    client.register_territory(&bid, &String::from_str(&env, "Barrio"));

    assert_eq!(client.get_vault_shares(&bid), 0);
    assert_eq!(client.get_vault_value(&bid), 0);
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

/// Registrar de nuevo el mismo territory_id se rechaza: ni lo duplica en el índice ni le
/// cambia el nombre.
#[test]
fn test_list_territories_no_duplicates_on_re_register() {
    let env = Env::default();
    env.mock_all_auths();
    let Stack { client, .. } = setup(&env);

    let bid = territory_id(&env);

    // Primer registro
    client.register_territory(&bid, &String::from_str(&env, "Centro"));
    // Segundo registro del mismo id: en v1 sobrescribía el nombre; aquí es un error.
    assert_eq!(
        client.try_register_territory(&bid, &String::from_str(&env, "Centro v2")),
        Err(Ok(Error::TerritoryExists))
    );

    // El índice no debe tener duplicados
    let territories = client.list_territories();
    assert_eq!(territories.len(), 1);
    assert_eq!(territories.get(0).unwrap(), bid);
    assert_eq!(
        client.get_territory(&bid).name,
        String::from_str(&env, "Centro")
    );
}

// TTL (sección 7.2.7 del plan), en su propio archivo: `test/ttl.rs`.
mod ttl;

// Revisión adversarial del E2, en `test/adv.rs`: lo que comprobó y los límites conocidos que
// documentan docs/contracts/limits.md y roles.md. Si una corrección cambia uno de esos límites,
// su test cambia con ella.
mod adv;

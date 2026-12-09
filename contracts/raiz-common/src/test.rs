#![cfg(test)]

//! Tests de `raiz-common`, sobre un contrato de prueba que solo llama a sus funciones.
//!
//! Ninguno usa `mock_all_auths`: cada llamada lleva la autorización de una sola dirección, y
//! una llamada sin la autorización que el contrato pide falla como fallaría en la red.

extern crate std;

use crate::{
    admin, ensure_contract, init_roles, is_contract, operator, require_admin, require_operator,
    testutils::{
        account, entry_ttl, has_entry, instance_ttl_from_inside, jump, max_ttl, new_entry_ttl,
        operator_step, raise_entry_ttl, raise_shared_ttl, shared_ttl, sign, sign_nothing,
        testnet_ttl, user_step, user_target,
    },
    Level, NotAContract, OperatorIsAdmin, OperatorSet,
};
use soroban_sdk::{
    contract, contracterror, contractimpl,
    testutils::{Address as _, Events as _},
    xdr::ToXdr as _,
    Address, Env, Event as _, IntoVal, InvokeError,
};

// ─────────────────────────────────────────────────────────────────────────────
// Contrato de prueba
// ─────────────────────────────────────────────────────────────────────────────

#[contracterror]
#[derive(Copy, Clone, Debug, Eq, PartialEq)]
#[repr(u32)]
pub enum Error {
    InvalidOperator = 1,
    NotAContract = 2,
    /// Lo devuelve `fail_after_bumping`, después de extenderlo todo.
    Failed = 3,
}

impl From<OperatorIsAdmin> for Error {
    fn from(_: OperatorIsAdmin) -> Self {
        Error::InvalidOperator
    }
}

impl From<NotAContract> for Error {
    fn from(_: NotAContract) -> Self {
        Error::NotAContract
    }
}

#[contract]
pub struct Harness;

#[contractimpl]
impl Harness {
    pub fn __constructor(env: Env, admin: Address, operator: Address) -> Result<(), Error> {
        init_roles(&env, &admin, &operator)?;
        Ok(())
    }

    pub fn admin_only(env: Env) -> Result<Address, Error> {
        Ok(require_admin(&env))
    }

    pub fn operator_only(env: Env) -> Result<Address, Error> {
        Ok(require_operator(&env))
    }

    pub fn set_operator(env: Env, new_operator: Address) -> Result<(), Error> {
        crate::set_operator(&env, &new_operator)?;
        Ok(())
    }

    pub fn roles(env: Env) -> (Address, Address) {
        (admin(&env), operator(&env))
    }

    pub fn check_contract(_env: Env, address: Address) -> Result<(), Error> {
        ensure_contract(&address)?;
        Ok(())
    }

    // TTL: una función por ayudante. Las entradas del Harness tienen por clave un `u32`.

    pub fn to_max(env: Env) {
        crate::bump_shared_to_max(&env);
    }

    pub fn as_operator(env: Env) {
        crate::bump_shared_operator(&env);
    }

    pub fn as_user(env: Env) {
        crate::bump_shared_user(&env);
    }

    pub fn other_as(env: Env, contract: Address, operator: bool) {
        let level = if operator {
            Level::Operator
        } else {
            Level::User
        };
        crate::bump_shared_of(&env, &contract, level);
    }

    /// Escribe sin extender: la entrada nace con el TTL mínimo.
    pub fn put_plain(env: Env, key: u32, value: u32) {
        env.storage().persistent().set(&key, &value);
    }

    pub fn put(env: Env, key: u32, value: u32) {
        crate::set_entry(&env, &key, &value);
    }

    pub fn get(env: Env, key: u32) -> Option<u32> {
        crate::get_entry(&env, &key)
    }

    pub fn touch(env: Env, key: u32) {
        crate::bump_entry(&env, &key);
    }

    /// Lo extiende todo (la entrada `key`, instancia y Wasm) y después devuelve un error.
    pub fn fail_after_bumping(env: Env, key: u32) -> Result<(), Error> {
        crate::bump_entry(&env, &key);
        crate::bump_shared_operator(&env);
        Err(Error::Failed)
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Ayudantes
// ─────────────────────────────────────────────────────────────────────────────

struct Ctx<'a> {
    client: HarnessClient<'a>,
    admin: Address,
    operator: Address,
    stranger: Address,
}

fn setup<'a>(env: &Env) -> Ctx<'a> {
    let admin = Address::generate(env);
    let operator = Address::generate(env);
    let stranger = Address::generate(env);
    let id = env.register(Harness, (&admin, &operator));
    Ctx {
        client: HarnessClient::new(env, &id),
        admin,
        operator,
        stranger,
    }
}

/// Así falla una llamada cuando falta la autorización: la corta el host, no el contrato.
const AUTH_FAILED: Result<Error, InvokeError> = Err(InvokeError::Abort);

// ─────────────────────────────────────────────────────────────────────────────
// Roles
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_role_01_constructor_stores_both_roles() {
    let env = Env::default();
    let ctx = setup(&env);
    assert_eq!(
        ctx.client.roles(),
        (ctx.admin.clone(), ctx.operator.clone())
    );
}

#[test]
#[should_panic(expected = "Error(Contract, #1)")] // InvalidOperator
fn ct_role_02_constructor_rejects_operator_equal_to_admin() {
    let env = Env::default();
    let admin = Address::generate(&env);
    env.register(Harness, (&admin, &admin));
}

#[test]
fn ct_role_03_require_admin_passes_only_with_the_admin() {
    for who in 0..3 {
        let env = Env::default();
        let ctx = setup(&env);
        let signer = [&ctx.admin, &ctx.operator, &ctx.stranger][who];
        sign(
            &env,
            signer,
            &ctx.client.address,
            "admin_only",
            ().into_val(&env),
        );
        let result = ctx.client.try_admin_only();
        if who == 0 {
            assert_eq!(result, Ok(Ok(ctx.admin.clone())));
        } else {
            assert_eq!(result.unwrap_err(), AUTH_FAILED, "firmante {who}");
        }
    }
}

#[test]
fn ct_role_04_require_operator_passes_only_with_the_operator() {
    for who in 0..3 {
        let env = Env::default();
        let ctx = setup(&env);
        let signer = [&ctx.admin, &ctx.operator, &ctx.stranger][who];
        sign(
            &env,
            signer,
            &ctx.client.address,
            "operator_only",
            ().into_val(&env),
        );
        let result = ctx.client.try_operator_only();
        if who == 1 {
            assert_eq!(result, Ok(Ok(ctx.operator.clone())));
        } else {
            assert_eq!(result.unwrap_err(), AUTH_FAILED, "firmante {who}");
        }
    }
}

#[test]
fn ct_role_05_nothing_passes_without_an_authorization() {
    let env = Env::default();
    let ctx = setup(&env);
    assert_eq!(ctx.client.try_admin_only().unwrap_err(), AUTH_FAILED);

    // Tampoco después de haber tenido todas las autorizaciones simuladas.
    env.mock_all_auths();
    assert_eq!(ctx.client.try_admin_only(), Ok(Ok(ctx.admin.clone())));
    sign_nothing(&env);
    assert_eq!(ctx.client.try_admin_only().unwrap_err(), AUTH_FAILED);
    assert_eq!(ctx.client.try_operator_only().unwrap_err(), AUTH_FAILED);
    assert_eq!(
        ctx.client.try_set_operator(&ctx.stranger).unwrap_err(),
        AUTH_FAILED
    );
}

#[test]
fn ct_role_06_an_authorization_for_other_arguments_does_not_pass() {
    let env = Env::default();
    let ctx = setup(&env);
    let other = Address::generate(&env);
    // El admin firma nombrar a `other`; la llamada intenta nombrar a `stranger`.
    sign(
        &env,
        &ctx.admin,
        &ctx.client.address,
        "set_operator",
        (&other,).into_val(&env),
    );
    assert_eq!(
        ctx.client.try_set_operator(&ctx.stranger).unwrap_err(),
        AUTH_FAILED
    );
    assert_eq!(ctx.client.roles().1, ctx.operator);
}

// ─────────────────────────────────────────────────────────────────────────────
// Cambio de operador
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_role_07_admin_sets_operator_and_the_event_says_who() {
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
    assert_eq!(
        ctx.client.roles(),
        (ctx.admin.clone(), new_operator.clone())
    );

    // El operador nuevo pasa; el anterior ya no.
    sign(
        &env,
        &new_operator,
        &ctx.client.address,
        "operator_only",
        ().into_val(&env),
    );
    assert_eq!(ctx.client.try_operator_only(), Ok(Ok(new_operator)));
    sign(
        &env,
        &ctx.operator,
        &ctx.client.address,
        "operator_only",
        ().into_val(&env),
    );
    assert_eq!(ctx.client.try_operator_only().unwrap_err(), AUTH_FAILED);
}

#[test]
fn ct_role_08_only_the_admin_sets_operator() {
    for signer_is_operator in [true, false] {
        let env = Env::default();
        let ctx = setup(&env);
        let signer = if signer_is_operator {
            &ctx.operator
        } else {
            &ctx.stranger
        };
        let new_operator = Address::generate(&env);
        sign(
            &env,
            signer,
            &ctx.client.address,
            "set_operator",
            (&new_operator,).into_val(&env),
        );
        assert_eq!(
            ctx.client.try_set_operator(&new_operator).unwrap_err(),
            AUTH_FAILED
        );
        assert_eq!(ctx.client.roles().1, ctx.operator);
        assert_eq!(env.events().all(), std::vec![]);
    }
}

#[test]
fn ct_role_09_the_admin_cannot_become_the_operator() {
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
    assert_eq!(ctx.client.roles().1, ctx.operator);
    assert_eq!(env.events().all(), std::vec![]);
}

// ─────────────────────────────────────────────────────────────────────────────
// Direcciones de contrato
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_addr_01_tells_contract_addresses_from_account_addresses() {
    let env = Env::default();
    let ctx = setup(&env);

    // Un contrato registrado, uno que no existe todavía y el contrato de un activo.
    assert!(is_contract(&ctx.client.address));
    assert!(is_contract(&Address::generate(&env)));
    let asset = env.register_stellar_asset_contract_v2(account(&env, 7));
    assert!(is_contract(&asset.address()));

    // Cuentas: no.
    for seed in [0u8, 1, 0x7f, 0xff] {
        assert!(!is_contract(&account(&env, seed)), "cuenta {seed}");
    }
    let known = Address::from_str(
        &env,
        "GA7QYNF7SOWQ3GLR2BGMZEHXAVIRZA4KVWLTJJFC7MGXUA74P7UJVSGZ",
    );
    assert!(!is_contract(&known));

    // La forma del XDR en la que se apoya `is_contract`: el tipo de valor (18, dirección) y
    // la clase de dirección (1 contrato, 0 cuenta).
    let head = |address: &Address| -> [u8; 8] {
        let xdr = address.to_xdr(&env);
        core::array::from_fn(|i| xdr.get(i as u32).unwrap())
    };
    assert_eq!(head(&ctx.client.address), [0, 0, 0, 18, 0, 0, 0, 1]);
    assert_eq!(head(&known), [0, 0, 0, 18, 0, 0, 0, 0]);
}

#[test]
fn ct_addr_02_ensure_contract_rejects_an_account() {
    let env = Env::default();
    let ctx = setup(&env);
    assert_eq!(
        ctx.client.try_check_contract(&Address::generate(&env)),
        Ok(Ok(()))
    );
    assert_eq!(
        ctx.client.try_check_contract(&account(&env, 9)),
        Err(Ok(Error::NotAContract))
    );
}

// ─────────────────────────────────────────────────────────────────────────────
// TTL
// ─────────────────────────────────────────────────────────────────────────────
//
// Con los parámetros de testnet. El constructor del Harness no extiende nada: instancia y
// Wasm nacen con el TTL mínimo, como cualquier entrada nueva.

/// Un Harness registrado con los parámetros de testnet.
fn ttl_setup<'a>(env: &Env) -> Ctx<'a> {
    testnet_ttl(env);
    setup(env)
}

#[test]
fn ct_ttl_common_01_the_numbers_on_testnet() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    // `max_ttl()` no cuenta el ledger actual: uno menos que el máximo que publica la red.
    assert_eq!(max_ttl(&env), 3_110_399);
    assert_eq!(operator_step(&env), 119_630); // 6,9 días de 17 280 ledgers
    assert_eq!(user_step(&env), 17_279); // un día menos un ledger
    assert_eq!(user_target(&env), 518_399); // 30 días menos un ledger
    assert_eq!(new_entry_ttl(&env), 120_959); // 7 días menos un ledger

    // Una llamada de usuario extiende con 29 días justos o menos; el operador, mientras le
    // falte un paso para el máximo.
    assert_eq!(user_target(&env) - user_step(&env), 29 * 17_280);
    assert_eq!(max_ttl(&env) - operator_step(&env), 2_990_769);
    // Un contrato recién registrado: instancia y Wasm con el TTL de una entrada nueva.
    assert_eq!(shared_ttl(&env, &ctx.client.address), (120_959, 120_959));
    assert_eq!(instance_ttl_from_inside(&env, &ctx.client.address), 120_959);
}

#[test]
fn ct_ttl_common_02_the_constructor_level_leaves_instance_and_wasm_at_the_max() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let max = max_ttl(&env);
    ctx.client.to_max();
    assert_eq!(shared_ttl(&env, id), (max, max));
    // Ya en el máximo no hace nada, y no falla.
    ctx.client.to_max();
    assert_eq!(shared_ttl(&env, id), (max, max));
    // Más tarde los vuelve a llevar al máximo de ese ledger, de una vez.
    jump(&env, 1_000_000);
    ctx.client.to_max();
    assert_eq!(shared_ttl(&env, id), (max, max));
}

#[test]
fn ct_ttl_common_03_an_operator_call_raises_instance_and_wasm_one_step_towards_the_max() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let (max, step, fresh) = (max_ttl(&env), operator_step(&env), new_entry_ttl(&env));

    // Desde el TTL con que nace, un paso y no más; cada llamada, otro.
    ctx.client.as_operator();
    assert_eq!(shared_ttl(&env, id), (fresh + step, fresh + step));
    ctx.client.as_operator();
    assert_eq!(shared_ttl(&env, id), (fresh + 2 * step, fresh + 2 * step));

    // Con menos de un paso hasta el máximo, nada.
    ctx.client.to_max();
    jump(&env, step - 1);
    ctx.client.as_operator();
    assert_eq!(shared_ttl(&env, id), (max - step + 1, max - step + 1));
    // Con un paso justo, ese paso: llega al máximo y no lo pasa.
    jump(&env, 1);
    ctx.client.as_operator();
    assert_eq!(shared_ttl(&env, id), (max, max));
}

#[test]
fn ct_ttl_common_04_a_user_call_raises_one_day_only_with_29_days_or_less() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let (target, step, fresh) = (user_target(&env), user_step(&env), new_entry_ttl(&env));

    // Desde el TTL con que nace (7 días), un paso.
    ctx.client.as_user();
    assert_eq!(shared_ttl(&env, id), (fresh + step, fresh + step));

    // Con más de 29 días, nada.
    raise_shared_ttl(&env, id, target - step + 1);
    ctx.client.as_user();
    assert_eq!(shared_ttl(&env, id), (target - step + 1, target - step + 1));
    // Con 29 días justos, un paso: hasta el techo de 30 días.
    jump(&env, 1);
    ctx.client.as_user();
    assert_eq!(shared_ttl(&env, id), (target, target));
    // Y de ahí no pasa.
    ctx.client.as_user();
    assert_eq!(shared_ttl(&env, id), (target, target));

    // Tampoco toca un TTL más alto, como el que dejan el constructor o el operador.
    ctx.client.to_max();
    jump(&env, 1_000_000);
    let high = max_ttl(&env) - 1_000_000;
    ctx.client.as_user();
    assert_eq!(shared_ttl(&env, id), (high, high));
}

#[test]
fn ct_ttl_common_05_an_entry_rises_one_step_per_call_towards_the_max() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let (max, step, fresh) = (max_ttl(&env), operator_step(&env), new_entry_ttl(&env));

    // `set_entry` escribe y extiende: la entrada nace con un paso sobre el mínimo.
    ctx.client.put(&1, &10);
    assert_eq!(entry_ttl(&env, id, &1u32), fresh + step);
    // Escrita sin extender nace con el mínimo, y cada lectura o escritura la sube un paso.
    ctx.client.put_plain(&2, &20);
    assert_eq!(entry_ttl(&env, id, &2u32), fresh);
    assert_eq!(ctx.client.get(&2), Some(20));
    assert_eq!(entry_ttl(&env, id, &2u32), fresh + step);
    ctx.client.put(&2, &21);
    assert_eq!(entry_ttl(&env, id, &2u32), fresh + 2 * step);
    ctx.client.touch(&2);
    assert_eq!(entry_ttl(&env, id, &2u32), fresh + 3 * step);
    // Ninguna llamada toca otra entrada, ni la instancia, ni el Wasm.
    assert_eq!(entry_ttl(&env, id, &1u32), fresh + step);
    assert_eq!(shared_ttl(&env, id), (fresh, fresh));

    // Con menos de un paso hasta el máximo, nada; con un paso justo, ese paso.
    raise_entry_ttl(&env, id, &2u32, max - step + 1);
    ctx.client.get(&2);
    ctx.client.put(&2, &22);
    ctx.client.touch(&2);
    assert_eq!(entry_ttl(&env, id, &2u32), max - step + 1);
    jump(&env, 1);
    ctx.client.get(&2);
    assert_eq!(entry_ttl(&env, id, &2u32), max);
}

#[test]
fn ct_ttl_common_06_reading_a_missing_entry_extends_nothing_and_does_not_fail() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    assert_eq!(ctx.client.get(&7), None);
    assert!(!has_entry(&env, &ctx.client.address, &7u32));
}

#[test]
fn ct_ttl_common_07_a_contract_extends_another_at_the_level_it_is_told() {
    let env = Env::default();
    let a = ttl_setup(&env);
    let b = setup(&env);
    let fresh = new_entry_ttl(&env);
    let after_operator = fresh + operator_step(&env);
    a.client.other_as(&b.client.address, &true);
    assert_eq!(
        shared_ttl(&env, &b.client.address),
        (after_operator, after_operator)
    );
    let after_user = after_operator + user_step(&env);
    a.client.other_as(&b.client.address, &false);
    assert_eq!(
        shared_ttl(&env, &b.client.address),
        (after_user, after_user)
    );
    // El que llama no se extiende.
    assert_eq!(shared_ttl(&env, &a.client.address), (fresh, fresh));
}

#[test]
fn ct_ttl_common_08_a_call_that_ends_in_error_extends_nothing() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let fresh = new_entry_ttl(&env);
    ctx.client.put_plain(&3, &30);
    assert_eq!(
        ctx.client.try_fail_after_bumping(&3),
        Err(Ok(Error::Failed))
    );
    assert_eq!(entry_ttl(&env, id, &3u32), fresh);
    assert_eq!(shared_ttl(&env, id), (fresh, fresh));
}

#[test]
fn ct_ttl_common_09_an_archived_entry_comes_back_with_the_minimum_when_a_call_touches_it() {
    let env = Env::default();
    let ctx = ttl_setup(&env);
    let id = &ctx.client.address;
    let fresh = new_entry_ttl(&env);
    ctx.client.put_plain(&4, &40);
    ctx.client.to_max();
    // La entrada se archiva; la instancia y el Wasm siguen vivos.
    jump(&env, fresh + 1);
    // Como en la red desde el Protocolo 23: la llamada que la toca la restaura con el mínimo,
    // y `get_entry` la sube después un paso.
    assert_eq!(ctx.client.get(&4), Some(40));
    assert_eq!(entry_ttl(&env, id, &4u32), fresh + operator_step(&env));
}

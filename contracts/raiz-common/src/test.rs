#![cfg(test)]

//! Tests de `raiz-common`, sobre un contrato de prueba que solo llama a sus funciones.
//!
//! Ninguno usa `mock_all_auths`: cada llamada lleva la autorización de una sola dirección, y
//! una llamada sin la autorización que el contrato pide falla como fallaría en la red.

extern crate std;

use crate::{
    admin, ensure_contract, init_roles, is_contract, operator, require_admin, require_operator,
    testutils::{account, sign, sign_nothing},
    NotAContract, OperatorIsAdmin, OperatorSet,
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

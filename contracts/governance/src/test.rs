#![cfg(test)]

//! Tests del contrato Governance.
//! Cubre: constructor, roles (admin, operador, admin de territorio y Treasury),
//! set_territory_admin, issue_credential (incluyendo que no se
//! emite dos veces al mismo Address), create_proposal, vote (1 voto por residente), tally con y sin
//! quórum, mark_executed solo por Treasury, list_active_proposals.
//!
//! Los tests de comportamiento simulan todas las autorizaciones (`mock_all_auths`). Los de
//! roles (`ct_role_…`) preparan el estado así y hacen la llamada que prueban con la
//! autorización de una sola dirección.

extern crate std;

use super::*;
use raiz_common::{
    testutils::{account, sign},
    OperatorSet,
};
use soroban_sdk::{
    testutils::{Address as _, BytesN as _, Events, Ledger},
    Address, BytesN, Env, Event as _, IntoVal, InvokeError, String, Symbol, Val,
};

const DAY: u64 = 86_400;

struct Ctx<'a> {
    client: GovernanceContractClient<'a>,
    admin: Address,
    operator: Address,
    /// Hace de Treasury: una dirección de contrato en la que no hay ningún contrato. El
    /// camino real, con el Treasury llamando, lo cubren los tests del Treasury.
    treasury: Address,
    /// Una dirección que todavía no es admin de ningún territorio: lo es de los que el
    /// test le asigne con `set_territory_admin`.
    territory_admin: Address,
    stranger: Address,
}

/// Registra el contrato con su constructor. No simula autorizaciones: cada test decide.
fn setup<'a>(env: &Env) -> Ctx<'a> {
    let admin = Address::generate(env);
    let operator = Address::generate(env);
    let treasury = Address::generate(env);
    let territory_admin = Address::generate(env);
    let stranger = Address::generate(env);

    let contract_id = env.register(GovernanceContract, (&admin, &operator, &treasury));
    let client = GovernanceContractClient::new(env, &contract_id);

    Ctx {
        client,
        admin,
        operator,
        treasury,
        territory_admin,
        stranger,
    }
}

fn territory_id(env: &Env) -> BytesN<32> {
    BytesN::random(env)
}

fn setup_territory_with_residents<'a>(
    env: &Env,
    ctx: &Ctx<'a>,
    n: u32,
) -> (BytesN<32>, Address, std::vec::Vec<Address>) {
    let bid = territory_id(env);
    let territory_admin = Address::generate(env);
    ctx.client.set_territory_admin(&bid, &territory_admin);

    let mut residents = std::vec::Vec::new();
    for _ in 0..n {
        let r = Address::generate(env);
        ctx.client.issue_credential(&territory_admin, &r, &bid);
        residents.push(r);
    }
    (bid, territory_admin, residents)
}

/// Deja una propuesta aprobada: cerrada, con quórum y mayoría, y ya contada.
fn passed_proposal<'a>(env: &Env, ctx: &Ctx<'a>) -> u64 {
    let (bid, _admin, residents) = setup_territory_with_residents(env, ctx, 10);
    let recipient = Address::generate(env);
    let id = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(env, "x"),
        &1i128,
        &recipient,
        &3u32,
    );
    for r in &residents[0..4] {
        ctx.client.vote(r, &id, &true);
    }
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_eq!(ctx.client.tally(&id), ProposalStatus::Passed);
    id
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
        GovernanceConfig {
            admin: ctx.admin.clone(),
            operator: ctx.operator.clone(),
            treasury: ctx.treasury.clone(),
        }
    );
}

#[test]
#[should_panic(expected = "Error(Contract, #211)")] // InvalidOperator
fn ct_ctor_02_rejects_an_operator_that_is_the_admin() {
    let env = Env::default();
    let admin = Address::generate(&env);
    let treasury = Address::generate(&env);
    env.register(GovernanceContract, (&admin, &admin, &treasury));
}

#[test]
#[should_panic(expected = "Error(Contract, #212)")] // NotAContract
fn ct_ctor_03_rejects_a_treasury_that_is_not_a_contract() {
    let env = Env::default();
    let admin = Address::generate(&env);
    let operator = Address::generate(&env);
    env.register(GovernanceContract, (&admin, &operator, &account(&env, 1)));
}

#[test]
fn ct_ctor_03_admin_and_operator_can_be_accounts() {
    let env = Env::default();
    let admin = account(&env, 1);
    let operator = account(&env, 2);
    let treasury = Address::generate(&env);
    let id = env.register(GovernanceContract, (&admin, &operator, &treasury));
    let config = GovernanceContractClient::new(&env, &id).config();
    assert_eq!((config.admin, config.operator), (admin, operator));
}

#[test]
fn ct_ctor_04_there_is_no_initialize() {
    let env = Env::default();
    // Con todas las autorizaciones simuladas: si la función existiera, la llamada llegaría.
    env.mock_all_auths();
    let ctx = setup(&env);
    // Control: así se llama a una función que sí existe.
    let config = env.try_invoke_contract::<GovernanceConfig, Error>(
        &ctx.client.address,
        &Symbol::new(&env, "config"),
        ().into_val(&env),
    );
    assert_eq!(config, Ok(Ok(ctx.client.config())));

    // Los argumentos de v1. Con el contrato de v1 esta llamada llega a su función.
    let initialize = env.try_invoke_contract::<Val, Error>(
        &ctx.client.address,
        &Symbol::new(&env, "initialize"),
        (&ctx.stranger, &ctx.stranger).into_val(&env),
    );
    assert_eq!(initialize.unwrap_err(), Err(InvokeError::Abort));
    assert_eq!(ctx.client.config().admin, ctx.admin);
    assert_eq!(ctx.client.config().treasury, ctx.treasury);
}

// ─────────────────────────────────────────────────────────────────────────────
// Roles
// ─────────────────────────────────────────────────────────────────────────────

#[derive(Clone, Copy, Debug, PartialEq)]
enum Who {
    Admin,
    Operator,
    TerritoryAdmin,
    Treasury,
    Stranger,
}

const EVERYONE: [Who; 5] = [
    Who::Admin,
    Who::Operator,
    Who::TerritoryAdmin,
    Who::Treasury,
    Who::Stranger,
];

fn address_of(ctx: &Ctx, who: Who) -> Address {
    match who {
        Who::Admin => ctx.admin.clone(),
        Who::Operator => ctx.operator.clone(),
        Who::TerritoryAdmin => ctx.territory_admin.clone(),
        Who::Treasury => ctx.treasury.clone(),
        Who::Stranger => ctx.stranger.clone(),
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
    attempt: impl Fn(&Env, &Ctx, &Address) -> Attempt,
) {
    for who in EVERYONE {
        let env = Env::default();
        let ctx = setup(&env);
        let result = attempt(&env, &ctx, &address_of(&ctx, who));
        if allowed.contains(&who) {
            assert_eq!(result, Ok(()), "{who:?} tiene que poder");
        } else {
            assert_eq!(result, Err(denied), "{who:?} no puede");
        }
    }
}

#[test]
fn ct_role_01_only_the_admin_sets_the_operator() {
    assert_only(&[Who::Admin], NO_AUTH, |env, ctx, signer| {
        let new_operator = Address::generate(env);
        sign(
            env,
            signer,
            &ctx.client.address,
            "set_operator",
            (&new_operator,).into_val(env),
        );
        let result = ctx.client.try_set_operator(&new_operator);
        let expected = if result.is_ok() {
            &new_operator
        } else {
            &ctx.operator
        };
        assert_eq!(&ctx.client.config().operator, expected);
        result.map(|r| r.unwrap())
    });
}

#[test]
fn ct_role_01_only_the_admin_names_a_territory_admin() {
    assert_only(&[Who::Admin], NO_AUTH, |env, ctx, signer| {
        let bid = territory_id(env);
        sign(
            env,
            signer,
            &ctx.client.address,
            "set_territory_admin",
            (&bid, &ctx.territory_admin).into_val(env),
        );
        let result = ctx
            .client
            .try_set_territory_admin(&bid, &ctx.territory_admin);

        // Lo que cambia nombrar un admin de territorio: quién emite ahí.
        env.mock_all_auths();
        let resident = Address::generate(env);
        let by_territory_admin =
            ctx.client
                .try_issue_credential(&ctx.territory_admin, &resident, &bid);
        assert_eq!(by_territory_admin.is_ok(), result.is_ok());
        result.map(|r| r.unwrap())
    });
}

#[test]
fn ct_role_01_without_a_territory_admin_only_the_operator_issues() {
    // Aquí quien llama se nombra a sí mismo en `issuer`: a quien no es la autoridad emisora
    // lo rechaza el contrato, con su error.
    assert_only(
        &[Who::Operator],
        Ok(Error::Unauthorized),
        |env, ctx, signer| {
            let bid = territory_id(env);
            let resident = Address::generate(env);
            sign(
                env,
                signer,
                &ctx.client.address,
                "issue_credential",
                (signer, &resident, &bid).into_val(env),
            );
            let result = ctx.client.try_issue_credential(signer, &resident, &bid);
            let expected = if result.is_ok() { 1 } else { 0 };
            assert_eq!(ctx.client.get_census(&bid), expected);
            result.map(|r| r.unwrap())
        },
    );
}

#[test]
fn ct_role_01_with_a_territory_admin_only_that_admin_issues() {
    // El operador deja de emitir en un territorio que tiene admin propio.
    assert_only(
        &[Who::TerritoryAdmin],
        Ok(Error::Unauthorized),
        |env, ctx, signer| {
            let bid = territory_id(env);
            env.mock_all_auths();
            ctx.client.set_territory_admin(&bid, &ctx.territory_admin);
            let resident = Address::generate(env);
            sign(
                env,
                signer,
                &ctx.client.address,
                "issue_credential",
                (signer, &resident, &bid).into_val(env),
            );
            let result = ctx.client.try_issue_credential(signer, &resident, &bid);
            let expected = if result.is_ok() { 1 } else { 0 };
            assert_eq!(ctx.client.get_census(&bid), expected);
            result.map(|r| r.unwrap())
        },
    );
}

#[test]
fn ct_role_01_only_the_treasury_marks_a_proposal_executed() {
    assert_only(&[Who::Treasury], NO_AUTH, |env, ctx, signer| {
        env.mock_all_auths();
        let id = passed_proposal(env, ctx);
        sign(
            env,
            signer,
            &ctx.client.address,
            "mark_executed",
            (id,).into_val(env),
        );
        let result = ctx.client.try_mark_executed(&id);
        let expected = if result.is_ok() {
            ProposalStatus::Executed
        } else {
            ProposalStatus::Passed
        };
        assert_eq!(ctx.client.get_proposal(&id).status, expected);
        result.map(|r| r.unwrap())
    });
}

#[test]
fn ct_role_02_naming_the_issuing_authority_does_not_lend_its_role() {
    let env = Env::default();
    let ctx = setup(&env);
    let open = territory_id(&env);
    let own = territory_id(&env);
    env.mock_all_auths();
    ctx.client.set_territory_admin(&own, &ctx.territory_admin);

    // Firma un extraño, pero dice que quien emite es la autoridad de cada territorio.
    let resident = Address::generate(&env);
    for (bid, authority) in [(&open, &ctx.operator), (&own, &ctx.territory_admin)] {
        sign(
            &env,
            &ctx.stranger,
            &ctx.client.address,
            "issue_credential",
            (authority, &resident, bid).into_val(&env),
        );
        assert_eq!(
            ctx.client.try_issue_credential(authority, &resident, bid),
            Err(NO_AUTH)
        );
        assert_eq!(ctx.client.get_census(bid), 0);
    }
}

#[test]
fn ct_role_02_a_territory_admin_issues_only_in_their_territory() {
    let env = Env::default();
    let ctx = setup(&env);
    let own = territory_id(&env);
    let open = territory_id(&env);
    let other = territory_id(&env);
    let other_admin = Address::generate(&env);
    env.mock_all_auths();
    ctx.client.set_territory_admin(&own, &ctx.territory_admin);
    ctx.client.set_territory_admin(&other, &other_admin);

    let resident = Address::generate(&env);
    // Ni en un territorio sin admin (ahí emite el operador) ni en el de otro admin.
    for bid in [&open, &other] {
        sign(
            &env,
            &ctx.territory_admin,
            &ctx.client.address,
            "issue_credential",
            (&ctx.territory_admin, &resident, bid).into_val(&env),
        );
        assert_eq!(
            ctx.client
                .try_issue_credential(&ctx.territory_admin, &resident, bid),
            Err(Ok(Error::Unauthorized))
        );
        assert_eq!(ctx.client.get_census(bid), 0);
    }
    sign(
        &env,
        &ctx.territory_admin,
        &ctx.client.address,
        "issue_credential",
        (&ctx.territory_admin, &resident, &own).into_val(&env),
    );
    ctx.client
        .issue_credential(&ctx.territory_admin, &resident, &own);
    assert_eq!(ctx.client.get_census(&own), 1);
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

    // El operador anterior ya no emite credenciales; el nuevo sí.
    let bid = territory_id(&env);
    let resident = Address::generate(&env);
    for (issuer, passes) in [(&ctx.operator, false), (&new_operator, true)] {
        sign(
            &env,
            issuer,
            &ctx.client.address,
            "issue_credential",
            (issuer, &resident, &bid).into_val(&env),
        );
        let result = ctx.client.try_issue_credential(issuer, &resident, &bid);
        if passes {
            assert_eq!(result, Ok(Ok(())));
        } else {
            assert_eq!(result, Err(Ok(Error::Unauthorized)));
        }
    }
    assert_eq!(ctx.client.get_census(&bid), 1);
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
fn ct_err_01_error_numbers_are_in_the_200_series() {
    let numbers = [
        (Error::Unauthorized, 201),
        (Error::AlreadyResident, 202),
        (Error::NotAResident, 203),
        (Error::ProposalNotFound, 205),
        (Error::InvalidDuration, 206),
        (Error::InvalidAmount, 207),
        (Error::AlreadyVoted, 208),
        (Error::ProposalClosed, 209),
        (Error::ProposalNotActive, 210),
        (Error::InvalidOperator, 211),
        (Error::NotAContract, 212),
    ];
    for (error, number) in numbers {
        assert_eq!(error as u32, number, "{error:?}");
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Admin de territorio
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_set_territory_admin_starts_the_census_at_zero() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let bid = territory_id(&env);
    let territory_admin = Address::generate(&env);
    ctx.client.set_territory_admin(&bid, &territory_admin);
    // Contador de residentes inicia en 0
    assert_eq!(ctx.client.get_census(&bid), 0);
}

#[test]
fn test_set_territory_admin_keeps_the_census_the_operator_started() {
    // El operador emite mientras el territorio no tiene admin propio. Nombrarlo después no
    // pone el censo a cero, y quien emite a partir de ahí sigue la cuenta.
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let bid = territory_id(&env);
    for _ in 0..2 {
        let resident = Address::generate(&env);
        ctx.client.issue_credential(&ctx.operator, &resident, &bid);
    }
    assert_eq!(ctx.client.get_census(&bid), 2);

    ctx.client.set_territory_admin(&bid, &ctx.territory_admin);
    assert_eq!(ctx.client.get_census(&bid), 2);

    let resident = Address::generate(&env);
    ctx.client
        .issue_credential(&ctx.territory_admin, &resident, &bid);
    assert_eq!(ctx.client.get_census(&bid), 3);
}

// ─────────────────────────────────────────────────────────────────────────────
// issue_credential — una credencial por dirección
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_issue_credential_ok() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 1);

    let token = ctx.client.get_credential(&residents[0]);
    assert_eq!(token.resident, residents[0]);
    assert_eq!(token.territory_id, bid);
    assert_eq!(ctx.client.get_census(&bid), 1);
}

#[test]
fn test_issue_credential_no_reissue() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 1);

    // Una segunda emisión al MISMO address debe fallar (1 residente = 1 voto).
    let result = ctx
        .client
        .try_issue_credential(&territory_admin, &residents[0], &bid);
    assert!(result.is_err());
}

#[test]
fn test_issue_credential_rejects_wrong_admin() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let bid = territory_id(&env);
    let territory_admin = Address::generate(&env);
    ctx.client.set_territory_admin(&bid, &territory_admin);

    // Otro address que NO es el admin del territorio intenta emitir.
    let attacker = Address::generate(&env);
    let resident = Address::generate(&env);
    let result = ctx.client.try_issue_credential(&attacker, &resident, &bid);
    assert_eq!(result, Err(Ok(Error::Unauthorized)));
}

// ─────────────────────────────────────────────────────────────────────────────
// create_proposal
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_create_proposal_by_resident() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 1);

    let recipient = Address::generate(&env);
    let id = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "Pintura para la plaza"),
        &10_000_000i128,
        &recipient,
        &7u32,
    );
    assert_eq!(id, 0);

    let p = ctx.client.get_proposal(&id);
    assert_eq!(p.proposer, residents[0]);
    assert_eq!(p.amount, 10_000_000);
    assert_eq!(p.status, ProposalStatus::Active);
}

#[test]
fn test_create_proposal_non_resident_rejected() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, _residents) = setup_territory_with_residents(&env, &ctx, 1);

    let outsider = Address::generate(&env);
    let recipient = Address::generate(&env);
    let result = ctx.client.try_create_proposal(
        &outsider,
        &bid,
        &String::from_str(&env, "Intento"),
        &10_000_000i128,
        &recipient,
        &7u32,
    );
    assert!(result.is_err());
}

#[test]
fn test_create_proposal_invalid_duration() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 1);
    let recipient = Address::generate(&env);

    // 2 días < mínimo (3)
    let r1 = ctx.client.try_create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &2u32,
    );
    assert!(r1.is_err());

    // 15 días > máximo (14)
    let r2 = ctx.client.try_create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &15u32,
    );
    assert!(r2.is_err());
}

// ─────────────────────────────────────────────────────────────────────────────
// vote
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_vote_increments_counters() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 3);
    let recipient = Address::generate(&env);
    let id = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &7u32,
    );

    ctx.client.vote(&residents[0], &id, &true);
    ctx.client.vote(&residents[1], &id, &true);
    ctx.client.vote(&residents[2], &id, &false);

    let p = ctx.client.get_proposal(&id);
    assert_eq!(p.votes_for, 2);
    assert_eq!(p.votes_against, 1);
}

#[test]
fn test_no_double_vote() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 1);
    let recipient = Address::generate(&env);
    let id = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &7u32,
    );

    ctx.client.vote(&residents[0], &id, &true);
    let result = ctx.client.try_vote(&residents[0], &id, &false);
    assert!(result.is_err());
}

#[test]
fn test_vote_rejects_non_resident() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 1);
    let recipient = Address::generate(&env);
    let id = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &7u32,
    );

    let outsider = Address::generate(&env);
    let result = ctx.client.try_vote(&outsider, &id, &true);
    assert!(result.is_err());
}

#[test]
fn test_vote_after_close_rejected() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 1);
    let recipient = Address::generate(&env);
    let id = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &3u32,
    );

    // Adelanta el ledger 4 días (más allá del cierre de 3 días)
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    let result = ctx.client.try_vote(&residents[0], &id, &true);
    assert!(result.is_err());
}

// ─────────────────────────────────────────────────────────────────────────────
// tally
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_tally_passes_with_quorum_and_majority() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    // 10 residentes — quórum 30% = necesita ≥ 3 votos.
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let recipient = Address::generate(&env);
    let id = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &3u32,
    );

    // 3 votos a favor, 1 en contra → quórum 4/10 = 40% ≥ 30%, mayoría a favor.
    ctx.client.vote(&residents[0], &id, &true);
    ctx.client.vote(&residents[1], &id, &true);
    ctx.client.vote(&residents[2], &id, &true);
    ctx.client.vote(&residents[3], &id, &false);

    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    let status = ctx.client.tally(&id);
    assert_eq!(status, ProposalStatus::Passed);
}

#[test]
fn test_tally_rejects_without_quorum() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    // 10 residentes — quórum 30% = necesita ≥ 3 votos.
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let recipient = Address::generate(&env);
    let id = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &3u32,
    );

    // Solo 2 votos → 2/10 = 20% < 30%. Sin quórum.
    ctx.client.vote(&residents[0], &id, &true);
    ctx.client.vote(&residents[1], &id, &true);

    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    let status = ctx.client.tally(&id);
    assert_eq!(status, ProposalStatus::Rejected);
}

#[test]
fn test_tally_rejects_with_quorum_but_majority_against() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let recipient = Address::generate(&env);
    let id = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &3u32,
    );

    // Quórum cumplido (4/10 = 40%) pero mayoría en contra.
    ctx.client.vote(&residents[0], &id, &false);
    ctx.client.vote(&residents[1], &id, &false);
    ctx.client.vote(&residents[2], &id, &false);
    ctx.client.vote(&residents[3], &id, &true);

    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    let status = ctx.client.tally(&id);
    assert_eq!(status, ProposalStatus::Rejected);
}

#[test]
fn test_tally_before_close_returns_active() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 5);
    let recipient = Address::generate(&env);
    let id = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &7u32,
    );
    ctx.client.vote(&residents[0], &id, &true);

    // Antes del cierre → Active, sin modificar la propuesta.
    let status = ctx.client.tally(&id);
    assert_eq!(status, ProposalStatus::Active);

    let p = ctx.client.get_proposal(&id);
    assert_eq!(p.status, ProposalStatus::Active);
}

#[test]
fn test_tally_is_idempotent() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let recipient = Address::generate(&env);
    let id = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &3u32,
    );
    for r in &residents[0..4] {
        ctx.client.vote(r, &id, &true);
    }

    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    let s1 = ctx.client.tally(&id);
    let s2 = ctx.client.tally(&id);
    assert_eq!(s1, s2);
    assert_eq!(s1, ProposalStatus::Passed);
}

// ─────────────────────────────────────────────────────────────────────────────
// mark_executed
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_mark_executed_marks_a_passed_proposal() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let id = passed_proposal(&env, &ctx);

    ctx.client.mark_executed(&id);
    let p = ctx.client.get_proposal(&id);
    assert_eq!(p.status, ProposalStatus::Executed);
}

#[test]
fn test_mark_executed_rejects_if_not_passed() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let recipient = Address::generate(&env);
    let id = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &3u32,
    );
    // Sin votos suficientes → Rejected tras tally
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    let s = ctx.client.tally(&id);
    assert_eq!(s, ProposalStatus::Rejected);

    let result = ctx.client.try_mark_executed(&id);
    assert_eq!(result, Err(Ok(Error::ProposalNotActive)));
}

// ─────────────────────────────────────────────────────────────────────────────
// list_active_proposals
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn test_list_active_proposals_excludes_closed() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let recipient = Address::generate(&env);

    let id_a = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "A"),
        &1i128,
        &recipient,
        &3u32,
    );
    let id_b = ctx.client.create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "B"),
        &1i128,
        &recipient,
        &7u32,
    );

    // Cierra A votando, adelantando el ledger y haciendo tally
    for r in &residents[0..4] {
        ctx.client.vote(r, &id_a, &true);
    }
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    ctx.client.tally(&id_a);

    // B aún es Active (cierra a 7 días, solo pasaron 4)
    let active = ctx.client.list_active_proposals(&bid);
    assert_eq!(active.len(), 1);
    assert_eq!(active.get(0).unwrap().id, id_b);
}

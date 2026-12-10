#![cfg(test)]

//! Tests del contrato Governance.
//! Cubre: constructor, roles (admin, operador, admin de territorio y Treasury),
//! set_territory_admin, issue_credential (incluyendo que no se
//! emite dos veces al mismo Address), revoke_credential y lo que cambia con ella (`ct_cred_…`:
//! quién revoca, qué queda después, el censo de cada propuesta y quién puede votarla),
//! create_proposal, vote (1 voto por residente), tally con y sin
//! quórum, mark_executed solo por Treasury, list_active_proposals y los eventos (`ct_evt_…`).
//!
//! Los tests de comportamiento simulan todas las autorizaciones (`mock_all_auths`). Los de
//! roles (`ct_role_…`) preparan el estado así y hacen la llamada que prueban con la
//! autorización de una sola dirección. Los de `ct_cred_01_…` no simulan ninguna: también el
//! montaje va firmado, llamada a llamada.

extern crate std;

use super::*;
use raiz_common::{
    testutils::{account, events_of, sign, sign_nothing, wire_event},
    OperatorSet,
};
use soroban_sdk::{
    testutils::{Address as _, BytesN as _, Events, Ledger},
    xdr::ScVal,
    Address, BytesN, Env, Event as _, IntoVal, InvokeError, Map, String, Symbol, Val,
};

const DAY: u64 = 86_400;

/// Una hora cualquiera (segundos unix, enero de 2027) para los tests que miran marcas de
/// tiempo: el entorno de test arranca en 0.
const T0: u64 = 1_800_000_000;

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

/// Crea en `territory` una propuesta de `days` días a nombre de `proposer`.
fn propose(env: &Env, ctx: &Ctx, proposer: &Address, territory: &BytesN<32>, days: u32) -> u64 {
    ctx.client.create_proposal(
        proposer,
        territory,
        &String::from_str(env, "x"),
        &1i128,
        &Address::generate(env),
        &days,
    )
}

/// Los votos a favor y en contra que lleva una propuesta.
fn votes(ctx: &Ctx, proposal_id: u64) -> (u32, u32) {
    let proposal = ctx.client.get_proposal(&proposal_id);
    (proposal.votes_for, proposal.votes_against)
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
        (Error::NotEligible, 204),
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

    // Una segunda emisión al MISMO address debe fallar (1 residente = 1 voto) mientras la
    // credencial exista. Después de revocarla sí se puede: CT-CRED-03.
    let result = ctx
        .client
        .try_issue_credential(&territory_admin, &residents[0], &bid);
    assert_eq!(result, Err(Ok(Error::AlreadyResident)));
    assert_eq!(ctx.client.get_census(&bid), 1);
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
// revoke_credential — quién revoca (CT-CRED-01)
// ─────────────────────────────────────────────────────────────────────────────
// Sin `mock_all_auths`: también el montaje va firmado, llamada a llamada.

/// `set_territory_admin` con la firma del admin del protocolo y ninguna más.
fn name_territory_admin(env: &Env, ctx: &Ctx, territory: &BytesN<32>, territory_admin: &Address) {
    sign(
        env,
        &ctx.admin,
        &ctx.client.address,
        "set_territory_admin",
        (territory, territory_admin).into_val(env),
    );
    ctx.client.set_territory_admin(territory, territory_admin);
}

/// `issue_credential` con la firma de `issuer` y ninguna más.
fn issue_signed(
    env: &Env,
    ctx: &Ctx,
    issuer: &Address,
    resident: &Address,
    territory: &BytesN<32>,
) {
    sign(
        env,
        issuer,
        &ctx.client.address,
        "issue_credential",
        (issuer, resident, territory).into_val(env),
    );
    ctx.client.issue_credential(issuer, resident, territory);
}

/// Intenta `revoke_credential(issuer, resident)` con la firma de `signer` y ninguna más.
fn revoke_signed_by(
    env: &Env,
    ctx: &Ctx,
    signer: &Address,
    issuer: &Address,
    resident: &Address,
) -> Attempt {
    sign(
        env,
        signer,
        &ctx.client.address,
        "revoke_credential",
        (issuer, resident).into_val(env),
    );
    ctx.client
        .try_revoke_credential(issuer, resident)
        .map(|r| r.unwrap())
}

/// Quién intenta revocar en CT-CRED-01.
#[derive(Clone, Copy, Debug, PartialEq)]
enum Revoker {
    /// El admin del protocolo.
    Admin,
    Operator,
    /// `ctx.territory_admin`: el admin del territorio de la credencial, cuando lo tiene.
    TerritoryAdmin,
    /// El admin de otro territorio.
    OtherTerritoryAdmin,
    /// El dueño de la credencial.
    Resident,
    /// Otro residente del mismo territorio.
    Neighbour,
    Treasury,
    Stranger,
}

const REVOKERS: [Revoker; 8] = [
    Revoker::Admin,
    Revoker::Operator,
    Revoker::TerritoryAdmin,
    Revoker::OtherTerritoryAdmin,
    Revoker::Resident,
    Revoker::Neighbour,
    Revoker::Treasury,
    Revoker::Stranger,
];

/// Sobre qué se intenta revocar: un territorio con dos residentes, y otro territorio con su
/// propio admin.
struct RevokeScene<'a> {
    ctx: Ctx<'a>,
    territory: BytesN<32>,
    resident: Address,
    neighbour: Address,
    other_territory_admin: Address,
}

impl RevokeScene<'_> {
    fn address_of(&self, who: Revoker) -> Address {
        match who {
            Revoker::Admin => self.ctx.admin.clone(),
            Revoker::Operator => self.ctx.operator.clone(),
            Revoker::TerritoryAdmin => self.ctx.territory_admin.clone(),
            Revoker::OtherTerritoryAdmin => self.other_territory_admin.clone(),
            Revoker::Resident => self.resident.clone(),
            Revoker::Neighbour => self.neighbour.clone(),
            Revoker::Treasury => self.ctx.treasury.clone(),
            Revoker::Stranger => self.ctx.stranger.clone(),
        }
    }

    fn resident_has_a_credential(&self) -> bool {
        self.ctx.client.try_get_credential(&self.resident).is_ok()
    }
}

/// Monta la escena. Con `own_admin`, el territorio tiene admin propio (`ctx.territory_admin`)
/// y es él quien emitió las credenciales; sin él, las emitió el operador.
fn revoke_scene<'a>(env: &Env, own_admin: bool) -> RevokeScene<'a> {
    let ctx = setup(env);
    let territory = territory_id(env);
    let issuer = if own_admin {
        name_territory_admin(env, &ctx, &territory, &ctx.territory_admin);
        ctx.territory_admin.clone()
    } else {
        ctx.operator.clone()
    };
    let other_territory_admin = Address::generate(env);
    name_territory_admin(env, &ctx, &territory_id(env), &other_territory_admin);

    let resident = Address::generate(env);
    let neighbour = Address::generate(env);
    issue_signed(env, &ctx, &issuer, &resident, &territory);
    issue_signed(env, &ctx, &issuer, &neighbour, &territory);
    RevokeScene {
        ctx,
        territory,
        resident,
        neighbour,
        other_territory_admin,
    }
}

#[test]
fn ct_cred_01_only_the_issuing_authority_revokes() {
    // (¿el territorio tiene admin propio?, quién firma y se nombra en `issuer`, ¿revoca?)
    let matrix = [
        (true, Revoker::TerritoryAdmin, true),
        (true, Revoker::Operator, false),
        (true, Revoker::Admin, false),
        (true, Revoker::OtherTerritoryAdmin, false),
        (true, Revoker::Resident, false),
        (true, Revoker::Neighbour, false),
        (true, Revoker::Treasury, false),
        (true, Revoker::Stranger, false),
        (false, Revoker::Operator, true),
        (false, Revoker::Admin, false),
        (false, Revoker::OtherTerritoryAdmin, false),
        (false, Revoker::Resident, false),
        (false, Revoker::Neighbour, false),
        (false, Revoker::Treasury, false),
        (false, Revoker::Stranger, false),
    ];
    for (own_admin, who, revokes) in matrix {
        let env = Env::default();
        let s = revoke_scene(&env, own_admin);
        let signer = s.address_of(who);
        let case = std::format!("admin propio: {own_admin}, firma {who:?}");

        let result = revoke_signed_by(&env, &s.ctx, &signer, &signer, &s.resident);

        if revokes {
            assert_eq!(result, Ok(()), "{case}");
            assert_eq!(
                s.ctx.client.try_get_credential(&s.resident).err(),
                Some(Ok(Error::NotAResident)),
                "{case}"
            );
            assert_eq!(s.ctx.client.get_census(&s.territory), 1, "{case}");
        } else {
            // A quien no es la autoridad emisora lo rechaza el contrato, con su error.
            assert_eq!(result, Err(Ok(Error::Unauthorized)), "{case}");
            assert!(s.resident_has_a_credential(), "{case}");
            assert_eq!(s.ctx.client.get_census(&s.territory), 2, "{case}");
        }
    }
}

#[test]
fn ct_cred_01_naming_the_issuing_authority_does_not_lend_its_role() {
    for (own_admin, authority) in [(true, Revoker::TerritoryAdmin), (false, Revoker::Operator)] {
        let env = Env::default();
        let s = revoke_scene(&env, own_admin);
        let authority = s.address_of(authority);
        let revoke = || s.ctx.client.try_revoke_credential(&authority, &s.resident);

        // Firma otro, pero en `issuer` pone a la autoridad emisora: lo corta el host.
        for who in REVOKERS {
            let signer = s.address_of(who);
            if signer == authority {
                continue;
            }
            assert_eq!(
                revoke_signed_by(&env, &s.ctx, &signer, &authority, &s.resident),
                Err(NO_AUTH),
                "admin propio: {own_admin}, firma {who:?}"
            );
        }

        // Sin ninguna firma, tampoco.
        sign_nothing(&env);
        assert_eq!(revoke(), Err(NO_AUTH));

        // Y la firma de la autoridad vale solo para lo que firmó: la de revocar a un residente
        // no revoca a otro, y la de emitir no revoca.
        sign(
            &env,
            &authority,
            &s.ctx.client.address,
            "revoke_credential",
            (&authority, &s.neighbour).into_val(&env),
        );
        assert_eq!(revoke(), Err(NO_AUTH));
        sign(
            &env,
            &authority,
            &s.ctx.client.address,
            "issue_credential",
            (&authority, &s.resident, &s.territory).into_val(&env),
        );
        assert_eq!(revoke(), Err(NO_AUTH));

        assert!(s.resident_has_a_credential());
        assert_eq!(s.ctx.client.get_census(&s.territory), 2);
    }
}

#[test]
fn ct_cred_01_the_authority_is_the_one_the_territory_has_when_revoking() {
    // El operador emite mientras el territorio no tiene admin propio. Desde que lo tiene, esa
    // credencial la revoca el admin del territorio y ya no el operador.
    let env = Env::default();
    let ctx = setup(&env);
    let territory = territory_id(&env);
    // Una cuenta (`G…`): quien pierde la credencial no firma nada.
    let resident = account(&env, 7);
    issue_signed(&env, &ctx, &ctx.operator, &resident, &territory);
    name_territory_admin(&env, &ctx, &territory, &ctx.territory_admin);

    assert_eq!(
        revoke_signed_by(&env, &ctx, &ctx.operator, &ctx.operator, &resident),
        Err(Ok(Error::Unauthorized))
    );
    assert_eq!(ctx.client.get_census(&territory), 1);

    assert_eq!(
        revoke_signed_by(
            &env,
            &ctx,
            &ctx.territory_admin,
            &ctx.territory_admin,
            &resident
        ),
        Ok(())
    );
    assert!(ctx.client.try_get_credential(&resident).is_err());
    assert_eq!(ctx.client.get_census(&territory), 0);
}

// ─────────────────────────────────────────────────────────────────────────────
// revoke_credential — qué queda después (CT-CRED-02 a 04 y 08)
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_cred_02_after_revoking_there_is_no_credential_and_the_census_drops_by_one() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (territory, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 3);
    let (elsewhere, _, _) = setup_territory_with_residents(&env, &ctx, 2);
    let open = propose(&env, &ctx, &residents[0], &territory, 7);
    let revoked = &residents[1];

    ctx.client.revoke_credential(&territory_admin, revoked);

    assert_eq!(
        ctx.client.try_get_credential(revoked).err(),
        Some(Ok(Error::NotAResident))
    );
    assert_eq!(ctx.client.get_census(&territory), 2);

    // La dirección no propone ni vota: ni en la propuesta que ya estaba abierta ni en una
    // que se cree después.
    assert_eq!(
        ctx.client.try_create_proposal(
            revoked,
            &territory,
            &String::from_str(&env, "x"),
            &1i128,
            &Address::generate(&env),
            &7u32,
        ),
        Err(Ok(Error::NotAResident))
    );
    let later = propose(&env, &ctx, &residents[0], &territory, 7);
    assert_eq!((open, later), (0, 1));
    for id in [open, later] {
        assert_eq!(
            ctx.client.try_vote(revoked, &id, &true),
            Err(Ok(Error::NotAResident))
        );
        assert_eq!(votes(&ctx, id), (0, 0));
    }

    // A los demás no les cambia nada, ni al otro territorio.
    assert_eq!(
        ctx.client.get_credential(&residents[2]).territory_id,
        territory
    );
    ctx.client.vote(&residents[2], &open, &true);
    assert_eq!(votes(&ctx, open), (1, 0));
    assert_eq!(ctx.client.get_census(&elsewhere), 2);
}

#[test]
fn ct_cred_03_recovering_is_issuing_again_to_the_same_address_or_to_another() {
    let env = Env::default();
    env.mock_all_auths();
    env.ledger().set_timestamp(T0);
    let ctx = setup(&env);
    let (territory, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 2);
    let resident = &residents[1];

    // A la misma dirección: la credencial es otra, con su propia fecha.
    ctx.client.revoke_credential(&territory_admin, resident);
    env.ledger().with_mut(|l| l.timestamp += DAY);
    ctx.client
        .issue_credential(&territory_admin, resident, &territory);
    let credential = ctx.client.get_credential(resident);
    assert_eq!(
        (
            credential.resident,
            credential.territory_id,
            credential.issued_at
        ),
        (resident.clone(), territory.clone(), T0 + DAY)
    );
    assert_eq!(ctx.client.get_census(&territory), 2);

    // A otra dirección, como quien perdió la wallet: aquí, una cuenta (`G…`).
    ctx.client.revoke_credential(&territory_admin, resident);
    let new_address = account(&env, 9);
    ctx.client
        .issue_credential(&territory_admin, &new_address, &territory);
    assert_eq!(
        ctx.client.try_get_credential(resident).err(),
        Some(Ok(Error::NotAResident))
    );
    assert_eq!(
        ctx.client.get_credential(&new_address).territory_id,
        territory
    );
    assert_eq!(ctx.client.get_census(&territory), 2);

    // La credencial nueva propone y vota en lo que se cree a partir de ahí.
    let id = propose(&env, &ctx, &new_address, &territory, 7);
    ctx.client.vote(&new_address, &id, &true);
    assert_eq!(votes(&ctx, id), (1, 0));
}

#[test]
fn ct_cred_04_votes_cast_by_a_revoked_credential_still_count() {
    // Diez residentes: el quórum (30 %) son tres votos. Se revoca a quien votó el último.
    //  - A favor: con su voto hay quórum justo (3 de 10); sin él no lo habría (2 de 10).
    //  - En contra: con su voto hay empate (2 a 2) y no pasa; sin él pasaría (2 a 1, y 3 de 10).
    let cases: [(&[bool], (u32, u32), ProposalStatus); 2] = [
        (&[true, true, true], (3, 0), ProposalStatus::Passed),
        (
            &[true, true, false, false],
            (2, 2),
            ProposalStatus::Rejected,
        ),
    ];
    for (ballots, counted, outcome) in cases {
        let env = Env::default();
        env.mock_all_auths();
        let ctx = setup(&env);
        let (territory, territory_admin, residents) =
            setup_territory_with_residents(&env, &ctx, 10);
        let id = propose(&env, &ctx, &residents[0], &territory, 3);
        for (resident, support) in residents.iter().zip(ballots) {
            ctx.client.vote(resident, &id, support);
        }

        ctx.client
            .revoke_credential(&territory_admin, &residents[ballots.len() - 1]);

        assert_eq!(votes(&ctx, id), counted);
        env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
        assert_eq!(ctx.client.tally(&id), outcome);
        assert_eq!(votes(&ctx, id), counted);
    }
}

#[test]
fn ct_cred_08_revoking_a_non_resident_is_an_error_and_keeps_the_census() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (own, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 2);
    // Un territorio sin admin propio, con un residente.
    let open = territory_id(&env);
    ctx.client
        .issue_credential(&ctx.operator, &Address::generate(&env), &open);
    let never_a_resident = Address::generate(&env);

    // Lo pida el admin de un territorio o el operador: no hay credencial que revocar.
    for issuer in [&territory_admin, &ctx.operator] {
        assert_eq!(
            ctx.client.try_revoke_credential(issuer, &never_a_resident),
            Err(Ok(Error::NotAResident))
        );
    }
    assert_eq!(ctx.client.get_census(&own), 2);
    assert_eq!(ctx.client.get_census(&open), 1);

    // Revocar dos veces: la segunda es el mismo error, y el censo bajó una sola vez.
    ctx.client
        .revoke_credential(&territory_admin, &residents[0]);
    assert_eq!(
        ctx.client
            .try_revoke_credential(&territory_admin, &residents[0]),
        Err(Ok(Error::NotAResident))
    );
    assert_eq!(ctx.client.get_census(&own), 1);
    assert_eq!(ctx.client.get_census(&open), 1);

    // El error es el mismo para cualquiera, y sin firma: sin credencial no se sabe de qué
    // territorio sería, y sin territorio no hay autoridad emisora que comprobar.
    sign_nothing(&env);
    assert_eq!(
        ctx.client
            .try_revoke_credential(&ctx.stranger, &never_a_resident),
        Err(Ok(Error::NotAResident))
    );
}

// ─────────────────────────────────────────────────────────────────────────────
// El censo de cada propuesta (CT-CRED-05)
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_cred_05_revoking_after_creation_does_not_raise_the_turnout() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (territory, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let id = propose(&env, &ctx, &residents[0], &territory, 3);
    assert_eq!(ctx.client.get_proposal(&id).census, 10);

    // Votan dos de diez: 20 %, sin quórum.
    ctx.client.vote(&residents[0], &id, &true);
    ctx.client.vote(&residents[1], &id, &true);
    // Se revoca a cuatro que no votaron. Sobre el censo vigente (6), esos dos votos serían el
    // 33 % y la propuesta pasaría.
    for resident in &residents[6..10] {
        ctx.client.revoke_credential(&territory_admin, resident);
    }
    assert_eq!(ctx.client.get_census(&territory), 6);
    assert_eq!(ctx.client.get_proposal(&id).census, 10);

    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_eq!(ctx.client.tally(&id), ProposalStatus::Rejected);

    // Una propuesta que se cree ahora sí nace con el censo de ahora.
    let later = propose(&env, &ctx, &residents[0], &territory, 3);
    assert_eq!(ctx.client.get_proposal(&later).census, 6);
}

#[test]
fn ct_cred_05_issuing_after_creation_does_not_lower_the_turnout() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (territory, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let id = propose(&env, &ctx, &residents[0], &territory, 3);
    assert_eq!(ctx.client.get_proposal(&id).census, 10);

    // Votan tres de diez: 30 %, el quórum justo.
    for resident in &residents[0..3] {
        ctx.client.vote(resident, &id, &true);
    }
    // Un segundo después se emiten cinco credenciales más (en el mismo ledger que la propuesta
    // es otro caso: ver `limit_creation_ledger_…`). Sobre el censo vigente (15), esos tres
    // votos serían el 20 % y la propuesta no pasaría.
    env.ledger().with_mut(|l| l.timestamp += 1);
    for _ in 0..5 {
        ctx.client
            .issue_credential(&territory_admin, &Address::generate(&env), &territory);
    }
    assert_eq!(ctx.client.get_census(&territory), 15);
    assert_eq!(ctx.client.get_proposal(&id).census, 10);

    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_eq!(ctx.client.tally(&id), ProposalStatus::Passed);

    // Una propuesta que se cree ahora sí nace con el censo de ahora.
    let later = propose(&env, &ctx, &residents[0], &territory, 3);
    assert_eq!(ctx.client.get_proposal(&later).census, 15);
}

// ─────────────────────────────────────────────────────────────────────────────
// Quién vota en cada propuesta (CT-CRED-06 y 07)
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn ct_cred_06_a_credential_issued_after_the_proposal_does_not_vote_in_it() {
    let env = Env::default();
    env.mock_all_auths();
    env.ledger().set_timestamp(T0);
    let ctx = setup(&env);
    let (territory, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 3);
    let before = propose(&env, &ctx, &residents[0], &territory, 7);

    // Un segundo después de crearse la propuesta llega un residente nuevo.
    env.ledger().with_mut(|l| l.timestamp += 1);
    let newcomer = Address::generate(&env);
    ctx.client
        .issue_credential(&territory_admin, &newcomer, &territory);

    for support in [true, false] {
        assert_eq!(
            ctx.client.try_vote(&newcomer, &before, &support),
            Err(Ok(Error::NotEligible))
        );
    }
    assert_eq!(votes(&ctx, before), (0, 0));

    // En las siguientes sí vota: en la que crea otro y en la que crea él mismo. Y cuenta en
    // el censo de las dos.
    let by_another = propose(&env, &ctx, &residents[0], &territory, 7);
    let by_the_newcomer = propose(&env, &ctx, &newcomer, &territory, 7);
    for id in [by_another, by_the_newcomer] {
        ctx.client.vote(&newcomer, &id, &true);
        assert_eq!(votes(&ctx, id), (1, 0));
        assert_eq!(ctx.client.get_proposal(&id).census, 4);
    }

    // Quien ya era residente vota en la primera como siempre.
    ctx.client.vote(&residents[1], &before, &true);
    assert_eq!(votes(&ctx, before), (1, 0));
    assert_eq!(ctx.client.get_proposal(&before).census, 3);
}

#[test]
fn ct_cred_06_a_credential_issued_in_the_creation_ledger_before_the_proposal_votes_in_it() {
    // La hora es la del ledger, en segundos: todas las transacciones de un ledger llevan la
    // misma. Una credencial emitida en ese ledger antes de crearse la propuesta cuenta en su
    // censo y vota en ella, como cualquier residente anterior. La que se emite después en ese
    // mismo ledger también vota: es el límite conocido (`limit_creation_ledger_…`).
    let env = Env::default();
    env.mock_all_auths();
    env.ledger().set_timestamp(T0);
    let ctx = setup(&env);
    let (territory, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 3);

    let just_before = Address::generate(&env);
    ctx.client
        .issue_credential(&territory_admin, &just_before, &territory);
    let id = propose(&env, &ctx, &residents[0], &territory, 7);

    let proposal = ctx.client.get_proposal(&id);
    assert_eq!(proposal.created_at, T0);
    assert_eq!(ctx.client.get_credential(&just_before).issued_at, T0);
    assert_eq!(proposal.census, 4);
    ctx.client.vote(&just_before, &id, &true);
    assert_eq!(votes(&ctx, id), (1, 0));
}

#[test]
fn ct_cred_06_vote_checks_the_proposal_and_the_territory_before_the_date() {
    // El orden de `vote`: que la propuesta exista, que esté activa y abierta, que quien vota
    // sea residente de su territorio, que su credencial no sea posterior y que no haya votado.
    // Aquí vota siempre una credencial posterior a la propuesta, y gana el error anterior.
    let env = Env::default();
    env.mock_all_auths();
    env.ledger().set_timestamp(T0);
    let ctx = setup(&env);
    let (territory, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let (elsewhere, elsewhere_admin, _) = setup_territory_with_residents(&env, &ctx, 1);
    let short = propose(&env, &ctx, &residents[0], &territory, 3);
    let long = propose(&env, &ctx, &residents[0], &territory, 14);
    for resident in &residents[0..3] {
        ctx.client.vote(resident, &short, &true);
    }

    env.ledger().with_mut(|l| l.timestamp += 3 * DAY);
    let newcomer = Address::generate(&env);
    ctx.client
        .issue_credential(&territory_admin, &newcomer, &territory);
    let outsider = Address::generate(&env);
    ctx.client
        .issue_credential(&elsewhere_admin, &outsider, &elsewhere);

    assert_eq!(
        ctx.client.try_vote(&newcomer, &99, &true),
        Err(Ok(Error::ProposalNotFound))
    );
    // Cerrada (pasaron sus tres días) y todavía sin contar.
    assert_eq!(
        ctx.client.try_vote(&newcomer, &short, &true),
        Err(Ok(Error::ProposalClosed))
    );
    // Ya contada.
    assert_eq!(ctx.client.tally(&short), ProposalStatus::Passed);
    assert_eq!(
        ctx.client.try_vote(&newcomer, &short, &true),
        Err(Ok(Error::ProposalNotActive))
    );
    // Abierta, pero de otro territorio.
    assert_eq!(
        ctx.client.try_vote(&outsider, &long, &true),
        Err(Ok(Error::NotAResident))
    );
    // Abierta y de su territorio: solo entonces decide la fecha de la credencial.
    assert_eq!(
        ctx.client.try_vote(&newcomer, &long, &true),
        Err(Ok(Error::NotEligible))
    );
    assert_eq!(votes(&ctx, long), (0, 0));
}

/// Un residente vota; una hora después se le revoca la credencial y se emite otra, a la misma
/// dirección o a una nueva. La credencial reemitida no vota en esa propuesta.
fn reissued_after_the_proposal_does_not_vote_again(to_the_same_address: bool) {
    let env = Env::default();
    env.mock_all_auths();
    env.ledger().set_timestamp(T0);
    let ctx = setup(&env);
    let (territory, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 3);
    let id = propose(&env, &ctx, &residents[0], &territory, 7);
    let voter = &residents[1];
    ctx.client.vote(voter, &id, &true);

    env.ledger().with_mut(|l| l.timestamp += 3_600);
    ctx.client.revoke_credential(&territory_admin, voter);
    let reissued_to = if to_the_same_address {
        voter.clone()
    } else {
        Address::generate(&env)
    };
    ctx.client
        .issue_credential(&territory_admin, &reissued_to, &territory);

    for support in [true, false] {
        assert_eq!(
            ctx.client.try_vote(&reissued_to, &id, &support),
            Err(Ok(Error::NotEligible))
        );
    }
    assert_eq!(votes(&ctx, id), (1, 0));
}

#[test]
fn ct_cred_07_reissuing_to_the_same_address_after_the_proposal_does_not_vote_again() {
    reissued_after_the_proposal_does_not_vote_again(true);
}

#[test]
fn ct_cred_07_reissuing_to_another_address_after_the_proposal_does_not_vote_again() {
    // Quien recupera una wallet perdida recibe la credencial en otra dirección: tampoco así
    // vota dos veces la misma persona.
    reissued_after_the_proposal_does_not_vote_again(false);
}

#[test]
fn ct_cred_07_reissuing_in_the_same_second_does_not_vote_again() {
    // Todo en el segundo en que se creó la propuesta: la credencial reemitida no es posterior
    // a ella, pero el voto de esa dirección sigue registrado.
    let env = Env::default();
    env.mock_all_auths();
    env.ledger().set_timestamp(T0);
    let ctx = setup(&env);
    let (territory, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 3);
    let id = propose(&env, &ctx, &residents[0], &territory, 7);
    let voter = &residents[1];
    ctx.client.vote(voter, &id, &true);

    ctx.client.revoke_credential(&territory_admin, voter);
    ctx.client
        .issue_credential(&territory_admin, voter, &territory);
    assert_eq!(
        ctx.client.get_credential(voter).issued_at,
        ctx.client.get_proposal(&id).created_at
    );

    for support in [true, false] {
        assert_eq!(
            ctx.client.try_vote(voter, &id, &support),
            Err(Ok(Error::AlreadyVoted))
        );
    }
    assert_eq!(votes(&ctx, id), (1, 0));
}

// ─────────────────────────────────────────────────────────────────────────────
// Límite conocido: el ledger en que se crea la propuesta (CT-CRED-06 y 07, parciales)
// ─────────────────────────────────────────────────────────────────────────────
//
// `vote` compara la hora de la credencial con la de la propuesta, y la hora del ledger va en
// segundos: todas las transacciones de un ledger llevan la misma, y en el ledger de la
// propuesta no se sabe qué fue antes. Ahí, y solo ahí, la autoridad emisora puede hacer votar
// a quien no estaba en el censo de la propuesta, y a la misma persona más de una vez. Estos
// tests lo dejan a la vista y no dicen que sea lo deseable: no llevan el prefijo `ct_cred_`
// porque fijan lo contrario de lo que piden CT-CRED-06 y 07.

#[test]
fn limit_creation_ledger_a_credential_issued_after_the_proposal_votes_in_it() {
    let env = Env::default();
    env.mock_all_auths();
    env.ledger().set_timestamp(T0);
    let ctx = setup(&env);
    let (territory, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 3);
    let id = propose(&env, &ctx, &residents[0], &territory, 7);
    let just_after = Address::generate(&env);
    ctx.client
        .issue_credential(&territory_admin, &just_after, &territory);

    assert_eq!(ctx.client.get_credential(&just_after).issued_at, T0);
    // No cuenta en el censo de la propuesta…
    assert_eq!(ctx.client.get_proposal(&id).census, 3);
    assert_eq!(ctx.client.get_census(&territory), 4);
    // …y aun así vota en ella.
    ctx.client.vote(&just_after, &id, &true);
    assert_eq!(votes(&ctx, id), (1, 0));
}

#[test]
fn limit_creation_ledger_new_credentials_pass_a_proposal_alone() {
    // Lo que puede hacer con eso la autoridad emisora: con un censo de 10, el quórum son tres
    // votos, y bastan tres credenciales emitidas en ese ledger.
    let env = Env::default();
    env.mock_all_auths();
    env.ledger().set_timestamp(T0);
    let ctx = setup(&env);
    let (territory, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let id = propose(&env, &ctx, &residents[0], &territory, 3);

    for _ in 0..3 {
        let newcomer = Address::generate(&env);
        ctx.client
            .issue_credential(&territory_admin, &newcomer, &territory);
        ctx.client.vote(&newcomer, &id, &true);
    }
    assert_eq!(votes(&ctx, id), (3, 0));
    assert_eq!(ctx.client.get_proposal(&id).census, 10);
    assert_eq!(ctx.client.get_census(&territory), 13);

    // No votó nadie de su censo, y pasa.
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_eq!(ctx.client.tally(&id), ProposalStatus::Passed);
}

#[test]
fn limit_creation_ledger_reissuing_to_another_address_votes_again() {
    // Si a quien votó se le revoca la credencial y se le emite otra en una dirección nueva
    // dentro de ese ledger, la credencial nueva no es posterior a la propuesta y su dirección
    // no ha votado: vota otra vez.
    let env = Env::default();
    env.mock_all_auths();
    env.ledger().set_timestamp(T0);
    let ctx = setup(&env);
    let (territory, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 3);
    let id = propose(&env, &ctx, &residents[0], &territory, 7);
    let voter = &residents[1];
    ctx.client.vote(voter, &id, &true);

    ctx.client.revoke_credential(&territory_admin, voter);
    let new_address = Address::generate(&env);
    ctx.client
        .issue_credential(&territory_admin, &new_address, &territory);

    ctx.client.vote(&new_address, &id, &true);
    assert_eq!(votes(&ctx, id), (2, 0));
    assert_eq!(ctx.client.get_proposal(&id).census, 3);

    // Un segundo después ya no: es el caso de CT-CRED-07.
    env.ledger().with_mut(|l| l.timestamp += 1);
    ctx.client.revoke_credential(&territory_admin, &new_address);
    let another = Address::generate(&env);
    ctx.client
        .issue_credential(&territory_admin, &another, &territory);
    assert_eq!(
        ctx.client.try_vote(&another, &id, &true),
        Err(Ok(Error::NotEligible))
    );
    assert_eq!(votes(&ctx, id), (2, 0));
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
    assert_eq!(p.census, 1);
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
    assert_eq!(result, Err(Ok(Error::NotAResident)));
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
    assert_eq!(r1, Err(Ok(Error::InvalidDuration)));

    // 15 días > máximo (14)
    let r2 = ctx.client.try_create_proposal(
        &residents[0],
        &bid,
        &String::from_str(&env, "x"),
        &1i128,
        &recipient,
        &15u32,
    );
    assert_eq!(r2, Err(Ok(Error::InvalidDuration)));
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
    assert_eq!(result, Err(Ok(Error::AlreadyVoted)));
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
    assert_eq!(result, Err(Ok(Error::NotAResident)));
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
    assert_eq!(result, Err(Ok(Error::ProposalClosed)));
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
fn test_tally_quorum_is_30_percent_and_not_less() {
    // 7 votos de un censo de 24 son el 29,2 %: no hay quórum. Con un quórum de entre el 21 y
    // el 29 % lo habría. El 30 % justo (3 de 10) pasa: lo fija ct_cred_05.
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 24);
    let id = propose(&env, &ctx, &residents[0], &bid, 3);
    for r in &residents[0..7] {
        ctx.client.vote(r, &id, &true);
    }
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_eq!(ctx.client.tally(&id), ProposalStatus::Rejected);
}

#[test]
fn test_tally_votes_against_count_for_the_quorum() {
    // 2 a favor y 1 en contra de un censo de 10: 3 votos, el 30 %. El quórum se alcanza
    // gracias al voto en contra, y la mayoría es a favor.
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (bid, _admin, residents) = setup_territory_with_residents(&env, &ctx, 10);
    let id = propose(&env, &ctx, &residents[0], &bid, 3);
    ctx.client.vote(&residents[0], &id, &true);
    ctx.client.vote(&residents[1], &id, &true);
    ctx.client.vote(&residents[2], &id, &false);
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_eq!(ctx.client.tally(&id), ProposalStatus::Passed);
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

// ─────────────────────────────────────────────────────────────────────────────
// Eventos
// ─────────────────────────────────────────────────────────────────────────────
// Cada test escribe a mano lo que tiene que viajar en cadena (sección 4.3 del plan): el
// nombre y los temas, y los datos en un mapa por nombre de campo. `events_of` devuelve lo
// que emitió la última llamada, así que se mira justo después de la llamada que se prueba.

#[test]
fn ct_evt_13_credential_issued_has_the_topics_and_data_of_section_4() {
    let env = Env::default();
    env.mock_all_auths();
    env.ledger().set_timestamp(T0);
    let ctx = setup(&env);
    let territory = territory_id(&env);
    let resident = Address::generate(&env);

    ctx.client
        .issue_credential(&ctx.operator, &resident, &territory);

    // Temas: el nombre, el territorio y el residente. Datos: cuándo se emitió.
    let mut data: Map<Symbol, Val> = Map::new(&env);
    data.set(Symbol::new(&env, "issued_at"), T0.into_val(&env));
    assert_eq!(
        events_of(&env, &ctx.client.address),
        std::vec![wire_event(
            &env,
            (
                Symbol::new(&env, "credential_issued"),
                territory.clone(),
                resident.clone()
            ),
            data,
        )]
    );

    // Una emisión rechazada no emite nada.
    assert_eq!(
        ctx.client
            .try_issue_credential(&ctx.operator, &resident, &territory),
        Err(Ok(Error::AlreadyResident))
    );
    assert_eq!(events_of(&env, &ctx.client.address), std::vec![]);
}

#[test]
fn ct_evt_14_credential_revoked_has_the_topics_and_data_of_section_4() {
    let env = Env::default();
    env.mock_all_auths();
    env.ledger().set_timestamp(T0);
    let ctx = setup(&env);
    let territory = territory_id(&env);
    let resident = Address::generate(&env);
    ctx.client
        .issue_credential(&ctx.operator, &resident, &territory);

    env.ledger().with_mut(|l| l.timestamp += 30 * DAY);
    ctx.client.revoke_credential(&ctx.operator, &resident);

    // Temas: el nombre, el territorio y el residente. Datos: cuándo se había emitido la
    // credencial que se borra, no cuándo se revoca.
    let mut data: Map<Symbol, Val> = Map::new(&env);
    data.set(Symbol::new(&env, "issued_at"), T0.into_val(&env));
    assert_eq!(
        events_of(&env, &ctx.client.address),
        std::vec![wire_event(
            &env,
            (
                Symbol::new(&env, "credential_revoked"),
                territory,
                resident.clone()
            ),
            data,
        )]
    );

    // Revocar a quien ya no tiene credencial no emite nada.
    assert_eq!(
        ctx.client.try_revoke_credential(&ctx.operator, &resident),
        Err(Ok(Error::NotAResident))
    );
    assert_eq!(events_of(&env, &ctx.client.address), std::vec![]);
}

#[test]
fn ct_evt_15_proposal_created_has_the_topics_and_data_of_section_4() {
    let env = Env::default();
    env.mock_all_auths();
    env.ledger().set_timestamp(T0);
    let ctx = setup(&env);
    let (territory, _admin, residents) = setup_territory_with_residents(&env, &ctx, 3);
    // Una propuesta antes, para que la que se mira no sea la número 0.
    propose(&env, &ctx, &residents[0], &territory, 7);
    let recipient = Address::generate(&env);

    let id = ctx.client.create_proposal(
        &residents[1],
        &territory,
        &String::from_str(&env, "Pintura para la plaza"),
        &25_000_000i128,
        &recipient,
        &5u32,
    );
    let emitted = events_of(&env, &ctx.client.address);
    assert_eq!(id, 1);

    // Temas: el nombre y el territorio. Datos: los seis campos, por nombre. La descripción
    // no viaja en el evento.
    let mut data: Map<Symbol, Val> = Map::new(&env);
    data.set(Symbol::new(&env, "proposal_id"), 1u64.into_val(&env));
    data.set(Symbol::new(&env, "proposer"), residents[1].into_val(&env));
    data.set(Symbol::new(&env, "amount"), 25_000_000i128.into_val(&env));
    data.set(Symbol::new(&env, "recipient"), recipient.into_val(&env));
    data.set(
        Symbol::new(&env, "closes_at"),
        (T0 + 5 * DAY).into_val(&env),
    );
    data.set(Symbol::new(&env, "census"), 3u32.into_val(&env));
    assert_eq!(
        emitted,
        std::vec![wire_event(
            &env,
            (Symbol::new(&env, "proposal_created"), territory.clone()),
            data,
        )]
    );

    // Una propuesta rechazada no emite nada.
    assert_eq!(
        ctx.client.try_create_proposal(
            &residents[1],
            &territory,
            &String::from_str(&env, "x"),
            &0i128,
            &recipient,
            &5u32,
        ),
        Err(Ok(Error::InvalidAmount))
    );
    assert_eq!(events_of(&env, &ctx.client.address), std::vec![]);
}

#[test]
fn ct_evt_16_vote_cast_has_the_topics_and_data_of_section_4() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (territory, _admin, residents) = setup_territory_with_residents(&env, &ctx, 3);
    propose(&env, &ctx, &residents[0], &territory, 7);
    let id = propose(&env, &ctx, &residents[0], &territory, 7);
    assert_eq!(id, 1);

    // Un voto a favor y otro en contra: temas, el nombre y el territorio; datos, la
    // propuesta, quién vota y qué vota.
    for (resident, support) in [(&residents[1], true), (&residents[2], false)] {
        ctx.client.vote(resident, &id, &support);

        let mut data: Map<Symbol, Val> = Map::new(&env);
        data.set(Symbol::new(&env, "proposal_id"), 1u64.into_val(&env));
        data.set(Symbol::new(&env, "resident"), resident.into_val(&env));
        data.set(Symbol::new(&env, "support"), support.into_val(&env));
        assert_eq!(
            events_of(&env, &ctx.client.address),
            std::vec![wire_event(
                &env,
                (Symbol::new(&env, "vote_cast"), territory.clone()),
                data,
            )]
        );
    }

    // Un voto rechazado no emite nada.
    assert_eq!(
        ctx.client.try_vote(&residents[1], &id, &false),
        Err(Ok(Error::AlreadyVoted))
    );
    assert_eq!(events_of(&env, &ctx.client.address), std::vec![]);
}

#[test]
fn ct_evt_17_proposal_tallied_has_the_topics_and_data_of_section_4() {
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let (territory, _admin, residents) = setup_territory_with_residents(&env, &ctx, 10);
    // La 0 no llega al quórum; la 1 pasa.
    let rejected = propose(&env, &ctx, &residents[0], &territory, 3);
    let passed = propose(&env, &ctx, &residents[0], &territory, 3);
    for resident in &residents[0..3] {
        ctx.client.vote(resident, &passed, &true);
    }

    // Contar una propuesta abierta devuelve `Active` y no emite nada.
    assert_eq!(ctx.client.tally(&passed), ProposalStatus::Active);
    assert_eq!(events_of(&env, &ctx.client.address), std::vec![]);

    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    for (id, status) in [(rejected, "Rejected"), (passed, "Passed")] {
        ctx.client.tally(&id);

        // Temas: el nombre y el territorio. Datos: la propuesta y el resultado, que viaja como
        // cualquier enumeración del contrato: una lista con el nombre de la variante.
        let mut data: Map<Symbol, Val> = Map::new(&env);
        data.set(Symbol::new(&env, "proposal_id"), id.into_val(&env));
        data.set(
            Symbol::new(&env, "status"),
            soroban_sdk::vec![&env, Symbol::new(&env, status)].into_val(&env),
        );
        assert_eq!(
            events_of(&env, &ctx.client.address),
            std::vec![wire_event(
                &env,
                (Symbol::new(&env, "proposal_tallied"), territory.clone()),
                data,
            )],
            "{status}"
        );

        // Contarla otra vez devuelve lo mismo y no vuelve a emitir.
        ctx.client.tally(&id);
        assert_eq!(
            events_of(&env, &ctx.client.address),
            std::vec![],
            "{status}"
        );
    }
    assert_eq!((rejected, passed), (0, 1));
}

#[test]
fn ct_evt_18_governance_emits_the_events_of_section_4_and_no_other() {
    // Qué emite cada función que cambia estado, por el nombre del evento (el tema 0).
    let env = Env::default();
    env.mock_all_auths();
    let ctx = setup(&env);
    let names = || -> std::vec::Vec<std::string::String> {
        events_of(&env, &ctx.client.address)
            .iter()
            .map(|(topics, _)| match &topics[0] {
                ScVal::Symbol(name) => name.to_utf8_string_lossy(),
                other => panic!("el tema 0 no es un símbolo: {other:?}"),
            })
            .collect()
    };
    const NOTHING: [&str; 0] = [];
    let territory = territory_id(&env);
    let resident = Address::generate(&env);

    ctx.client.set_operator(&Address::generate(&env));
    assert_eq!(names(), ["operator_set"]);
    // Nombrar al admin de un territorio no tiene evento en la sección 4.3.
    ctx.client
        .set_territory_admin(&territory, &ctx.territory_admin);
    assert_eq!(names(), NOTHING);
    ctx.client
        .issue_credential(&ctx.territory_admin, &resident, &territory);
    assert_eq!(names(), ["credential_issued"]);
    let id = propose(&env, &ctx, &resident, &territory, 3);
    assert_eq!(names(), ["proposal_created"]);
    ctx.client.vote(&resident, &id, &true);
    assert_eq!(names(), ["vote_cast"]);
    env.ledger().with_mut(|l| l.timestamp += 4 * DAY);
    assert_eq!(ctx.client.tally(&id), ProposalStatus::Passed);
    assert_eq!(names(), ["proposal_tallied"]);
    // Marcarla ejecutada tampoco: la ejecución la anuncia el Treasury, con `execution_v2`.
    ctx.client.mark_executed(&id);
    assert_eq!(names(), NOTHING);
    ctx.client
        .revoke_credential(&ctx.territory_admin, &resident);
    assert_eq!(names(), ["credential_revoked"]);
}

// TTL (sección 7.2.7 del plan), en su propio archivo: `test/ttl.rs`.
mod ttl;

// Revisión adversarial del E2, en `test/adv.rs`: lo que comprobó y los límites conocidos que
// documentan docs/contracts/limits.md y roles.md. Si una corrección cambia uno de esos límites,
// su test cambia con ella.
mod adv;

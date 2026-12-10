//! Revisión adversarial del E2: roles y ejecución, con los cinco contratos de verdad.
//! Es parte de la suite: fija lo que la revisión comprobó y los límites conocidos que
//! documentan docs/contracts/limits.md y roles.md.

use super::*;

/// Avanza un ledger: `seconds` después y con el número siguiente.
fn next_ledger(env: &Env, seconds: u64) {
    env.ledger().with_mut(|l| {
        l.timestamp += seconds;
        l.sequence_number += 1;
    });
}

/// Un territorio sin admin propio (sus credenciales las emite el operador), con un comercio,
/// `residents` residentes y un fondo de 2 USDC. Devuelve el territorio, el comercio y los
/// residentes.
fn territory_without_admin(
    env: &Env,
    s: &Stack,
    residents: u32,
) -> (BytesN<32>, Address, std::vec::Vec<Address>) {
    let bid = territory_id(env);
    s.pool
        .register_territory(&bid, &String::from_str(env, "Sin admin"));
    let merchant = Address::generate(env);
    s.pool.register_merchant(
        &merchant,
        &bid,
        &String::from_str(env, "Cafe"),
        &Symbol::new(env, "cafe"),
        &0,
        &0,
        &BytesN::from_array(env, &[7u8; 32]),
    );
    let mut legit = std::vec::Vec::new();
    for _ in 0..residents {
        let resident = Address::generate(env);
        s.governance.issue_credential(&s.operator, &resident, &bid);
        legit.push(resident);
    }
    let payer = Address::generate(env);
    s.usdc_admin.mint(&payer, &10_000_000_000i128);
    assert_eq!(
        s.pool
            .pay_merchant(&payer, &merchant, &1_000_000_000i128, &true),
        20_000_000
    );
    (bid, merchant, legit)
}

// ─────────────────────────────────────────────────────────────────────────────
// D-26: "el admin lo corta con set_operator"
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn adv_role_rotating_the_operator_does_not_stop_a_vote_it_already_won() {
    let env = Env::default();
    let s = build_stack(&env);
    env.ledger().with_mut(|l| {
        l.timestamp = 1_800_000_000;
        l.sequence_number = 1_000;
    });
    let (bid, _, legit) = territory_without_admin(&env, &s, 10);
    let fund = s.pool.get_pool_balance(&bid);
    assert_eq!(fund, 20_000_000);

    // Un ledger después, la clave del operador (la del relayer) está en otras manos. Emite once
    // credenciales a direcciones suyas en el territorio sin admin.
    next_ledger(&env, 60);
    let attacker = Address::generate(&env);
    let sybils: std::vec::Vec<Address> = (0..11).map(|_| Address::generate(&env)).collect();
    for sybil in &sybils {
        s.governance.issue_credential(&s.operator, sybil, &bid);
    }
    assert_eq!(s.governance.get_census(&bid), 21);

    // Otro ledger después (fuera del ledger de creación: nada del hueco conocido): una
    // propuesta por todo el fondo para el atacante, de 3 días, y sus once votos. Los diez
    // residentes legítimos votan en contra.
    next_ledger(&env, 5);
    let id = s.governance.create_proposal(
        &sybils[0],
        &bid,
        &String::from_str(&env, "Mantenimiento"),
        &fund,
        &attacker,
        &3u32,
    );
    for sybil in &sybils {
        next_ledger(&env, 5);
        s.governance.vote(sybil, &id, &true);
    }
    for resident in &legit {
        next_ledger(&env, 5);
        s.governance.vote(resident, &id, &false);
    }

    // Una hora después el admin hace lo que dice D-26: rota el operador en Governance y en el
    // Pool, y el operador nuevo revoca las once credenciales.
    next_ledger(&env, 3_600);
    let new_operator = Address::generate(&env);
    s.governance.set_operator(&new_operator);
    s.pool.set_operator(&new_operator);
    for sybil in &sybils {
        s.governance.revoke_credential(&new_operator, sybil);
    }
    assert_eq!(s.governance.get_census(&bid), 10);
    // El operador anterior ya no emite.
    let late = Address::generate(&env);
    assert_eq!(
        s.governance
            .try_issue_credential(&s.operator, &late, &bid),
        Err(Ok(governance::Error::Unauthorized))
    );

    // Tres días después cualquiera ejecuta, y el fondo sale para el atacante.
    next_ledger(&env, 3 * DAY);
    let proposal = s.governance.get_proposal(&id);
    std::println!(
        "propuesta {id}: censo {}, a favor {}, en contra {}; censo vigente {}",
        proposal.census,
        proposal.votes_for,
        proposal.votes_against,
        s.governance.get_census(&bid)
    );
    let executed = s.treasury.try_execute_proposal(&id);
    std::println!(
        "ejecución: {executed:?}; saldo del atacante {}; fondo del territorio {}",
        s.usdc.balance(&attacker),
        s.pool.get_pool_balance(&bid)
    );
    assert_eq!(executed, Ok(Ok(())));
    assert_eq!(s.usdc.balance(&attacker), fund);
    assert_eq!(s.pool.get_pool_balance(&bid), 0);
}

// ─────────────────────────────────────────────────────────────────────────────
// Ejecución fuera de orden: una propuesta aprobada no caduca
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn adv_exec_a_passed_proposal_stays_executable_forever() {
    let env = Env::default();
    let s = build_stack(&env);
    env.ledger().with_mut(|l| {
        l.timestamp = 1_800_000_000;
        l.sequence_number = 1_000;
    });
    let (bid, merchant, residents) = territory_without_admin(&env, &s, 10);
    let early = Address::generate(&env);
    let later = Address::generate(&env);

    // P1 pide 3 USDC con un fondo de 2: se aprueba, pero no se puede ejecutar.
    next_ledger(&env, 5);
    let p1 = create_and_vote(&env, &s, &bid, &residents, &early, 30_000_000, 4, 0);
    // P2, creada después, pide 1,5 USDC y se aprueba.
    next_ledger(&env, 5);
    let p2 = create_and_vote(&env, &s, &bid, &residents, &later, 15_000_000, 4, 0);
    next_ledger(&env, 4 * DAY);
    // El Pool la rechaza con InvalidAmount (106): pide más de lo que hay. Al revertirse, tampoco
    // queda guardado el recuento: P1 sigue en estado Active.
    let first_try = s.treasury.try_execute_proposal(&p1);
    std::println!("P1 a los 4 días: {first_try:?}");
    assert!(first_try.is_err());
    s.treasury.execute_proposal(&p2);
    assert_eq!(s.usdc.balance(&later), 15_000_000);

    // Un año y medio después el fondo creció con pagos nuevos: P1 sigue aprobada (el recuento
    // de entonces da Passed) y cualquiera la ejecuta, sin que los residentes de ahora voten nada.
    next_ledger(&env, 540 * DAY);
    let payer = Address::generate(&env);
    s.usdc_admin.mint(&payer, &10_000_000_000i128);
    s.pool
        .pay_merchant(&payer, &merchant, &2_000_000_000i128, &true);
    std::println!(
        "estado de P1: {:?}; fondo: {}",
        s.governance.get_proposal(&p1).status,
        s.pool.get_pool_balance(&bid)
    );
    let late_try = s.treasury.try_execute_proposal(&p1);
    std::println!("P1 a los 544 días: {late_try:?}");
    assert_eq!(late_try, Ok(Ok(())));
    assert_eq!(s.usdc.balance(&early), 30_000_000);
}

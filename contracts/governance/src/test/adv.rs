//! Revisión adversarial del E2: credenciales y roles de Governance.
//! Es parte de la suite: fija lo que la revisión comprobó y los límites conocidos que
//! documentan docs/contracts/limits.md y roles.md.

use super::*;
use soroban_sdk::{
    testutils::EnvTestConfig,
    xdr::{self, WriteXdr},
    TryFromVal,
};

// ─────────────────────────────────────────────────────────────────────────────
// Admin de territorio que actúa fuera de su territorio
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn adv_role_a_territory_admin_takes_an_address_away_from_another_territory() {
    let env = Env::default();
    let ctx = setup(&env);
    let own = territory_id(&env);
    let other = territory_id(&env);
    let other_admin = Address::generate(&env);
    env.mock_all_auths();
    ctx.client.set_territory_admin(&own, &ctx.territory_admin);
    ctx.client.set_territory_admin(&other, &other_admin);
    // La dirección que el otro territorio va a inscribir.
    let wanted = Address::generate(&env);

    // El admin de `own` se adelanta y le emite una credencial en su territorio. Firma solo él:
    // a quien recibe la credencial no se le pide nada.
    sign(
        &env,
        &ctx.territory_admin,
        &ctx.client.address,
        "issue_credential",
        (&ctx.territory_admin, &wanted, &own).into_val(&env),
    );
    ctx.client
        .issue_credential(&ctx.territory_admin, &wanted, &own);

    // La autoridad de `other` ya no puede emitirle...
    sign(
        &env,
        &other_admin,
        &ctx.client.address,
        "issue_credential",
        (&other_admin, &wanted, &other).into_val(&env),
    );
    let issued = ctx.client.try_issue_credential(&other_admin, &wanted, &other);
    std::println!("emitir en el otro territorio: {issued:?}");
    assert_eq!(issued, Err(Ok(Error::AlreadyResident)));

    // ...ni revocar la credencial ajena para liberarla; tampoco el operador.
    for revoker in [&other_admin, &ctx.operator] {
        sign(
            &env,
            revoker,
            &ctx.client.address,
            "revoke_credential",
            (revoker, &wanted).into_val(&env),
        );
        let revoked = ctx.client.try_revoke_credential(revoker, &wanted);
        std::println!("revocar desde fuera: {revoked:?}");
        assert_eq!(revoked, Err(Ok(Error::Unauthorized)));
    }
    assert_eq!(ctx.client.get_census(&other), 0);
    assert_eq!(ctx.client.get_credential(&wanted).territory_id, own);
}

// ─────────────────────────────────────────────────────────────────────────────
// Cambio de operador que deja al anterior con poder
// ─────────────────────────────────────────────────────────────────────────────

#[test]
fn adv_role_rotating_the_operator_leaves_it_the_territories_it_administers() {
    let env = Env::default();
    let ctx = setup(&env);
    let bid = territory_id(&env);
    env.mock_all_auths();
    // El admin nombró a la cuenta del operador admin de un territorio (el seed de v1 hacía lo
    // mismo con el admin).
    ctx.client.set_territory_admin(&bid, &ctx.operator);

    // Rota el operador: firma solo el admin.
    let new_operator = Address::generate(&env);
    sign(
        &env,
        &ctx.admin,
        &ctx.client.address,
        "set_operator",
        (&new_operator,).into_val(&env),
    );
    ctx.client.set_operator(&new_operator);
    assert_eq!(ctx.client.config().operator, new_operator);

    // El operador anterior sigue emitiendo en ese territorio; el nuevo no.
    let resident = Address::generate(&env);
    sign(
        &env,
        &ctx.operator,
        &ctx.client.address,
        "issue_credential",
        (&ctx.operator, &resident, &bid).into_val(&env),
    );
    let by_old = ctx.client.try_issue_credential(&ctx.operator, &resident, &bid);
    std::println!("emite el operador anterior: {by_old:?}");
    assert_eq!(by_old, Ok(Ok(())));
    let another = Address::generate(&env);
    sign(
        &env,
        &new_operator,
        &ctx.client.address,
        "issue_credential",
        (&new_operator, &another, &bid).into_val(&env),
    );
    let by_new = ctx.client.try_issue_credential(&new_operator, &another, &bid);
    std::println!("emite el operador nuevo: {by_new:?}");
    assert_eq!(by_new, Err(Ok(Error::Unauthorized)));
    assert_eq!(ctx.client.get_census(&bid), 1);
}

// ─────────────────────────────────────────────────────────────────────────────
// Un residente llena el índice de propuestas de su territorio
// ─────────────────────────────────────────────────────────────────────────────

/// El mayor tamaño de una entrada de datos con los límites de mainnet del SDK.
const MAX_ENTRY: usize = 65_536;

/// Tamaño, como lo mide el host (la entrada de ledger entera en XDR), del índice
/// `TerritoryProposals` de un territorio.
fn index_entry_size(env: &Env, ctx: &Ctx, bid: &BytesN<32>) -> usize {
    let contract = xdr::ScAddress::try_from(&ctx.client.address).unwrap();
    let key_val: Val = DataKey::TerritoryProposals(bid.clone()).into_val(env);
    let key = ScVal::try_from_val(env, &key_val).unwrap();
    env.to_ledger_snapshot()
        .entries()
        .into_iter()
        .find_map(|(_, (entry, _))| match &entry.data {
            xdr::LedgerEntryData::ContractData(data)
                if data.contract == contract && data.key == key =>
            {
                Some(entry.to_xdr(xdr::Limits::none()).unwrap().len())
            }
            _ => None,
        })
        .unwrap()
}

/// Lo mismo que la prueba siguiente, en pequeño y en menos de un segundo: el índice mide 148 B
/// fijos y 12 B por propuesta, recontar y revocar no lo encogen, y por eso caben 5 449.
#[test]
fn adv_dos_the_proposal_index_grows_twelve_bytes_per_proposal_and_never_shrinks() {
    let env = Env::default();
    let ctx = setup(&env);
    env.mock_all_auths();
    env.ledger().with_mut(|l| l.timestamp = T0);
    let (bid, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 1);
    let spammer = &residents[0];
    let recipient = Address::generate(&env);
    let tiny = String::from_str(&env, "x");

    let mut ids = std::vec::Vec::new();
    let mut sizes = std::vec::Vec::new();
    for _ in 0..4 {
        ids.push(
            ctx.client
                .create_proposal(spammer, &bid, &tiny, &1i128, &recipient, &3u32),
        );
        sizes.push(index_entry_size(&env, &ctx, &bid));
    }
    let per_proposal = sizes[1] - sizes[0];
    let overhead = sizes[0] - per_proposal;
    std::println!("índice: {overhead} B fijos y {per_proposal} B por propuesta");
    assert_eq!((overhead, per_proposal), (148, 12));
    assert!(sizes.windows(2).all(|w| w[1] - w[0] == per_proposal));
    // La propuesta 5 450 ya no cabe en una entrada de 64 KiB.
    assert_eq!((MAX_ENTRY - overhead) / per_proposal, 5_449);

    // Cerrar y recontar todas, y revocar a quien las creó, no quitan nada del índice.
    env.ledger().with_mut(|l| l.timestamp += 15 * DAY);
    for id in &ids {
        ctx.client.tally(id);
    }
    ctx.client.revoke_credential(&territory_admin, spammer);
    assert_eq!(index_entry_size(&env, &ctx, &bid), sizes[3]);
}

/// La misma cuenta a escala real: 5 449 propuestas, y la siguiente falla. Tarda unos diez
/// minutos, así que no corre en cada push. A mano:
/// `cargo test -p governance adv_dos_one_resident -- --ignored`.
#[test]
#[ignore = "tarda unos diez minutos; la versión rápida es adv_dos_the_proposal_index_grows_twelve_bytes_per_proposal_and_never_shrinks"]
#[should_panic(expected = "contract data entry with key")]
fn adv_dos_one_resident_fills_the_proposal_index_of_a_territory() {
    // Miles de llamadas: sin guardar la foto del entorno al terminar.
    let env = Env::new_with_config(EnvTestConfig {
        capture_snapshot_at_drop: false,
    });
    let ctx = setup(&env);
    env.mock_all_auths();
    env.ledger().with_mut(|l| l.timestamp = T0);
    let (bid, territory_admin, residents) = setup_territory_with_residents(&env, &ctx, 2);
    let (spammer, honest) = (&residents[0], &residents[1]);
    let recipient = Address::generate(&env);
    let tiny = String::from_str(&env, "x");

    // Cada propuesta suma 12 bytes al índice, que no se poda nunca.
    ctx.client
        .create_proposal(spammer, &bid, &tiny, &1i128, &recipient, &3u32);
    let first = index_entry_size(&env, &ctx, &bid);
    ctx.client
        .create_proposal(spammer, &bid, &tiny, &1i128, &recipient, &3u32);
    let per_proposal = index_entry_size(&env, &ctx, &bid) - first;
    let overhead = first - per_proposal;
    std::println!("índice: {overhead} B fijos y {per_proposal} B por propuesta");

    // Un solo residente propone, siempre en el mismo territorio, hasta que la propuesta
    // siguiente ya no cabe en el índice.
    let mut created = 2usize;
    while overhead + per_proposal * (created + 1) <= MAX_ENTRY {
        ctx.client
            .create_proposal(spammer, &bid, &tiny, &1i128, &recipient, &3u32);
        created += 1;
    }
    let size = index_entry_size(&env, &ctx, &bid);
    std::println!(
        "propuestas del mismo residente: {created}; el índice mide {size} B (límite {MAX_ENTRY})"
    );
    assert_eq!(size, overhead + per_proposal * created);

    // Revocar al que lo llenó no lo vacía, y que todas cierren tampoco.
    ctx.client.revoke_credential(&territory_admin, spammer);
    env.ledger().with_mut(|l| l.timestamp += 15 * DAY);
    // La propuesta siguiente, de otro residente, ya no se puede crear.
    std::println!("propuesta de otro residente, con todas cerradas:");
    ctx.client
        .create_proposal(honest, &bid, &tiny, &1i128, &recipient, &3u32);
}

#[test]
#[should_panic(expected = "total footprint ledger entries")]
fn adv_dos_list_active_proposals_stops_answering_at_399_proposals() {
    let env = Env::new_with_config(EnvTestConfig {
        capture_snapshot_at_drop: false,
    });
    let ctx = setup(&env);
    env.mock_all_auths();
    env.ledger().with_mut(|l| l.timestamp = T0);
    let (bid, _, residents) = setup_territory_with_residents(&env, &ctx, 1);
    let recipient = Address::generate(&env);
    let tiny = String::from_str(&env, "x");
    for _ in 0..398 {
        ctx.client
            .create_proposal(&residents[0], &bid, &tiny, &1i128, &recipient, &3u32);
    }
    std::println!(
        "con 398 propuestas, list_active_proposals devuelve {}",
        ctx.client.list_active_proposals(&bid).len()
    );
    // Cerradas siguen en el índice y, mientras nadie las cuente, en estado Active: se leen
    // todas igual.
    env.ledger().with_mut(|l| l.timestamp += 15 * DAY);
    std::println!(
        "cerradas las 398, devuelve {}",
        ctx.client.list_active_proposals(&bid).len()
    );
    ctx.client
        .create_proposal(&residents[0], &bid, &tiny, &1i128, &recipient, &3u32);
    std::println!("con 399 propuestas (398 cerradas y una activa):");
    ctx.client.list_active_proposals(&bid);
}

/// El Wasm de Governance que se despliega: `target/wasm/governance.wasm`, el que compila
/// `bash scripts/test.sh` con `stellar contract build`.
fn deployed_wasm() -> std::vec::Vec<u8> {
    let path = std::path::Path::new(env!("CARGO_MANIFEST_DIR"))
        .join("../target/wasm/governance.wasm");
    std::fs::read(&path).unwrap_or_else(|error| {
        panic!(
            "falta {} ({error}): desde contracts/, bash scripts/test.sh lo compila",
            path.display()
        )
    })
}

/// Del pánico del host, el límite de mainnet que cortó la llamada (o su primer renglón).
fn limit_message(panic: std::boxed::Box<dyn std::any::Any + Send>) -> std::string::String {
    let text = panic
        .downcast_ref::<std::string::String>()
        .cloned()
        .unwrap_or_default();
    match text.find("invocation resource limits are exceeded: ") {
        Some(start) => text[start..].split('"').next().unwrap_or_default().into(),
        None => text.lines().next().unwrap_or_default().into(),
    }
}

#[test]
fn adv_dos_on_the_deployed_wasm_list_active_proposals_stops_at_398_proposals() {
    let env = Env::new_with_config(EnvTestConfig {
        capture_snapshot_at_drop: false,
    });
    let (admin, operator, treasury) = (
        Address::generate(&env),
        Address::generate(&env),
        Address::generate(&env),
    );
    let contract_id = env.register(deployed_wasm().as_slice(), (&admin, &operator, &treasury));
    let ctx = Ctx {
        client: GovernanceContractClient::new(&env, &contract_id),
        admin,
        operator,
        treasury,
        territory_admin: Address::generate(&env),
        stranger: Address::generate(&env),
    };
    env.mock_all_auths();
    env.ledger().with_mut(|l| l.timestamp = T0);
    let (bid, _, residents) = setup_territory_with_residents(&env, &ctx, 1);
    let recipient = Address::generate(&env);
    let tiny = String::from_str(&env, "x");

    // Con el Wasm, la entrada de su código también cuenta en la huella de la lectura.
    let mut outcomes = std::vec::Vec::new();
    for n in 1..=399u32 {
        ctx.client
            .create_proposal(&residents[0], &bid, &tiny, &1i128, &recipient, &3u32);
        if ![300, 396, 397, 398, 399].contains(&n) {
            continue;
        }
        let listed = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            ctx.client.list_active_proposals(&bid).len()
        }));
        match listed {
            Ok(len) => {
                let used = env.cost_estimate().resources();
                std::println!(
                    "Wasm, {n} propuestas: devuelve {len}; huella {} entradas, {} instrucciones",
                    used.memory_read_entries + used.disk_read_entries + used.write_entries,
                    used.instructions
                );
                outcomes.push((n, true));
            }
            Err(panic) => {
                std::println!("Wasm, {n} propuestas: {}", limit_message(panic));
                outcomes.push((n, false));
                break;
            }
        }
    }
    assert_eq!(
        outcomes,
        std::vec![(300, true), (396, true), (397, true), (398, false)]
    );
}

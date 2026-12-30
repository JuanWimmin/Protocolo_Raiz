//! `open`, `status` y `config`.

use super::world::{Open, World, ABORTED, NOW, NO_BALANCE, PAYER_FUNDS, PAY_WINDOW, REDEEM_WINDOW};
use crate::{Error, KeyState, KeyStatus, PocketConfig, PocketState, PocketStatus};
use raiz_common::testutils::{events_of, wire_event};
use soroban_sdk::{
    testutils::{Address as _, Ledger as _},
    Address, BytesN, IntoVal, Map, Symbol, Val, Vec,
};

#[test]
fn open_locks_the_funds_and_status_shows_the_pocket() {
    let w = World::new();
    let open = w.args();

    let locked = w.open(&open).unwrap();
    let events = events_of(&w.env, &w.pocket);

    // Cinco sobres de hasta 26 USDC, cada uno con su aporte máximo de 0,52.
    assert_eq!(locked, 1_326_000_000);
    assert_eq!(w.balance(&w.payer), PAYER_FUNDS - locked);
    assert_eq!(w.balance(&w.pocket), locked);
    let unused = |public_key| KeyStatus {
        public_key,
        state: KeyState::Unused,
    };
    assert_eq!(
        w.client().status(&open.pocket_id),
        PocketStatus {
            state: PocketState::Open,
            asset: w.usdc.clone(),
            cap: 260_000_000,
            remaining: locked,
            valid_until: NOW + PAY_WINDOW,
            redeem_until: NOW + PAY_WINDOW + REDEEM_WINDOW,
            attestation_hash: open.attestation_hash.clone(),
            keys: Vec::from_iter(&w.env, open.public_keys.iter().map(unused)),
        }
    );

    // El evento, escrito a mano. No lleva la dirección de quien paga.
    let mut data: Map<Symbol, Val> = Map::new(&w.env);
    for (field, value) in [
        ("asset", w.usdc.to_val()),
        ("cap", open.cap.into_val(&w.env)),
        ("keys", 5u32.into_val(&w.env)),
        ("locked", locked.into_val(&w.env)),
        ("redeem_until", open.redeem_until.into_val(&w.env)),
        ("valid_until", open.valid_until.into_val(&w.env)),
    ] {
        data.set(Symbol::new(&w.env, field), value);
    }
    let topics = (Symbol::new(&w.env, "pocket_opened"), open.pocket_id);
    assert_eq!(events, [wire_event(&w.env, topics, data)]);
}

#[test]
fn open_needs_the_payers_signature_over_these_arguments() {
    let w = World::new();
    let open = w.args();
    let locked = 1_326_000_000;

    assert_eq!(w.call_open(&open), Err(ABORTED), "sin firma");
    let lower_cap = Open {
        cap: open.cap - 1,
        ..open.clone()
    };
    w.sign_open(&lower_cap, locked);
    assert_eq!(w.call_open(&open), Err(ABORTED), "firmó otro tope");
    let fewer_keys = Open {
        public_keys: w.keys(4),
        ..open.clone()
    };
    w.sign_open(&fewer_keys, locked);
    assert_eq!(w.call_open(&open), Err(ABORTED), "firmó otras llaves");
    w.sign_open(&open, locked - 1);
    assert_eq!(w.call_open(&open), Err(ABORTED), "firmó otro monto");
    assert_eq!(w.balance(&w.payer), PAYER_FUNDS);

    w.sign_open(&open, locked);
    assert_eq!(w.call_open(&open), Ok(locked));
}

#[test]
fn a_pocket_has_from_1_to_16_keys() {
    let w = World::new();
    let with = |count: usize| Open {
        pocket_id: BytesN::from_array(&w.env, &[count as u8; 32]),
        public_keys: w.keys(count),
        ..w.args()
    };
    assert_eq!(w.open(&with(0)), Err(Ok(Error::InvalidKeyCount)));
    assert_eq!(w.open(&with(1)), Ok(265_200_000));
    assert_eq!(w.open(&with(16)), Ok(16 * 265_200_000));
    let mut seventeen = w.args();
    seventeen.public_keys = w.keys(16);
    seventeen.public_keys.append(&w.keys(1));
    assert_eq!(w.open(&seventeen), Err(Ok(Error::InvalidKeyCount)));
}

#[test]
fn each_window_has_from_1_to_120960_ledgers() {
    let w = World::new();
    const MAX: u32 = 120_960;
    let invalid = Err(Ok(Error::InvalidWindow));
    for (index, (valid_until, redeem_until, expected)) in [
        (NOW - 1, NOW + 10, invalid),
        (NOW, NOW + 10, invalid),
        (NOW + 1, NOW + 2, Ok(1)),
        (NOW + MAX, NOW + MAX + 1, Ok(1)),
        (NOW + MAX + 1, NOW + MAX + 2, invalid),
        (NOW + 5, NOW + 4, invalid),
        (NOW + 5, NOW + 5, invalid),
        (NOW + 5, NOW + 5 + MAX, Ok(1)),
        (NOW + 5, NOW + 6 + MAX, invalid),
        (0, u32::MAX, invalid),
        (u32::MAX, u32::MAX, invalid),
    ]
    .into_iter()
    .enumerate()
    {
        let open = Open {
            pocket_id: BytesN::from_array(&w.env, &[index as u8; 32]),
            public_keys: w.keys(1),
            cap: 1,
            valid_until,
            redeem_until,
            ..w.args()
        };
        assert_eq!(w.open(&open), expected, "{valid_until} {redeem_until}");
    }
}

/// [TM-PKT-12] Con el bolsillo abierto.
#[test]
fn reuse_id_while_open() {
    let w = World::new();
    let open = w.args();
    let locked = w.open(&open).unwrap();
    // Ni con los mismos argumentos ni con otros.
    let other = Open {
        public_keys: w.keys(1),
        cap: 1,
        ..open.clone()
    };
    assert_eq!(w.open(&open), Err(Ok(Error::PocketExists)));
    assert_eq!(w.open(&other), Err(Ok(Error::PocketExists)));
    assert_eq!(w.balance(&w.pocket), locked);
    assert_eq!(w.client().status(&open.pocket_id).keys.len(), 5);
}

#[test]
fn an_open_without_funds_leaves_the_identifier_free() {
    let w = World::new();
    let poor = Open {
        cap: PAYER_FUNDS,
        ..w.args()
    };
    assert_eq!(w.open(&poor), Err(NO_BALANCE));
    let status = w.client().try_status(&poor.pocket_id);
    assert_eq!(status, Err(Ok(Error::PocketNotFound)));
    assert!(w.open(&w.args()).is_ok());
}

/// [TM-PKT-18] La red recorta sin avisar una extensión que pasa de su máximo, así que el contrato
/// lo mira antes.
#[test]
fn open_fails_beyond_max_ttl() {
    let w = World::new();
    let open = w.args();
    let needed = PAY_WINDOW + REDEEM_WINDOW + 518_400;
    // El máximo que publica la red cuenta el ledger actual.
    let set_max_ttl = |ttl: u32| {
        w.env
            .ledger()
            .with_mut(|ledger| ledger.max_entry_ttl = ttl + 1)
    };
    set_max_ttl(needed - 1);
    assert_eq!(w.open(&open), Err(Ok(Error::BeyondMaxTtl)));
    assert_eq!(w.balance(&w.payer), PAYER_FUNDS);
    set_max_ttl(needed);
    assert!(w.open(&open).is_ok());
}

/// El orden es el de la especificación (5.1): cada apertura falla también en todo lo que sigue.
#[test]
fn open_reports_the_first_failed_check() {
    let w = World::new();
    w.open(&w.args()).unwrap();
    // Con este máximo no cabe el margen de reembolso, y con este tope no alcanza el saldo.
    w.env
        .ledger()
        .with_mut(|ledger| ledger.max_entry_ttl = 518_400);
    let mut open = Open {
        public_keys: w.keys(0),
        cap: 0,
        valid_until: NOW,
        ..w.args()
    };
    assert_eq!(w.open(&open), Err(Ok(Error::PocketExists)));
    open.pocket_id = BytesN::from_array(&w.env, &[1; 32]);
    assert_eq!(w.open(&open), Err(Ok(Error::InvalidKeyCount)));
    open.public_keys = w.keys(5);
    assert_eq!(w.open(&open), Err(Ok(Error::InvalidAmount)));
    open.cap = PAYER_FUNDS;
    assert_eq!(w.open(&open), Err(Ok(Error::InvalidWindow)));
    open.valid_until = NOW + PAY_WINDOW;
    assert_eq!(w.open(&open), Err(Ok(Error::BeyondMaxTtl)));
}

#[test]
fn status_of_an_unknown_pocket() {
    let w = World::new();
    let id = BytesN::from_array(&w.env, &[1; 32]);
    assert_eq!(w.client().try_status(&id), Err(Ok(Error::PocketNotFound)));
}

/// El activo no se elige al desplegar: es el del Pool por el que se cobra.
#[test]
fn config_has_the_pool_and_its_asset() {
    let w = World::new();
    assert_eq!(
        w.client().config(),
        PocketConfig {
            admin: w.admin.clone(),
            pool: w.pool.clone(),
            asset: w.usdc.clone(),
            contribution_bps: 200,
        }
    );
    assert_eq!(w.client().version(), 1);
}

/// [TM-PKT-256] El admin y el Pool se eligen al desplegar, y nadie los elige otra vez. Lo impide la
/// red, que no deja llamar a un constructor.
#[test]
fn the_constructor_cannot_be_called_after_deploy() {
    let w = World::opened();
    let before = w.client().config();
    let thief = Address::generate(&w.env);
    w.env.mock_all_auths();
    let args: Vec<Val> = (&thief, &w.pool).into_val(&w.env);
    let constructor = Symbol::new(&w.env, "__constructor");
    let result = w
        .env
        .try_invoke_contract::<(), soroban_sdk::Error>(&w.pocket, &constructor, args);
    assert!(result.is_err(), "{result:?}");
    assert_eq!(w.client().config(), before);
}

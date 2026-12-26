//! `redeem`: cobrar un sobre por el Pool v2.

use super::world::{Envelope, Open, World, ABORTED};
use crate::{Error, KeyState, PocketState};
use pool::PoolContractClient;
use raiz_common::testutils::{events_of, sign_nothing, wire_event};
use soroban_sdk::{testutils::Ledger as _, BytesN, IntoVal, InvokeError, Map, Symbol, Val};

/// [TM-PKT-11] El Pool v2 acepta a `pocket` como pagador, y nadie firma el cobro. Lo recorren los
/// sobres válidos de los vectores: a una cuenta y a un contrato, con aporte, sin él, con uno que se
/// redondea a cero y por el tope.
#[test]
fn pool_v2_payment_with_contract_payer_real_auth() {
    let w = World::new();
    let open = Open {
        public_keys: w.keys(16),
        ..w.args()
    };
    let locked = w.open(&open).unwrap();
    let payer_balance = w.balance(&w.payer);
    let pool = PoolContractClient::new(&w.env, &w.pool);
    let (mut to_merchants, mut to_fund) = (0, 0);

    for vector in w.vectors("valid") {
        let envelope = w.envelope(vector);
        let contribution = super::world::units(&vector["contribution"]);
        let merchant_balance = w.balance(&envelope.merchant);
        sign_nothing(&w.env);

        assert_eq!(w.redeem(&envelope), Ok(contribution), "{}", vector["name"]);
        let events = events_of(&w.env, &w.pocket);

        to_merchants += envelope.amount;
        to_fund += contribution;
        let remaining = locked - to_merchants - to_fund;
        let received = w.balance(&envelope.merchant) - merchant_balance;
        assert_eq!(received, envelope.amount);
        assert_eq!(w.balance(&w.pool), to_fund);
        assert_eq!(pool.get_pool_balance(&w.territory), to_fund);
        assert_eq!(w.balance(&w.pocket), remaining);
        assert_eq!(w.balance(&w.payer), payer_balance);

        let digest = w.bytes::<32>(&vector["digest"]);
        let status = w.client().status(&open.pocket_id);
        assert_eq!(status.remaining, remaining);
        assert_eq!(status.state, PocketState::Open);
        let key = status.keys.get(envelope.key_index).unwrap();
        assert_eq!(key.state, KeyState::Redeemed(digest.clone()));

        // El evento, escrito a mano. No lleva la dirección de quien paga.
        let mut data: Map<Symbol, Val> = Map::new(&w.env);
        for (field, value) in [
            ("amount", envelope.amount.into_val(&w.env)),
            ("contribution", contribution.into_val(&w.env)),
            ("digest", digest.to_val()),
            ("key_index", envelope.key_index.into_val(&w.env)),
        ] {
            data.set(Symbol::new(&w.env, field), value);
        }
        let name = Symbol::new(&w.env, "pocket_redeemed");
        let topics = (name, &open.pocket_id, &envelope.merchant);
        assert_eq!(events, [wire_event(&w.env, topics, data)]);
    }
}

/// [TM-PKT-02]
#[test]
fn key_redeems_once() {
    let w = World::opened();
    let first = w.sign(0, &w.account_merchant, 100, true);
    assert_eq!(w.redeem(&first), Ok(2));
    let after_first = w.client().status(&first.pocket_id);

    let second = w.sign(0, &w.contract_merchant, 50, false);
    assert_eq!(w.redeem(&first), Err(Ok(Error::KeyUsed)), "el mismo sobre");
    assert_eq!(w.redeem(&second), Err(Ok(Error::KeyUsed)), "otro sobre");
    assert_eq!(w.client().status(&first.pocket_id), after_first);
    // Las otras llaves siguen valiendo.
    assert_eq!(w.redeem(&w.sign(1, &w.account_merchant, 50, true)), Ok(1));
}

/// [TM-PKT-06]
#[test]
fn amount_over_cap_rejected() {
    let w = World::opened();
    let cap = w.args().cap;
    let over = w.sign(0, &w.account_merchant, cap + 1, false);
    assert_eq!(w.redeem(&over), Err(Ok(Error::AmountOverCap)));
    assert_eq!(w.key_state(0), KeyState::Unused);
    let exact = w.sign(0, &w.account_merchant, cap, true);
    assert_eq!(w.redeem(&exact), Ok(5_200_000));
}

/// [TM-PKT-07] El último ledger del plazo todavía vale.
#[test]
fn redeem_at_redeem_until() {
    let w = World::opened();
    let envelope = w.sign(0, &w.account_merchant, 100, true);
    w.env.ledger().set_sequence_number(w.args().redeem_until);
    assert_eq!(w.redeem(&envelope), Ok(2));
}

/// [TM-PKT-07]
#[test]
fn redeem_after_redeem_until() {
    let w = World::opened();
    let envelope = w.sign(0, &w.account_merchant, 100, true);
    let expired = w.args().redeem_until + 1;
    w.env.ledger().set_sequence_number(expired);
    assert_eq!(w.redeem(&envelope), Err(Ok(Error::RedeemExpired)));
    assert_eq!(w.key_state(0), KeyState::Unused);
    assert_eq!(w.balance(&w.account_merchant), 0);
}

/// [TM-PKT-10] El error es el del Pool, y no se gasta la llave: si el comercio vuelve a estar
/// verificado, el mismo sobre se cobra.
#[test]
fn unverified_merchant_reverts_key_unused() {
    let w = World::opened();
    let envelope = w.sign(0, &w.account_merchant, 100, true);
    let before = w.client().status(&envelope.pocket_id);
    let merchant = &w.account_merchant;
    w.in_pool(|pool| pool.deregister_merchant(merchant, merchant));

    let not_verified = Err(Err(InvokeError::Contract(104)));
    assert_eq!(w.redeem(&envelope), not_verified);
    assert_eq!(w.client().status(&envelope.pocket_id), before);

    w.verify(merchant);
    assert_eq!(w.redeem(&envelope), Ok(2));
}

/// El operador registra por error el propio contrato, y el Pool lo acepta. Pagarse a sí mismo no
/// mueve nada: ese dinero se quedaría aquí sin ser de ningún bolsillo.
#[test]
fn pocket_is_never_its_own_merchant() {
    let w = World::opened();
    w.verify(&w.pocket);
    let envelope = w.sign(0, &w.pocket, 100, true);
    let before = w.client().status(&envelope.pocket_id);

    assert_eq!(w.redeem(&envelope), Err(Ok(Error::PaymentMismatch)));
    assert_eq!(w.client().status(&envelope.pocket_id), before);
}

/// [TM-PKT-15] Un RPC guarda unos 7 días de historial. A los 30 días del último plazo, y con el
/// bolsillo reembolsado, `status` sigue diciendo qué sobre cobró cada llave.
#[test]
fn status_reports_paid_digest_without_history() {
    let w = World::opened();
    let paid = w.sign(1, &w.account_merchant, 100, true);
    w.redeem(&paid).unwrap();
    let redeem_until = w.args().redeem_until;
    w.env.ledger().set_sequence_number(redeem_until + 1);
    w.refund(&paid.pocket_id).unwrap();

    w.env.ledger().set_sequence_number(redeem_until + 518_400);
    assert_eq!(w.key_state(1), KeyState::Redeemed(w.digest(&paid)));
    for unused in [0, 2, 3, 4] {
        assert_eq!(w.key_state(unused), KeyState::Refunded);
    }
}

/// El orden es el de la especificación (5.2): cada sobre falla también en todo lo que sigue.
#[test]
fn redeem_reports_the_first_failed_check() {
    let w = World::opened();
    let Open {
        pocket_id,
        cap,
        redeem_until,
        ..
    } = w.args();
    w.redeem(&w.sign(0, &w.account_merchant, 1, false)).unwrap();
    // El comercio no está verificado y la firma no vale.
    let redeem = |pocket_id: &BytesN<32>, key_index, amount| {
        w.redeem(&Envelope {
            pocket_id: pocket_id.clone(),
            key_index,
            merchant: w.payer.clone(),
            amount,
            contribute: true,
            signature: BytesN::from_array(&w.env, &[0; 64]),
        })
    };

    assert_eq!(redeem(&pocket_id, 1, 1), Err(ABORTED));
    assert_eq!(redeem(&pocket_id, 0, 1), Err(Ok(Error::KeyUsed)));
    assert_eq!(redeem(&pocket_id, 5, 1), Err(Ok(Error::KeyNotFound)));
    let over_cap = Err(Ok(Error::AmountOverCap));
    assert_eq!(redeem(&pocket_id, 5, cap + 1), over_cap);
    assert_eq!(redeem(&pocket_id, 5, 0), Err(Ok(Error::InvalidAmount)));
    w.env.ledger().set_sequence_number(redeem_until + 1);
    assert_eq!(redeem(&pocket_id, 5, 0), Err(Ok(Error::RedeemExpired)));
    let unknown = BytesN::from_array(&w.env, &[1; 32]);
    assert_eq!(redeem(&unknown, 5, 0), Err(Ok(Error::PocketNotFound)));
}

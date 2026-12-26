//! Lo que puede intentar quien tiene un sobre, y quien lo firmó.

use super::{
    stage,
    world::{Envelope, Open, World, ABORTED, NO_BALANCE, PAYER_FUNDS},
};
use crate::{Error, KeyState};
use p256::ecdsa::Signature;
use raiz_common::testutils::sign;
use soroban_sdk::{testutils::Ledger as _, token, BytesN, IntoVal};

/// Un bolsillo abierto y un sobre bueno: 100 a un comercio, con su aporte de 2.
fn with_envelope() -> (World, Envelope) {
    let w = World::opened();
    let envelope = w.sign(0, &w.account_merchant, 100, true);
    (w, envelope)
}

/// El sobre alterado no se paga ni gasta la llave: el bueno se cobra después.
fn assert_rejected(w: &World, altered: &Envelope, envelope: &Envelope) {
    assert_eq!(w.redeem(altered), Err(ABORTED));
    assert_eq!(w.key_state(0), KeyState::Unused);
    assert_eq!(w.redeem(envelope), Ok(2));
}

/// [TM-PKT-03] Dos comercios tienen sobres de la misma llave. Cobra el primero que llega, y el otro
/// lo sabe por el digest que da `status`.
#[test]
fn two_merchants_one_paid_status_shows_winner() {
    let w = World::opened();
    let winner = w.sign(0, &w.contract_merchant, 100, true);
    let loser = w.sign(0, &w.account_merchant, 200, true);
    assert_eq!(w.redeem(&winner), Ok(2));
    assert_eq!(w.redeem(&loser), Err(Ok(Error::KeyUsed)));

    assert_eq!(w.key_state(0), KeyState::Redeemed(w.digest(&winner)));
    assert_ne!(w.digest(&winner), w.digest(&loser));
    assert_eq!(w.balance(&w.contract_merchant), 100);
    assert_eq!(w.balance(&w.account_merchant), 0);
}

/// [TM-PKT-04] En otro bolsillo de la misma persona, con las mismas llaves.
#[test]
fn replay_other_pocket() {
    let (w, envelope) = with_envelope();
    let other = Open {
        pocket_id: BytesN::from_array(&w.env, &[1; 32]),
        ..w.args()
    };
    w.open(&other).unwrap();
    let replayed = Envelope {
        pocket_id: other.pocket_id,
        ..envelope.clone()
    };
    assert_rejected(&w, &replayed, &envelope);
}

/// [TM-PKT-04] En otro despliegue de `pocket`, con el mismo bolsillo.
#[test]
fn replay_other_contract() {
    let (w, envelope) = with_envelope();
    let other = w.through(&w.pool);
    other.open(&other.args()).unwrap();
    assert_eq!(other.redeem(&envelope), Err(ABORTED));
    assert_eq!(other.key_state(0), KeyState::Unused);
    assert_eq!(w.redeem(&envelope), Ok(2));
}

/// [TM-PKT-04] En otra red, con el mismo contrato y el mismo bolsillo.
#[test]
fn replay_other_network() {
    let (w, envelope) = with_envelope();
    let testnet = w.env.ledger().network_id().to_array();
    let public = "Public Global Stellar Network ; September 2015";
    let public = stage::sha256(&w.env, public).to_array();
    w.env.ledger().set_network_id(public);
    assert_eq!(w.redeem(&envelope), Err(ABORTED));
    assert_eq!(w.key_state(0), KeyState::Unused);
    w.env.ledger().set_network_id(testnet);
    assert_eq!(w.redeem(&envelope), Ok(2));
}

/// [TM-PKT-05] El otro comercio también está verificado.
#[test]
fn tampered_merchant() {
    let (w, envelope) = with_envelope();
    let altered = Envelope {
        merchant: w.contract_merchant.clone(),
        ..envelope.clone()
    };
    assert_rejected(&w, &altered, &envelope);
}

/// [TM-PKT-05]
#[test]
fn tampered_amount() {
    for amount in [99, 101] {
        let (w, envelope) = with_envelope();
        let altered = Envelope {
            amount,
            ..envelope.clone()
        };
        assert_rejected(&w, &altered, &envelope);
    }
}

/// [TM-PKT-05]
#[test]
fn tampered_flag() {
    let (w, envelope) = with_envelope();
    let altered = Envelope {
        contribute: false,
        ..envelope.clone()
    };
    assert_rejected(&w, &altered, &envelope);
}

/// [TM-PKT-05] En un bolsillo que repite la llave, el sobre de un índice no se cobra con el otro.
#[test]
fn tampered_key_index() {
    let w = World::new();
    let mut open = w.args();
    open.public_keys.set(1, open.public_keys.get_unchecked(0));
    w.open(&open).unwrap();
    let envelope = w.sign(0, &w.account_merchant, 100, true);
    let altered = Envelope {
        key_index: 1,
        ..envelope.clone()
    };
    assert_rejected(&w, &altered, &envelope);
    assert_eq!(w.redeem(&altered), Err(ABORTED));
    assert_eq!(w.key_state(1), KeyState::Unused);
}

/// [TM-PKT-08] Pasó el plazo de pagar, no el de cobrar. El contrato solo hace cumplir el segundo.
#[test]
fn delayed_inside_window_paid() {
    let (w, envelope) = with_envelope();
    w.env.ledger().set_sequence_number(w.args().valid_until + 1);
    assert_eq!(w.redeem(&envelope), Ok(2));
}

/// [TM-PKT-08] Pasó el plazo de cobrar: el dinero vuelve a quien abrió y el sobre ya no vale.
#[test]
fn delayed_after_window_rejected() {
    let (w, envelope) = with_envelope();
    let expired = Err(Ok(Error::RedeemExpired));
    w.env
        .ledger()
        .set_sequence_number(w.args().redeem_until + 1);
    assert_eq!(w.redeem(&envelope), expired);
    w.refund(&envelope.pocket_id).unwrap();
    assert_eq!(w.redeem(&envelope), expired);
    assert_eq!(w.balance(&w.payer), PAYER_FUNDS);
    assert_eq!(w.balance(&w.account_merchant), 0);
}

/// [TM-PKT-09] Quien paga vacía su wallet después de abrir. Lo bloqueado ya no está ahí.
#[test]
fn payer_drained_after_open_pocket_still_pays() {
    let (w, envelope) = with_envelope();
    let rest = w.balance(&w.payer);
    let args = (&w.payer, &w.contract_merchant, rest).into_val(&w.env);
    sign(&w.env, &w.payer, &w.usdc, "transfer", args);
    token::Client::new(&w.env, &w.usdc).transfer(&w.payer, &w.contract_merchant, &rest);
    assert_eq!(w.balance(&w.payer), 0);

    assert_eq!(w.redeem(&envelope), Ok(2));
    assert_eq!(w.balance(&w.account_merchant), 100);
}

/// [TM-PKT-13]
#[test]
fn zero_negative_overflow_amounts_and_caps() {
    let w = World::new();
    let invalid = Err(Ok(Error::InvalidAmount));
    let with = |cap: i128| Open { cap, ..w.args() };
    // El mayor tope cuyo aporte cabe en un i128. Con él ya no hay desborde, sino falta de saldo.
    let largest = i128::MAX / 200;
    for cap in [i128::MIN, -1, 0, largest + 1, i128::MAX] {
        assert_eq!(w.open(&with(cap)), invalid, "tope {cap}");
    }
    assert_eq!(w.open(&with(largest)), Err(NO_BALANCE));
    // El tope más pequeño: su aporte máximo es cero.
    assert_eq!(w.open(&with(1)), Ok(5));

    let redeem = |amount| w.redeem(&w.sign(0, &w.account_merchant, amount, true));
    for amount in [i128::MIN, -1, 0] {
        assert_eq!(redeem(amount), invalid, "monto {amount}");
    }
    for amount in [2, i128::MAX] {
        assert_eq!(
            redeem(amount),
            Err(Ok(Error::AmountOverCap)),
            "monto {amount}"
        );
    }
    assert_eq!(redeem(1), Ok(0));
}

/// [TM-PKT-14]
#[test]
fn malformed_signature() {
    let (w, envelope) = with_envelope();
    let good = envelope.signature.to_array();
    let (r, s) = good.split_at(32);
    let zero = [0; 32];
    for (name, signature) in [
        ("todo ceros", [zero, zero].concat()),
        ("todo unos", std::vec![0xff; 64]),
        ("r es cero", [&zero, s].concat()),
        ("s es cero", [r, &zero].concat()),
        ("s y r al revés", [s, r].concat()),
    ] {
        let altered = Envelope {
            signature: BytesN::from_array(&w.env, &signature.try_into().unwrap()),
            ..envelope.clone()
        };
        assert_eq!(w.redeem(&altered), Err(ABORTED), "{name}");
        assert_eq!(w.key_state(0), KeyState::Unused, "{name}");
    }
    assert_eq!(w.redeem(&envelope), Ok(2));
}

/// [TM-PKT-14] La misma firma con s en la mitad alta, como la puede dar un teléfono: también es una
/// firma válida de la llave, pero la red solo admite la otra.
#[test]
fn high_s_signature() {
    let (w, envelope) = with_envelope();
    let low = Signature::from_slice(&envelope.signature.to_array()).unwrap();
    let (r, s) = low.split_scalars();
    let high = Signature::from_scalars(r, -s).unwrap();
    assert_eq!(high.normalize_s(), Some(low));
    let altered = Envelope {
        signature: BytesN::from_array(&w.env, &high.to_bytes().into()),
        ..envelope.clone()
    };
    assert_rejected(&w, &altered, &envelope);
}

/// `open` no mira las claves. Con una que no es un punto de la curva no se puede pagar, y el dinero
/// vuelve con el reembolso.
#[test]
fn a_key_off_the_curve_never_pays() {
    let w = World::new();
    let mut key = w.keys(1).get_unchecked(0).to_array();
    key[64] ^= 1;
    let mut open = w.args();
    open.public_keys.set(0, BytesN::from_array(&w.env, &key));
    let locked = w.open(&open).unwrap();

    let envelope = w.sign(0, &w.account_merchant, 100, true);
    assert_eq!(w.redeem(&envelope), Err(ABORTED));
    w.env.ledger().set_sequence_number(open.redeem_until + 1);
    assert_eq!(w.refund(&open.pocket_id), Ok(locked));
}

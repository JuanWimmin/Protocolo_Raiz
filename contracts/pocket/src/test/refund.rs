//! `refund`: devolver lo que queda a quien abrió el bolsillo.

use super::world::{Open, World, PAYER_FUNDS};
use crate::{Error, PocketState};
use raiz_common::testutils::{events_of, sign_nothing, wire_event};
use soroban_sdk::{testutils::Ledger as _, BytesN, IntoVal, Map, Symbol, Val};

/// [TM-PKT-07] En el último ledger del plazo aún se puede cobrar, así que no se puede reembolsar.
#[test]
fn refund_at_redeem_until() {
    let w = World::opened();
    let open = w.args();
    w.env.ledger().set_sequence_number(open.redeem_until);
    let too_early = Err(Ok(Error::RefundTooEarly));
    assert_eq!(w.refund(&open.pocket_id), too_early);
    assert_eq!(w.client().status(&open.pocket_id).state, PocketState::Open);
}

/// [TM-PKT-07] Vuelve lo que no se gastó, a quien abrió. Nadie lo firma.
#[test]
fn refund_after_redeem_until() {
    let w = World::opened();
    let open = w.args();
    w.redeem(&w.sign(0, &w.account_merchant, 100, true))
        .unwrap();
    w.env.ledger().set_sequence_number(open.redeem_until + 1);
    sign_nothing(&w.env);

    // Lo que bloqueó, menos el pago de 100 y su aporte de 2.
    let left = 1_326_000_000 - 102;
    assert_eq!(w.refund(&open.pocket_id), Ok(left));
    let events = events_of(&w.env, &w.pocket);

    assert_eq!(w.balance(&w.payer), PAYER_FUNDS - 102);
    assert_eq!(w.balance(&w.pocket), 0);
    let status = w.client().status(&open.pocket_id);
    assert_eq!((status.state, status.remaining), (PocketState::Refunded, 0));

    // El evento, escrito a mano. No lleva la dirección de quien paga.
    let mut data: Map<Symbol, Val> = Map::new(&w.env);
    data.set(Symbol::new(&w.env, "amount"), left.into_val(&w.env));
    let topics = (Symbol::new(&w.env, "pocket_refunded"), open.pocket_id);
    assert_eq!(events, [wire_event(&w.env, topics, data)]);
}

/// Los fondos de los demás bolsillos están en el mismo saldo: un segundo reembolso los tocaría.
#[test]
fn a_pocket_is_refunded_once() {
    let w = World::opened();
    let open = w.args();
    let other = Open {
        pocket_id: BytesN::from_array(&w.env, &[1; 32]),
        ..open.clone()
    };
    let locked = w.open(&other).unwrap();
    w.env.ledger().set_sequence_number(open.redeem_until + 1);
    assert_eq!(w.refund(&open.pocket_id), Ok(locked));

    let again = Err(Ok(Error::AlreadyRefunded));
    assert_eq!(w.refund(&open.pocket_id), again);
    assert_eq!(w.balance(&w.pocket), locked);
    assert_eq!(w.refund(&other.pocket_id), Ok(locked));
}

/// Dos personas con un bolsillo cada una. Da igual quién abrió después.
#[test]
fn each_refund_goes_to_its_own_payer() {
    let w = World::opened();
    let first = w.args();
    let second = Open {
        payer: w.another_payer(),
        pocket_id: BytesN::from_array(&w.env, &[1; 32]),
        public_keys: w.keys(1),
        ..first.clone()
    };
    w.open(&second).unwrap();
    w.env.ledger().set_sequence_number(first.redeem_until + 1);

    w.refund(&first.pocket_id).unwrap();
    assert_eq!(w.balance(&first.payer), PAYER_FUNDS);
    assert!(w.balance(&second.payer) < PAYER_FUNDS);
    w.refund(&second.pocket_id).unwrap();
    assert_eq!(w.balance(&second.payer), PAYER_FUNDS);
}

/// [TM-PKT-12] Tras el reembolso.
#[test]
fn reuse_id_after_refund() {
    let w = World::opened();
    let open = w.args();
    let after = open.redeem_until + 1;
    w.env.ledger().set_sequence_number(after);
    w.refund(&open.pocket_id).unwrap();
    let again = Open {
        valid_until: after + 1,
        redeem_until: after + 2,
        ..open.clone()
    };
    assert_eq!(w.open(&again), Err(Ok(Error::PocketExists)));
    let status = w.client().status(&open.pocket_id);
    assert_eq!(status.state, PocketState::Refunded);
}

/// No queda nada que devolver, pero el bolsillo se cierra igual.
#[test]
fn a_spent_pocket_is_closed_without_a_transfer() {
    let w = World::new();
    let open = Open {
        public_keys: w.keys(1),
        ..w.args()
    };
    w.open(&open).unwrap();
    let all = w.sign(0, &w.account_merchant, open.cap, true);
    w.redeem(&all).unwrap();
    w.env.ledger().set_sequence_number(open.redeem_until + 1);

    assert_eq!(w.refund(&open.pocket_id), Ok(0));
    assert_eq!(events_of(&w.env, &w.usdc), []);
    let status = w.client().status(&open.pocket_id);
    assert_eq!(status.state, PocketState::Refunded);
}

#[test]
fn refund_of_an_unknown_pocket() {
    let w = World::new();
    let id = BytesN::from_array(&w.env, &[1; 32]);
    assert_eq!(w.refund(&id), Err(Ok(Error::PocketNotFound)));
}

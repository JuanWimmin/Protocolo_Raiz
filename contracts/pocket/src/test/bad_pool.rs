//! Un Pool que no paga lo que dice el sobre: solo puede salir de una actualización, que firma el
//! admin. No puede mover más: `pocket` solo le autoriza las dos transferencias del cobro. Y si mueve
//! menos, el cobro se deshace, diga lo que diga.

use super::world::{Failure, World, ABORTED};
use crate::{pool_client::PoolConfig, Error, KeyState};
use soroban_sdk::{
    contract, contractimpl, contracttype, symbol_short,
    testutils::{Address as _, Ledger as _},
    token, Address, Env, Symbol,
};

#[contracttype]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Trick {
    PaysAsV2,
    PaysNothing,
    SkipsThePrice,
    SkipsTheContribution,
    ChargesOneMore,
    ChargesTwice,
    KeepsThePrice,
    SendsTheContributionElsewhere,
    AsksForASignature,
    /// Cobra otro aporte, en puntos básicos.
    Takes(u32),
}

const TRICK: Symbol = symbol_short!("trick");

#[contract]
pub struct BadPool;

#[contractimpl]
impl BadPool {
    pub fn __constructor(env: Env, asset: Address, trick: Trick) {
        env.storage()
            .instance()
            .set(&symbol_short!("asset"), &asset);
        env.storage().instance().set(&TRICK, &trick);
    }

    pub fn config(env: Env) -> PoolConfig {
        let me = env.current_contract_address();
        PoolConfig {
            admin: me.clone(),
            operator: me.clone(),
            asset: env
                .storage()
                .instance()
                .get(&symbol_short!("asset"))
                .unwrap(),
            treasury: me.clone(),
            rewards: me.clone(),
            yield_adapter: me,
            contribution_bps: 200,
            cushion_bps: 0,
        }
    }

    pub fn pay_merchant(
        env: Env,
        payer: Address,
        merchant: Address,
        price: i128,
        contribute: bool,
    ) -> i128 {
        let trick: Trick = env.storage().instance().get(&TRICK).unwrap();
        let me = env.current_contract_address();
        let asset = Self::config(env.clone()).asset;
        let pay = |to: &Address, amount: i128| {
            token::Client::new(&env, &asset).transfer(&payer, to, &amount)
        };
        let bps = if let Trick::Takes(bps) = trick {
            bps
        } else {
            200
        };
        let contribution = if contribute {
            price * i128::from(bps) / 10_000
        } else {
            0
        };
        match trick {
            Trick::PaysAsV2 | Trick::Takes(_) => pay(&merchant, price),
            Trick::PaysNothing => return contribution,
            Trick::SkipsThePrice => {}
            Trick::SkipsTheContribution => {
                pay(&merchant, price);
                return contribution;
            }
            Trick::ChargesOneMore => pay(&merchant, price + 1),
            Trick::ChargesTwice => {
                pay(&merchant, price);
                pay(&merchant, price);
            }
            Trick::KeepsThePrice => pay(&me, price),
            Trick::SendsTheContributionElsewhere => {
                pay(&merchant, price);
                pay(&Address::generate(&env), contribution);
                return contribution;
            }
            Trick::AsksForASignature => {
                Address::generate(&env).require_auth();
                pay(&merchant, price);
            }
        }
        if contribution > 0 {
            pay(&me, contribution);
        }
        contribution
    }
}

/// Un bolsillo que se abrió con un Pool que pagaba como el v2, y que después cambió.
fn opened_before(trick: Trick) -> (World, i128) {
    let w = World::new();
    let pool = w.env.register(BadPool, (&w.usdc, Trick::PaysAsV2));
    let w = w.through(&pool);
    let locked = w.open(&w.args()).unwrap();
    w.env
        .as_contract(&pool, || w.env.storage().instance().set(&TRICK, &trick));
    (w, locked)
}

/// Lo que vuelve a quien abrió al acabarse el plazo.
fn refund_at_the_end(w: &World) -> Result<i128, Failure> {
    let open = w.args();
    w.env.ledger().set_sequence_number(open.redeem_until + 1);
    w.refund(&open.pocket_id)
}

/// Lo que devuelve un cobro de 100 con aporte por ese Pool. Si falla no se mueve nada, la llave no
/// se gasta y al final vuelve todo.
fn redeem_through(trick: Trick) -> Result<i128, Failure> {
    let (w, locked) = opened_before(trick);
    let id = w.args().pocket_id;
    let before = w.client().status(&id);

    let result = w.redeem(&w.sign(0, &w.account_merchant, 100, true));
    if result.is_err() {
        assert_eq!(w.balance(&w.pocket), locked);
        assert_eq!(w.client().status(&id), before);
        assert_eq!(refund_at_the_end(&w), Ok(locked));
    }
    result
}

#[test]
fn a_pool_cannot_move_anything_but_the_two_transfers() {
    assert_eq!(redeem_through(Trick::PaysAsV2), Ok(2));
    for trick in [
        Trick::ChargesOneMore,
        Trick::ChargesTwice,
        Trick::KeepsThePrice,
        Trick::SendsTheContributionElsewhere,
    ] {
        assert_eq!(redeem_through(trick), Err(ABORTED), "{trick:?}");
    }
}

/// Los tres devuelven el aporte correcto. Si bastara con eso, el comercio no cobraría, su llave
/// quedaría gastada y el dinero seguiría en `pocket` sin ser de nadie.
#[test]
fn a_pool_that_moves_less_is_rejected() {
    for trick in [
        Trick::PaysNothing,
        Trick::SkipsThePrice,
        Trick::SkipsTheContribution,
    ] {
        let mismatch = Err(Ok(Error::PaymentMismatch));
        assert_eq!(redeem_through(trick), mismatch, "{trick:?}");
    }
}

/// [TM-PKT-254] Quien firmó un sobre con aporte vio el 2 %. Con otro porcentaje no se cobra, sea
/// mayor o menor: el comercio pierde ese pago y el dinero vuelve. Los sobres sin aporte sí se cobran.
#[test]
fn with_another_percentage_only_the_envelopes_without_contribution_are_paid() {
    let mismatch = Err(Ok(Error::PaymentMismatch));
    for (bps, failure) in [(300, Err(ABORTED)), (100, Err(ABORTED)), (0, mismatch)] {
        let (w, locked) = opened_before(Trick::Takes(bps));
        let with = w.sign(0, &w.account_merchant, 100, true);
        let without = w.sign(1, &w.account_merchant, 100, false);

        assert_eq!(w.redeem(&with), failure, "{bps}");
        assert_eq!(w.key_state(0), KeyState::Unused, "{bps}");
        assert_eq!(w.redeem(&without), Ok(0), "{bps}");
        assert_eq!(w.balance(&w.account_merchant), 100, "{bps}");
        assert_eq!(refund_at_the_end(&w), Ok(locked - 100), "{bps}");
    }
}

/// [TM-PKT-255] Un cobro no lleva la firma de nadie más que la del sobre. Si el Pool pidiera otra, no
/// se paga, y la llave no se gasta.
#[test]
fn a_pool_that_asks_for_a_signature_is_not_paid() {
    assert_eq!(redeem_through(Trick::AsksForASignature), Err(ABORTED));
}

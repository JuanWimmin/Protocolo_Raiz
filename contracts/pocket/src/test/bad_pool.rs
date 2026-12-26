//! Un Pool que no paga lo que dice el sobre. `pocket` solo le autoriza las dos transferencias del
//! cobro, así que no puede mover nada más de los fondos de los bolsillos.

use super::world::{Failure, World, ABORTED};
use crate::{pool_client::PoolConfig, Error};
use soroban_sdk::{
    contract, contractimpl, contracttype, symbol_short, testutils::Address as _, token, Address,
    Env,
};

#[contracttype]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Trick {
    PaysAsV2,
    SkipsTheContribution,
    ChargesOneMore,
    ChargesTwice,
    KeepsThePrice,
    SendsTheContributionElsewhere,
}

#[contract]
pub struct BadPool;

#[contractimpl]
impl BadPool {
    pub fn __constructor(env: Env, asset: Address, trick: Trick) {
        env.storage()
            .instance()
            .set(&symbol_short!("asset"), &asset);
        env.storage()
            .instance()
            .set(&symbol_short!("trick"), &trick);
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
        _contribute: bool,
    ) -> i128 {
        let trick: Trick = env
            .storage()
            .instance()
            .get(&symbol_short!("trick"))
            .unwrap();
        let me = env.current_contract_address();
        let asset = Self::config(env.clone()).asset;
        let pay = |to: &Address, amount: i128| {
            token::Client::new(&env, &asset).transfer(&payer, to, &amount)
        };
        let contribution = price / 50;
        match trick {
            Trick::PaysAsV2 => pay(&merchant, price),
            Trick::SkipsTheContribution => {
                pay(&merchant, price);
                return 0;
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
        }
        pay(&me, contribution);
        contribution
    }
}

/// Lo que devuelve un cobro de 100 con aporte por ese Pool. Si falla, no se mueve nada.
fn redeem_through(trick: Trick) -> Result<i128, Failure> {
    let w = World::new();
    let pool = w.env.register(BadPool, (&w.usdc, trick));
    let w = w.through(&pool);
    let open = w.args();
    let locked = w.open(&open).unwrap();
    let before = w.client().status(&open.pocket_id);

    let result = w.redeem(&w.sign(0, &w.account_merchant, 100, true));
    if result.is_err() {
        assert_eq!(w.balance(&w.pocket), locked);
        assert_eq!(w.client().status(&open.pocket_id), before);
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

#[test]
fn a_pool_that_returns_another_contribution_is_rejected() {
    let mismatch = Err(Ok(Error::ContributionMismatch));
    assert_eq!(redeem_through(Trick::SkipsTheContribution), mismatch);
}

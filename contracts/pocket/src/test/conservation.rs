//! [TM-PKT-01] Los fondos se conservan: en cada bolsillo, lo bloqueado es lo que cobraron los
//! comercios, más lo que fue al fondo, más lo reembolsado, más lo que queda.

use super::world::{Envelope, Open, World, NOW, PAYER_FUNDS};
use proptest::{
    prelude::*,
    test_runner::{Config, RngAlgorithm, TestRng, TestRunner},
};
use soroban_sdk::{testutils::Ledger as _, BytesN};
use std::{cell::Cell, vec::Vec};

/// Los bolsillos que se reparten los pasos. El dinero de todos está en el mismo saldo.
const POCKETS: usize = 4;

#[derive(Clone, Debug)]
enum Step {
    Open {
        pocket: usize,
        keys: usize,
        cap: i128,
        pay_window: u32,
        redeem_window: u32,
    },
    Redeem {
        pocket: usize,
        key: usize,
        to_account: bool,
        /// Qué parte del tope se cobra, en porcentaje.
        share: i128,
        contribute: bool,
    },
    Refund {
        pocket: usize,
    },
    Wait(u32),
}

// Rangos cortos: así se repiten bolsillos y llaves, y se pasan a veces los topes y los plazos.
fn open(pocket: impl Strategy<Value = usize>) -> impl Strategy<Value = Step> {
    (pocket, 1..=5usize, 1..=300i128, 1..=60u32, 1..=60u32).prop_map(
        |(pocket, keys, cap, pay_window, redeem_window)| Step::Open {
            pocket,
            keys,
            cap,
            pay_window,
            redeem_window,
        },
    )
}

fn redeem() -> impl Strategy<Value = Step> {
    let (to_account, contribute) = (any::<bool>(), any::<bool>());
    (0..POCKETS, 0..=5usize, to_account, 0..=110i128, contribute).prop_map(
        |(pocket, key, to_account, share, contribute)| Step::Redeem {
            pocket,
            key,
            to_account,
            share,
            contribute,
        },
    )
}

/// Dos bolsillos se abren al empezar. Los demás, en cualquier momento.
fn sequence() -> impl Strategy<Value = Vec<Step>> {
    let step = prop_oneof![
        2 => open(0..POCKETS),
        8 => redeem(),
        2 => (0..POCKETS).prop_map(|pocket| Step::Refund { pocket }),
        2 => (1..=15u32).prop_map(Step::Wait),
    ];
    let start = [open(Just(0)), open(Just(1))];
    (start, proptest::collection::vec(step, 1..=40))
        .prop_map(|(start, steps)| [&start, &steps[..]].concat())
}

/// Lo que el test sabe de un bolsillo sin preguntarle al contrato.
struct Account {
    cap: i128,
    redeem_until: u32,
    used: Vec<bool>,
    locked: i128,
    to_merchants: i128,
    to_fund: i128,
    refunded: Option<i128>,
}

impl Account {
    fn left(&self) -> i128 {
        self.locked - self.to_merchants - self.to_fund - self.refunded.unwrap_or(0)
    }
}

/// Los pasos que salieron bien, para saber que las secuencias llegan a todo.
#[derive(Default)]
struct Seen {
    redeemed: Cell<u32>,
    refunded: Cell<u32>,
    rejected: Cell<u32>,
}

fn add(counter: &Cell<u32>) {
    counter.set(counter.get() + 1);
}

fn pocket_id(w: &World, pocket: usize) -> BytesN<32> {
    BytesN::from_array(&w.env, &[pocket as u8; 32])
}

/// Da el paso en el contrato y lo apunta. Falla si el contrato hace lo que no debe.
fn take(w: &World, accounts: &mut [Option<Account>; POCKETS], step: &Step, seen: &Seen) {
    let now = w.env.ledger().sequence();
    match *step {
        Step::Wait(ledgers) => w.env.ledger().set_sequence_number(now + ledgers),
        Step::Open {
            pocket,
            keys,
            cap,
            pay_window,
            redeem_window,
        } => {
            let valid_until = now + pay_window;
            let open = Open {
                pocket_id: pocket_id(w, pocket),
                public_keys: w.keys(keys),
                cap,
                valid_until,
                redeem_until: valid_until + redeem_window,
                ..w.args()
            };
            let result = w.open(&open);
            assert_eq!(result.is_ok(), accounts[pocket].is_none(), "{result:?}");
            if let Ok(locked) = result {
                assert_eq!(locked, keys as i128 * (cap + cap * 2 / 100));
                accounts[pocket] = Some(Account {
                    cap,
                    redeem_until: open.redeem_until,
                    used: std::vec![false; keys],
                    locked,
                    to_merchants: 0,
                    to_fund: 0,
                    refunded: None,
                });
            }
        }
        Step::Redeem {
            pocket,
            key,
            to_account,
            share,
            contribute,
        } => {
            let account = accounts[pocket].as_mut();
            let amount = account.as_ref().map_or(1, |account| account.cap) * share / 100;
            let merchant = match to_account {
                true => &w.account_merchant,
                false => &w.contract_merchant,
            };
            let result = w.redeem(&w.signed(Envelope {
                pocket_id: pocket_id(w, pocket),
                key_index: key as u32,
                merchant: merchant.clone(),
                amount,
                contribute,
                signature: BytesN::from_array(&w.env, &[0; 64]),
            }));
            let due = account.filter(|account| {
                now <= account.redeem_until
                    && (1..=account.cap).contains(&amount)
                    && account.used.get(key) == Some(&false)
            });
            assert_eq!(result.is_ok(), due.is_some(), "{result:?}");
            if let (Ok(contribution), Some(account)) = (result, due) {
                let expected = if contribute { amount * 2 / 100 } else { 0 };
                assert_eq!(contribution, expected);
                account.used[key] = true;
                account.to_merchants += amount;
                account.to_fund += contribution;
                add(&seen.redeemed);
            } else {
                add(&seen.rejected);
            }
        }
        Step::Refund { pocket } => {
            let result = w.refund(&pocket_id(w, pocket));
            let due = accounts[pocket]
                .as_mut()
                .filter(|account| now > account.redeem_until && account.refunded.is_none());
            assert_eq!(result.is_ok(), due.is_some(), "{result:?}");
            if let (Ok(amount), Some(account)) = (result, due) {
                assert_eq!(amount, account.left());
                account.refunded = Some(amount);
                add(&seen.refunded);
            }
        }
    }
}

/// Las cuentas del test y los saldos del activo cuadran, bolsillo a bolsillo y en total.
fn check(w: &World, accounts: &[Option<Account>; POCKETS]) {
    let sum = |field: fn(&Account) -> i128| accounts.iter().flatten().map(field).sum::<i128>();
    for (pocket, account) in accounts.iter().enumerate() {
        if let Some(account) = account {
            let status = w.client().status(&pocket_id(w, pocket));
            assert_eq!(status.remaining, account.left());
        }
    }
    let refunded = sum(|account| account.refunded.unwrap_or(0));
    let merchants = w.balance(&w.account_merchant) + w.balance(&w.contract_merchant);
    assert_eq!(w.balance(&w.pocket), sum(Account::left));
    assert_eq!(merchants, sum(|account| account.to_merchants));
    assert_eq!(w.balance(&w.pool), sum(|account| account.to_fund));
    let payer = PAYER_FUNDS - sum(|account| account.locked) + refunded;
    assert_eq!(w.balance(&w.payer), payer);
}

#[test]
fn conservation_over_random_sequences() {
    // La misma semilla siempre: un fallo se repite igual en cualquier máquina. Antes de darlo, busca
    // una secuencia más corta que también falle, con un límite para no tardar minutos.
    let config = Config {
        failure_persistence: None,
        max_shrink_iters: 64,
        ..Config::with_cases(32)
    };
    let rng = TestRng::deterministic_rng(RngAlgorithm::ChaCha);
    let seen = Seen::default();
    TestRunner::new_with_rng(config, rng)
        .run(&sequence(), |steps| {
            let w = World::new();
            let mut accounts = [const { None }; POCKETS];
            for step in &steps {
                take(&w, &mut accounts, step, &seen);
                check(&w, &accounts);
            }

            // Pasados todos los plazos, se puede reembolsar todo: no se queda nada en el contrato.
            w.env.ledger().set_sequence_number(NOW + 1_000);
            for pocket in 0..POCKETS {
                take(&w, &mut accounts, &Step::Refund { pocket }, &seen);
            }
            check(&w, &accounts);
            assert_eq!(w.balance(&w.pocket), 0);
            Ok(())
        })
        .unwrap();
    for (name, count) in [
        ("cobros", seen.redeemed),
        ("reembolsos", seen.refunded),
        ("rechazos", seen.rejected),
    ] {
        assert!(count.get() >= 50, "{name}: {}", count.get());
    }
}

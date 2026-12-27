//! Cuánto vive lo que guarda `pocket` (especificación, 5.7): hasta 30 días después del último cobro
//! posible de cada bolsillo.
//!
//! En la red, un TTL solo baja con el tiempo, y `open` ya lo deja donde hace falta. Para ver que
//! `redeem` lo alarga si se quedó corto, estos tests lo bajan a mano en el ledger del entorno.

use super::world::{Open, World, NOW, PAY_WINDOW, REDEEM_WINDOW};
use crate::{DataKey, REFUND_MARGIN};
use raiz_common::{
    keys::{INSTANCE, UNTIL_DEADLINE},
    testutils::{entry_ttl, jump, max_ttl, shared_ttl},
    Role,
};
use soroban_sdk::{
    xdr::{
        ContractDataDurability, ContractExecutable, LedgerEntryData, LedgerKey,
        LedgerKeyContractCode, LedgerKeyContractData, ScAddress, ScVal,
    },
    BytesN, IntoVal, TryFromVal, Val,
};
use std::rc::Rc;

/// Lo que tiene que vivir el bolsillo de `args` desde que se abre: 24 y 48 horas, y 30 días más.
const NEEDED: u32 = PAY_WINDOW + REDEEM_WINDOW + REFUND_MARGIN;

/// La entrada del ledger donde `pocket` guarda `key`.
fn data_entry(w: &World, key: ScVal) -> LedgerKey {
    LedgerKey::ContractData(LedgerKeyContractData {
        contract: ScAddress::try_from(&w.pocket).unwrap(),
        key,
        durability: ContractDataDurability::Persistent,
    })
}

/// Deja en `ttl` el TTL de una entrada del ledger, también si estaba por encima.
fn set_ttl(w: &World, entry: LedgerKey, ttl: u32) -> LedgerEntryData {
    let entry = Rc::new(entry);
    let (value, _) = w.env.host().get_ledger_entry(&entry).unwrap().unwrap();
    let live_until = Some(w.env.ledger().sequence() + ttl);
    w.env
        .host()
        .add_ledger_entry(&entry, &value, live_until)
        .unwrap();
    value.data.clone()
}

fn set_entry_ttl(w: &World, key: &DataKey, ttl: u32) {
    let key: Val = key.into_val(&w.env);
    let key = ScVal::try_from_val(&w.env, &key).unwrap();
    set_ttl(w, data_entry(w, key), ttl);
}

/// La instancia y el Wasm van siempre juntos.
fn set_shared_ttl(w: &World, ttl: u32) {
    let instance = set_ttl(w, data_entry(w, ScVal::LedgerKeyContractInstance), ttl);
    let LedgerEntryData::ContractData(instance) = instance else {
        unreachable!()
    };
    let ScVal::ContractInstance(instance) = instance.val else {
        unreachable!()
    };
    let ContractExecutable::Wasm(hash) = instance.executable else {
        unreachable!()
    };
    set_ttl(
        w,
        LedgerKey::ContractCode(LedgerKeyContractCode { hash }),
        ttl,
    );
}

/// Cien ledgers después de abrir, cobra un sobre de cada llave con el TTL de la clase en un valor
/// distinto. `redeem` lo sube a lo que falta para el plazo solo si es menor.
fn assert_redeem_extends(w: &World, set: impl Fn(u32, u32), get: impl Fn(u32) -> u32) {
    jump(&w.env, 100);
    let needed = NEEDED - 100;
    for (key_index, before, after) in [
        (0, needed + 1, needed + 1),
        (1, needed, needed),
        (2, needed - 1, needed),
        (3, 1, needed),
    ] {
        set(key_index, before);
        w.redeem(&w.sign(key_index, &w.account_merchant, 100, true))
            .unwrap();
        assert_eq!(get(key_index), after, "con {before}");
    }
}

/// [TM-PKT-18] El registro del bolsillo.
#[test]
fn ttl_per_key_class_pocket() {
    let w = World::opened();
    let key = DataKey::Pocket(w.args().pocket_id);
    assert_eq!(key.class(), UNTIL_DEADLINE);
    assert_eq!(entry_ttl(&w.env, &w.pocket, &key), NEEDED);
    assert_redeem_extends(
        &w,
        |_, ttl| set_entry_ttl(&w, &key, ttl),
        |_| entry_ttl(&w.env, &w.pocket, &key),
    );
}

/// [TM-PKT-18] Cada llave. Un cobro solo alarga la suya.
#[test]
fn ttl_per_key_class_key() {
    let w = World::opened();
    let key = |index| DataKey::Key(w.args().pocket_id, index);
    let ttl_of = |index| entry_ttl(&w.env, &w.pocket, &key(index));
    assert_eq!(key(0).class(), UNTIL_DEADLINE);
    for index in 0..5 {
        assert_eq!(ttl_of(index), NEEDED, "llave {index}");
    }
    assert_redeem_extends(&w, |index, ttl| set_entry_ttl(&w, &key(index), ttl), ttl_of);
    assert_eq!(ttl_of(4), NEEDED - 100);
}

/// [TM-PKT-18] La instancia, con el admin, el Pool y el activo dentro, y el Wasm. Nacen en el
/// máximo de la red, y con varios bolsillos abiertos viven lo que pide el más largo.
#[test]
fn ttl_per_key_class_instance_and_wasm() {
    let w = World::new();
    for class in [
        Role::Admin.class(),
        DataKey::Pool.class(),
        DataKey::Asset.class(),
    ] {
        assert_eq!(class, INSTANCE);
    }
    let max = max_ttl(&w.env);
    assert_eq!(shared_ttl(&w.env, &w.pocket), (max, max));

    set_shared_ttl(&w, 1);
    w.open(&w.args()).unwrap();
    assert_eq!(shared_ttl(&w.env, &w.pocket), (NEEDED, NEEDED));
    let shorter = Open {
        pocket_id: BytesN::from_array(&w.env, &[1; 32]),
        valid_until: NOW + 1,
        redeem_until: NOW + 2,
        ..w.args()
    };
    w.open(&shorter).unwrap();
    assert_eq!(shared_ttl(&w.env, &w.pocket), (NEEDED, NEEDED));

    assert_redeem_extends(
        &w,
        |_, ttl| set_shared_ttl(&w, ttl),
        |_| {
            let (instance, wasm) = shared_ttl(&w.env, &w.pocket);
            assert_eq!(instance, wasm);
            instance
        },
    );
}

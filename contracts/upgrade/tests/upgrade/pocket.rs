//! La actualización de `pocket` con un bolsillo abierto, sobre su Wasm compilado y el de los
//! contratos de v2 por los que cobra.
//!
//! Los sobres son los de los vectores: la red es la de testnet y `pocket` va en su dirección, que
//! es lo que firmó cada llave.

use super::*;
use ::pocket::{Error, KeyState, PocketContractClient, PocketState};
use raiz_common::testutils::shared_ttl;
use serde_json::Value;

fn bytes<const N: usize>(env: &Env, hex: &Value) -> BytesN<N> {
    let hex = hex.as_str().unwrap();
    BytesN::from_array(
        env,
        &core::array::from_fn(|at| u8::from_str_radix(&hex[2 * at..2 * at + 2], 16).unwrap()),
    )
}

fn address(env: &Env, strkey: &Value) -> Address {
    Address::from_str(env, strkey.as_str().unwrap())
}

fn units(amount: &Value) -> i128 {
    amount.as_str().unwrap().parse().unwrap()
}

/// [TM-PKT-253] Solo el admin cambia el código. Un bolsillo abierto conserva sus fondos y sus llaves,
/// y el código nuevo lo cobra y lo reembolsa.
#[test]
fn only_the_admin_upgrades_pocket_and_open_pockets_stay() {
    let w = World::new();
    let env = &w.env;
    let vectors: Value =
        serde_json::from_str(include_str!("../../../vectors/pocket/envelope-v1.json")).unwrap();
    let data = &vectors["pocket"];
    env.ledger()
        .set_network_id(bytes(env, &data["networkId"]).to_array());
    let pocket = address(env, &data["contract"]);
    env.register_at(
        &pocket,
        wasm("wasm", "pocket").as_slice(),
        (&w.admin, &w.pool),
    );
    let client = PocketContractClient::new(env, &pocket);
    let balance = |who: &Address| token::Client::new(env, &w.usdc).balance(who);

    // Dos sobres para el mismo comercio, que es un contrato: uno se cobra antes y otro después.
    let sealed = |name: &str| {
        let valid = vectors["envelopes"]["valid"].as_array().unwrap();
        valid
            .iter()
            .find(|envelope| envelope["name"] == name)
            .unwrap()
    };
    let (first, second) = (sealed("contract_at_the_cap"), sealed("last_key_index"));
    let merchant = address(env, &first["merchant"]);
    w.pool_client().register_merchant(
        &merchant,
        &w.territory,
        &String::from_str(env, "Cafe"),
        &Symbol::new(env, "cafe"),
        &4_597,
        &-74_073,
        &BytesN::from_array(env, &[9; 32]),
    );

    // Un bolsillo con las 16 llaves de los vectores.
    let id: BytesN<32> = bytes(env, &data["pocketId"]);
    let keys = data["publicKeys"].as_array().unwrap();
    let public_keys = Vec::from_iter(env, keys.iter().map(|key| bytes(env, key)));
    let now = env.ledger().sequence();
    token::StellarAssetClient::new(env, &w.usdc).mint(&w.payer, &5_000_000_000);
    let funds = balance(&w.payer);
    let locked = client.open(
        &w.payer,
        &id,
        &public_keys,
        &units(&data["cap"]),
        &(now + 100),
        &(now + 200),
        &BytesN::from_array(env, &[5; 32]),
    );

    // Desde aquí, nadie firma nada que el test no pida.
    sign_nothing(env);
    let redeem = |envelope: &Value| {
        let paid = client.try_redeem(
            &id,
            &(envelope["keyIndex"].as_u64().unwrap() as u32),
            &merchant,
            &units(&envelope["amount"]),
            &envelope["contribute"].as_bool().unwrap(),
            &bytes(env, &envelope["signature"]),
        );
        paid.map(|contribution| contribution.unwrap())
    };
    assert_eq!(redeem(first), Ok(units(&first["contribution"])));
    let spent = units(&first["amount"]) + units(&first["contribution"]);

    jump(env, 50);
    let reads = || {
        std::vec![
            scval(env, client.config()),
            scval(env, client.status(&id)),
            scval(env, balance(&pocket)),
        ]
    };
    let before = reads();
    assert_eq!(w.version_at(&pocket), 1);

    let wasm_hash = w.upload_fixture("pocket");
    for (who, signer) in [
        ("el operador", Some(&w.operator)),
        ("quien abrió el bolsillo", Some(&w.payer)),
        ("nadie", None),
    ] {
        assert_eq!(
            w.upgrade_at(&pocket, signer, &wasm_hash),
            Err(NO_AUTH.into()),
            "con la firma de {who} no se actualiza"
        );
        assert_eq!(w.version_at(&pocket), 1);
    }
    assert_eq!(w.upgrade_at(&pocket, Some(&w.admin), &wasm_hash), Ok(()));
    assert_eq!(events_of(env, &pocket), [upgraded(env, &wasm_hash)]);
    assert_eq!(w.version_at(&pocket), 2);

    // Lo guardado sigue igual, y el código nuevo no vence antes que un bolsillo: queda en el máximo.
    assert_eq!(reads(), before);
    assert_eq!(shared_ttl(env, &pocket), (max_ttl(env), max_ttl(env)));

    sign_nothing(env);
    assert_eq!(redeem(first), Err(Ok(Error::KeyUsed)));
    assert_eq!(redeem(second), Ok(0));
    let left = locked - spent - units(&second["amount"]);
    env.ledger().set_sequence_number(now + 201);
    assert_eq!(client.refund(&id), left);
    assert_eq!(balance(&pocket), 0);
    assert_eq!(balance(&w.payer), funds - locked + left);
    let status = client.status(&id);
    assert_eq!(status.state, PocketState::Refunded);
    let digest = bytes(env, &first["digest"]);
    assert_eq!(
        status.keys.get_unchecked(2).state,
        KeyState::Redeemed(digest)
    );
}

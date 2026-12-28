//! Los vectores: los del sobre, que se generan en Node; los del aporte de v2, y los del contrato,
//! que salen de aquí.

use super::stage::NETWORK_PASSPHRASE;
use super::world::{decode, units, Open, World, ABORTED};
use crate::{
    DataKey, KeyState, PocketState, CONTRIBUTION_BPS, MAX_KEYS, MAX_WINDOW, REFUND_MARGIN,
};
use raiz_common::testutils::{events_of, WireEvent};
use rewards::RewardsContractClient;
use serde_json::{json, Value};
use soroban_sdk::{
    testutils::{Events as _, Ledger as _},
    xdr::{ContractEventBody, Limits, ReadXdr, ScAddress, ScVal, WriteXdr},
    Address, IntoVal, TryFromVal, Val,
};
use std::{format, path::Path, string::String, string::ToString, vec::Vec};

/// [TM-PKT-19] El contrato rearma, byte a byte, los mensajes que firmó Node, y rechaza cada sobre
/// que los vectores dan por malo. Que paga los buenos lo prueba
/// `pool_v2_payment_with_contract_payer_real_auth`.
#[test]
fn envelope_fixture_v1_matches() {
    let w = World::new();
    let constants = &w.fixture["constants"];
    assert_eq!(constants["maxKeys"], MAX_KEYS);
    assert_eq!(constants["maxWindowLedgers"], MAX_WINDOW);
    assert_eq!(constants["refundMarginLedgers"], REFUND_MARGIN);
    assert_eq!(constants["contributionBps"], CONTRIBUTION_BPS);

    let open = Open {
        public_keys: w.keys(16),
        ..w.args()
    };
    w.open(&open).unwrap();
    let before = w.client().status(&open.pocket_id);
    for vector in w.vectors("valid") {
        let envelope = w.envelope(vector);
        let message: std::vec::Vec<u8> = w.message(&envelope).iter().collect();
        assert_eq!(message, decode(&vector["message"]), "{}", vector["name"]);
        assert_eq!(w.digest(&envelope), w.bytes(&vector["digest"]));
    }
    for vector in w.vectors("invalid") {
        let envelope = w.envelope(vector);
        let message: std::vec::Vec<u8> = w.message(&envelope).iter().collect();
        assert_eq!(message, decode(&vector["message"]), "{}", vector["name"]);
        assert_eq!(w.redeem(&envelope), Err(ABORTED), "{}", vector["name"]);
    }
    assert_eq!(before.state, PocketState::Open);
    assert_eq!(w.client().status(&open.pocket_id), before);
}

fn scval(value: &Value) -> ScVal {
    ScVal::from_xdr_base64(value["xdr"].as_str().unwrap(), Limits::none()).unwrap()
}

/// [TM-PKT-16] Los pagos de los vectores de v2, hechos con sobres: el mismo aporte, los mismos
/// cambios de saldo, con `pocket` en el lugar de quien paga, y el mismo evento del Pool.
#[test]
fn contribution_vectors_v2() {
    let vectors = include_str!("../../../vectors/payment_v2.json");
    let vectors: Value = serde_json::from_str(vectors).unwrap();
    let w = World::new();
    let merchant = vectors["addresses"]["merchant"].as_str().unwrap();
    let merchant = Address::from_str(&w.env, merchant);
    w.open_account(&merchant);
    w.verify(&merchant);
    let open = Open {
        public_keys: w.keys(16),
        ..w.args()
    };
    w.open(&open).unwrap();

    for (key, case) in (0..).zip(vectors["cases"].as_array().unwrap()) {
        let name = &case["name"];
        let args = case["invocation"]["args"].as_array().unwrap();
        let (price, contribute) = (units(&args[2]["value"]), &args[3]["value"]);
        let envelope = w.sign(key, &merchant, price, contribute.as_bool().unwrap());
        let balances = || [&w.pocket, &merchant, &w.pool].map(|who| w.balance(who));

        let before = balances();
        let returned = units(&case["returns"]["value"]);
        assert_eq!(w.redeem(&envelope), Ok(returned), "{name}");
        let events = events_of(&w.env, &w.pool);

        let changes = &case["balance_changes"];
        let changes = ["payer", "merchant", "pool"].map(|who| units(&changes[who]));
        let after = balances();
        assert_eq!(
            [0, 1, 2].map(|who| after[who] - before[who]),
            changes,
            "{name}"
        );
        let topics = case["event"]["topics"].as_array().unwrap();
        let expected: WireEvent = (
            topics.iter().map(scval).collect(),
            scval(&case["event"]["data"]),
        );
        assert_eq!(events, [expected], "{name}");
    }
}

/// [TM-PKT-17] Los puntos son de quien el Pool ve pagar, y es `pocket`: quien abrió el bolsillo no
/// recibe ninguno, y nadie los puede canjear.
#[test]
fn points_accrue_to_pocket_contract() {
    let w = World::opened();
    // El aporte de 26 USDC es 0,52, y da un punto por centavo.
    let cap = w.args().cap;
    w.redeem(&w.sign(0, &w.account_merchant, cap, true))
        .unwrap();
    let rewards = RewardsContractClient::new(&w.env, &w.rewards);
    assert_eq!(rewards.get_points(&w.pocket), 52);
    assert_eq!(rewards.get_points(&w.payer), 0);
}

fn base64(value: &impl WriteXdr) -> String {
    value.to_xdr_base64(Limits::none()).unwrap()
}

fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

fn strkey(address: &Address) -> String {
    ScAddress::try_from(address).unwrap().to_string()
}

/// El registro del bolsillo tal como queda guardado: su clave y su valor. Es lo que da
/// `getLedgerEntries`, y el único sitio que dice qué cuenta lo abrió.
fn record(w: &World) -> Value {
    let (key, value) = w.env.as_contract(&w.pocket, || {
        let key: Val = DataKey::Pocket(w.args().pocket_id).into_val(&w.env);
        let value: Val = w.env.storage().persistent().get(&key).unwrap();
        (key, value)
    });
    let xdr = |value: &Val| base64(&ScVal::try_from_val(&w.env, value).unwrap());
    json!({ "key": xdr(&key), "value": xdr(&value) })
}

/// Montos pagados con un sobre y el aporte que movió el contrato: los más pequeños, donde se ve que
/// redondea hacia abajo; dos en los que falla una cuenta con decimales, y los mayores, hasta el tope.
/// Sin señal, la app calcula el aporte para enseñarlo, y tiene que dar lo mismo.
fn contributions() -> Vec<Value> {
    let w = World::new();
    let open = Open {
        public_keys: w.keys(16),
        ..w.args()
    };
    w.open(&open).unwrap();
    let amounts = [
        1,
        49,
        50,
        99,
        87_000,
        300_000,
        123_456_789,
        open.cap - 1,
        open.cap,
    ];
    let paid = (0..).zip(amounts).map(|(key, amount)| {
        let envelope = w.sign(key, &w.account_merchant, amount, true);
        let contribution = w.redeem(&envelope).unwrap();
        json!({ "amount": amount.to_string(), "contribution": contribution.to_string() })
    });
    paid.collect()
}

/// Lo que acaba de pasar en `function`: sus argumentos, lo que devolvió, los eventos de toda la
/// llamada en su orden y el `status` en que deja el bolsillo.
fn call(w: &World, function: &str, args: &[(&str, Val)], returned: i128) -> Value {
    let args = args.iter().map(|(name, value)| {
        let value = ScVal::try_from_val(&w.env, value).unwrap();
        json!({ "name": name, "xdr": base64(&value) })
    });
    let args: Vec<Value> = args.collect();
    // Antes de `status`: el entorno solo guarda los eventos de la última llamada.
    let events = w.env.events().all();
    let events = events.events().iter().map(|event| {
        let ContractEventBody::V0(body) = &event.body;
        json!({
            "contract": ScAddress::Contract(event.contract_id.clone().unwrap()).to_string(),
            "topics": body.topics.iter().map(base64).collect::<Vec<_>>(),
            "data": base64(&body.data),
        })
    });
    let events: Vec<Value> = events.collect();

    let status = w.client().status(&w.args().pocket_id);
    let keys = status.keys.iter().map(|key| {
        let public_key = hex(&key.public_key.to_array());
        match key.state {
            KeyState::Unused => json!({ "publicKey": public_key, "state": "Unused" }),
            KeyState::Refunded => json!({ "publicKey": public_key, "state": "Refunded" }),
            KeyState::Redeemed(digest) => json!({
                "publicKey": public_key, "state": "Redeemed", "digest": hex(&digest.to_array()),
            }),
        }
    });
    let keys: Vec<Value> = keys.collect();
    let value: Val = status.clone().into_val(&w.env);
    json!({
        "function": function,
        "args": args,
        "returns": returned.to_string(),
        "events": events,
        "status": {
            "xdr": base64(&ScVal::try_from_val(&w.env, &value).unwrap()),
            "state": format!("{:?}", status.state),
            "asset": strkey(&status.asset),
            "cap": status.cap.to_string(),
            "remaining": status.remaining.to_string(),
            "validUntil": status.valid_until,
            "redeemUntil": status.redeem_until,
            "attestationHash": hex(&status.attestation_hash.to_array()),
            "keys": keys,
        },
    })
}

/// Abrir, cobrar un sobre y reembolsar, hecho con el contrato de verdad y escrito en XDR. Con esto
/// prueban sus decodificadores la herramienta de evidencia, el relayer y la app.
/// `UPDATE_VECTORS=1` reescribe el archivo.
#[test]
fn contract_v1_json() {
    let w = World::new();
    let env = &w.env;
    let open = w.args();
    let pocket_id = open.pocket_id.into_val(env);

    let locked = w.open(&open).unwrap();
    let args = [
        ("payer", open.payer.into_val(env)),
        ("pocket_id", pocket_id),
        ("public_keys", open.public_keys.into_val(env)),
        ("cap", open.cap.into_val(env)),
        ("valid_until", open.valid_until.into_val(env)),
        ("redeem_until", open.redeem_until.into_val(env)),
        ("attestation_hash", open.attestation_hash.into_val(env)),
    ];
    let opened = call(&w, "open", &args, locked);
    let record = record(&w);

    let envelope = w.envelope(&w.vectors("valid")[0]);
    let contribution = w.redeem(&envelope).unwrap();
    let args = [
        ("pocket_id", pocket_id),
        ("key_index", envelope.key_index.into_val(env)),
        ("merchant", envelope.merchant.into_val(env)),
        ("amount", envelope.amount.into_val(env)),
        ("contribute", envelope.contribute.into_val(env)),
        ("signature", envelope.signature.into_val(env)),
    ];
    let redeemed = call(&w, "redeem", &args, contribution);

    env.ledger().set_sequence_number(open.redeem_until + 1);
    let amount = w.refund(&open.pocket_id).unwrap();
    let refunded = call(&w, "refund", &[("pocket_id", pocket_id)], amount);

    let document = json!({
        "schema": "raiz-vectors/pocket-contract/1",
        "notes": [
            "Lo escribe el test contract_v1_json de contracts/pocket, con los contratos de verdad. No se edita a mano: UPDATE_VECTORS=1 cargo test -p pocket contract_v1_json.",
            "El bolsillo de envelope-v1.json con sus cinco primeras llaves: se abre, se cobra el primer sobre de esos vectores y, un ledger después de redeem_until, se reembolsa.",
            "Cada llamada lleva sus argumentos en orden, lo que devuelve, todos los eventos que se emiten en ella y el status que deja. Los xdr son un ScVal en base64, como los da el RPC.",
            "Los montos van como texto, en unidades mínimas del activo. territory es el del comercio, al que va el aporte.",
            "record es el registro del bolsillo recién abierto, como lo guarda el contrato: su clave y su valor. contributions son otros montos, pagados con sobres de otro bolsillo igual, y el aporte de cada uno.",
        ],
        "networkPassphrase": NETWORK_PASSPHRASE,
        "addresses": {
            "pocket": strkey(&w.pocket),
            "pool": strkey(&w.pool),
            "asset": strkey(&w.usdc),
            "payer": strkey(&w.payer),
            "merchant": strkey(&w.account_merchant),
        },
        "territory": hex(&w.territory.to_array()),
        "calls": [opened, redeemed, refunded],
        "record": record,
        "contributions": contributions(),
    });

    let path = Path::new(env!("CARGO_MANIFEST_DIR")).join("../vectors/pocket/contract-v1.json");
    if std::env::var("UPDATE_VECTORS").as_deref() == Ok("1") {
        let text = serde_json::to_string_pretty(&document).unwrap() + "\n";
        std::fs::write(&path, text).unwrap();
        return;
    }
    let stored = std::fs::read_to_string(&path).unwrap();
    let stored: Value = serde_json::from_str(&stored).unwrap();
    assert_eq!(
        stored, document,
        "si el cambio es el esperado, UPDATE_VECTORS=1"
    );
}

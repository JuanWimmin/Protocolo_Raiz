//! Los vectores: los del sobre, que se generan en Node, y los del aporte de v2.

use super::world::{decode, units, Open, World, ABORTED};
use crate::{PocketState, CONTRIBUTION_BPS, MAX_KEYS, MAX_WINDOW, REFUND_MARGIN};
use raiz_common::testutils::{events_of, WireEvent};
use rewards::RewardsContractClient;
use serde_json::Value;
use soroban_sdk::{
    xdr::{Limits, ReadXdr, ScVal},
    Address,
};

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

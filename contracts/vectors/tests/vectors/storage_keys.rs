//! `vectors/storage_keys.json`: una clave de ejemplo de cada clase de `key-classes.json`, en XDR,
//! tal como la codifica el propio contrato, y la de su entrada en el ledger. Es la referencia
//! contra la que la CLI de TTL del E4 (`tools/ttl`) prueba su codificador: una clave mal
//! codificada se lee como "no existe" y nunca se extiende.
//!
//! Cada clave sale del tipo de verdad (el `DataKey` de cada contrato y `raiz_common::Role`), con
//! la codificación de `#[contracttype]`, y su durabilidad, de su `class()`. Que haya un ejemplo
//! por cada variante lo comprueba el test contra la especificación de cada `DataKey`, como hace
//! `key_classes`. El saldo en el contrato del activo sale del almacenamiento del contrato del
//! activo de verdad (el del host), después de acuñar a nombre del Pool.

use crate::json::{base64, hex, obj, string, strings, strkey, Json};
use crate::key_classes;
use crate::stage;
use raiz_common::keys::{Durability, KeyClass};
use raiz_common::Role;
use soroban_sdk::{
    testutils::storage::Persistent as _,
    token::StellarAssetClient,
    xdr::{
        ContractDataDurability, Hash, LedgerKey, LedgerKeyContractCode, LedgerKeyContractData,
        ScAddress, ScVal,
    },
    Address, BytesN, Env, IntoVal, TryFromVal, Val,
};

/// Un argumento de ejemplo, con el nombre de su tipo como en `key-classes.json`.
enum Arg {
    Bytes32(BytesN<32>),
    Address(Address),
    U64(u64),
}

impl Arg {
    /// El tipo y el valor como texto: los `BytesN<32>` en hexadecimal, las direcciones como `G…`
    /// o `C…` y los `u64` como cadena decimal, que es como los escribe la CLI de TTL.
    fn json(&self) -> Json {
        let (type_, value) = match self {
            Arg::Bytes32(bytes) => ("BytesN<32>", hex(&bytes.to_array())),
            Arg::Address(address) => ("Address", strkey(address)),
            Arg::U64(n) => ("u64", n.to_string()),
        };
        obj([("type", string(type_)), ("value", string(value))])
    }
}

/// Una clave de ejemplo de una clase: la variante, sus argumentos, la clave ya convertida en
/// `Val` por su tipo de verdad y la clase que ese tipo le da.
struct Example {
    variant: &'static str,
    args: Vec<Arg>,
    key: Val,
    class: KeyClass,
}

/// Los argumentos de ejemplo. Las cuentas salen de `SHA-256("raiz/vectors/<rol>")`, como en el
/// resto de los vectores; los números son distintos entre sí y distintos de cero, para que un
/// argumento cambiado de sitio no pase por bueno.
struct Samples {
    territory: BytesN<32>,
    merchant: Address,
    resident: Address,
    payer: Address,
}

pub fn document() -> Json {
    let env = &stage::env();
    let s = Samples {
        territory: stage::territory(env),
        merchant: stage::account(env, "merchant"),
        resident: stage::account(env, "resident"),
        payer: stage::account(env, "payer"),
    };
    let contracts: [(&str, Vec<Example>, Vec<String>); 5] = [
        (
            "pool",
            pool_examples(env, &s),
            expected(env, &["Admin", "Operator"], &pool::DataKey::spec_xdr()),
        ),
        (
            "governance",
            governance_examples(env, &s),
            expected(env, &["Admin", "Operator"], &governance::DataKey::spec_xdr()),
        ),
        (
            "treasury",
            treasury_examples(env, &s),
            expected(env, &["Admin"], &treasury::DataKey::spec_xdr()),
        ),
        (
            "rewards",
            rewards_examples(env, &s),
            expected(env, &["Admin", "Operator"], &rewards::DataKey::spec_xdr()),
        ),
        (
            "yield_adapter",
            adapter_examples(env, &s),
            expected(env, &["Admin"], &yield_adapter::DataKey::spec_xdr()),
        ),
    ];

    let mut by_contract = Vec::new();
    for (name, examples, expected) in contracts {
        let got: Vec<String> = examples.iter().map(|e| e.variant.to_string()).collect();
        assert_eq!(
            got, expected,
            "{name}: los ejemplos de storage_keys tienen que ser uno por clase, en el orden de \
             key-classes.json (los roles que guarda y después su DataKey)"
        );
        let id = stage::contract(env, name);
        let wasm_hash = stage::sha256(env, &format!("raiz/vectors/wasm/{name}")).to_array();
        let classes = examples
            .iter()
            .map(|example| class(env, &id, example))
            .collect();
        by_contract.push((
            name.to_string(),
            obj([
                ("id", string(strkey(&id))),
                (
                    "instance",
                    obj([(
                        "ledger_key",
                        string(base64(&contract_data(&id, ScVal::LedgerKeyContractInstance))),
                    )]),
                ),
                (
                    "wasm",
                    obj([
                        ("hash", string(hex(&wasm_hash))),
                        (
                            "ledger_key",
                            string(base64(&LedgerKey::ContractCode(LedgerKeyContractCode {
                                hash: Hash(wasm_hash),
                            }))),
                        ),
                    ]),
                ),
                ("classes", Json::Arr(classes)),
            ]),
        ));
    }

    obj([
        ("schema", string("raiz-vectors/storage-keys/1")),
        (
            "notes",
            strings(&[
                "Generado por el test `vectors` de contracts/vectors con los tipos de verdad de los contratos. No se edita a mano: UPDATE_VECTORS=1 cargo test -p raiz-vectors.",
                "Una clave de ejemplo por cada clase de contracts/key-classes.json, en su mismo orden, para probar contra ella el codificador de la CLI de TTL (tools/ttl). key es la clave (un ScVal) en XDR base64, como la codifica el DataKey del contrato (o raiz_common::Role); ledger_key, la de su entrada en el ledger (LedgerKey::ContractData, persistente, en el contrato id). Las clases de instancia no tienen ledger_key: viven dentro de la entrada de instancia.",
                "args: el tipo de cada argumento, como en key-classes.json, y su valor como texto: BytesN<32> en hexadecimal, Address como G… o C…, u64 como cadena decimal.",
                "Los ID de los contratos y las cuentas salen de SHA-256(\"raiz/vectors/<rol>\"); el territorio es SHA-256(\"raiz/territory/la-candelaria\") (4.6). El wasm.hash es SHA-256(\"raiz/vectors/wasm/<contrato>\"), un valor fijo: instance y wasm traen la clave de la entrada de instancia y la del código.",
                "foreign.asset: el saldo de un contrato en el contrato del activo (el USDC de Blend en testnet, con su dirección real), sacado de su almacenamiento después de acuñar a nombre del Pool. Para el contrato del activo es la variante Balance de su DataKey, persistente.",
            ]),
        ),
        ("network_passphrase", string(stage::NETWORK_PASSPHRASE)),
        ("contracts", Json::Obj(by_contract)),
        ("foreign", obj([("asset", asset_balance(env))])),
    ])
}

/// Los nombres de las clases de un contrato, en el orden de `key-classes.json`: los roles que
/// guarda y las variantes de su `DataKey`, según su especificación.
fn expected(env: &Env, roles: &[&str], spec: &[u8]) -> Vec<String> {
    let mut names: Vec<String> = roles.iter().map(|role| role.to_string()).collect();
    names.extend(key_classes::variants(env, spec).into_iter().map(|v| v.name));
    names
}

fn class(env: &Env, contract: &Address, example: &Example) -> Json {
    let key = ScVal::try_from_val(env, &example.key).unwrap();
    assert_eq!(
        variant_of(&key),
        example.variant,
        "el ejemplo de {} está mal rotulado",
        example.variant
    );
    let mut fields = vec![
        ("variant".to_string(), string(example.variant)),
        (
            "args".to_string(),
            Json::Arr(example.args.iter().map(Arg::json).collect()),
        ),
        (
            "durability".to_string(),
            string(example.class.durability.name()),
        ),
        ("key".to_string(), string(base64(&key))),
    ];
    if example.class.durability == Durability::Persistent {
        fields.push((
            "ledger_key".to_string(),
            string(base64(&contract_data(contract, key))),
        ));
    }
    Json::Obj(fields)
}

fn contract_data(contract: &Address, key: ScVal) -> LedgerKey {
    LedgerKey::ContractData(LedgerKeyContractData {
        contract: ScAddress::try_from(contract).unwrap(),
        key,
        durability: ContractDataDurability::Persistent,
    })
}

/// El nombre de la variante de una clave: el primer elemento de su vector.
fn variant_of(key: &ScVal) -> String {
    match key {
        ScVal::Vec(Some(items)) => match items.as_slice().first() {
            Some(ScVal::Symbol(name)) => name.to_utf8_string().unwrap(),
            _ => panic!("{key:?} no empieza por el nombre de una variante"),
        },
        _ => panic!("{key:?} no es la clave de una variante"),
    }
}

fn role(env: &Env, role: Role, variant: &'static str) -> Example {
    let class = role.class();
    Example {
        variant,
        args: vec![],
        key: role.into_val(env),
        class,
    }
}

fn pool_examples(env: &Env, s: &Samples) -> Vec<Example> {
    use pool::DataKey as K;
    let ex = |variant: &'static str, args: Vec<Arg>, key: K| Example {
        variant,
        args,
        class: key.class(),
        key: key.into_val(env),
    };
    let t = &s.territory;
    vec![
        role(env, Role::Admin, "Admin"),
        role(env, Role::Operator, "Operator"),
        ex("Asset", vec![], K::Asset),
        ex("Treasury", vec![], K::Treasury),
        ex("Rewards", vec![], K::Rewards),
        ex("YieldAdapter", vec![], K::YieldAdapter),
        ex("CushionBps", vec![], K::CushionBps),
        ex("Territory", vec![Arg::Bytes32(t.clone())], K::Territory(t.clone())),
        ex(
            "Merchant",
            vec![Arg::Address(s.merchant.clone())],
            K::Merchant(s.merchant.clone()),
        ),
        ex(
            "TerritoryMerchants",
            vec![Arg::Bytes32(t.clone())],
            K::TerritoryMerchants(t.clone()),
        ),
        ex("AllTerritories", vec![], K::AllTerritories),
    ]
}

fn governance_examples(env: &Env, s: &Samples) -> Vec<Example> {
    use governance::DataKey as K;
    let ex = |variant: &'static str, args: Vec<Arg>, key: K| Example {
        variant,
        args,
        class: key.class(),
        key: key.into_val(env),
    };
    let t = &s.territory;
    vec![
        role(env, Role::Admin, "Admin"),
        role(env, Role::Operator, "Operator"),
        ex("Treasury", vec![], K::Treasury),
        ex(
            "TerritoryAdmin",
            vec![Arg::Bytes32(t.clone())],
            K::TerritoryAdmin(t.clone()),
        ),
        ex(
            "Credential",
            vec![Arg::Address(s.resident.clone())],
            K::Credential(s.resident.clone()),
        ),
        ex("Proposal", vec![Arg::U64(7)], K::Proposal(7)),
        ex("ProposalCount", vec![], K::ProposalCount),
        ex("Census", vec![Arg::Bytes32(t.clone())], K::Census(t.clone())),
        ex(
            "TerritoryProposals",
            vec![Arg::Bytes32(t.clone())],
            K::TerritoryProposals(t.clone()),
        ),
        ex(
            "Vote",
            vec![Arg::U64(7), Arg::Address(s.resident.clone())],
            K::Vote(7, s.resident.clone()),
        ),
    ]
}

fn treasury_examples(env: &Env, s: &Samples) -> Vec<Example> {
    use treasury::DataKey as K;
    let ex = |variant: &'static str, args: Vec<Arg>, key: K| Example {
        variant,
        args,
        class: key.class(),
        key: key.into_val(env),
    };
    let t = &s.territory;
    vec![
        role(env, Role::Admin, "Admin"),
        ex("Pool", vec![], K::Pool),
        ex("Governance", vec![], K::Governance),
        ex("Execution", vec![Arg::U64(3)], K::Execution(3)),
        ex(
            "ExecutionCount",
            vec![Arg::Bytes32(t.clone())],
            K::ExecutionCount(t.clone()),
        ),
        ex(
            "TerritoryExecutions",
            vec![Arg::Bytes32(t.clone())],
            K::TerritoryExecutions(t.clone()),
        ),
        ex("TotalExecutions", vec![], K::TotalExecutions),
    ]
}

fn rewards_examples(env: &Env, s: &Samples) -> Vec<Example> {
    use rewards::DataKey as K;
    let ex = |variant: &'static str, args: Vec<Arg>, key: K| Example {
        variant,
        args,
        class: key.class(),
        key: key.into_val(env),
    };
    let t = &s.territory;
    vec![
        role(env, Role::Admin, "Admin"),
        role(env, Role::Operator, "Operator"),
        ex("Pool", vec![], K::Pool),
        ex(
            "Points",
            vec![Arg::Address(s.payer.clone())],
            K::Points(s.payer.clone()),
        ),
        ex("Reward", vec![Arg::U64(2)], K::Reward(2)),
        ex("RewardCount", vec![], K::RewardCount),
        ex("Redemption", vec![Arg::U64(5)], K::Redemption(5)),
        ex("RedemptionCount", vec![], K::RedemptionCount),
        ex(
            "TerritoryRewards",
            vec![Arg::Bytes32(t.clone())],
            K::TerritoryRewards(t.clone()),
        ),
    ]
}

fn adapter_examples(env: &Env, s: &Samples) -> Vec<Example> {
    use yield_adapter::DataKey as K;
    let ex = |variant: &'static str, args: Vec<Arg>, key: K| Example {
        variant,
        args,
        class: key.class(),
        key: key.into_val(env),
    };
    let t = &s.territory;
    vec![
        role(env, Role::Admin, "Admin"),
        ex("Pool", vec![], K::Pool),
        ex("BlendPool", vec![], K::BlendPool),
        ex("Asset", vec![], K::Asset),
        ex("Shares", vec![Arg::Bytes32(t.clone())], K::Shares(t.clone())),
        ex("TotalShares", vec![], K::TotalShares),
    ]
}

/// El saldo del Pool en el contrato del activo: se acuña a su nombre y se busca la clave en el
/// almacenamiento persistente de ese contrato, que es el del host.
fn asset_balance(env: &Env) -> Json {
    let (asset, _) = stage::usdc(env);
    let pool = stage::contract(env, "pool");
    StellarAssetClient::new(env, &asset).mint(&pool, &10_000_000);
    let stored = env.as_contract(&asset, || env.storage().persistent().all());
    let balances: Vec<ScVal> = stored
        .keys()
        .iter()
        .map(|key| ScVal::try_from_val(env, &key).unwrap())
        .filter(|key| variant_of(key) == "Balance")
        .collect();
    assert_eq!(
        balances.len(),
        1,
        "después de acuñar al Pool tiene que haber un solo saldo en el contrato del activo"
    );
    let key = balances.into_iter().next().unwrap();
    let ScVal::Vec(Some(items)) = &key else {
        unreachable!()
    };
    assert_eq!(
        items.as_slice().get(1),
        Some(&ScVal::Address(ScAddress::try_from(&pool).unwrap())),
        "la clave del saldo no es la del Pool"
    );
    obj([
        ("id", string(strkey(&asset))),
        (
            "classes",
            Json::Arr(vec![obj([
                ("variant", string("Balance")),
                ("args", Json::Arr(vec![Arg::Address(pool.clone()).json()])),
                ("durability", string("persistent")),
                ("key", string(base64(&key))),
                ("ledger_key", string(base64(&contract_data(&asset, key)))),
            ])]),
        ),
    ])
}

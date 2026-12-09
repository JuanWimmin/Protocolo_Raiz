//! Vectores del Pool: los pagos de 7.2.4 (`payment_v2.json`), un ejemplo de cada evento que
//! emite (`events.json`) y sus errores (`errors.json`).
//!
//! Todo sale del contrato de verdad. Antes de escribir un evento, se compara con el que dice la
//! sección 4.2, escrito aquí a mano: si el contrato emitiera otra cosa, el test falla en vez de
//! exportarla.

use crate::json::{self, obj, string, strings, Json};
use crate::stage;
use pool::{PoolContract, PoolContractClient};
use raiz_common::testutils::{events_of, wire_event, WireEvent};
use rewards::RewardsContract;
use soroban_sdk::{
    contract, contractimpl, contracttype,
    testutils::{AuthorizedFunction, AuthorizedInvocation},
    token,
    xdr::{self, ScVal},
    Address, BytesN, Env, IntoVal, Map, Symbol, TryFromVal, Val,
};

// El aporte, en puntos básicos (4.2): c = piso(P × 200 / 10 000).
const CONTRIBUTION_BPS: i128 = 200;
// Lo que tiene el pagador antes de pagar: 100 USDC.
const PAYER_FUNDS: i128 = 1_000_000_000;

/// Un caso de `payment_v2.json`.
struct Case {
    name: &'static str,
    test: &'static str,
    description: &'static str,
    price: i128,
    contribute: bool,
}

// Los de 7.1: c = 0, c = 2 %, el borde en el que c redondea a 0 y el estado por defecto.
const CASES: [Case; 5] = [
    Case {
        name: "contribution-off",
        test: "CT-PAY-01",
        description: "Aporte apagado: c = 0. El comercio recibe P, el pagador pierde P y el Pool no recibe nada.",
        price: 42_000_000,
        contribute: false,
    },
    Case {
        name: "contribution-on",
        test: "CT-PAY-02",
        description: "Aporte encendido: c = piso(P × 200 / 10 000). El comercio recibe P, el Pool recibe c y el pagador pierde P + c.",
        price: 42_000_000,
        contribute: true,
    },
    Case {
        name: "rounds-to-zero",
        test: "CT-PAY-03",
        description: "Borde: con P de 1 a 49 stroops y el aporte encendido, c = 0. El evento dice contribute: true y contribution: 0, y no hay segunda transferencia.",
        price: 49,
        contribute: true,
    },
    Case {
        name: "first-contribution",
        test: "CT-PAY-03",
        description: "El otro lado del borde: con P = 50 y el aporte encendido, c = 1.",
        price: 50,
        contribute: true,
    },
    Case {
        name: "default",
        test: "CT-PAY-05",
        description: "Estado por defecto: aporte encendido. Lo elige el pagador, y la bandera viaja en la invocación que firma (authorization).",
        price: 100_000_000,
        contribute: true,
    },
];

/// Un comercio de los vectores: nombre inventado y una celda de La Candelaria.
pub(crate) struct Shop {
    role: &'static str,
    name: &'static str,
    category: &'static str,
    lat_e3: i32,
    lng_e3: i32,
}

pub(crate) const SHOP: Shop = Shop {
    role: "merchant",
    name: "Café de prueba",
    category: "cafe",
    lat_e3: 4_597,
    lng_e3: -74_073,
};

// El nombre es opcional: este comercio no lo tiene.
const OTHER_SHOP: Shop = Shop {
    role: "other-merchant",
    name: "",
    category: "artesania",
    lat_e3: 4_596,
    lng_e3: -74_070,
};

// ─────────────────────────────────────────────────────────────────────────────
// Un adaptador de rendimiento mínimo, con la interfaz que usa el Pool. Cada share vale 1,1
// unidades del activo: los vectores fijan los eventos del Pool, no el rendimiento de Blend, y
// así `amount` y `shares` no coinciden en sus eventos.
// ─────────────────────────────────────────────────────────────────────────────

#[contracttype]
enum AdapterKey {
    Asset,
    Shares(BytesN<32>),
}

#[contract]
pub struct FixedRateAdapter;

#[contractimpl]
impl FixedRateAdapter {
    pub fn __constructor(env: Env, asset: Address) {
        env.storage().instance().set(&AdapterKey::Asset, &asset);
    }

    pub fn deposit(env: Env, territory_id: BytesN<32>, amount: i128) -> i128 {
        let shares = amount * 10 / 11;
        let held = Self::shares_of(env.clone(), territory_id.clone());
        env.storage()
            .instance()
            .set(&AdapterKey::Shares(territory_id), &(held + shares));
        shares
    }

    pub fn withdraw(env: Env, territory_id: BytesN<32>, shares: i128, to: Address) -> i128 {
        let held = Self::shares_of(env.clone(), territory_id.clone());
        env.storage()
            .instance()
            .set(&AdapterKey::Shares(territory_id), &(held - shares));
        let amount = shares * 11 / 10;
        let asset: Address = env.storage().instance().get(&AdapterKey::Asset).unwrap();
        token::Client::new(&env, &asset).transfer(&env.current_contract_address(), &to, &amount);
        amount
    }

    pub fn shares_of(env: Env, territory_id: BytesN<32>) -> i128 {
        env.storage()
            .instance()
            .get(&AdapterKey::Shares(territory_id))
            .unwrap_or(0)
    }

    pub fn value_of(env: Env, territory_id: BytesN<32>) -> i128 {
        Self::shares_of(env, territory_id) * 11 / 10
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// El escenario
// ─────────────────────────────────────────────────────────────────────────────

/// El Pool desplegado con sus vecinos, y las direcciones de los roles. El escenario de
/// Governance parte de este.
pub(crate) struct Stage {
    pub(crate) env: Env,
    pub(crate) pool: PoolContractClient<'static>,
    pub(crate) asset: Address,
    pub(crate) asset_xdr: xdr::Asset,
    pub(crate) admin: Address,
    pub(crate) operator: Address,
    pub(crate) payer: Address,
    pub(crate) merchant: Address,
    pub(crate) rewards: Address,
    pub(crate) treasury: Address,
    pub(crate) adapter: Address,
    pub(crate) territory: BytesN<32>,
}

pub(crate) fn deploy() -> Stage {
    let env = stage::env();
    let (asset, asset_xdr) = stage::usdc(&env);
    let admin = stage::account(&env, "admin");
    let operator = stage::account(&env, "operator");
    // El pagador es un contrato, como la cuenta de una wallet con passkey; el comercio, una
    // cuenta `G…` con su línea de confianza.
    let payer = stage::contract(&env, "payer");
    let merchant = stage::account(&env, SHOP.role);
    stage::open_account(&env, &merchant);
    stage::open_trustline(&env, &merchant, &asset_xdr);
    let pool = stage::contract(&env, "pool");
    let rewards = stage::contract(&env, "rewards");
    // Aquí el Treasury es solo una dirección: lo despliega el escenario de Governance, el único
    // que lo ejercita.
    let treasury = stage::contract(&env, "treasury");
    let adapter = stage::contract(&env, "yield_adapter");
    env.register_at(&rewards, RewardsContract, (&admin, &operator, &pool));
    env.register_at(&adapter, FixedRateAdapter, (&asset,));
    env.register_at(
        &pool,
        PoolContract,
        (&admin, &operator, &asset, &treasury, &rewards, &adapter),
    );
    let territory = stage::territory(&env);
    let client = PoolContractClient::new(&env, &pool);
    Stage {
        env,
        pool: client,
        asset,
        asset_xdr,
        admin,
        operator,
        payer,
        merchant,
        rewards,
        treasury,
        adapter,
        territory,
    }
}

impl Stage {
    pub(crate) fn register_territory(&self) {
        let name = soroban_sdk::String::from_str(&self.env, stage::TERRITORY_NAME);
        self.pool.register_territory(&self.territory, &name);
    }

    pub(crate) fn register_merchant(&self, merchant: &Address, shop: &Shop) {
        let env = &self.env;
        self.pool.register_merchant(
            merchant,
            &self.territory,
            &soroban_sdk::String::from_str(env, shop.name),
            &Symbol::new(env, shop.category),
            &shop.lat_e3,
            &shop.lng_e3,
            &consent(env),
        );
    }

    pub(crate) fn fund_payer(&self) {
        token::StellarAssetClient::new(&self.env, &self.asset).mint(&self.payer, &PAYER_FUNDS);
    }

    fn balance(&self, address: &Address) -> i128 {
        token::Client::new(&self.env, &self.asset).balance(address)
    }

    /// Los roles de los vectores y sus direcciones.
    fn addresses(&self, extra: &[(&str, Address)]) -> Json {
        let mut fields = std::vec![
            ("pool", self.pool.address.clone()),
            ("asset", self.asset.clone()),
            (
                "asset_issuer",
                Address::from_str(&self.env, stage::USDC_ISSUER)
            ),
            ("rewards", self.rewards.clone()),
            ("treasury", self.treasury.clone()),
            ("yield_adapter", self.adapter.clone()),
            ("admin", self.admin.clone()),
            ("operator", self.operator.clone()),
            ("payer", self.payer.clone()),
            ("merchant", self.merchant.clone()),
        ];
        fields.extend(extra.iter().cloned());
        Json::Obj(
            fields
                .into_iter()
                .map(|(role, address)| (role.to_string(), string(json::strkey(&address))))
                .collect(),
        )
    }

    fn territory(&self) -> Json {
        obj([
            ("slug", string(stage::TERRITORY_SLUG)),
            ("name", string(stage::TERRITORY_NAME)),
            ("id", string(json::hex(&self.territory.to_array()))),
        ])
    }
}

/// El consentimiento de los comercios de los vectores: el hash de un texto inventado.
fn consent(env: &Env) -> BytesN<32> {
    stage::sha256(env, "raiz/vectors/consent")
}

fn scval(env: &Env, value: &impl IntoVal<Env, Val>) -> ScVal {
    ScVal::try_from_val(env, &value.into_val(env)).unwrap()
}

// ─────────────────────────────────────────────────────────────────────────────
// Los eventos de la sección 4.2, escritos a mano
// ─────────────────────────────────────────────────────────────────────────────

/// Los datos de un evento: un mapa de símbolo a valor.
pub(crate) fn data(env: &Env, fields: &[(&str, Val)]) -> Map<Symbol, Val> {
    let mut map = Map::new(env);
    for (key, value) in fields {
        map.set(Symbol::new(env, key), *value);
    }
    map
}

fn payment_event(st: &Stage, price: i128, contribution: i128, contribute: bool) -> WireEvent {
    let env = &st.env;
    wire_event(
        env,
        (
            Symbol::new(env, "payment_v2"),
            st.territory.clone(),
            st.merchant.clone(),
        ),
        data(
            env,
            &[
                ("asset", st.asset.into_val(env)),
                ("price", price.into_val(env)),
                ("contribution", contribution.into_val(env)),
                ("contribute", contribute.into_val(env)),
            ],
        ),
    )
}

fn territory_registered(st: &Stage) -> WireEvent {
    let env = &st.env;
    let name = soroban_sdk::String::from_str(env, stage::TERRITORY_NAME);
    wire_event(
        env,
        (
            Symbol::new(env, "territory_registered"),
            st.territory.clone(),
        ),
        data(env, &[("name", name.into_val(env))]),
    )
}

fn merchant_registered(st: &Stage, merchant: &Address, shop: &Shop) -> WireEvent {
    let env = &st.env;
    wire_event(
        env,
        (
            Symbol::new(env, "merchant_registered"),
            st.territory.clone(),
            merchant.clone(),
        ),
        data(
            env,
            &[
                ("category", Symbol::new(env, shop.category).into_val(env)),
                ("lat_e3", shop.lat_e3.into_val(env)),
                ("lng_e3", shop.lng_e3.into_val(env)),
                ("consent", consent(env).into_val(env)),
            ],
        ),
    )
}

fn merchant_removed(st: &Stage, merchant: &Address, by_merchant: bool) -> WireEvent {
    let env = &st.env;
    wire_event(
        env,
        (
            Symbol::new(env, "merchant_removed"),
            st.territory.clone(),
            merchant.clone(),
        ),
        data(env, &[("by_merchant", by_merchant.into_val(env))]),
    )
}

fn vault(st: &Stage, name: &str, amount: i128, shares: i128) -> WireEvent {
    let env = &st.env;
    wire_event(
        env,
        (Symbol::new(env, name), st.territory.clone()),
        data(
            env,
            &[
                ("amount", amount.into_val(env)),
                ("shares", shares.into_val(env)),
            ],
        ),
    )
}

pub(crate) fn operator_set(st: &Stage, operator: &Address) -> WireEvent {
    let env = &st.env;
    wire_event(
        env,
        (Symbol::new(env, "operator_set"),),
        data(env, &[("operator", operator.into_val(env))]),
    )
}

/// `upgraded`: el mismo en los cinco contratos.
pub(crate) fn upgraded(env: &Env, wasm_hash: &BytesN<32>) -> WireEvent {
    wire_event(
        env,
        (Symbol::new(env, "upgraded"),),
        data(env, &[("wasm_hash", wasm_hash.into_val(env))]),
    )
}

// ─────────────────────────────────────────────────────────────────────────────
// Cómo se escriben
// ─────────────────────────────────────────────────────────────────────────────

/// Un evento como lo entrega el RPC: el contrato que lo emite, cada tema y los datos en XDR de
/// un `ScVal`, y lo mismo ya decodificado. `topics` nombra los temas que siguen al nombre.
fn event(contract: &Address, topics: &[&str], (wire_topics, wire_data): &WireEvent) -> Json {
    assert_eq!(wire_topics.len(), topics.len() + 1);
    let ScVal::Symbol(name) = &wire_topics[0] else {
        panic!("el primer tema es el nombre del evento");
    };
    let mut rendered = std::vec![json::field_with_xdr("event", &wire_topics[0])];
    for (topic, value) in topics.iter().zip(&wire_topics[1..]) {
        rendered.push(json::field_with_xdr(topic, value));
    }
    let ScVal::Map(Some(map)) = wire_data else {
        panic!("los datos de un evento son un mapa");
    };
    let fields = map
        .iter()
        .map(|entry| {
            let ScVal::Symbol(key) = &entry.key else {
                panic!("las claves de los datos son símbolos");
            };
            json::field(&key.to_utf8_string().unwrap(), &entry.val)
        })
        .collect();
    obj([
        ("name", string(name.to_utf8_string().unwrap())),
        ("contract_id", string(json::strkey(contract))),
        ("topics", Json::Arr(rendered)),
        (
            "data",
            obj([
                ("xdr", string(json::base64(wire_data))),
                ("fields", Json::Arr(fields)),
            ]),
        ),
    ])
}

/// Los nombres de los argumentos de las llamadas que firma el pagador.
fn argument_names(function: &str) -> &'static [&'static str] {
    match function {
        "pay_merchant" => &["payer", "merchant", "price", "contribute"],
        "transfer" => &["from", "to", "amount"],
        other => panic!("{other}: el pagador no tendría que firmar esa llamada"),
    }
}

fn function_name(env: &Env, function: &Symbol) -> xdr::ScSymbol {
    let ScVal::Symbol(name) = scval(env, function) else {
        unreachable!();
    };
    name
}

/// Lo que firma el pagador, decodificado: la llamada, sus argumentos y, dentro, las que
/// autoriza.
fn authorization(env: &Env, invocation: &AuthorizedInvocation) -> Json {
    let AuthorizedFunction::Contract((contract, function, args)) = &invocation.function else {
        panic!("el pagador solo autoriza llamadas a contratos");
    };
    let function = function_name(env, function).to_utf8_string().unwrap();
    let names = argument_names(&function);
    assert_eq!(args.len() as usize, names.len(), "{function}");
    let args = names
        .iter()
        .zip(args.iter())
        .map(|(name, arg)| json::field(name, &ScVal::try_from_val(env, &arg).unwrap()))
        .collect();
    obj([
        ("contract_id", string(json::strkey(contract))),
        ("function", string(function)),
        ("args", Json::Arr(args)),
        (
            "sub_invocations",
            Json::Arr(
                invocation
                    .sub_invocations
                    .iter()
                    .map(|sub| authorization(env, sub))
                    .collect(),
            ),
        ),
    ])
}

/// Lo mismo, como el `SorobanAuthorizedInvocation` de la entrada de autorización que firma.
fn authorization_xdr(
    env: &Env,
    invocation: &AuthorizedInvocation,
) -> xdr::SorobanAuthorizedInvocation {
    let AuthorizedFunction::Contract((contract, function, args)) = &invocation.function else {
        panic!("el pagador solo autoriza llamadas a contratos");
    };
    let args: Vec<ScVal> = args
        .iter()
        .map(|arg| ScVal::try_from_val(env, &arg).unwrap())
        .collect();
    let sub_invocations: Vec<xdr::SorobanAuthorizedInvocation> = invocation
        .sub_invocations
        .iter()
        .map(|sub| authorization_xdr(env, sub))
        .collect();
    xdr::SorobanAuthorizedInvocation {
        function: xdr::SorobanAuthorizedFunction::ContractFn(xdr::InvokeContractArgs {
            contract_address: xdr::ScAddress::try_from(contract).unwrap(),
            function_name: function_name(env, function),
            args: args.try_into().unwrap(),
        }),
        sub_invocations: sub_invocations.try_into().unwrap(),
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Los documentos
// ─────────────────────────────────────────────────────────────────────────────

/// Un caso de pago, en un despliegue nuevo.
fn payment(case: &Case) -> Json {
    let st = deploy();
    let env = &st.env;
    st.register_territory();
    st.register_merchant(&st.merchant, &SHOP);
    st.fund_payer();
    let watched = [
        st.payer.clone(),
        st.merchant.clone(),
        st.pool.address.clone(),
    ];
    let before: Vec<i128> = watched.iter().map(|address| st.balance(address)).collect();

    let returned = st
        .pool
        .pay_merchant(&st.payer, &st.merchant, &case.price, &case.contribute);
    // Lo que deja la llamada, antes de que otra lo reemplace.
    let auths = env.auths();
    let emitted = events_of(env, &st.pool.address);
    let changes: Vec<i128> = watched
        .iter()
        .zip(&before)
        .map(|(address, before)| st.balance(address) - before)
        .collect();

    // Lo que dice la sección 4.2, calculado aquí y no por el contrato.
    let contribution = if case.contribute {
        case.price * CONTRIBUTION_BPS / 10_000
    } else {
        0
    };
    assert_eq!(returned, contribution, "{}", case.name);
    assert_eq!(
        changes,
        [-(case.price + contribution), case.price, contribution],
        "{}",
        case.name
    );
    assert_eq!(
        emitted,
        std::vec![payment_event(
            &st,
            case.price,
            contribution,
            case.contribute
        )],
        "{}",
        case.name
    );
    // Firma el pagador y nadie más.
    let [(signer, signed)] = auths.as_slice() else {
        panic!("{}: firma más de una dirección", case.name);
    };
    assert_eq!(signer, &st.payer, "{}", case.name);

    let args = [
        ("payer", scval(env, &st.payer)),
        ("merchant", scval(env, &st.merchant)),
        ("price", scval(env, &case.price)),
        ("contribute", scval(env, &case.contribute)),
    ];
    obj([
        ("name", string(case.name)),
        ("test", string(case.test)),
        ("description", string(case.description)),
        (
            "invocation",
            obj([
                ("contract_id", string(json::strkey(&st.pool.address))),
                ("function", string("pay_merchant")),
                (
                    "args",
                    Json::Arr(
                        args.iter()
                            .map(|(name, value)| json::field_with_xdr(name, value))
                            .collect(),
                    ),
                ),
            ]),
        ),
        ("authorization", authorization(env, signed)),
        (
            "authorization_xdr",
            string(json::base64(&authorization_xdr(env, signed))),
        ),
        (
            "returns",
            json::field_with_xdr("contribution", &scval(env, &returned)),
        ),
        (
            "balance_changes",
            obj([
                ("payer", string(changes[0].to_string())),
                ("merchant", string(changes[1].to_string())),
                ("pool", string(changes[2].to_string())),
            ]),
        ),
        (
            "event",
            event(&st.pool.address, &["territory", "merchant"], &emitted[0]),
        ),
    ])
}

/// `payment_v2.json`: los casos de CT-PAY-01 a 03 y el estado por defecto de 7.1.
pub fn payment_v2() -> Json {
    let st = deploy();
    obj([
        ("schema", string("raiz-vectors/payment_v2/1")),
        (
            "notes",
            strings(&[
                "Generado por el test `vectors` de contracts/vectors con los contratos de verdad. No se edita a mano: UPDATE_VECTORS=1 cargo test -p raiz-vectors.",
                "Cada caso es un despliegue nuevo con el territorio y el comercio registrados y 100 USDC en la cuenta del pagador.",
                "invocation: la llamada a pay_merchant con sus argumentos. authorization: lo que firma el pagador (la raíz es pay_merchant, con la bandera contribute; dentro, las transferencias del token); authorization_xdr es ese SorobanAuthorizedInvocation en XDR.",
                "event: el evento payment_v2 como lo entrega getEvents del RPC (cada tema y los datos en XDR base64 de un ScVal) y lo mismo ya decodificado. No lleva la dirección del pagador.",
                "balance_changes: lo que varía el saldo de pagador, comercio y Pool en el activo.",
                "Los i128 van como cadenas; las direcciones como G… o C…; los BytesN<32>, en hexadecimal.",
            ]),
        ),
        ("network_passphrase", string(stage::NETWORK_PASSPHRASE)),
        ("contribution_bps", Json::Int(CONTRIBUTION_BPS as i64)),
        ("addresses", st.addresses(&[])),
        ("territory", st.territory()),
        ("cases", Json::Arr(CASES.iter().map(payment).collect())),
    ])
}

/// Un ejemplo de `events.json`: lo que emitió el Pool en la última llamada, que tiene que ser
/// exactamente `expected`.
fn example(st: &Stage, function: &str, topics: &[&str], expected: WireEvent) -> Json {
    example_of(&st.env, "pool", &st.pool.address, function, topics, expected)
}

/// Lo mismo para cualquier contrato: lo que emitió `address` (el contrato `contract` de los
/// vectores) en la última llamada, que tiene que ser exactamente `expected`.
pub(crate) fn example_of(
    env: &Env,
    contract: &str,
    address: &Address,
    function: &str,
    topics: &[&str],
    expected: WireEvent,
) -> Json {
    let emitted = events_of(env, address);
    assert_eq!(emitted, std::vec![expected], "{contract}.{function}");
    obj([
        ("contract", string(contract)),
        ("function", string(function)),
        ("event", event(address, topics, &emitted[0])),
    ])
}

/// Los roles de `events.json` que no salen en los pagos.
pub(crate) fn event_roles(env: &Env) -> [(&'static str, Address); 2] {
    [
        ("other_merchant", stage::account(env, OTHER_SHOP.role)),
        ("new_operator", stage::account(env, "new-operator")),
    ]
}

/// Las direcciones y el territorio de `events.json`: los roles del Pool y los del escenario
/// de Governance.
pub fn events_header() -> (Json, Json) {
    let st = deploy();
    let mut roles = event_roles(&st.env).to_vec();
    roles.extend(crate::governance::roles(&st.env));
    (st.addresses(&roles), st.territory())
}

/// Un ejemplo de cada evento que emite el Pool (4.2), en un mismo despliegue y en este orden.
pub fn events() -> Vec<Json> {
    let st = deploy();
    let env = &st.env;
    let [(_, other_merchant), (_, new_operator)] = event_roles(env);
    let mut out = Vec::new();

    st.register_territory();
    out.push(example(
        &st,
        "register_territory",
        &["territory"],
        territory_registered(&st),
    ));

    // El nombre del comercio no viaja en el evento.
    st.register_merchant(&st.merchant, &SHOP);
    out.push(example(
        &st,
        "register_merchant",
        &["territory", "merchant"],
        merchant_registered(&st, &st.merchant, &SHOP),
    ));

    // Un pago de 25 USDC con aporte: 0,5 USDC al fondo.
    st.fund_payer();
    st.pool
        .pay_merchant(&st.payer, &st.merchant, &250_000_000, &true);
    out.push(example(
        &st,
        "pay_merchant",
        &["territory", "merchant"],
        payment_event(&st, 250_000_000, 5_000_000, true),
    ));

    // El operador invierte 0,33 USDC del fondo y rescata un tercio de las shares.
    st.pool
        .deposit_idle_to_vault(&st.operator, &st.territory, &3_300_000);
    out.push(example(
        &st,
        "deposit_idle_to_vault",
        &["territory"],
        vault(&st, "vault_deposit", 3_300_000, 3_000_000),
    ));
    st.pool
        .redeem_from_vault(&st.operator, &st.territory, &1_000_000);
    out.push(example(
        &st,
        "redeem_from_vault",
        &["territory"],
        vault(&st, "vault_redeem", 1_100_000, 1_000_000),
    ));

    // Las dos bajas: la que pide el propio comercio y la que hace el operador.
    st.pool.deregister_merchant(&st.merchant, &st.merchant);
    out.push(example(
        &st,
        "deregister_merchant",
        &["territory", "merchant"],
        merchant_removed(&st, &st.merchant, true),
    ));
    st.register_merchant(&other_merchant, &OTHER_SHOP);
    st.pool.deregister_merchant(&st.operator, &other_merchant);
    out.push(example(
        &st,
        "deregister_merchant",
        &["territory", "merchant"],
        merchant_removed(&st, &other_merchant, false),
    ));

    st.pool.set_operator(&new_operator);
    out.push(example(
        &st,
        "set_operator",
        &[],
        operator_set(&st, &new_operator),
    ));

    // Y el admin cambia el código por otro ya subido.
    let wasm_hash = stage::upload(env, "pool", PoolContract);
    st.pool.upgrade(&wasm_hash);
    out.push(example(&st, "upgrade", &[], upgraded(env, &wasm_hash)));
    out
}

pub fn errors() -> Json {
    json::errors(&pool::Error::spec_xdr())
}

//! Ayudantes para los tests de los contratos. Solo existen con la feature `testutils`.

extern crate std;

use soroban_sdk::{
    testutils::{
        storage::{Instance as _, Persistent as _},
        Deployer as _, Events as _, Ledger as _, MockAuth, MockAuthInvoke,
    },
    xdr::{AccountId, ContractEventBody, PublicKey, ScAddress, ScVal, Uint256},
    Address, Env, IntoVal, TryFromVal, Val, Vec,
};

/// Una dirección de cuenta (`G…`). `Address::generate` solo da direcciones de contrato.
pub fn account(env: &Env, seed: u8) -> Address {
    let key = PublicKey::PublicKeyTypeEd25519(Uint256([seed; 32]));
    Address::try_from_val(env, &ScAddress::Account(AccountId(key))).unwrap()
}

/// Deja como única autorización disponible la de `signer` para llamar a `fn_name(args)` en
/// `contract`, sin sub-invocaciones. Sustituye a cualquier autorización anterior, también a
/// `mock_all_auths`. Una llamada que pida otra autorización falla como fallaría en la red:
/// con el cliente `try_…`, el resultado es `Err(Err(InvokeError::Abort))`.
///
/// `signer` no puede ser un contrato registrado en el test: el SDK instala en esa dirección
/// una cuenta de prueba que firma, y pisaría el contrato.
pub fn sign(env: &Env, signer: &Address, contract: &Address, fn_name: &str, args: Vec<Val>) {
    env.mock_auths(&[MockAuth {
        address: signer,
        invoke: &MockAuthInvoke {
            contract,
            fn_name,
            args,
            sub_invokes: &[],
        },
    }]);
}

/// Deja el entorno sin ninguna autorización: solo pasan las llamadas que no piden firma, y las
/// que un contrato se autoriza a sí mismo al llamar a otro.
pub fn sign_nothing(env: &Env) {
    env.mock_auths(&[]);
}

/// Los temas y los datos de un evento, como viajan en cadena.
pub type WireEvent = (std::vec::Vec<ScVal>, ScVal);

/// Lo que viaja en cadena de un evento con esos temas y esos datos. Sirve para escribir a
/// mano el evento que un test espera, sin pasar por el tipo que lo emite: así el test fija
/// la forma en cadena y no solo que el contrato use su propio tipo.
pub fn wire_event(
    env: &Env,
    topics: impl IntoVal<Env, Vec<Val>>,
    data: impl IntoVal<Env, Val>,
) -> WireEvent {
    let topics: Vec<Val> = topics.into_val(env);
    let data: Val = data.into_val(env);
    (
        topics
            .iter()
            .map(|topic| ScVal::try_from_val(env, &topic).unwrap())
            .collect(),
        ScVal::try_from_val(env, &data).unwrap(),
    )
}

/// Los eventos que emitió `contract` en la última llamada hecha desde el test, en orden.
pub fn events_of(env: &Env, contract: &Address) -> std::vec::Vec<WireEvent> {
    env.events()
        .all()
        .filter_by_contract(contract)
        .events()
        .iter()
        .map(|event| {
            let ContractEventBody::V0(body) = &event.body;
            (body.topics.to_vec(), body.data.clone())
        })
        .collect()
}

// ─────────────────────────────────────────────────────────────────────────────
// TTL
// ─────────────────────────────────────────────────────────────────────────────
//
// Un contrato registrado de forma nativa en el entorno de test tiene entrada de código, con
// TTL que se lee y se extiende como el de un Wasm desplegado: el host le crea una entrada
// `ContractCode` de relleno (`register_test_contract_with_constructor`, soroban-env-host
// 30.0.1) y la instancia apunta a ella. Por eso estos tests no necesitan el Wasm compilado.
//
// El entorno de test restaura solo, con el TTL mínimo, una entrada persistente archivada que
// una llamada toque, como la red desde el Protocolo 23. Leer desde el test el TTL de una
// entrada archivada, en cambio, hace fallar el test.

/// El TTL máximo de testnet (hecho 2 del plan), como lo publica la red: cuenta el ledger
/// actual, así que `max_ttl()` vale uno menos.
pub const TESTNET_MAX_ENTRY_TTL: u32 = 3_110_400;
/// El TTL mínimo de una entrada persistente en testnet, como lo publica la red: también
/// cuenta el ledger actual, así que una entrada nueva nace con un TTL de uno menos.
pub const TESTNET_MIN_PERSISTENT_TTL: u32 = 120_960;

/// Pone en el entorno los parámetros de TTL de testnet tal como los recibe el host en la red.
/// No usa `set_max_entry_ttl` del SDK: ese le suma uno al valor para no contar el ledger
/// actual, y el máximo dejaría de ser el de la red. Va antes de registrar los contratos.
pub fn testnet_ttl(env: &Env) {
    env.ledger().with_mut(|ledger| {
        ledger.max_entry_ttl = TESTNET_MAX_ENTRY_TTL;
        ledger.min_persistent_entry_ttl = TESTNET_MIN_PERSISTENT_TTL;
    });
}

/// `max_ttl()` en el ledger actual: el TTL más largo que una extensión puede dar.
pub fn max_ttl(env: &Env) -> u32 {
    env.ledger().max_live_until_ledger() - env.ledger().sequence()
}

/// El paso del operador y de las entradas que deben seguir vivas: max/26.
pub fn operator_step(env: &Env) -> u32 {
    max_ttl(env) / 26
}

/// El paso de una llamada de usuario: max/180, un día con el máximo de 180 días.
pub fn user_step(env: &Env) -> u32 {
    max_ttl(env) / 180
}

/// Hasta dónde sube una llamada de usuario: max/6, 30 días con el máximo de 180.
pub fn user_target(env: &Env) -> u32 {
    max_ttl(env) / 6
}

/// El TTL con que nace una entrada persistente: el mínimo de la red sin el ledger actual.
pub fn new_entry_ttl(env: &Env) -> u32 {
    env.ledger().get().min_persistent_entry_ttl - 1
}

/// El TTL de la instancia de `contract`.
pub fn instance_ttl(env: &Env, contract: &Address) -> u32 {
    env.deployer().get_contract_instance_ttl(contract)
}

/// El TTL del código (el Wasm) de `contract`.
pub fn code_ttl(env: &Env, contract: &Address) -> u32 {
    env.deployer().get_contract_code_ttl(contract)
}

/// Los TTL de la instancia y del código de `contract`, en ese orden.
pub fn shared_ttl(env: &Env, contract: &Address) -> (u32, u32) {
    (instance_ttl(env, contract), code_ttl(env, contract))
}

/// El TTL de la entrada persistente `key` de `contract`.
pub fn entry_ttl<K>(env: &Env, contract: &Address, key: &K) -> u32
where
    K: IntoVal<Env, Val>,
{
    env.as_contract(contract, || env.storage().persistent().get_ttl(key))
}

/// Si `contract` tiene la entrada persistente `key`.
pub fn has_entry<K>(env: &Env, contract: &Address, key: &K) -> bool
where
    K: IntoVal<Env, Val>,
{
    env.as_contract(contract, || env.storage().persistent().has(key))
}

/// Sube a `ttl` el TTL de la entrada `key` de `contract`, desde el test. Solo sube: si ya
/// estaba por encima, no la toca.
pub fn raise_entry_ttl<K>(env: &Env, contract: &Address, key: &K, ttl: u32)
where
    K: IntoVal<Env, Val>,
{
    env.as_contract(contract, || {
        env.storage()
            .persistent()
            .extend_ttl_with_limits(key, ttl, 0, u32::MAX)
    });
}

/// Sube a `ttl` el TTL de la instancia y del código de `contract`, desde el test. Solo sube.
pub fn raise_shared_ttl(env: &Env, contract: &Address, ttl: u32) {
    env.as_contract(contract, || {
        env.storage()
            .instance()
            .extend_ttl_with_limits(ttl, 0, u32::MAX)
    });
}

/// Avanza el ledger `ledgers` ledgers: todo TTL baja en esa cantidad. La hora no se mueve.
pub fn jump(env: &Env, ledgers: u32) {
    env.ledger()
        .with_mut(|ledger| ledger.sequence_number += ledgers);
}

/// Avanza el ledger lo justo para que el TTL de la instancia de `contract` quede en `ttl`.
/// El del código baja lo mismo.
pub fn jump_to_shared_ttl(env: &Env, contract: &Address, ttl: u32) {
    jump(env, instance_ttl(env, contract) - ttl);
}

/// Avanza el ledger lo justo para que el TTL de la entrada `key` de `contract` quede en `ttl`.
pub fn jump_to_entry_ttl<K>(env: &Env, contract: &Address, key: &K, ttl: u32)
where
    K: IntoVal<Env, Val>,
{
    jump(env, entry_ttl(env, contract, key) - ttl);
}

/// Lo mismo que `instance_ttl`, leído desde dentro del contrato: comprueba que las dos formas
/// de leerlo coinciden.
pub fn instance_ttl_from_inside(env: &Env, contract: &Address) -> u32 {
    env.as_contract(contract, || env.storage().instance().get_ttl())
}

/// Deja en `ttl` el TTL de la instancia y del código de `contract`: avanza el ledger si están
/// por encima, los sube si están por debajo. Los dos tienen que ir juntos, como van siempre
/// (nacen juntos y los extiende la misma llamada).
pub fn set_shared_ttl(env: &Env, contract: &Address, ttl: u32) {
    let (instance, code) = shared_ttl(env, contract);
    assert_eq!(instance, code, "la instancia y el Wasm no van juntos");
    if instance > ttl {
        jump(env, instance - ttl);
    } else {
        raise_shared_ttl(env, contract, ttl);
    }
}

/// Deja en `ttl` el TTL de la entrada `key` de `contract`: avanza el ledger si está por
/// encima, la sube si está por debajo.
pub fn set_entry_ttl<K>(env: &Env, contract: &Address, key: &K, ttl: u32)
where
    K: IntoVal<Env, Val> + Clone,
{
    let current = entry_ttl(env, contract, key);
    if current > ttl {
        jump(env, current - ttl);
    } else {
        raise_entry_ttl(env, contract, key, ttl);
    }
}

/// Un TTL bajo (unas 14 horas), para ver que una llamada sube un paso y no más.
pub const LOW_TTL: u32 = 10_000;

/// CT-TTL-OP para una llamada de nivel operador a `contract`, que `call` hace y que se puede
/// repetir tres veces. Con menos de un paso hasta el máximo, no extiende; con un paso justo,
/// sube instancia y Wasm ese paso, hasta el máximo; desde abajo, un paso y no más.
pub fn assert_operator_level(env: &Env, contract: &Address, what: &str, call: &dyn Fn()) {
    let (max, step) = (max_ttl(env), operator_step(env));
    set_shared_ttl(env, contract, max - step + 1);
    call();
    let above = max - step + 1;
    assert_eq!(
        shared_ttl(env, contract),
        (above, above),
        "{what}: por encima del umbral"
    );
    jump(env, 1);
    call();
    assert_eq!(
        shared_ttl(env, contract),
        (max, max),
        "{what}: en el umbral"
    );
    set_shared_ttl(env, contract, LOW_TTL);
    call();
    let low = LOW_TTL + step;
    assert_eq!(shared_ttl(env, contract), (low, low), "{what}: desde abajo");
}

/// CT-TTL-USER para una llamada de nivel usuario a `contract`, que `call` hace y que se puede
/// repetir cuatro veces. Con más de 29 días no extiende el Wasm (ni la instancia); con 29
/// justos, los sube un día (max/180), hasta 30 (max/6); en 30, nada; desde abajo, un día y
/// no más.
pub fn assert_user_level(env: &Env, contract: &Address, what: &str, call: &dyn Fn()) {
    let (target, step) = (user_target(env), user_step(env));
    let above = target - step + 1;
    set_shared_ttl(env, contract, above);
    call();
    assert_eq!(
        shared_ttl(env, contract),
        (above, above),
        "{what}: con más de 29 días"
    );
    jump(env, 1);
    call();
    assert_eq!(
        shared_ttl(env, contract),
        (target, target),
        "{what}: con 29 días"
    );
    call();
    assert_eq!(
        shared_ttl(env, contract),
        (target, target),
        "{what}: con 30 días"
    );
    set_shared_ttl(env, contract, LOW_TTL);
    call();
    let low = LOW_TTL + step;
    assert_eq!(shared_ttl(env, contract), (low, low), "{what}: desde abajo");
}

/// Una llamada que no cambia el TTL de la instancia ni del Wasm de `contract`, esté donde
/// esté: una lectura pura, o una llamada que no cambia nada.
pub fn assert_shared_untouched(env: &Env, contract: &Address, what: &str, call: &dyn Fn()) {
    set_shared_ttl(env, contract, LOW_TTL);
    call();
    assert_eq!(
        shared_ttl(env, contract),
        (LOW_TTL, LOW_TTL),
        "{what}: no debería extender instancia ni Wasm"
    );
}

/// Las comprobaciones 2 a 4 de una entrada que debe seguir viva, con `touch`, una llamada
/// que la lee o la escribe y que se puede repetir tres veces. Con menos de un paso hasta el
/// máximo, no la extiende; con un paso justo, la sube ese paso, hasta el máximo; desde abajo,
/// un paso y no más. La comprobación 1 (con qué TTL nace) la hace cada test.
pub fn assert_entry_level<K>(env: &Env, contract: &Address, key: &K, what: &str, touch: &dyn Fn())
where
    K: IntoVal<Env, Val> + Clone,
{
    let (max, step) = (max_ttl(env), operator_step(env));
    set_entry_ttl(env, contract, key, max - step + 1);
    touch();
    assert_eq!(
        entry_ttl(env, contract, key),
        max - step + 1,
        "{what}: por encima del umbral"
    );
    jump(env, 1);
    touch();
    assert_eq!(entry_ttl(env, contract, key), max, "{what}: en el umbral");
    assert_entry_step(env, contract, key, what, touch);
}

/// Desde un TTL bajo, `touch` sube la entrada `key` exactamente un paso.
pub fn assert_entry_step<K>(env: &Env, contract: &Address, key: &K, what: &str, touch: &dyn Fn())
where
    K: IntoVal<Env, Val> + Clone,
{
    set_entry_ttl(env, contract, key, LOW_TTL);
    touch();
    assert_eq!(
        entry_ttl(env, contract, key),
        LOW_TTL + operator_step(env),
        "{what}: desde abajo, un paso"
    );
}

/// Una entrada que puede archivarse: `touch` no la extiende.
pub fn assert_entry_untouched<K>(
    env: &Env,
    contract: &Address,
    key: &K,
    what: &str,
    touch: &dyn Fn(),
) where
    K: IntoVal<Env, Val> + Clone,
{
    set_entry_ttl(env, contract, key, LOW_TTL);
    touch();
    assert_eq!(
        entry_ttl(env, contract, key),
        LOW_TTL,
        "{what}: no debería extenderla"
    );
}

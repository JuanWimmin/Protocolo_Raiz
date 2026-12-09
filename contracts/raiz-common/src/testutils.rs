//! Ayudantes para los tests de los contratos. Solo existen con la feature `testutils`.

extern crate std;

use soroban_sdk::{
    testutils::{Events as _, MockAuth, MockAuthInvoke},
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

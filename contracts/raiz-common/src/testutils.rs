//! Ayudantes para los tests de los contratos. Solo existen con la feature `testutils`.

use soroban_sdk::{
    testutils::{MockAuth, MockAuthInvoke},
    xdr::{AccountId, PublicKey, ScAddress, Uint256},
    Address, Env, TryFromVal, Val, Vec,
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

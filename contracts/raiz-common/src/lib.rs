#![no_std]

//! RAÍZ · `raiz-common`
//! --------------------
//! Lo que los cinco contratos harían igual, escrito una sola vez: quién es el admin y quién el
//! operador de un contrato, cómo se exige que una dirección guardada haya autorizado la llamada,
//! y cómo se distingue una dirección de contrato de una de cuenta.
//!
//! Es una biblioteca, no un contrato: no se despliega. Sus funciones leen y escriben en el
//! almacenamiento de instancia del contrato que las llama.
//!
//! Los dos roles (sección 4.1 del plan del SOW 2):
//!   - **Admin**: la clave en frío. Lo fija el constructor y ninguna función lo cambia.
//!   - **Operador**: la cuenta por la que firma el relayer. Lo fija el constructor y solo el
//!     admin lo cambia, con `set_operator`. Nunca es la misma dirección que el admin: si lo
//!     fuera, la clave en frío tendría que firmar el trabajo de todos los días.

use soroban_sdk::{
    contractevent, contracttype, unwrap::UnwrapOptimized, xdr::ToXdr, Address, Env, IntoVal, Val,
};

/// Clave de instancia de cada rol. En cadena es `Admin` u `Operator`, igual que si la variante
/// estuviera en el `DataKey` del contrato; está aquí para que solo este archivo la escriba.
#[contracttype]
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Role {
    Admin,
    Operator,
}

/// El operador que se quiere nombrar es el admin.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct OperatorIsAdmin;

/// Donde hace falta la dirección de un contrato llegó la de una cuenta.
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub struct NotAContract;

/// El admin nombró un operador nuevo.
#[contractevent(topics = ["operator_set"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct OperatorSet {
    pub operator: Address,
}

// ─────────────────────────────────────────────────────────────────────────────
// Direcciones guardadas
// ─────────────────────────────────────────────────────────────────────────────

/// Lee de la instancia la dirección guardada en `key`.
///
/// Las direcciones de instancia (roles y referencias a otros contratos) las escribe el
/// constructor, así que existen siempre: si faltara una, el contrato se detiene.
pub fn stored_address<K>(env: &Env, key: &K) -> Address
where
    K: IntoVal<Env, Val>,
{
    env.storage().instance().get(key).unwrap_optimized()
}

/// Exige que la dirección guardada en `key` haya autorizado la llamada, y la devuelve.
///
/// Es la única comprobación de "solo tal dirección" de los contratos de RAÍZ, y sirve igual para
/// un rol que para otro contrato (el Pool, el Treasury). Si quien llama directamente es ese otro
/// contrato, el host da la autorización por buena sin firma: un contrato autoriza las llamadas
/// que hace él mismo. Si no hay autorización, la llamada entera falla en el host; no hay un
/// error del contrato que devolver.
pub fn require_auth_of<K>(env: &Env, key: &K) -> Address
where
    K: IntoVal<Env, Val>,
{
    let address = stored_address(env, key);
    address.require_auth();
    address
}

// ─────────────────────────────────────────────────────────────────────────────
// Roles
// ─────────────────────────────────────────────────────────────────────────────

/// Guarda el admin de un contrato sin operador. Solo para el constructor.
pub fn init_admin(env: &Env, admin: &Address) {
    env.storage().instance().set(&Role::Admin, admin);
}

/// Guarda admin y operador. Solo para el constructor. No guarda nada si son la misma dirección.
pub fn init_roles(env: &Env, admin: &Address, operator: &Address) -> Result<(), OperatorIsAdmin> {
    if operator == admin {
        return Err(OperatorIsAdmin);
    }
    init_admin(env, admin);
    env.storage().instance().set(&Role::Operator, operator);
    Ok(())
}

pub fn admin(env: &Env) -> Address {
    stored_address(env, &Role::Admin)
}

pub fn operator(env: &Env) -> Address {
    stored_address(env, &Role::Operator)
}

/// Exige la autorización del admin y devuelve su dirección.
pub fn require_admin(env: &Env) -> Address {
    require_auth_of(env, &Role::Admin)
}

/// Exige la autorización del operador y devuelve su dirección.
pub fn require_operator(env: &Env) -> Address {
    require_auth_of(env, &Role::Operator)
}

/// Cambia el operador. Solo el admin; el operador nuevo no puede ser el admin.
/// Emite `operator_set`.
pub fn set_operator(env: &Env, new_operator: &Address) -> Result<(), OperatorIsAdmin> {
    let admin = require_admin(env);
    if *new_operator == admin {
        return Err(OperatorIsAdmin);
    }
    env.storage().instance().set(&Role::Operator, new_operator);
    OperatorSet {
        operator: new_operator.clone(),
    }
    .publish(env);
    Ok(())
}

// ─────────────────────────────────────────────────────────────────────────────
// Direcciones de contrato
// ─────────────────────────────────────────────────────────────────────────────

/// Dónde dice el XDR de una dirección de qué clase es. Empieza con los cuatro bytes del tipo de
/// valor (`SCV_ADDRESS`) y sigue con los cuatro de la clase (`ScAddressType`), en big-endian:
/// el último vale 0 en una cuenta y 1 en un contrato. El host no admite en un `Address`
/// ninguna otra clase.
const ADDRESS_KIND_BYTE: u32 = 7;
const ADDRESS_KIND_CONTRACT: u8 = 1;

/// Dice si `address` es de contrato (`C…`) y no de cuenta (`G…`).
///
/// Lo decide por la dirección sola, sin consultar el ledger: vale para un contrato que todavía
/// no se desplegó, que es justo el caso del constructor (los cinco contratos se referencian
/// entre sí por IDs calculados antes de desplegar). Por eso mismo no dice si en esa dirección
/// hay o habrá algo.
///
/// Mira el XDR y no el texto de la dirección: medido, pasarla a texto para ver si empieza por
/// `C` son unos 400 bytes más de Wasm en cada contrato.
pub fn is_contract(address: &Address) -> bool {
    let xdr = address.to_xdr(address.env());
    xdr.get(ADDRESS_KIND_BYTE) == Some(ADDRESS_KIND_CONTRACT)
}

/// Rechaza una dirección que no sea de contrato. Para las referencias del constructor.
pub fn ensure_contract(address: &Address) -> Result<(), NotAContract> {
    if is_contract(address) {
        Ok(())
    } else {
        Err(NotAContract)
    }
}

#[cfg(any(test, feature = "testutils"))]
pub mod testutils;

#[cfg(test)]
mod test;

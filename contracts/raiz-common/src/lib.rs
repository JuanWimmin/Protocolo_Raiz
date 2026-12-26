#![no_std]

//! RAÍZ · `raiz-common`
//! --------------------
//! Lo que los contratos harían igual, escrito una sola vez: quién es el admin y quién el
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
//!
//! Y el TTL (D-24 y sección 7.2.7 del plan): cuánto extiende cada llamada la instancia, el Wasm
//! y las entradas persistentes del contrato, y el inventario de claves (`keys`). Y la
//! actualización del código (D-23 y sección 7.2.6), que solo puede hacer el admin.

use soroban_sdk::{
    contractevent, contracttype, unwrap::UnwrapOptimized, xdr::ToXdr, Address, BytesN,
    ContractExecutable, Env, IntoVal, TryFromVal, Val,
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

/// El admin cambió el código del contrato por el Wasm `wasm_hash`.
#[contractevent(topics = ["upgraded"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Upgraded {
    pub wasm_hash: BytesN<32>,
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
// Actualización (D-23 y sección 7.2.6 del plan del SOW 2)
// ─────────────────────────────────────────────────────────────────────────────

/// Cambia el código del contrato que llama por el Wasm `new_wasm_hash`, que ya tiene que estar
/// subido a la red. Solo el admin. Emite `upgraded`.
///
/// La instancia sigue siendo la misma, con todo lo que guarda: solo cambia el código que la
/// ejecuta. Quien tenga la clave del admin puede, así, cambiar las reglas del contrato: por eso
/// el admin va en frío (D-26). Se usa el ejecutable Wasm, no la referencia externa del SDK 30,
/// que daría el control del código a un tercero (D-23).
///
/// Un hash que no se ha subido hace fallar la llamada en el host, y no cambia nada.
pub fn upgrade(env: &Env, new_wasm_hash: &BytesN<32>) {
    require_admin(env);
    env.deployer()
        .update_current_contract(ContractExecutable::Wasm(new_wasm_hash.clone()));
    Upgraded {
        wasm_hash: new_wasm_hash.clone(),
    }
    .publish(env);
    // Instancia y Wasm suben un paso de operador, como en toda llamada del admin (D-24 a). El
    // host apunta la instancia al Wasm nuevo en el momento (la llamada en curso sigue con el
    // código anterior), así que lo que se extiende aquí es la entrada de código del Wasm nuevo.
    // Esa entrada nació con el TTL mínimo de la red al subirla: queda con unas dos semanas en
    // testnet, y cada llamada del admin o del operador la sube otro paso. Lo fija `ct_upg_ttl`
    // en contracts/upgrade.
    bump_shared_operator(env);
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

// ─────────────────────────────────────────────────────────────────────────────
// TTL (D-24 y sección 7.2.7 del plan del SOW 2)
// ─────────────────────────────────────────────────────────────────────────────
//
// Todo pasa por `extend_ttl_with_limits(extend_to, min, max)`: el host extiende
// `min(extend_to − TTL, max)` ledgers, y solo si eso llega a `min`. Aquí min = max = un paso,
// así que cada llamada sube exactamente un paso o nada: lo que paga de alquiler tiene cota.
// Pasos y techos son fracciones de `max_ttl()`, el TTL más largo que admite la red en este
// ledger, sin constantes en días ni en ledgers: si la red cambia su máximo, cambian con él.
//
// Con los parámetros de testnet (hecho 2 del plan: un máximo de 3 110 400 ledgers que cuenta
// el actual, así que `max_ttl()` vale 3 110 399; 17 280 ledgers por día):
//   - operador y entradas: pasos de 119 630 ledgers (6,9 días), mientras al TTL le falte al
//     menos un paso para el máximo (2 990 769 ledgers o menos);
//   - usuario: un paso de 17 279 ledgers (un día menos un ledger), solo con 501 120 ledgers
//     (29 días) o menos; una llamada de usuario nunca lleva el TTL más allá de 518 399.
//
// Una simulación no escribe nada: lo que la app lee simulando no extiende ni cobra, y la misma
// lectura dentro de una transacción sí. Una llamada que termina en error tampoco extiende
// nada: el host deshace todo lo que hizo, extensiones incluidas.
//
// La cota es por llamada, no por transacción. Una transacción que hace varias llamadas al mismo
// contrato le suma un paso por cada una que cambia estado. El caso mayor es `execute_proposal`:
// sube Governance dos días (`tally`, que cierra la propuesta, y `mark_executed`) y el Pool uno o
// dos (`withdraw_to`, y `redeem_from_vault` si antes rescata del adapter). Lo fija
// `ct_ttl_treasury_execute_proposal_extends_each_contract_once_per_call`.

/// Quién paga una llamada que cambia estado: decide cuánto extiende instancia y Wasm (D-24).
#[derive(Clone, Copy, Debug, Eq, PartialEq)]
pub enum Level {
    /// Quien despliega, en el constructor: hasta el máximo de una vez. Un contrato recién
    /// desplegado nace con el TTL mínimo (7 días en testnet).
    Deploy,
    /// El admin, el operador o el admin de un territorio: un paso de max/26 hacia el máximo.
    Operator,
    /// Un pagador, un comercio, un residente o cualquiera, y lo que otro contrato llama dentro
    /// de su flujo (la tarifa la paga quien firma): un paso de max/180, solo hasta max/6.
    User,
}

/// Deja instancia y Wasm del contrato que llama en el máximo. Solo para el constructor.
pub fn bump_shared_to_max(env: &Env) {
    bump_shared(env, Level::Deploy)
}

/// Extiende instancia y Wasm del contrato que llama al nivel del operador.
pub fn bump_shared_operator(env: &Env) {
    bump_shared(env, Level::Operator)
}

/// Extiende instancia y Wasm del contrato que llama al nivel de usuario.
pub fn bump_shared_user(env: &Env) {
    bump_shared(env, Level::User)
}

/// Extiende instancia y Wasm del contrato que llama al nivel `level`. Para las funciones que
/// admiten dos autoridades: el nivel es el de quien llama de verdad en esa invocación.
// Los ayudantes de TTL no se copian en cada sitio que los llama (`inline(never)`): cada copia
// costaría bytes de Wasm, y una llamada cuesta unos pocos.
#[inline(never)]
pub fn bump_shared(env: &Env, level: Level) {
    bump_shared_of(env, &env.current_contract_address(), level)
}

/// Extiende instancia y Wasm de `contract` al nivel `level`. Para el adapter, que no sabe
/// quién empezó el flujo que lo llama: lo extiende el Pool, al nivel de quien lo llamó a él.
pub fn bump_shared_of(env: &Env, contract: &Address, level: Level) {
    let max = env.storage().max_ttl();
    let (extend_to, min, step) = match level {
        Level::Deploy => (max, 0, max),
        Level::Operator => (max, max / 26, max / 26),
        Level::User => (max / 6, max / 180, max / 180),
    };
    env.deployer()
        .extend_ttl_with_limits(contract.clone(), extend_to, min, step);
}

/// Extiende una entrada persistente que debe seguir viva: un paso de max/26 hacia el máximo,
/// si a su TTL le falta al menos ese paso. La entrada tiene que existir. Una vez por llamada
/// como mucho: dos subirían dos pasos.
pub fn bump_entry<K>(env: &Env, key: &K)
where
    K: IntoVal<Env, Val>,
{
    bump_entry_val(env, key.into_val(env))
}

#[inline(never)]
fn bump_entry_val(env: &Env, key: Val) {
    let max = env.storage().max_ttl();
    let step = max / 26;
    env.storage()
        .persistent()
        .extend_ttl_with_limits(&key, max, step, step);
}

/// Lee una entrada persistente que debe seguir viva y, si existe, la extiende (`bump_entry`).
/// Para lo que la llamada lee: si además lo escribe, se escribe con `set` y no con
/// `set_entry`, o subiría dos pasos. Lo que la llamada escribe sin haberlo leído así, con
/// `set_entry`.
///
/// No sirve para claves cuyo valor es `()`. Las devolvería como si no existieran y no las
/// extendería. Hoy ninguna clave lo es.
pub fn get_entry<K, V>(env: &Env, key: &K) -> Option<V>
where
    K: IntoVal<Env, Val>,
    V: TryFromVal<Env, Val>,
    V::Error: core::fmt::Debug,
{
    let value = get_entry_val(env, key.into_val(env));
    if value.is_void() {
        None
    } else {
        Some(V::try_from_val(env, &value).unwrap_optimized())
    }
}

// Devuelve `()` si la entrada no existe: ningún contrato guarda `()` como valor, y devolver un
// `Val` ocupa menos Wasm en cada sitio que la llama que devolver un `Option<Val>`.
#[inline(never)]
fn get_entry_val(env: &Env, key: Val) -> Val {
    match env.storage().persistent().get(&key) {
        Some(value) => {
            bump_entry_val(env, key);
            value
        }
        None => Val::VOID.to_val(),
    }
}

/// Escribe una entrada persistente que debe seguir viva y la extiende (`bump_entry`).
pub fn set_entry<K, V>(env: &Env, key: &K, value: &V)
where
    K: IntoVal<Env, Val>,
    V: IntoVal<Env, Val>,
{
    set_entry_val(env, key.into_val(env), value.into_val(env))
}

#[inline(never)]
fn set_entry_val(env: &Env, key: Val, value: Val) {
    env.storage().persistent().set(&key, &value);
    bump_entry_val(env, key);
}

// ─────────────────────────────────────────────────────────────────────────────
// Inventario de claves (sección 7.2.7 del plan)
// ─────────────────────────────────────────────────────────────────────────────

/// De qué clase es cada clave: dónde vive y si tiene que seguir viva. Cada contrato tiene un
/// `DataKey::class` con un `match` sin rama `_` (una variante sin clasificar no compila), y de
/// ahí salen sus tests de TTL y `contracts/key-classes.json`. Solo existe fuera del Wasm: no
/// ocupa ni un byte en cadena.
#[cfg(not(target_family = "wasm"))]
pub mod keys {
    use crate::Role;

    /// Dónde vive una clave.
    #[derive(Clone, Copy, Debug, Eq, PartialEq)]
    pub enum Durability {
        /// Dentro de la entrada de instancia del contrato: vive y se extiende con ella.
        Instance,
        /// En una entrada persistente propia, con su TTL.
        Persistent,
    }

    /// Si la entrada tiene que seguir viva.
    #[derive(Clone, Copy, Debug, Eq, PartialEq)]
    pub enum Lifecycle {
        /// Se extiende con `bump_entry` cada vez que una llamada que termina bien la lee o la
        /// escribe.
        MustLive,
        /// Quien la crea la deja viva hasta que deje de hacer falta, que se sabe desde el
        /// principio. Después puede archivarse, y la restaura la transacción que la toque.
        UntilDeadline,
        /// No se extiende nunca. Archivada no se pierde: la restaura sola la transacción que
        /// la toque, y la paga quien firma.
        MayArchive,
    }

    #[derive(Clone, Copy, Debug, Eq, PartialEq)]
    pub struct KeyClass {
        pub durability: Durability,
        pub lifecycle: Lifecycle,
    }

    /// Una clave de instancia: vive lo que vive la instancia.
    pub const INSTANCE: KeyClass = KeyClass {
        durability: Durability::Instance,
        lifecycle: Lifecycle::MustLive,
    };

    /// Una entrada persistente que debe seguir viva.
    pub const MUST_LIVE: KeyClass = KeyClass {
        durability: Durability::Persistent,
        lifecycle: Lifecycle::MustLive,
    };

    /// Una entrada persistente que vive hasta un plazo. Solo las tiene `pocket`.
    pub const UNTIL_DEADLINE: KeyClass = KeyClass {
        durability: Durability::Persistent,
        lifecycle: Lifecycle::UntilDeadline,
    };

    /// Una entrada persistente que puede archivarse.
    pub const MAY_ARCHIVE: KeyClass = KeyClass {
        durability: Durability::Persistent,
        lifecycle: Lifecycle::MayArchive,
    };

    impl Durability {
        /// Como se escribe en `key-classes.json`.
        pub fn name(self) -> &'static str {
            match self {
                Durability::Instance => "instance",
                Durability::Persistent => "persistent",
            }
        }
    }

    impl Lifecycle {
        /// Como se escribe en `key-classes.json`.
        pub fn name(self) -> &'static str {
            match self {
                Lifecycle::MustLive => "debe-vivir",
                Lifecycle::UntilDeadline => "vive-hasta-su-plazo",
                Lifecycle::MayArchive => "puede-archivarse",
            }
        }
    }

    impl Role {
        /// Admin y operador viven en la instancia de cada contrato.
        pub fn class(&self) -> KeyClass {
            match self {
                Role::Admin | Role::Operator => INSTANCE,
            }
        }
    }
}

#[cfg(any(test, feature = "testutils"))]
pub mod testutils;

#[cfg(test)]
mod test;

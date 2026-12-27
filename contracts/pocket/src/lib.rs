#![no_std]

//! RAÍZ · Contrato Pocket
//! ----------------------
//! Pago diferido: quien paga bloquea fondos con señal y después, sin señal, firma promesas de pago
//! que cualquiera puede traer aquí para que cobre el comercio. La especificación, con los formatos
//! byte a byte y las reglas, es `docs/protocol/pocket-envelope-v1.md`.
//!
//! Quién puede qué: `open` pide la firma de quien paga. `status` solo lee. El admin y el Pool los
//! fija el constructor y ninguna función los cambia; el admin solo puede actualizar el código. No
//! hay operador.
//!
//! El dinero de todos los bolsillos está en el saldo de este contrato. Lo que separa uno de otro es
//! `remaining`, en el registro de cada uno.
//!
//! El registro guarda la dirección de quien paga, porque ahí vuelve lo que sobre. Es pública, como
//! todo en la cadena, pero ni los eventos ni `status` la dan.
//!
//! TTL: el constructor deja instancia y Wasm en el máximo. Todo lo de un bolsillo (su registro, sus
//! llaves, la instancia y el Wasm) tiene que vivir hasta un margen después de su último cobro
//! posible. No sigue los pasos de `raiz-common`, porque aquí se sabe cuándo deja de hacer falta.

use soroban_sdk::{
    contract, contracterror, contractevent, contractimpl, contracttype, token,
    unwrap::UnwrapOptimized, Address, BytesN, Env, Vec,
};

// La interfaz del Pool v2 que se usa aquí. Los tipos van iguales que en `contracts/pool/src/lib.rs`.
mod pool_client {
    use soroban_sdk::{contractclient, contracttype, Address, Env};

    #[contracttype]
    #[derive(Clone)]
    pub struct PoolConfig {
        pub admin: Address,
        pub operator: Address,
        pub asset: Address,
        pub treasury: Address,
        pub rewards: Address,
        pub yield_adapter: Address,
        pub contribution_bps: u32,
        pub cushion_bps: u32,
    }

    #[allow(dead_code)]
    #[contractclient(name = "PoolClient")]
    pub trait Pool {
        fn config(env: Env) -> PoolConfig;
    }
}

/// Las llaves que caben en un bolsillo.
pub const MAX_KEYS: u32 = 16;
/// Lo que puede durar cada una de las dos ventanas, en ledgers: 7 días a 5 segundos por ledger.
pub const MAX_WINDOW: u32 = 120_960;
/// Los ledgers que todo lo de un bolsillo sigue vivo después de su último cobro posible: 30 días.
pub const REFUND_MARGIN: u32 = 518_400;
/// El aporte del Pool v2, en puntos básicos. Allí también es fijo.
pub const CONTRIBUTION_BPS: u32 = 200;
const BPS_DENOMINATOR: i128 = 10_000;

#[contracterror]
#[derive(Copy, Clone, Debug, Eq, PartialEq, PartialOrd, Ord)]
#[repr(u32)]
pub enum Error {
    PocketNotFound = 601,
    /// El identificador ya se usó, aunque el bolsillo se haya reembolsado.
    PocketExists = 602,
    InvalidKeyCount = 603,
    InvalidAmount = 604,
    InvalidWindow = 605,
    /// La red no permite guardar el bolsillo tanto tiempo.
    BeyondMaxTtl = 606,
}

/// Admin y referencias que fijó el constructor, y el aporte.
#[contracttype]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PocketConfig {
    pub admin: Address,
    pub pool: Address,
    pub asset: Address,
    pub contribution_bps: u32,
}

#[contracttype]
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum PocketState {
    Open,
    Refunded,
}

#[contracttype]
#[derive(Clone, Debug, Eq, PartialEq)]
pub enum KeyState {
    Unused,
    /// Con el digest del sobre que se pagó.
    Redeemed(BytesN<32>),
    /// No se usó, y el bolsillo ya se reembolsó.
    Refunded,
}

#[contracttype]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct KeyStatus {
    pub public_key: BytesN<65>,
    pub state: KeyState,
}

#[contracttype]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PocketStatus {
    pub state: PocketState,
    pub asset: Address,
    pub cap: i128,
    pub remaining: i128,
    pub valid_until: u32,
    pub redeem_until: u32,
    pub attestation_hash: BytesN<32>,
    /// Por índice de llave.
    pub keys: Vec<KeyStatus>,
}

/// Se abrió un bolsillo con `keys` llaves y `locked` bloqueado.
#[contractevent(topics = ["pocket_opened"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PocketOpened {
    #[topic]
    pub pocket_id: BytesN<32>,
    pub asset: Address,
    pub cap: i128,
    pub keys: u32,
    pub locked: i128,
    pub valid_until: u32,
    pub redeem_until: u32,
}

// El registro de un bolsillo. No se borra nunca: así su identificador cuenta siempre como usado.
#[contracttype]
#[derive(Clone)]
pub struct Pocket {
    pub payer: Address,
    pub asset: Address,
    pub cap: i128,
    pub key_count: u32,
    pub valid_until: u32,
    pub redeem_until: u32,
    pub attestation_hash: BytesN<32>,
    pub remaining: i128,
    pub state: PocketState,
}

// Una llave del bolsillo. `paid` es el digest del sobre que pagó.
#[contracttype]
#[derive(Clone)]
pub struct Key {
    pub public_key: BytesN<65>,
    pub paid: Option<BytesN<32>>,
}

// El admin se guarda con la clave de `raiz_common::Role`.
#[contracttype]
#[derive(Clone)]
pub enum DataKey {
    // El Pool v2 (instance): por él se cobra.
    Pool,
    // El activo del Pool (instance), leído al desplegar.
    Asset,
    // El registro del bolsillo (persistent).
    Pocket(BytesN<32>),
    // La llave de ese índice (persistent). Cada una en su entrada: un cobro solo escribe la suya.
    Key(BytesN<32>, u32),
}

/// piso(amount × 200 / 10 000), la misma cuenta que hace el Pool. Falla si no cabe en un i128.
fn contribution(amount: i128) -> Result<i128, Error> {
    let scaled = amount.checked_mul(CONTRIBUTION_BPS.into());
    Ok(scaled.ok_or(Error::InvalidAmount)? / BPS_DENOMINATOR)
}

/// Si de `from` a `to` hay de 1 a `MAX_WINDOW` ledgers.
fn is_window(from: u32, to: u32) -> bool {
    matches!(to.checked_sub(from), Some(1..=MAX_WINDOW))
}

fn get_pocket(env: &Env, pocket_id: &BytesN<32>) -> Result<Pocket, Error> {
    let key = DataKey::Pocket(pocket_id.clone());
    env.storage()
        .persistent()
        .get(&key)
        .ok_or(Error::PocketNotFound)
}

#[contract]
pub struct PocketContract;

#[contractimpl]
impl PocketContract {
    /// Fija el admin y el Pool. Toma el activo del Pool, que ya tiene que estar desplegado.
    pub fn __constructor(env: Env, admin: Address, pool: Address) {
        let asset = pool_client::PoolClient::new(&env, &pool).config().asset;
        raiz_common::init_admin(&env, &admin);
        env.storage().instance().set(&DataKey::Pool, &pool);
        env.storage().instance().set(&DataKey::Asset, &asset);
        raiz_common::bump_shared_to_max(&env);
    }

    /// Bloquea el tope y su aporte máximo por cada llave. Devuelve lo bloqueado.
    #[allow(clippy::too_many_arguments)]
    pub fn open(
        env: Env,
        payer: Address,
        pocket_id: BytesN<32>,
        public_keys: Vec<BytesN<65>>,
        cap: i128,
        valid_until: u32,
        redeem_until: u32,
        attestation_hash: BytesN<32>,
    ) -> Result<i128, Error> {
        payer.require_auth();

        // Un registro archivado cuenta como usado: la red lo restaura antes de llegar aquí, o la
        // transacción falla sin ejecutar el contrato (especificación, 5.7).
        let pocket_key = DataKey::Pocket(pocket_id.clone());
        let storage = env.storage().persistent();
        if storage.has(&pocket_key) {
            return Err(Error::PocketExists);
        }
        let key_count = public_keys.len();
        if key_count == 0 || key_count > MAX_KEYS {
            return Err(Error::InvalidKeyCount);
        }
        if cap <= 0 {
            return Err(Error::InvalidAmount);
        }
        // Si cap × 200 cabe en un i128, el total de 16 llaves también.
        let locked = i128::from(key_count) * (cap + contribution(cap)?);
        let now = env.ledger().sequence();
        if !is_window(now, valid_until) || !is_window(valid_until, redeem_until) {
            return Err(Error::InvalidWindow);
        }
        // La red recorta sin avisar una extensión que pasa de su máximo: hay que mirarlo antes.
        let ttl = redeem_until + REFUND_MARGIN - now;
        if ttl > env.storage().max_ttl() {
            return Err(Error::BeyondMaxTtl);
        }

        let asset = raiz_common::stored_address(&env, &DataKey::Asset);
        storage.set(
            &pocket_key,
            &Pocket {
                payer: payer.clone(),
                asset: asset.clone(),
                cap,
                key_count,
                valid_until,
                redeem_until,
                attestation_hash,
                remaining: locked,
                state: PocketState::Open,
            },
        );
        storage.extend_ttl(&pocket_key, ttl, ttl);
        for (index, public_key) in (0..).zip(public_keys.iter()) {
            let key = DataKey::Key(pocket_id.clone(), index);
            storage.set(
                &key,
                &Key {
                    public_key,
                    paid: None,
                },
            );
            storage.extend_ttl(&key, ttl, ttl);
        }
        env.storage().instance().extend_ttl(ttl, ttl);

        token::Client::new(&env, &asset).transfer(&payer, &env.current_contract_address(), &locked);

        PocketOpened {
            pocket_id,
            asset,
            cap,
            keys: key_count,
            locked,
            valid_until,
            redeem_until,
        }
        .publish(&env);
        Ok(locked)
    }

    /// El estado del bolsillo y de cada llave.
    pub fn status(env: Env, pocket_id: BytesN<32>) -> Result<PocketStatus, Error> {
        let pocket = get_pocket(&env, &pocket_id)?;
        let mut keys = Vec::new(&env);
        for index in 0..pocket.key_count {
            let key = DataKey::Key(pocket_id.clone(), index);
            let key: Key = env.storage().persistent().get(&key).unwrap_optimized();
            let state = match (key.paid, &pocket.state) {
                (Some(digest), _) => KeyState::Redeemed(digest),
                (None, PocketState::Open) => KeyState::Unused,
                (None, PocketState::Refunded) => KeyState::Refunded,
            };
            keys.push_back(KeyStatus {
                public_key: key.public_key,
                state,
            });
        }
        Ok(PocketStatus {
            state: pocket.state,
            asset: pocket.asset,
            cap: pocket.cap,
            remaining: pocket.remaining,
            valid_until: pocket.valid_until,
            redeem_until: pocket.redeem_until,
            attestation_hash: pocket.attestation_hash,
            keys,
        })
    }

    pub fn config(env: Env) -> PocketConfig {
        PocketConfig {
            admin: raiz_common::admin(&env),
            pool: raiz_common::stored_address(&env, &DataKey::Pool),
            asset: raiz_common::stored_address(&env, &DataKey::Asset),
            contribution_bps: CONTRIBUTION_BPS,
        }
    }

    /// Versión de la interfaz.
    pub fn version(_env: Env) -> u32 {
        // `upgrade-fixture` solo existe para los tests de actualización.
        if cfg!(feature = "upgrade-fixture") {
            2
        } else {
            1
        }
    }
}

// En la raíz, para que también lo vea el escenario que se comparte con `contracts/vectors`.
#[cfg(test)]
#[macro_use]
extern crate std;
#[cfg(test)]
mod test;

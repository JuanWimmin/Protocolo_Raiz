#![no_std]

//! RAÍZ · Contrato Pocket
//! ----------------------
//! Pago diferido: quien paga bloquea fondos con señal y después, sin señal, firma promesas de pago
//! que cualquiera puede traer aquí para que cobre el comercio. La especificación, con los formatos
//! byte a byte y las reglas, es `docs/protocol/pocket-envelope-v1.md`.
//!
//! Quién puede qué: `open` pide la firma de quien paga. `redeem` y `refund` las llama cualquiera: el
//! dinero solo puede ir al comercio que dice el sobre o volver a quien abrió. El admin y el Pool
//! los fija el constructor y ninguna función los cambia; el admin solo puede actualizar el código.
//! No hay operador.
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
    auth::{ContractContext, InvokerContractAuthEntry, SubContractInvocation},
    contract, contracterror, contractevent, contractimpl, contracttype, symbol_short, token,
    unwrap::UnwrapOptimized,
    vec,
    xdr::ToXdr,
    Address, Bytes, BytesN, Env, IntoVal, Val, Vec,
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
        fn pay_merchant(
            env: Env,
            payer: Address,
            merchant: Address,
            price: i128,
            contribute: bool,
        ) -> i128;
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
/// Con lo que empieza el mensaje de un sobre de esta versión.
const ENVELOPE_DOMAIN: &[u8; 23] = b"RAIZ/POCKET/ENVELOPE/v1";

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
    KeyNotFound = 607,
    /// La llave ya pagó un sobre.
    KeyUsed = 608,
    AmountOverCap = 609,
    RedeemExpired = 610,
    RefundTooEarly = 611,
    AlreadyRefunded = 612,
    /// El Pool no movió justo el monto y su aporte.
    PaymentMismatch = 613,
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

/// Se pagó un sobre: `amount` al comercio y `contribution` al fondo.
#[contractevent(topics = ["pocket_redeemed"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PocketRedeemed {
    #[topic]
    pub pocket_id: BytesN<32>,
    #[topic]
    pub merchant: Address,
    pub key_index: u32,
    pub amount: i128,
    pub contribution: i128,
    pub digest: BytesN<32>,
}

/// Volvió `amount` a quien abrió el bolsillo.
#[contractevent(topics = ["pocket_refunded"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PocketRefunded {
    #[topic]
    pub pocket_id: BytesN<32>,
    pub amount: i128,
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

// La clase de cada clave (`contracts/vectors/pocket/key-classes.json`). Sin rama `_`: una variante
// nueva sin clasificar no compila. Fuera del Wasm: no ocupa bytes en cadena.
#[cfg(not(target_family = "wasm"))]
impl DataKey {
    pub fn class(&self) -> raiz_common::keys::KeyClass {
        use raiz_common::keys::{INSTANCE, UNTIL_DEADLINE};
        match self {
            DataKey::Pool | DataKey::Asset => INSTANCE,
            DataKey::Pocket(_) | DataKey::Key(_, _) => UNTIL_DEADLINE,
        }
    }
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

/// Los ledgers que lo de un bolsillo tiene que vivir desde ahora.
fn needed_ttl(env: &Env, redeem_until: u32) -> u32 {
    redeem_until + REFUND_MARGIN - env.ledger().sequence()
}

/// Guarda una entrada de un bolsillo y la deja viva `ttl` ledgers como mínimo.
fn save<V: IntoVal<Env, Val>>(env: &Env, key: &DataKey, value: &V, ttl: u32) {
    let storage = env.storage().persistent();
    storage.set(key, value);
    storage.extend_ttl(key, ttl, ttl);
}

fn get_pocket(env: &Env, pocket_key: &DataKey) -> Result<Pocket, Error> {
    let pocket = env.storage().persistent().get(pocket_key);
    pocket.ok_or(Error::PocketNotFound)
}

/// Los bytes que firma la llave (especificación, 4.1). Salen de lo que sabe el contrato y de los
/// argumentos de `redeem`: nadie los pasa hechos.
fn envelope_message(
    env: &Env,
    pocket_id: &BytesN<32>,
    key_index: u32,
    merchant: &Address,
    amount: i128,
    contribute: bool,
) -> Bytes {
    let mut message = Bytes::from_slice(env, ENVELOPE_DOMAIN);
    message.append(env.ledger().network_id().as_ref());
    message.append(&env.current_contract_address().to_xdr(env));
    message.append(pocket_id.as_ref());
    message.extend_from_array(&key_index.to_be_bytes());
    message.append(&merchant.to_xdr(env));
    message.extend_from_array(&amount.to_be_bytes());
    message.push_back(contribute.into());
    message
}

/// Paga por el Pool v2, con este contrato como pagador.
fn pay(
    env: &Env,
    asset: &Address,
    merchant: &Address,
    amount: i128,
    contribute: bool,
    contribution: i128,
) -> Result<(), Error> {
    let payer = env.current_contract_address();
    let pool = raiz_common::stored_address(env, &DataKey::Pool);
    // Las transferencias las hace el Pool, dentro de su llamada. Se autorizan una a una y con su
    // monto exacto: si intenta otra, la red aborta.
    let transfer = |to: &Address, value: i128| {
        InvokerContractAuthEntry::Contract(SubContractInvocation {
            context: ContractContext {
                contract: asset.clone(),
                fn_name: symbol_short!("transfer"),
                args: (&payer, to, value).into_val(env),
            },
            sub_invocations: vec![env],
        })
    };
    let mut transfers = vec![env, transfer(merchant, amount)];
    if contribution > 0 {
        transfers.push_back(transfer(&pool, contribution));
    }
    // Eso le pone un máximo, no un mínimo: que haya pagado lo dice el saldo, no lo que devuelva. Se
    // lee antes de autorizar porque la autorización solo vale para la llamada que va detrás.
    let token = token::Client::new(env, asset);
    let before = token.balance(&payer);
    env.authorize_as_current_contract(transfers);
    pool_client::PoolClient::new(env, &pool).pay_merchant(&payer, merchant, &amount, &contribute);
    if before - token.balance(&payer) != amount + contribution {
        return Err(Error::PaymentMismatch);
    }
    Ok(())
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
        if env.storage().persistent().has(&pocket_key) {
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
        let ttl = needed_ttl(&env, redeem_until);
        if ttl > env.storage().max_ttl() {
            return Err(Error::BeyondMaxTtl);
        }

        let asset = raiz_common::stored_address(&env, &DataKey::Asset);
        save(
            &env,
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
            ttl,
        );
        for (index, public_key) in (0..).zip(public_keys.iter()) {
            save(
                &env,
                &DataKey::Key(pocket_id.clone(), index),
                &Key {
                    public_key,
                    paid: None,
                },
                ttl,
            );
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

    /// Paga un sobre al comercio que dice. La llama cualquiera. Devuelve el aporte.
    pub fn redeem(
        env: Env,
        pocket_id: BytesN<32>,
        key_index: u32,
        merchant: Address,
        amount: i128,
        contribute: bool,
        signature: BytesN<64>,
    ) -> Result<i128, Error> {
        let pocket_key = DataKey::Pocket(pocket_id.clone());
        let mut pocket = get_pocket(&env, &pocket_key)?;
        if env.ledger().sequence() > pocket.redeem_until {
            return Err(Error::RedeemExpired);
        }
        if amount <= 0 {
            return Err(Error::InvalidAmount);
        }
        if amount > pocket.cap {
            return Err(Error::AmountOverCap);
        }
        let key_key = DataKey::Key(pocket_id.clone(), key_index);
        let key = env.storage().persistent().get(&key_key);
        let mut key: Key = key.ok_or(Error::KeyNotFound)?;
        if key.paid.is_some() {
            return Err(Error::KeyUsed);
        }

        let message = envelope_message(&env, &pocket_id, key_index, &merchant, amount, contribute);
        let digest = env.crypto().sha256(&message);
        // Si la firma no vale, la red aborta aquí: no hay un error que devolver.
        env.crypto()
            .secp256r1_verify(&key.public_key, &digest, &signature);
        let digest = digest.to_bytes();

        let contribution = if contribute { contribution(amount)? } else { 0 };
        key.paid = Some(digest.clone());
        pocket.remaining -= amount + contribution;
        // `open` ya dejó todo vivo hasta este mismo ledger: aquí solo sube lo que se quedó corto.
        let ttl = needed_ttl(&env, pocket.redeem_until);
        save(&env, &key_key, &key, ttl);
        save(&env, &pocket_key, &pocket, ttl);
        env.storage().instance().extend_ttl(ttl, ttl);
        pay(
            &env,
            &pocket.asset,
            &merchant,
            amount,
            contribute,
            contribution,
        )?;

        PocketRedeemed {
            pocket_id,
            merchant,
            key_index,
            amount,
            contribution,
            digest,
        }
        .publish(&env);
        Ok(contribution)
    }

    /// Desde `redeem_until` + 1, devuelve lo que queda a quien abrió. La llama cualquiera.
    pub fn refund(env: Env, pocket_id: BytesN<32>) -> Result<i128, Error> {
        let pocket_key = DataKey::Pocket(pocket_id.clone());
        let mut pocket = get_pocket(&env, &pocket_key)?;
        if env.ledger().sequence() <= pocket.redeem_until {
            return Err(Error::RefundTooEarly);
        }
        if pocket.state == PocketState::Refunded {
            return Err(Error::AlreadyRefunded);
        }

        let amount = pocket.remaining;
        pocket.remaining = 0;
        pocket.state = PocketState::Refunded;
        env.storage().persistent().set(&pocket_key, &pocket);
        if amount > 0 {
            token::Client::new(&env, &pocket.asset).transfer(
                &env.current_contract_address(),
                &pocket.payer,
                &amount,
            );
        }

        PocketRefunded { pocket_id, amount }.publish(&env);
        Ok(amount)
    }

    /// El estado del bolsillo y de cada llave.
    pub fn status(env: Env, pocket_id: BytesN<32>) -> Result<PocketStatus, Error> {
        let pocket = get_pocket(&env, &DataKey::Pocket(pocket_id.clone()))?;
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

    /// Cambia el código. Solo el admin. Lo guardado no cambia.
    pub fn upgrade(env: Env, new_wasm_hash: BytesN<32>) {
        raiz_common::upgrade(&env, &new_wasm_hash);
        // El Wasm nuevo nace con el TTL mínimo de la red, y los bolsillos abiertos piden más.
        raiz_common::bump_shared_to_max(&env);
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

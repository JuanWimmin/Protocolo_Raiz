#![no_std]

//! RAÍZ · Contrato Rewards
//! ------------------------
//! Puntos no transferibles + catálogo de premios (artesanías) por territorio.
//! El pagador acumula puntos pagando con aporte; los canjea por premios físicos
//! que el artesano entrega manualmente (y marca como entregados en el contrato).
//!
//! Reglas (ver `docs/raiz_v2_spec_contratos.md` §Contrato 4):
//!   - 1 punto por cada 0.01 USDC de aporte (100_000 stroops = 1 punto).
//!   - Solo el contrato Pool registrado puede llamar `accrue_points`.
//!   - Los puntos NO son transferibles entre pagadores.
//!   - `redeem` quema puntos y decrementa stock atómicamente.
//!   - `claim_redemption` solo lo puede llamar el artesano dueño del reward.
//!
//! Quién puede qué:
//!   - Admin: `set_operator`.
//!   - Operador: `register_reward`.
//!   - Pool (contrato): `accrue_points`.
//! Admin, operador y Pool los fija el constructor. Ninguna función cambia el admin ni el Pool.
//!
//! TTL (D-24 y sección 7.2.7 del plan; ayudantes en `raiz-common`): el constructor deja
//! instancia y Wasm en el máximo. Lo que cambia estado los extiende al terminar bien: al nivel
//! del operador lo del admin y el operador; al de usuario `accrue_points` (la llama el Pool en
//! un pago), `redeem` y `claim_redemption`. Los premios, sus contadores y el índice por
//! territorio deben seguir vivos: suben un paso por llamada que los lee o los escribe, también
//! en las lecturas. Los puntos y los canjes no se extienden nunca.

use raiz_common::{NotAContract, OperatorIsAdmin};
use soroban_sdk::{
    contract, contracterror, contractevent, contractimpl, contracttype, Address, BytesN, Env,
    String, Vec,
};

// ─────────────────────────────────────────────────────────────────────────────
// Errores
// ─────────────────────────────────────────────────────────────────────────────

#[contracterror]
#[derive(Copy, Clone, Debug, Eq, PartialEq, PartialOrd, Ord)]
#[repr(u32)]
pub enum Error {
    Unauthorized = 401,
    RewardNotFound = 402,
    InsufficientPoints = 403,
    OutOfStock = 404,
    RedemptionNotFound = 405,
    AlreadyClaimed = 406,
    InvalidParams = 407,
    /// El operador no puede ser el admin.
    InvalidOperator = 408,
    /// El Pool tiene que ser una dirección de contrato.
    NotAContract = 409,
}

impl From<OperatorIsAdmin> for Error {
    fn from(_: OperatorIsAdmin) -> Self {
        Error::InvalidOperator
    }
}

impl From<NotAContract> for Error {
    fn from(_: NotAContract) -> Self {
        Error::NotAContract
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Tipos
// ─────────────────────────────────────────────────────────────────────────────

#[contracttype]
#[derive(Clone)]
pub struct Reward {
    pub id: u64,
    pub territory_id: BytesN<32>,
    pub name: String,
    pub artisan: Address,
    pub points_cost: u64,
    pub stock: u32,
    pub image_ref: String, // URL para MVP, ipfs:// en v2
}

#[contracttype]
#[derive(Clone)]
pub struct Redemption {
    pub id: u64,
    pub payer: Address,
    pub reward_id: u64,
    pub redeemed_at: u64,
    pub claimed: bool,
}

/// Roles y referencia que fijó el constructor.
#[contracttype]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RewardsConfig {
    pub admin: Address,
    pub operator: Address,
    pub pool: Address,
}

// ─────────────────────────────────────────────────────────────────────────────
// Eventos
// ─────────────────────────────────────────────────────────────────────────────
// Viajan en cadena igual que en v1: el nombre y el territorio como temas, y los datos en
// una lista, en el orden de los campos.

/// Un pagador canjeó puntos por un premio.
#[contractevent(topics = ["redeem"], data_format = "vec")]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RewardRedeemed {
    #[topic]
    pub territory: BytesN<32>,
    pub payer: Address,
    pub reward_id: u64,
    pub redemption_id: u64,
}

/// El artesano entregó un premio canjeado.
#[contractevent(topics = ["claim"], data_format = "vec")]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct RedemptionClaimed {
    #[topic]
    pub territory: BytesN<32>,
    pub artisan: Address,
    pub redemption_id: u64,
}

/// El admin y el operador se guardan con las claves de `raiz_common::Role`.
#[contracttype]
#[derive(Clone)]
pub enum DataKey {
    Pool,
    Points(Address),
    Reward(u64),
    RewardCount,
    Redemption(u64),
    RedemptionCount,
    // Extensión a la spec: índice de reward_ids por territorio (para list_rewards eficiente).
    TerritoryRewards(BytesN<32>),
}

// La clase de cada clave (sección 7.2.7 del plan; `contracts/key-classes.json`). Sin rama `_`:
// una variante nueva sin clasificar no compila. Fuera del Wasm: no ocupa bytes en cadena.
#[cfg(not(target_family = "wasm"))]
impl DataKey {
    pub fn class(&self) -> raiz_common::keys::KeyClass {
        use raiz_common::keys::{INSTANCE, MAY_ARCHIVE, MUST_LIVE};
        match self {
            DataKey::Pool => INSTANCE,
            DataKey::Reward(_)
            | DataKey::RewardCount
            | DataKey::RedemptionCount
            | DataKey::TerritoryRewards(_) => MUST_LIVE,
            // Los puntos y los canjes no se extienden nunca: archivados no se pierden, los
            // restaura la transacción que los toque y la paga quien firma.
            DataKey::Points(_) | DataKey::Redemption(_) => MAY_ARCHIVE,
        }
    }
}

// 1 punto por cada 0.01 USDC = 100_000 stroops.
const POINTS_PER_STROOP_DIVISOR: i128 = 100_000;

// ─────────────────────────────────────────────────────────────────────────────
// Contrato
// ─────────────────────────────────────────────────────────────────────────────

#[contract]
pub struct RewardsContract;

#[contractimpl]
impl RewardsContract {
    /// Fija los roles y la referencia al Pool. Se ejecuta una sola vez, al desplegar.
    pub fn __constructor(
        env: Env,
        admin: Address,
        operator: Address,
        pool: Address,
    ) -> Result<(), Error> {
        // `pool` es el ID del Pool, calculado antes de desplegarlo: solo se puede comprobar
        // que es una dirección de contrato.
        raiz_common::ensure_contract(&pool)?;
        raiz_common::init_roles(&env, &admin, &operator)?;
        env.storage().instance().set(&DataKey::Pool, &pool);
        raiz_common::set_entry(&env, &DataKey::RewardCount, &0u64);
        raiz_common::set_entry(&env, &DataKey::RedemptionCount, &0u64);
        raiz_common::bump_shared_to_max(&env);
        Ok(())
    }

    /// Cambia el operador. Solo el admin.
    pub fn set_operator(env: Env, new_operator: Address) -> Result<(), Error> {
        raiz_common::set_operator(&env, &new_operator)?;
        raiz_common::bump_shared_operator(&env);
        Ok(())
    }

    /// Cambia el código del contrato por el Wasm `new_wasm_hash`, ya subido. Solo el admin:
    /// con su clave se cambian las reglas del contrato (D-26).
    pub fn upgrade(env: Env, new_wasm_hash: BytesN<32>) -> Result<(), Error> {
        raiz_common::upgrade(&env, &new_wasm_hash);
        Ok(())
    }

    /// Registra una nueva artesanía. Solo el operador.
    pub fn register_reward(
        env: Env,
        territory_id: BytesN<32>,
        name: String,
        artisan: Address,
        points_cost: u64,
        stock: u32,
        image_ref: String,
    ) -> Result<u64, Error> {
        raiz_common::require_operator(&env);
        if points_cost == 0 || stock == 0 {
            return Err(Error::InvalidParams);
        }

        // Lo que esta llamada lee y además escribe se extiende una sola vez: al leerlo, con
        // `get_entry`, o al escribirlo, con `set_entry`.
        let id: u64 = raiz_common::get_entry(&env, &DataKey::RewardCount).unwrap_or(0);
        let reward = Reward {
            id,
            territory_id: territory_id.clone(),
            name,
            artisan,
            points_cost,
            stock,
            image_ref,
        };
        raiz_common::set_entry(&env, &DataKey::Reward(id), &reward);
        env.storage()
            .persistent()
            .set(&DataKey::RewardCount, &(id + 1));

        // Índice por territorio
        let key = DataKey::TerritoryRewards(territory_id);
        let mut index: Vec<u64> = env
            .storage()
            .persistent()
            .get(&key)
            .unwrap_or(Vec::new(&env));
        index.push_back(id);
        raiz_common::set_entry(&env, &key, &index);

        raiz_common::bump_shared_operator(&env);
        Ok(id)
    }

    /// Acumula puntos a un pagador. Solo el Pool.
    pub fn accrue_points(env: Env, payer: Address, contribution: i128) -> Result<(), Error> {
        raiz_common::require_auth_of(&env, &DataKey::Pool);
        if contribution <= 0 {
            return Ok(()); // aporte 0: no-op silencioso (no cambia nada: no extiende nada)
        }

        // Satura en vez de truncar o desbordar: Rewards nunca hace fallar un pago (revisión
        // adversarial del E2). Solo cambia algo con aportes de 1,8·10^24 stroops o más.
        let points_to_add =
            u64::try_from(contribution / POINTS_PER_STROOP_DIVISOR).unwrap_or(u64::MAX);
        // Los puntos pueden archivarse: no se extienden.
        let current: u64 = env
            .storage()
            .persistent()
            .get(&DataKey::Points(payer.clone()))
            .unwrap_or(0);
        env.storage()
            .persistent()
            .set(&DataKey::Points(payer), &current.saturating_add(points_to_add));
        raiz_common::bump_shared_user(&env);
        Ok(())
    }

    /// Canje atómico: quema puntos + decrementa stock + crea Redemption.
    pub fn redeem(env: Env, payer: Address, reward_id: u64) -> Result<u64, Error> {
        payer.require_auth();

        let mut reward: Reward = raiz_common::get_entry(&env, &DataKey::Reward(reward_id))
            .ok_or(Error::RewardNotFound)?;
        if reward.stock == 0 {
            return Err(Error::OutOfStock);
        }

        let points: u64 = env
            .storage()
            .persistent()
            .get(&DataKey::Points(payer.clone()))
            .unwrap_or(0);
        if points < reward.points_cost {
            return Err(Error::InsufficientPoints);
        }

        // Atómico: quema puntos primero, luego stock, luego Redemption.
        env.storage().persistent().set(
            &DataKey::Points(payer.clone()),
            &(points - reward.points_cost),
        );
        reward.stock -= 1;
        env.storage()
            .persistent()
            .set(&DataKey::Reward(reward_id), &reward);

        // RedemptionCount se extiende al leerlo. El canje, Redemption(n), puede archivarse:
        // no se extiende.
        let red_id: u64 = raiz_common::get_entry(&env, &DataKey::RedemptionCount).unwrap_or(0);
        let redemption = Redemption {
            id: red_id,
            payer: payer.clone(),
            reward_id,
            redeemed_at: env.ledger().timestamp(),
            claimed: false,
        };
        env.storage()
            .persistent()
            .set(&DataKey::Redemption(red_id), &redemption);
        env.storage()
            .persistent()
            .set(&DataKey::RedemptionCount, &(red_id + 1));

        RewardRedeemed {
            territory: reward.territory_id,
            payer,
            reward_id,
            redemption_id: red_id,
        }
        .publish(&env);
        raiz_common::bump_shared_user(&env);
        Ok(red_id)
    }

    /// El artesano marca el premio como entregado. Solo el artesano del reward.
    pub fn claim_redemption(
        env: Env,
        artisan: Address,
        redemption_id: u64,
    ) -> Result<(), Error> {
        artisan.require_auth();
        let mut redemption: Redemption = env
            .storage()
            .persistent()
            .get(&DataKey::Redemption(redemption_id))
            .ok_or(Error::RedemptionNotFound)?;
        if redemption.claimed {
            return Err(Error::AlreadyClaimed);
        }
        let reward: Reward = raiz_common::get_entry(&env, &DataKey::Reward(redemption.reward_id))
            .ok_or(Error::RewardNotFound)?;
        if reward.artisan != artisan {
            return Err(Error::Unauthorized);
        }
        redemption.claimed = true;
        env.storage()
            .persistent()
            .set(&DataKey::Redemption(redemption_id), &redemption);

        RedemptionClaimed {
            territory: reward.territory_id,
            artisan,
            redemption_id,
        }
        .publish(&env);
        raiz_common::bump_shared_user(&env);
        Ok(())
    }

    // ── Lecturas ──────────────────────────────────────────────────────────
    // Extienden lo que leen y que debe seguir vivo, no la instancia ni el Wasm. Simuladas
    // no escriben nada; dentro de una transacción, sí.

    /// Versión de la interfaz: 2 (D-49).
    pub fn version(_env: Env) -> u32 {
        // `upgrade-fixture` solo existe para los tests de actualización (CT-UPG): compila el
        // mismo contrato con la versión 3, y no cambia nada más.
        if cfg!(feature = "upgrade-fixture") {
            3
        } else {
            2
        }
    }

    pub fn config(env: Env) -> RewardsConfig {
        RewardsConfig {
            admin: raiz_common::admin(&env),
            operator: raiz_common::operator(&env),
            pool: raiz_common::stored_address(&env, &DataKey::Pool),
        }
    }

    pub fn get_points(env: Env, payer: Address) -> u64 {
        env.storage()
            .persistent()
            .get(&DataKey::Points(payer))
            .unwrap_or(0)
    }

    pub fn get_reward(env: Env, reward_id: u64) -> Result<Reward, Error> {
        raiz_common::get_entry(&env, &DataKey::Reward(reward_id)).ok_or(Error::RewardNotFound)
    }

    pub fn get_redemption(env: Env, redemption_id: u64) -> Result<Redemption, Error> {
        env.storage()
            .persistent()
            .get(&DataKey::Redemption(redemption_id))
            .ok_or(Error::RedemptionNotFound)
    }

    pub fn list_rewards(env: Env, territory_id: BytesN<32>) -> Vec<Reward> {
        let ids: Vec<u64> = raiz_common::get_entry(&env, &DataKey::TerritoryRewards(territory_id))
            .unwrap_or(Vec::new(&env));
        let mut out: Vec<Reward> = Vec::new(&env);
        for id in ids.iter() {
            if let Some(r) = raiz_common::get_entry::<_, Reward>(&env, &DataKey::Reward(id)) {
                out.push_back(r);
            }
        }
        out
    }
}

#[cfg(test)]
mod test;

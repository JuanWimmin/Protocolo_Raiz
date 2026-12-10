#![no_std]

//! RAÍZ · Contrato Pool
//! ---------------------
//! El corazón de los pagos. Un pago lleva el precio entero al comercio y, si el pagador lo
//! elige, un aporte del 2 % al fondo del territorio del comercio; por ese aporte, Rewards le
//! acumula puntos al pagador. No hay comisión: el contrato no mueve nada más.
//!
//! También gestiona el yield sobre fondos ociosos (F1): el operador o el
//! Treasury pueden depositar los fondos ociosos (`deposit_idle_to_vault`) y
//! rescatarlos (`redeem_from_vault`) a través del contrato `yield_adapter` —
//! Pool NO conoce a Blend, solo la interfaz estándar del adapter. El yield
//! queda en `pool_balance` tras el rescate. En los nombres
//! `deposit_idle_to_vault`/`redeem_from_vault`/`get_vault_shares`/
//! `get_vault_value` y en los eventos `vault_deposit`/`vault_redeem`, "vault"
//! significa "la fuente de yield tras el adapter".
//!
//! Quién puede qué (sección 4.1 del plan del SOW 2):
//!   - Admin: `set_operator` y `set_cushion_bps`.
//!   - Operador: `register_territory` y `register_merchant`.
//!   - El propio comercio o el operador: `deregister_merchant`.
//!   - Treasury (contrato): `withdraw_to`.
//!   - Operador o Treasury: `deposit_idle_to_vault` y `redeem_from_vault`.
//!   - Pagador: `pay_merchant`.
//! Admin, operador, activo, Treasury, Rewards y adapter los fija el constructor.
//! De todos ellos solo el operador tiene una función que lo cambie.
//!
//! Convenciones:
//!   - Montos en USDC se manejan como i128 en stroops (7 decimales). 1 USDC = 10_000_000.
//!   - contribution_bps = 200 (2 %). Es una constante: ninguna función la cambia.
//!   - territory_id = BytesN<32>. Por convención, SHA-256 de "raiz/territory/<slug>".
//!   - Coordenadas en milésimas de grado (`lat_e3`, `lng_e3`): una posición exacta no cabe.
//!   - El token USDC se maneja vía su Stellar Asset Contract (SAC) usando la interfaz token.
//!   - Los eventos no llevan al pagador. Los del token sí: el pago no es privado.
//!   - Un comentario `///` sobre algo exportado (función, tipo, variante de error, evento)
//!     viaja dentro del Wasm: una línea corta como mucho. El porqué va en comentarios `//`.
//!
//! TTL (D-24 y sección 7.2.7 del plan; ayudantes en `raiz-common`): el constructor deja
//! instancia y Wasm en el máximo. Lo que cambia estado los extiende al terminar bien: al nivel
//! del operador lo del admin y el operador; al de usuario `pay_merchant` y `withdraw_to` (la
//! llama el Treasury dentro de `execute_proposal`). Las funciones con dos autoridades
//! (`deregister_merchant`, `deposit_idle_to_vault`, `redeem_from_vault`) usan el nivel de quien
//! llama de verdad, y las dos de inversión extienden con él también la instancia y el Wasm del
//! adapter, que no sabe quién empezó el flujo. Todas las entradas persistentes deben seguir
//! vivas: cada una sube un paso por llamada que la lee o la escribe, también en las lecturas.

use raiz_common::{Level, NotAContract, OperatorIsAdmin};
use soroban_sdk::{
    contract, contracterror, contractevent, contractimpl, contracttype, panic_with_error, token,
    unwrap::UnwrapOptimized, Address, BytesN, Env, String, Symbol, Vec,
};

// ─────────────────────────────────────────────────────────────────────────────
// Errores
// ─────────────────────────────────────────────────────────────────────────────

// Los nombres son los de la sección 4.2 del plan, más los dos del constructor. Los números
// se exportan en `contracts/vectors/errors.json`: no se renumeran.
#[contracterror]
#[derive(Copy, Clone, Debug, Eq, PartialEq, PartialOrd, Ord)]
#[repr(u32)]
pub enum Error {
    Unauthorized = 101,
    TerritoryNotFound = 102,
    TerritoryExists = 103,
    MerchantNotFound = 104,
    MerchantExists = 105,
    InvalidAmount = 106,
    /// Un nombre tiene de 2 a 40 caracteres.
    InvalidName = 107,
    InvalidCoordinates = 108,
    /// El consentimiento no puede ser 32 ceros.
    ConsentRequired = 109,
    InsufficientLiquidity = 110,
    InvalidBps = 111,
    /// `limit` no puede pasar de 50.
    InvalidPage = 112,
    /// El operador no puede ser el admin.
    InvalidOperator = 113,
    /// El activo, el Treasury, Rewards y el adapter tienen que ser direcciones de contrato.
    NotAContract = 114,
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
// Tipos de almacenamiento (sección 4.2 del plan)
// ─────────────────────────────────────────────────────────────────────────────

// `pool_balance` es lo que el fondo tiene líquido en este contrato; `total_collected`, todo
// lo aportado desde el principio. No se cuentan pagadores: contarlos exigiría guardar en
// cadena un registro por pagador (D-44).
#[contracttype]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerritoryData {
    pub id: BytesN<32>,
    pub name: String,
    pub pool_balance: i128,
    pub total_collected: i128,
    pub payment_count: u64,
}

// Un comercio registrado está verificado, y uno dado de baja no existe: no hay bandera.
// `consent` es el hash de la versión del texto de consentimiento que el comercio aceptó
// (D-34): lo afirma el operador, no lo prueba una firma del comercio.
#[contracttype]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MerchantData {
    pub address: Address,
    pub territory_id: BytesN<32>,
    pub name: String,
    pub category: Symbol,
    pub lat_e3: i32,
    pub lng_e3: i32,
    pub consent: BytesN<32>,
    pub registered_at: u64,
}

/// Roles y referencias que fijó el constructor, el aporte y el colchón vigente.
#[contracttype]
#[derive(Clone, Debug, Eq, PartialEq)]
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

// Claves de almacenamiento. El admin y el operador se guardan con las claves de
// `raiz_common::Role`.
#[contracttype]
#[derive(Clone)]
pub enum DataKey {
    // El activo en el que se paga (instance): el contrato del USDC.
    Asset,
    // El contrato Treasury (instance): el único que retira del fondo.
    Treasury,
    // El contrato Rewards (instance).
    Rewards,
    // F1: Address del contrato yield_adapter (instance), compartido para
    // todos los territorios. Antes era DefindexVault. La contabilidad de shares
    // por territorio YA NO vive aquí — vive en el adapter (única fuente de verdad).
    YieldAdapter,
    // F1: colchón líquido no invertido, en bps (instance, default 2000 = 20%).
    // Fracción del fondo del territorio que NUNCA se deposita en el adapter, para
    // que Treasury tenga liquidez inmediata sin depender de un rescate.
    CushionBps,
    Territory(BytesN<32>),
    Merchant(Address),
    // Índice de comercios por territorio, en orden de registro, para list_merchants
    // (alimenta el mapa). Existe, vacío, desde que se registra el territorio.
    TerritoryMerchants(BytesN<32>),
    // Índice global de territorios registrados (persistent Vec<BytesN<32>>), en orden
    // de registro. Permite que la app descubra territorios sin llevar la lista escrita.
    AllTerritories,
}

// La clase de cada clave (sección 7.2.7 del plan; `contracts/key-classes.json`). Sin rama `_`:
// una variante nueva sin clasificar no compila. Fuera del Wasm: no ocupa bytes en cadena.
#[cfg(not(target_family = "wasm"))]
impl DataKey {
    pub fn class(&self) -> raiz_common::keys::KeyClass {
        use raiz_common::keys::{INSTANCE, MUST_LIVE};
        match self {
            DataKey::Asset
            | DataKey::Treasury
            | DataKey::Rewards
            | DataKey::YieldAdapter
            | DataKey::CushionBps => INSTANCE,
            DataKey::Territory(_)
            | DataKey::Merchant(_)
            | DataKey::TerritoryMerchants(_)
            | DataKey::AllTerritories => MUST_LIVE,
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Eventos (sección 4.2 del plan)
// ─────────────────────────────────────────────────────────────────────────────
//
// El primer tema es el nombre del evento; los campos `#[topic]` son los temas siguientes y
// el resto viaja en un mapa por nombre de campo. Ninguno lleva al pagador (D-21). El XDR
// exacto de cada uno está en `contracts/vectors/events.json`.
//
// Los campos van sin `///`: ese comentario viajaría en el Wasm.

#[contractevent(topics = ["payment_v2"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct PaymentV2 {
    #[topic]
    pub territory: BytesN<32>,
    #[topic]
    pub merchant: Address,
    pub asset: Address,
    pub price: i128,
    pub contribution: i128,
    pub contribute: bool,
}

#[contractevent(topics = ["territory_registered"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TerritoryRegistered {
    #[topic]
    pub territory: BytesN<32>,
    pub name: String,
}

// Sin el nombre del comercio: quien lo quiera lo lee con `get_merchant`.
#[contractevent(topics = ["merchant_registered"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MerchantRegistered {
    #[topic]
    pub territory: BytesN<32>,
    #[topic]
    pub merchant: Address,
    pub category: Symbol,
    pub lat_e3: i32,
    pub lng_e3: i32,
    pub consent: BytesN<32>,
}

// `by_merchant` dice si la baja la pidió el propio comercio (si no, fue el operador).
#[contractevent(topics = ["merchant_removed"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct MerchantRemoved {
    #[topic]
    pub territory: BytesN<32>,
    #[topic]
    pub merchant: Address,
    pub by_merchant: bool,
}

// `amount` es lo que salió del fondo líquido y `shares` lo que el adapter acreditó.
#[contractevent(topics = ["vault_deposit"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct VaultDeposit {
    #[topic]
    pub territory: BytesN<32>,
    pub amount: i128,
    pub shares: i128,
}

// `shares` es lo que se rescató y `amount` lo que volvió al fondo líquido.
#[contractevent(topics = ["vault_redeem"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct VaultRedeem {
    #[topic]
    pub territory: BytesN<32>,
    pub amount: i128,
    pub shares: i128,
}

// ─────────────────────────────────────────────────────────────────────────────
// Interfaz del contrato Rewards (para cross-contract call)
// ─────────────────────────────────────────────────────────────────────────────
//
// Cliente declarado a mano con `#[contractclient]` en lugar de `contractimport!`:
// evita el build de dos pasos (compilar el wasm de Rewards antes que Pool).
// Mantener en sync con la firma real de `rewards::accrue_points`
// (contracts/rewards/src/lib.rs). Si Rewards cambia esa firma, actualizar aquí.
mod rewards_contract {
    use soroban_sdk::{contractclient, Address, Env};

    #[allow(dead_code)]
    #[contractclient(name = "Client")]
    pub trait Rewards {
        /// Acumula puntos para `payer` proporcional a `contribution`. Rewards
        /// exige la autorización del Pool que tiene guardado: la da este
        /// contrato por ser quien llama.
        fn accrue_points(env: Env, payer: Address, contribution: i128);
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Interfaz del yield_adapter (cliente declarado a mano, F1)
// ─────────────────────────────────────────────────────────────────────────────
//
// Se usa `#[contractclient]` en lugar de `contractimport!`: evita el build de
// dos pasos. Mantener en sync con `contracts/yield_adapter/src/lib.rs`
// (interfaz estándar del Contrato 5 en la spec — cualquier implementación de
// yield_adapter debe respetar EXACTAMENTE estas firmas).
//
// NOTA: las funciones públicas del adapter devuelven `Result<T, Error>`, pero
// el trait del cliente declara solo el tipo de éxito (`T`) — el host de
// Soroban traduce `Result::Err` en un trap/panic en la llamada cross-contract,
// no en un `Result` XDR. Mismo patrón que `PoolClient`/`GovernanceClient` en
// treasury/src/lib.rs.
mod yield_adapter_client {
    use soroban_sdk::{contractclient, Address, BytesN, Env};

    #[allow(dead_code)]
    #[contractclient(name = "Client")]
    pub trait YieldAdapter {
        /// Deposita `amount` (ya transferido al adapter por Pool) y devuelve
        /// las shares acreditadas al territorio. Solo el Pool.
        fn deposit(env: Env, territory_id: BytesN<32>, amount: i128) -> i128;
        /// Retira `shares` del territorio y envía el USDC resultante a `to`.
        /// Devuelve el USDC (stroops) efectivamente enviado. Solo el Pool.
        fn withdraw(env: Env, territory_id: BytesN<32>, shares: i128, to: Address) -> i128;
        /// Shares del territorio (lectura pura, sin auth).
        fn shares_of(env: Env, territory_id: BytesN<32>) -> i128;
        /// Valor actual en USDC stroops de las shares del territorio.
        fn value_of(env: Env, territory_id: BytesN<32>) -> i128;
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Contrato
// ─────────────────────────────────────────────────────────────────────────────

const BPS_DENOMINATOR: i128 = 10_000;
// El aporte: 2 % del precio. Es una constante y no un dato guardado: no existe función que
// lo cambie (D-20) y cambiarlo exige actualizar el contrato.
const CONTRIBUTION_BPS: u32 = 200;
// Colchón líquido por defecto: 20% del fondo del territorio nunca se invierte.
const DEFAULT_CUSHION_BPS: u32 = 2_000;
// Lo más que devuelve `list_merchants` en una llamada.
const MAX_PAGE: u32 = 50;
// Un nombre tiene de 2 a 40 caracteres. Se cuentan puntos de código de UTF-8, no bytes: los
// nombres llevan tildes y eñes. Un punto de código ocupa 4 bytes como mucho.
const NAME_MIN_CHARS: usize = 2;
const NAME_MAX_CHARS: usize = 40;
const NAME_MAX_BYTES: usize = 4 * NAME_MAX_CHARS;
// Milésimas de grado: de −90° a 90° de latitud y de −180° a 180° de longitud.
const MAX_LAT_E3: i32 = 90_000;
const MAX_LNG_E3: i32 = 180_000;

#[contract]
pub struct PoolContract;

#[contractimpl]
impl PoolContract {
    /// Fija los roles y las referencias. Se ejecuta una sola vez, al desplegar.
    pub fn __constructor(
        env: Env,
        admin: Address,
        operator: Address,
        asset: Address,
        treasury: Address,
        rewards: Address,
        yield_adapter: Address,
    ) -> Result<(), Error> {
        // `treasury`, `rewards` y `yield_adapter` son los IDs de esos contratos, calculados
        // antes de desplegarlos (el Pool y ellos se referencian en círculo): de las cuatro
        // referencias solo se puede comprobar que son direcciones de contrato.
        raiz_common::ensure_contract(&asset)?;
        raiz_common::ensure_contract(&treasury)?;
        raiz_common::ensure_contract(&rewards)?;
        raiz_common::ensure_contract(&yield_adapter)?;
        raiz_common::init_roles(&env, &admin, &operator)?;
        env.storage().instance().set(&DataKey::Asset, &asset);
        env.storage().instance().set(&DataKey::Treasury, &treasury);
        env.storage().instance().set(&DataKey::Rewards, &rewards);
        env.storage()
            .instance()
            .set(&DataKey::YieldAdapter, &yield_adapter);
        env.storage()
            .instance()
            .set(&DataKey::CushionBps, &DEFAULT_CUSHION_BPS);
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

    /// Fija el colchón líquido, en bps. Solo el admin.
    pub fn set_cushion_bps(env: Env, bps: u32) -> Result<(), Error> {
        // El colchón (por defecto 2000 bps = 20 %) es la fracción del fondo del territorio
        // que nunca se invierte, para que el Treasury tenga liquidez inmediata.
        raiz_common::require_admin(&env);
        if bps > 10_000 {
            return Err(Error::InvalidBps);
        }
        env.storage().instance().set(&DataKey::CushionBps, &bps);
        raiz_common::bump_shared_operator(&env);
        Ok(())
    }

    /// Registra un territorio nuevo. Solo el operador.
    pub fn register_territory(env: Env, id: BytesN<32>, name: String) -> Result<(), Error> {
        raiz_common::require_operator(&env);

        // El nombre de un territorio es obligatorio; el de un comercio, no.
        if name.is_empty() {
            return Err(Error::InvalidName);
        }
        Self::check_name(&name)?;

        // Nada se sobrescribe: registrar de nuevo un territorio le pondría el fondo a cero.
        let key = DataKey::Territory(id.clone());
        if env.storage().persistent().has(&key) {
            return Err(Error::TerritoryExists);
        }
        let territory = TerritoryData {
            id: id.clone(),
            name: name.clone(),
            pool_balance: 0,
            total_collected: 0,
            payment_count: 0,
        };
        raiz_common::set_entry(&env, &key, &territory);

        // Lo que esta llamada lee y además escribe se extiende una sola vez: al escribirlo.
        let mut all = Self::territory_ids(&env);
        all.push_back(id.clone());
        raiz_common::set_entry(&env, &DataKey::AllTerritories, &all);

        // El índice de comercios nace vacío con el territorio: así existe para todo
        // territorio de `AllTerritories`, tenga comercios o no.
        raiz_common::set_entry(
            &env,
            &DataKey::TerritoryMerchants(id.clone()),
            &Vec::<Address>::new(&env),
        );

        TerritoryRegistered {
            territory: id,
            name,
        }
        .publish(&env);
        raiz_common::bump_shared_operator(&env);
        Ok(())
    }

    /// Registra un comercio en un territorio. Solo el operador.
    pub fn register_merchant(
        env: Env,
        merchant: Address,
        territory_id: BytesN<32>,
        name: String,
        category: Symbol,
        lat_e3: i32,
        lng_e3: i32,
        consent: BytesN<32>,
    ) -> Result<(), Error> {
        raiz_common::require_operator(&env);

        Self::check_name(&name)?;
        if !(-MAX_LAT_E3..=MAX_LAT_E3).contains(&lat_e3)
            || !(-MAX_LNG_E3..=MAX_LNG_E3).contains(&lng_e3)
        {
            return Err(Error::InvalidCoordinates);
        }
        if consent.to_array() == [0u8; 32] {
            return Err(Error::ConsentRequired);
        }

        let territory_key = DataKey::Territory(territory_id.clone());
        if !env.storage().persistent().has(&territory_key) {
            return Err(Error::TerritoryNotFound);
        }
        raiz_common::bump_entry(&env, &territory_key);
        // Nada se sobrescribe: para cambiar los datos de un comercio se lo da de baja y se
        // lo registra de nuevo.
        let key = DataKey::Merchant(merchant.clone());
        if env.storage().persistent().has(&key) {
            return Err(Error::MerchantExists);
        }

        let data = MerchantData {
            address: merchant.clone(),
            territory_id: territory_id.clone(),
            name,
            category: category.clone(),
            lat_e3,
            lng_e3,
            consent: consent.clone(),
            registered_at: env.ledger().timestamp(),
        };
        raiz_common::set_entry(&env, &key, &data);

        // El índice es una sola entrada que se reescribe entera en cada alta y en cada baja,
        // y una entrada de datos no pasa de 64 KiB: un territorio admite como mucho 1 486
        // comercios de cuenta (G…); el alta siguiente aborta por límite de recursos. Medido
        // con los límites de red de soroban-sdk 30: con 1 000 comercios el índice ocupa
        // 44 012 B y cada alta escribe unos 45 KB.
        let index_key = DataKey::TerritoryMerchants(territory_id.clone());
        let mut index = Self::merchant_addresses(&env, &index_key);
        index.push_back(merchant.clone());
        raiz_common::set_entry(&env, &index_key, &index);

        MerchantRegistered {
            territory: territory_id,
            merchant,
            category,
            lat_e3,
            lng_e3,
            consent,
        }
        .publish(&env);
        raiz_common::bump_shared_operator(&env);
        Ok(())
    }

    /// Da de baja un comercio. `caller` es el propio comercio o el operador.
    pub fn deregister_merchant(env: Env, caller: Address, merchant: Address) -> Result<(), Error> {
        let by_merchant = caller == merchant;
        let level = Self::require_operator_or(&env, &caller, &merchant)?;

        // El comercio se borra: no se extiende.
        let key = DataKey::Merchant(merchant.clone());
        let data: MerchantData = env
            .storage()
            .persistent()
            .get(&key)
            .ok_or(Error::MerchantNotFound)?;
        // Dado de baja, el comercio no existe: no se le puede pagar, no aparece en la lista
        // y se puede volver a registrar.
        env.storage().persistent().remove(&key);

        let index_key = DataKey::TerritoryMerchants(data.territory_id.clone());
        let mut index = Self::merchant_addresses(&env, &index_key);
        // Quitarlo conserva el orden de los demás.
        if let Some(position) = index.first_index_of(&merchant) {
            index.remove(position);
        }
        raiz_common::set_entry(&env, &index_key, &index);

        MerchantRemoved {
            territory: data.territory_id,
            merchant,
            by_merchant,
        }
        .publish(&env);
        raiz_common::bump_shared(&env, level);
        Ok(())
    }

    /// Paga al comercio y, con `contribute`, el 2 % al fondo. Devuelve el aporte.
    pub fn pay_merchant(
        env: Env,
        payer: Address,
        merchant: Address,
        price: i128,
        contribute: bool,
    ) -> Result<i128, Error> {
        // La firma del pagador cubre los cuatro argumentos y las transferencias que siguen:
        // el contrato no confía en lo que la interfaz haya calculado.
        payer.require_auth();

        if price <= 0 {
            return Err(Error::InvalidAmount);
        }

        // Se extienden al leerlas, una vez: la escritura del territorio no lo vuelve a extender.
        let merchant_data: MerchantData =
            raiz_common::get_entry(&env, &DataKey::Merchant(merchant.clone()))
                .ok_or(Error::MerchantNotFound)?;
        let territory_key = DataKey::Territory(merchant_data.territory_id.clone());
        let mut territory: TerritoryData =
            raiz_common::get_entry(&env, &territory_key).ok_or(Error::TerritoryNotFound)?;

        // c = piso(P × 200 / 10 000). Con el aporte encendido y un precio de menos de 50
        // stroops, c es 0: el pago vale y no hay segunda transferencia. Un precio tan grande
        // que P × 200 no quepa en un i128 se rechaza.
        let contribution = if contribute {
            price
                .checked_mul(CONTRIBUTION_BPS as i128)
                .ok_or(Error::InvalidAmount)?
                / BPS_DENOMINATOR
        } else {
            0
        };

        // Las dos únicas transferencias: el precio entero al comercio y el aporte al fondo,
        // que custodia este contrato. Nada va al admin ni al operador.
        let asset = Self::asset(&env);
        let token = token::Client::new(&env, &asset);
        token.transfer(&payer, &merchant, &price);
        if contribution > 0 {
            token.transfer(&payer, &env.current_contract_address(), &contribution);
        }

        territory.pool_balance = territory
            .pool_balance
            .checked_add(contribution)
            .ok_or(Error::InvalidAmount)?;
        territory.total_collected = territory
            .total_collected
            .checked_add(contribution)
            .ok_or(Error::InvalidAmount)?;
        territory.payment_count += 1;
        env.storage().persistent().set(&territory_key, &territory);

        // Cross-contract: acumula puntos en Rewards (proporcional al aporte).
        // Rewards exige la autorización del Pool que tiene guardado; la da este
        // contrato por ser quien llama.
        if contribution > 0 {
            let rewards = rewards_contract::Client::new(&env, &Self::rewards(&env));
            rewards.accrue_points(&payer, &contribution);
        }

        PaymentV2 {
            territory: merchant_data.territory_id,
            merchant,
            asset,
            price,
            contribution,
            contribute,
        }
        .publish(&env);

        raiz_common::bump_shared_user(&env);
        Ok(contribution)
    }

    /// Paga del fondo del territorio a `recipient`. Solo el Treasury.
    // Lo usa `Treasury.execute_proposal` tras un voto aprobado: nivel de usuario.
    pub fn withdraw_to(
        env: Env,
        territory_id: BytesN<32>,
        recipient: Address,
        amount: i128,
    ) -> Result<(), Error> {
        raiz_common::require_auth_of(&env, &DataKey::Treasury);

        let mut territory = Self::territory(&env, &territory_id)?;

        if amount <= 0 || amount > territory.pool_balance {
            return Err(Error::InvalidAmount);
        }

        let usdc = token::Client::new(&env, &Self::asset(&env));
        let pool_addr = env.current_contract_address();
        usdc.transfer(&pool_addr, &recipient, &amount);

        territory.pool_balance -= amount;
        env.storage()
            .persistent()
            .set(&DataKey::Territory(territory_id), &territory);
        raiz_common::bump_shared_user(&env);
        Ok(())
    }

    // ── Yield sobre fondos ociosos (F1: vía yield_adapter) ──────────────────

    /// Invierte fondos líquidos del territorio. `caller` es el operador o el Treasury.
    //
    // Flujo: `usdc.transfer(pool → adapter, amount)` — llamada DIRECTA al SAC
    // (invoker auth, sin `authorize_as_current_contract`: a diferencia de
    // DeFindex, aquí Pool mismo mueve los fondos, no el adapter) — seguido de
    // `adapter.deposit(territory_id, amount)`. El
    // `authorize_as_current_contract` para la sub-invocación a Blend vive
    // ahora DENTRO del adapter, no en Pool.
    //
    // Valida el colchón líquido ANTES de mover fondos: tras depositar, el
    // saldo idle restante del territorio debe seguir representando al menos
    // `cushion_bps` del valor total (idle + invertido).
    pub fn deposit_idle_to_vault(
        env: Env,
        caller: Address,
        territory_id: BytesN<32>,
        amount: i128,
    ) -> Result<(), Error> {
        let level = Self::require_operator_or(&env, &caller, &Self::treasury(&env))?;

        let mut territory = Self::territory(&env, &territory_id)?;

        if amount <= 0 || amount > territory.pool_balance {
            return Err(Error::InvalidAmount);
        }

        let adapter_addr = Self::yield_adapter(&env);
        let usdc_addr = Self::asset(&env);

        let adapter_client = yield_adapter_client::Client::new(&env, &adapter_addr);

        // Colchón: (pool_balance - amount) * 10_000 >= (pool_balance + value_of) * cushion_bps
        let cushion_bps: u32 = env
            .storage()
            .instance()
            .get(&DataKey::CushionBps)
            .unwrap_or(DEFAULT_CUSHION_BPS);
        let current_value = adapter_client.value_of(&territory_id);
        let remaining_liquid = territory.pool_balance - amount;
        let total_value = territory.pool_balance + current_value;
        if remaining_liquid * BPS_DENOMINATOR < total_value * (cushion_bps as i128) {
            return Err(Error::InsufficientLiquidity);
        }

        let usdc = token::Client::new(&env, &usdc_addr);
        let pool_addr = env.current_contract_address();
        // Invocación directa al SAC: invoker auth (Pool es el invocador
        // directo), SIN authorize_as_current_contract — eso vive en el adapter.
        usdc.transfer(&pool_addr, &adapter_addr, &amount);

        let shares = adapter_client.deposit(&territory_id, &amount);

        territory.pool_balance -= amount;
        env.storage()
            .persistent()
            .set(&DataKey::Territory(territory_id.clone()), &territory);

        VaultDeposit {
            territory: territory_id,
            amount,
            shares,
        }
        .publish(&env);
        Self::bump_with_adapter(&env, &adapter_addr, level);
        Ok(())
    }

    /// Rescata shares de vuelta al fondo líquido. `caller` es el operador o el Treasury.
    //
    // El rescate realiza el yield: lo que vuelve se suma a `pool_balance`. El adapter valida
    // `shares <= shares_of(territory_id)` — corrige el bug pre-F1 de rescatar shares
    // contablemente ajenas a otro territorio.
    pub fn redeem_from_vault(
        env: Env,
        caller: Address,
        territory_id: BytesN<32>,
        shares: i128,
    ) -> Result<(), Error> {
        let level = Self::require_operator_or(&env, &caller, &Self::treasury(&env))?;

        let mut territory = Self::territory(&env, &territory_id)?;

        if shares <= 0 {
            return Err(Error::InvalidAmount);
        }

        let pool_addr = env.current_contract_address();
        let adapter_addr = Self::yield_adapter(&env);
        let adapter_client = yield_adapter_client::Client::new(&env, &adapter_addr);
        let got = adapter_client.withdraw(&territory_id, &shares, &pool_addr);

        territory.pool_balance += got;
        env.storage()
            .persistent()
            .set(&DataKey::Territory(territory_id.clone()), &territory);

        VaultRedeem {
            territory: territory_id,
            amount: got,
            shares,
        }
        .publish(&env);
        Self::bump_with_adapter(&env, &adapter_addr, level);
        Ok(())
    }

    // ── Lecturas ──────────────────────────────────────────────────────────
    // Extienden lo que leen, no la instancia ni el Wasm. Simuladas no escriben nada; dentro de
    // una transacción, sí.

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

    pub fn config(env: Env) -> PoolConfig {
        PoolConfig {
            admin: raiz_common::admin(&env),
            operator: raiz_common::operator(&env),
            asset: Self::asset(&env),
            treasury: Self::treasury(&env),
            rewards: Self::rewards(&env),
            yield_adapter: Self::yield_adapter(&env),
            contribution_bps: CONTRIBUTION_BPS,
            cushion_bps: env
                .storage()
                .instance()
                .get(&DataKey::CushionBps)
                .unwrap_or(DEFAULT_CUSHION_BPS),
        }
    }

    pub fn get_pool_balance(env: Env, territory_id: BytesN<32>) -> i128 {
        Self::territory(&env, &territory_id)
            .map(|b| b.pool_balance)
            .unwrap_or(0)
    }

    /// Shares del territorio en la fuente de yield.
    // Delega en el adapter: el Pool no guarda shares propias.
    pub fn get_vault_shares(env: Env, territory_id: BytesN<32>) -> i128 {
        yield_adapter_client::Client::new(&env, &Self::yield_adapter(&env)).shares_of(&territory_id)
    }

    /// Valor actual, en el activo, de las shares del territorio.
    pub fn get_vault_value(env: Env, territory_id: BytesN<32>) -> i128 {
        yield_adapter_client::Client::new(&env, &Self::yield_adapter(&env)).value_of(&territory_id)
    }

    pub fn get_territory(env: Env, id: BytesN<32>) -> Result<TerritoryData, Error> {
        Self::territory(&env, &id)
    }

    pub fn get_merchant(env: Env, merchant: Address) -> Result<MerchantData, Error> {
        raiz_common::get_entry(&env, &DataKey::Merchant(merchant)).ok_or(Error::MerchantNotFound)
    }

    /// Comercios del territorio en orden de registro, desde `start`; `limit` <= 50.
    pub fn list_merchants(
        env: Env,
        territory_id: BytesN<32>,
        start: u32,
        limit: u32,
    ) -> Vec<MerchantData> {
        // La firma de la sección 4.2 no devuelve `Result`: el rechazo sale por aquí, y quien
        // llama lo ve igual, como el error 112 del contrato.
        if limit > MAX_PAGE {
            panic_with_error!(&env, Error::InvalidPage);
        }
        let index: Vec<Address> =
            raiz_common::get_entry(&env, &DataKey::TerritoryMerchants(territory_id))
                .unwrap_or(Vec::new(&env));
        // Una página más corta que `limit` es la última. Pasado el final no hay nada.
        let end = start.saturating_add(limit).min(index.len());
        let mut page: Vec<MerchantData> = Vec::new(&env);
        for position in start..end {
            // El índice y los comercios se escriben y se borran juntos: todo el que está en
            // el índice existe. Cada comercio de la página se extiende.
            let merchant: MerchantData =
                raiz_common::get_entry(&env, &DataKey::Merchant(index.get_unchecked(position)))
                    .unwrap_optimized();
            page.push_back(merchant);
        }
        page
    }

    /// Los territorios registrados, en orden de registro.
    // Permite que la app descubra los territorios sin llevar la lista escrita.
    pub fn list_territories(env: Env) -> Vec<BytesN<32>> {
        raiz_common::get_entry(&env, &DataKey::AllTerritories).unwrap_or(Vec::new(&env))
    }

    // ── Internos ──────────────────────────────────────────────────────────

    /// Para las funciones que admiten a dos direcciones: `caller` tiene que ser el operador
    /// u `other`, y haber autorizado la llamada. Devuelve el nivel de TTL de quien llama: el
    /// del operador si es el operador, y el de usuario si es `other` (el comercio, o el
    /// Treasury dentro de `execute_proposal`).
    fn require_operator_or(env: &Env, caller: &Address, other: &Address) -> Result<Level, Error> {
        let level = if *caller == raiz_common::operator(env) {
            Level::Operator
        } else if caller == other {
            Level::User
        } else {
            return Err(Error::Unauthorized);
        };
        caller.require_auth();
        Ok(level)
    }

    /// El territorio `id`, extendido (las lecturas y lo que la llamada luego reescribe).
    fn territory(env: &Env, id: &BytesN<32>) -> Result<TerritoryData, Error> {
        raiz_common::get_entry(env, &DataKey::Territory(id.clone())).ok_or(Error::TerritoryNotFound)
    }

    /// Extiende instancia y Wasm de este contrato y del adapter al nivel `level`: el adapter
    /// no sabe quién empezó el flujo que lo llama (su interfaz no lo dice).
    fn bump_with_adapter(env: &Env, adapter: &Address, level: Level) {
        raiz_common::bump_shared(env, level);
        raiz_common::bump_shared_of(env, adapter, level);
    }

    /// Acepta un nombre vacío o de 2 a 40 caracteres. No comprueba que sea UTF-8 bien
    /// formado: cuenta los bytes que empiezan un punto de código.
    fn check_name(name: &String) -> Result<(), Error> {
        let len = name.len() as usize;
        if len == 0 {
            return Ok(());
        }
        if len > NAME_MAX_BYTES {
            return Err(Error::InvalidName);
        }
        let mut buffer = [0u8; NAME_MAX_BYTES];
        let bytes = &mut buffer[..len];
        name.copy_into_slice(bytes);
        // En UTF-8, los bytes de continuación son los que empiezan por `10`.
        let chars = bytes.iter().filter(|byte| **byte & 0xC0 != 0x80).count();
        if (NAME_MIN_CHARS..=NAME_MAX_CHARS).contains(&chars) {
            Ok(())
        } else {
            Err(Error::InvalidName)
        }
    }

    // Estas dos leen sin extender: quien las llama reescribe el índice con `set_entry`, que lo
    // extiende una vez.
    fn territory_ids(env: &Env) -> Vec<BytesN<32>> {
        env.storage()
            .persistent()
            .get(&DataKey::AllTerritories)
            .unwrap_or(Vec::new(env))
    }

    fn merchant_addresses(env: &Env, index_key: &DataKey) -> Vec<Address> {
        env.storage()
            .persistent()
            .get(index_key)
            .unwrap_or(Vec::new(env))
    }

    fn asset(env: &Env) -> Address {
        raiz_common::stored_address(env, &DataKey::Asset)
    }

    fn treasury(env: &Env) -> Address {
        raiz_common::stored_address(env, &DataKey::Treasury)
    }

    fn rewards(env: &Env) -> Address {
        raiz_common::stored_address(env, &DataKey::Rewards)
    }

    fn yield_adapter(env: &Env) -> Address {
        raiz_common::stored_address(env, &DataKey::YieldAdapter)
    }
}

mod test;

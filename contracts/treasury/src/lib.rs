#![no_std]

//! RAÍZ · Contrato Treasury
//! -------------------------
//! Ejecución trustless de propuestas aprobadas. Cualquiera puede llamar
//! `execute_proposal`: si Governance dice que pasó, Treasury orquesta:
//!
//!   1. Tally en Governance → debe ser Passed.
//!   2. Pide los detalles (amount, recipient, territory_id) a Governance.
//!   3. Llama a Pool.withdraw_to para transferir USDC del pool al recipient.
//!   4. Registra una Execution auditable.
//!   5. Marca la propuesta como Executed en Governance.
//!   6. Emite evento `execution`.
//!
//! Ver `docs/raiz_v2_spec_contratos.md` §Contrato 3.
//!
//! Quién puede qué (sección 4.1 del plan del SOW 2): `execute_proposal` no pide la
//! autorización de nadie. El Pool y Governance aceptan las llamadas de los pasos 3 y 5
//! porque quien los llama es este contrato, que es el Treasury que tienen guardado. El
//! admin, el Pool y Governance los fija el constructor y ninguna función los cambia.
//!
//! TTL (D-24 y sección 7.2.7 del plan; ayudantes en `raiz-common`): el constructor deja
//! instancia y Wasm en el máximo, y `execute_proposal` los extiende al nivel de usuario. Todas
//! las entradas persistentes deben seguir vivas: cada una sube un paso por llamada que la lee o
//! la escribe, también en las lecturas.

use raiz_common::NotAContract;
use soroban_sdk::{
    contract, contractclient, contracterror, contractevent, contractimpl, contracttype, Address,
    Bytes, BytesN, Env, Vec,
};

// ─────────────────────────────────────────────────────────────────────────────
// Clientes cross-contract (interfaces declaradas a mano)
// ─────────────────────────────────────────────────────────────────────────────
// Mantener los tipos en sync con `contracts/governance/src/lib.rs`.
// Si Governance cambia la firma de tally/get_proposal/mark_executed o el
// struct Proposal, hay que actualizar aquí. El spec-auditor lo flageará.

mod governance_client {
    use soroban_sdk::{contractclient, contracttype, Address, BytesN, Env, String};

    #[contracttype]
    #[derive(Clone, Debug, Eq, PartialEq)]
    pub enum ProposalStatus {
        Active,
        Passed,
        Rejected,
        Executed,
    }

    #[contracttype]
    #[derive(Clone)]
    pub struct Proposal {
        pub id: u64,
        pub territory_id: BytesN<32>,
        pub proposer: Address,
        pub description: String,
        pub amount: i128,
        pub recipient: Address,
        pub votes_for: u32,
        pub votes_against: u32,
        pub created_at: u64,
        pub closes_at: u64,
        pub status: ProposalStatus,
        pub census: u32,
    }

    // `#[contractclient]` consume el trait para generar el Client; el trait
    // queda como contrato lógico pero no se usa más → suprimimos dead_code.
    #[allow(dead_code)]
    #[contractclient(name = "GovernanceClient")]
    pub trait Governance {
        fn tally(env: Env, proposal_id: u64) -> ProposalStatus;
        fn get_proposal(env: Env, proposal_id: u64) -> Proposal;
        /// Solo el Treasury: Governance exige la autorización del que tiene guardado.
        fn mark_executed(env: Env, proposal_id: u64);
    }
}

#[allow(dead_code)]
#[contractclient(name = "PoolClient")]
pub trait Pool {
    /// Solo el Treasury: el Pool exige la autorización del que tiene guardado.
    fn withdraw_to(env: Env, territory_id: BytesN<32>, recipient: Address, amount: i128);
    /// Lee las shares del vault que tiene este territorio (sin requerir auth).
    fn get_vault_shares(env: Env, territory_id: BytesN<32>) -> i128;
    /// Rescata todas las shares del vault de vuelta al pool_balance.
    /// Solo puede llamar el operador o el Treasury — Treasury pasa su propia Address.
    fn redeem_from_vault(env: Env, caller: Address, territory_id: BytesN<32>, shares: i128);
}

// ─────────────────────────────────────────────────────────────────────────────
// Errores
// ─────────────────────────────────────────────────────────────────────────────

#[contracterror]
#[derive(Copy, Clone, Debug, Eq, PartialEq, PartialOrd, Ord)]
#[repr(u32)]
pub enum Error {
    ProposalNotPassed = 301,
    /// El Pool y Governance tienen que ser direcciones de contrato.
    NotAContract = 302,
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
pub struct Execution {
    pub proposal_id: u64,
    pub territory_id: BytesN<32>,
    pub amount: i128,
    pub recipient: Address,
    pub executed_at: u64,
    pub ref_hash: BytesN<32>,
}

/// Admin y referencias que fijó el constructor.
#[contracttype]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TreasuryConfig {
    pub admin: Address,
    pub pool: Address,
    pub governance: Address,
}

/// Una propuesta aprobada se ejecutó: el fondo del territorio pagó al beneficiario.
#[contractevent(topics = ["execution_v2"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ExecutionV2 {
    #[topic]
    pub territory: BytesN<32>,
    pub proposal_id: u64,
    pub amount: i128,
    pub recipient: Address,
}

// El admin se guarda con la clave de `raiz_common::Role`.
#[contracttype]
#[derive(Clone)]
pub enum DataKey {
    // El contrato Pool (instance): de donde sale el dinero de cada ejecución.
    Pool,
    // El contrato Governance (instance): quien dice si una propuesta pasó.
    Governance,
    Execution(u64),
    ExecutionCount(BytesN<32>),     // contador por territorio (spec)
    TerritoryExecutions(BytesN<32>),   // índice execution_ids por territorio (para listar)
    TotalExecutions,                // contador global de execution_ids
}

// La clase de cada clave (sección 7.2.7 del plan; `contracts/key-classes.json`). Sin rama `_`:
// una variante nueva sin clasificar no compila. Fuera del Wasm: no ocupa bytes en cadena.
#[cfg(not(target_family = "wasm"))]
impl DataKey {
    pub fn class(&self) -> raiz_common::keys::KeyClass {
        use raiz_common::keys::{INSTANCE, MUST_LIVE};
        match self {
            DataKey::Pool | DataKey::Governance => INSTANCE,
            DataKey::Execution(_)
            | DataKey::ExecutionCount(_)
            | DataKey::TerritoryExecutions(_)
            | DataKey::TotalExecutions => MUST_LIVE,
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Contrato
// ─────────────────────────────────────────────────────────────────────────────

#[contract]
pub struct TreasuryContract;

#[contractimpl]
impl TreasuryContract {
    /// Fija el admin y las referencias al Pool y a Governance. Se ejecuta una sola vez, al
    /// desplegar.
    pub fn __constructor(
        env: Env,
        admin: Address,
        pool: Address,
        governance: Address,
    ) -> Result<(), Error> {
        // `pool` y `governance` son los IDs de esos contratos, calculados antes de
        // desplegarlos (este contrato y ellos se referencian en círculo): solo se puede
        // comprobar que son direcciones de contrato.
        raiz_common::ensure_contract(&pool)?;
        raiz_common::ensure_contract(&governance)?;
        raiz_common::init_admin(&env, &admin);
        env.storage().instance().set(&DataKey::Pool, &pool);
        env.storage()
            .instance()
            .set(&DataKey::Governance, &governance);
        raiz_common::set_entry(&env, &DataKey::TotalExecutions, &0u64);
        raiz_common::bump_shared_to_max(&env);
        Ok(())
    }

    /// Cambia el código del contrato por el Wasm `new_wasm_hash`, ya subido. Solo el admin:
    /// con su clave se cambian las reglas del contrato (D-26).
    pub fn upgrade(env: Env, new_wasm_hash: BytesN<32>) -> Result<(), Error> {
        raiz_common::upgrade(&env, &new_wasm_hash);
        Ok(())
    }

    /// Ejecuta una propuesta aprobada. Trustless: cualquiera puede llamar.
    /// Si Governance dice que pasó, Treasury orquesta el resto.
    pub fn execute_proposal(env: Env, proposal_id: u64) -> Result<(), Error> {
        let gov_addr = raiz_common::stored_address(&env, &DataKey::Governance);
        let pool_addr = raiz_common::stored_address(&env, &DataKey::Pool);

        let governance = governance_client::GovernanceClient::new(&env, &gov_addr);

        // 1. Tally — solo si pasó podemos ejecutar.
        let status = governance.tally(&proposal_id);
        if status != governance_client::ProposalStatus::Passed {
            return Err(Error::ProposalNotPassed);
        }

        // 2. Carga los detalles de la propuesta.
        let proposal = governance.get_proposal(&proposal_id);

        // 3. Si hay shares en el vault, rescatarlas primero para que el saldo
        //    idle del pool sea suficiente para el retiro. El yield queda en pool_balance.
        let treasury_addr = env.current_contract_address();
        let pool = PoolClient::new(&env, &pool_addr);
        let vault_shares = pool.get_vault_shares(&proposal.territory_id);
        if vault_shares > 0 {
            // redeem_from_vault sube pool_balance += got, baja VaultShares = 0
            pool.redeem_from_vault(&treasury_addr, &proposal.territory_id, &vault_shares);
        }

        // Ahora pool_balance >= vault_yield + idle anterior; ejecuta el retiro.
        pool.withdraw_to(
            &proposal.territory_id,
            &proposal.recipient,
            &proposal.amount,
        );

        // 4. Registra la Execution. Lo que esta llamada lee y además escribe se extiende una
        // sola vez: al leerlo, con `get_entry`, o al escribirlo, con `set_entry`.
        let exec_id: u64 = raiz_common::get_entry(&env, &DataKey::TotalExecutions).unwrap_or(0);
        let executed_at = env.ledger().timestamp();
        let ref_hash = Self::compute_ref_hash(&env, proposal_id, &proposal.territory_id, executed_at);

        let execution = Execution {
            proposal_id,
            territory_id: proposal.territory_id.clone(),
            amount: proposal.amount,
            recipient: proposal.recipient.clone(),
            executed_at,
            ref_hash,
        };
        raiz_common::set_entry(&env, &DataKey::Execution(exec_id), &execution);
        env.storage()
            .persistent()
            .set(&DataKey::TotalExecutions, &(exec_id + 1));

        // Contador e índice por territorio
        let count_key = DataKey::ExecutionCount(proposal.territory_id.clone());
        let count: u64 = env.storage().persistent().get(&count_key).unwrap_or(0);
        raiz_common::set_entry(&env, &count_key, &(count + 1));

        let index_key = DataKey::TerritoryExecutions(proposal.territory_id.clone());
        let mut index: Vec<u64> = env
            .storage()
            .persistent()
            .get(&index_key)
            .unwrap_or(Vec::new(&env));
        index.push_back(exec_id);
        raiz_common::set_entry(&env, &index_key, &index);

        // 5. Marca la propuesta como Executed en Governance.
        governance.mark_executed(&proposal_id);

        // 6. Evento auditable.
        ExecutionV2 {
            territory: proposal.territory_id,
            proposal_id,
            amount: proposal.amount,
            recipient: proposal.recipient,
        }
        .publish(&env);

        raiz_common::bump_shared_user(&env);
        Ok(())
    }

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

    pub fn config(env: Env) -> TreasuryConfig {
        TreasuryConfig {
            admin: raiz_common::admin(&env),
            pool: raiz_common::stored_address(&env, &DataKey::Pool),
            governance: raiz_common::stored_address(&env, &DataKey::Governance),
        }
    }

    // Las lecturas extienden lo que leen, no la instancia ni el Wasm. Simuladas no escriben
    // nada; dentro de una transacción, sí.

    /// Devuelve todas las ejecuciones de un territorio (para el dashboard).
    pub fn get_execution_log(env: Env, territory_id: BytesN<32>) -> Vec<Execution> {
        let ids: Vec<u64> =
            raiz_common::get_entry(&env, &DataKey::TerritoryExecutions(territory_id))
                .unwrap_or(Vec::new(&env));
        let mut out: Vec<Execution> = Vec::new(&env);
        for id in ids.iter() {
            if let Some(e) = raiz_common::get_entry::<_, Execution>(&env, &DataKey::Execution(id)) {
                out.push_back(e);
            }
        }
        out
    }

    pub fn get_execution(env: Env, execution_id: u64) -> Option<Execution> {
        raiz_common::get_entry(&env, &DataKey::Execution(execution_id))
    }

    pub fn get_execution_count(env: Env, territory_id: BytesN<32>) -> u64 {
        raiz_common::get_entry(&env, &DataKey::ExecutionCount(territory_id)).unwrap_or(0)
    }

    // ── Internos ──────────────────────────────────────────────────────────

    /// Hash determinístico auditable: sha256(proposal_id || territory_id || executed_at).
    /// No es el hash de la transacción de Stellar (ese solo lo conoce el cliente off-chain),
    /// pero es único por ejecución y reproducible para comparar.
    fn compute_ref_hash(
        env: &Env,
        proposal_id: u64,
        territory_id: &BytesN<32>,
        executed_at: u64,
    ) -> BytesN<32> {
        let mut preimage = Bytes::new(env);
        preimage.append(&Bytes::from_array(env, &proposal_id.to_be_bytes()));
        preimage.append(&Bytes::from_array(env, &territory_id.to_array()));
        preimage.append(&Bytes::from_array(env, &executed_at.to_be_bytes()));
        env.crypto().sha256(&preimage).into()
    }
}

#[cfg(test)]
mod test;

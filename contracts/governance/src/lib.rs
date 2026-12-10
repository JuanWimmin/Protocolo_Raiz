#![no_std]

//! RAÍZ · Contrato Governance
//! ---------------------------
//! Credenciales de residencia + propuestas + votación. Es el órgano
//! democrático del territorio: solo residentes verificados pueden crear propuestas
//! y votar. El Treasury consulta el resultado y ejecuta trustless si pasa.
//!
//! Reglas clave (ver `docs/raiz_v2_spec_contratos.md` §Contrato 2, y la sección 4.3 del plan
//! del SOW 2 para lo que cambia en v2: la revocación, el censo de cada propuesta y quién vota):
//!   - La credencial no se transfiere: NO existe función `transfer`. Un residente nunca puede cederla.
//!   - 1 residente = 1 voto. No se emite una segunda credencial al mismo Address mientras
//!     tenga una.
//!   - La autoridad emisora puede revocar una credencial. Revocar baja el censo vigente y no
//!     toca los votos ya emitidos. Recuperar una credencial es emitir otra, a la misma
//!     dirección o a una nueva.
//!   - Quórum: (votes_for + votes_against) ≥ 30% del censo que tenía el territorio cuando se
//!     creó la propuesta (`Proposal.census`), no del vigente.
//!   - Una propuesta la vota quien ya era residente cuando se creó: una credencial emitida
//!     después no vota en ella (`NotEligible`), sí en las siguientes. Límite conocido: en el
//!     ledger en que se crea la propuesta no se distingue antes de después (ver `vote`).
//!   - Mayoría simple: votes_for > votes_against.
//!   - Duración de propuesta: configurable, entre 3 y 14 días.
//!
//! Quién puede qué (sección 4.1 del plan del SOW 2):
//!   - Admin: `set_operator` y `set_territory_admin`.
//!   - Autoridad emisora (`issue_credential` y `revoke_credential`): el admin del territorio
//!     si lo tiene; si no, el operador.
//!   - Treasury (contrato): `mark_executed`.
//!   - Residentes: `create_proposal` y `vote`. Cualquiera: `tally`.
//! Admin, operador y Treasury los fija el constructor. De los tres solo el operador
//! tiene una función que lo cambie.
//!
//! Los comentarios `///` de lo que el contrato exporta (funciones, tipos, campos, errores y
//! eventos) van dentro del Wasm, en su especificación, y el Wasm tiene presupuesto de tamaño
//! (`contracts/wasm-budget.txt`): por eso son de una línea corta, y el detalle va en `//`.
//!
//! TTL (D-24 y sección 7.2.7 del plan; ayudantes en `raiz-common`): el constructor deja
//! instancia y Wasm en el máximo. Lo que cambia estado los extiende al terminar bien: al nivel
//! del operador lo del admin, el operador y el admin de un territorio; al de usuario
//! `create_proposal`, `vote`, `tally` cuando cierra la propuesta y `mark_executed`. Cada entrada
//! que debe seguir viva sube un paso por llamada que la lee o la escribe, también en las
//! lecturas; los votos no se extienden nunca.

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
    Unauthorized = 201,
    AlreadyResident = 202,
    NotAResident = 203,
    // La credencial se emitió después de crearse la propuesta: no vota en ella.
    NotEligible = 204,
    ProposalNotFound = 205,
    InvalidDuration = 206,
    InvalidAmount = 207,
    AlreadyVoted = 208,
    ProposalClosed = 209,
    ProposalNotActive = 210,
    /// El operador no puede ser el admin.
    InvalidOperator = 211,
    /// El Treasury tiene que ser una dirección de contrato.
    NotAContract = 212,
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

/// Intransferible por diseño.
// Sin campo `transferable` y sin función transfer.
#[contracttype]
#[derive(Clone)]
pub struct Credential {
    pub resident: Address,
    pub territory_id: BytesN<32>,
    pub issued_at: u64, // ledger timestamp en segundos unix
}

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
    // El censo del territorio al crearla: sobre él se calcula su quórum.
    pub census: u32,
}

/// Roles y referencia que fijó el constructor.
#[contracttype]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct GovernanceConfig {
    pub admin: Address,
    pub operator: Address,
    pub treasury: Address,
}

// ─────────────────────────────────────────────────────────────────────────────
// Eventos
// ─────────────────────────────────────────────────────────────────────────────
// Los de la sección 4.3 del plan del SOW 2. En cadena, el primer tema es el nombre del evento;
// le siguen los campos marcados con `#[topic]`, y el resto viaja en un mapa por nombre de campo.
// `set_operator` emite además `operator_set`, que está en `raiz-common`.

#[contractevent(topics = ["credential_issued"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CredentialIssued {
    #[topic]
    pub territory: BytesN<32>,
    #[topic]
    pub resident: Address,
    pub issued_at: u64,
}

#[contractevent(topics = ["credential_revoked"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct CredentialRevoked {
    #[topic]
    pub territory: BytesN<32>,
    #[topic]
    pub resident: Address,
    // El de la credencial que se borra.
    pub issued_at: u64,
}

#[contractevent(topics = ["proposal_created"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProposalCreated {
    #[topic]
    pub territory: BytesN<32>,
    pub proposal_id: u64,
    pub proposer: Address,
    pub amount: i128,
    pub recipient: Address,
    pub closes_at: u64,
    pub census: u32,
}

#[contractevent(topics = ["vote_cast"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct VoteCast {
    #[topic]
    pub territory: BytesN<32>,
    pub proposal_id: u64,
    pub resident: Address,
    pub support: bool,
}

#[contractevent(topics = ["proposal_tallied"])]
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct ProposalTallied {
    #[topic]
    pub territory: BytesN<32>,
    pub proposal_id: u64,
    pub status: ProposalStatus,
}

// El admin y el operador se guardan con las claves de `raiz_common::Role`.
#[contracttype]
#[derive(Clone)]
pub enum DataKey {
    // El contrato Treasury (instance): el único que marca propuestas como Executed.
    Treasury,
    // Por territorio / propuesta (tal cual spec)
    TerritoryAdmin(BytesN<32>),               // territory_id -> Address admin del territorio
    Credential(Address),               // residente -> Credential
    Proposal(u64),                   // proposal_id -> Proposal
    ProposalCount,                   // contador global de propuestas
    Census(BytesN<32>),       // territory_id -> número de residentes (quórum)
    TerritoryProposals(BytesN<32>),     // territory_id -> Vec<u64> proposal ids (para listar)
    Vote(u64, Address),              // (proposal_id, resident) -> bool
}

// La clase de cada clave (sección 7.2.7 del plan; `contracts/key-classes.json`). Sin rama `_`:
// una variante nueva sin clasificar no compila. Fuera del Wasm: no ocupa bytes en cadena.
#[cfg(not(target_family = "wasm"))]
impl DataKey {
    pub fn class(&self) -> raiz_common::keys::KeyClass {
        use raiz_common::keys::{INSTANCE, MAY_ARCHIVE, MUST_LIVE};
        match self {
            DataKey::Treasury => INSTANCE,
            // Una propuesta vive siempre, también cerrada o ejecutada: cuesta poco y la CLI
            // de TTL la enumera con `range ProposalCount` sin condición.
            DataKey::TerritoryAdmin(_)
            | DataKey::Credential(_)
            | DataKey::Proposal(_)
            | DataKey::ProposalCount
            | DataKey::Census(_)
            | DataKey::TerritoryProposals(_) => MUST_LIVE,
            // Un voto solo sirve para no votar dos veces: archivado, lo restaura la
            // transacción que lo toque.
            DataKey::Vote(_, _) => MAY_ARCHIVE,
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Contrato
// ─────────────────────────────────────────────────────────────────────────────

const MIN_DURATION_DAYS: u32 = 3;
const MAX_DURATION_DAYS: u32 = 14;
const SECONDS_PER_DAY: u64 = 86_400;
const QUORUM_PCT: u32 = 30;

#[contract]
pub struct GovernanceContract;

#[contractimpl]
impl GovernanceContract {
    /// Fija admin, operador y Treasury.
    // Se ejecuta una sola vez, al desplegar.
    pub fn __constructor(
        env: Env,
        admin: Address,
        operator: Address,
        treasury: Address,
    ) -> Result<(), Error> {
        // `treasury` es el ID del Treasury, calculado antes de desplegarlo (los dos contratos
        // se referencian en círculo): solo se puede comprobar que es una dirección de contrato.
        raiz_common::ensure_contract(&treasury)?;
        raiz_common::init_roles(&env, &admin, &operator)?;
        env.storage().instance().set(&DataKey::Treasury, &treasury);
        raiz_common::set_entry(&env, &DataKey::ProposalCount, &0u64);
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

    /// Nombra al admin de un territorio. Solo el admin.
    // Desde entonces las credenciales de ese territorio las emite y las revoca su admin, en
    // lugar del operador.
    pub fn set_territory_admin(
        env: Env,
        territory_id: BytesN<32>,
        territory_admin: Address,
    ) -> Result<(), Error> {
        raiz_common::require_admin(&env);
        raiz_common::set_entry(
            &env,
            &DataKey::TerritoryAdmin(territory_id.clone()),
            &territory_admin,
        );
        // Inicializa el contador de residentes del territorio si no existe.
        let count_key = DataKey::Census(territory_id);
        if !env.storage().persistent().has(&count_key) {
            env.storage().persistent().set(&count_key, &0u32);
        }
        raiz_common::bump_entry(&env, &count_key);
        raiz_common::bump_shared_operator(&env);
        Ok(())
    }

    /// Emite una credencial. Solo la autoridad emisora.
    // La autoridad emisora de un territorio es su admin si lo tiene; si no, el operador.
    // `issuer` es quien llama. No emite una segunda credencial al mismo Address mientras tenga
    // una (1 residente = 1 voto).
    pub fn issue_credential(
        env: Env,
        issuer: Address,
        resident: Address,
        territory_id: BytesN<32>,
    ) -> Result<(), Error> {
        Self::require_issuing_authority(&env, &issuer, &territory_id)?;

        // 1 residente = 1 voto: si ya tiene credencial, falla.
        let key = DataKey::Credential(resident.clone());
        if env.storage().persistent().has(&key) {
            return Err(Error::AlreadyResident);
        }

        let issued_at = env.ledger().timestamp();
        let credential = Credential {
            resident: resident.clone(),
            territory_id: territory_id.clone(),
            issued_at,
        };
        raiz_common::set_entry(&env, &key, &credential);

        let count_key = DataKey::Census(territory_id.clone());
        let count: u32 = env.storage().persistent().get(&count_key).unwrap_or(0);
        raiz_common::set_entry(&env, &count_key, &(count + 1));

        CredentialIssued {
            territory: territory_id,
            resident,
            issued_at,
        }
        .publish(&env);
        raiz_common::bump_shared_operator(&env);
        Ok(())
    }

    /// Revoca una credencial. Solo la autoridad emisora.
    // La autoridad es la que tiene ahora el territorio de la credencial: su admin si lo tiene;
    // si no, el operador. `issuer` es quien llama. Borra la credencial y baja en uno el censo
    // vigente. No toca los votos que esa dirección ya emitió ni el censo de las propuestas ya
    // creadas. Después se puede emitir otra credencial, a la misma dirección o a una nueva.
    pub fn revoke_credential(env: Env, issuer: Address, resident: Address) -> Result<(), Error> {
        // Sin credencial no se sabe de qué territorio sería ni, por tanto, qué autoridad
        // comprobar: por eso este error va antes que la autorización.
        let key = DataKey::Credential(resident.clone());
        let credential: Credential = env
            .storage()
            .persistent()
            .get(&key)
            .ok_or(Error::NotAResident)?;
        Self::require_issuing_authority(&env, &issuer, &credential.territory_id)?;

        env.storage().persistent().remove(&key);
        // Toda credencial que existe está contada en el censo de su territorio. Si no lo
        // estuviera, la resta se saldría de rango y la llamada se detendría (`overflow-checks`).
        let census_key = DataKey::Census(credential.territory_id.clone());
        let census: u32 = env.storage().persistent().get(&census_key).unwrap_or(0);
        raiz_common::set_entry(&env, &census_key, &(census - 1));

        CredentialRevoked {
            territory: credential.territory_id,
            resident,
            issued_at: credential.issued_at,
        }
        .publish(&env);
        raiz_common::bump_shared_operator(&env);
        Ok(())
    }

    /// Crea una propuesta. Solo residentes del territorio.
    pub fn create_proposal(
        env: Env,
        proposer: Address,
        territory_id: BytesN<32>,
        description: String,
        amount: i128,
        recipient: Address,
        duration_days: u32,
    ) -> Result<u64, Error> {
        proposer.require_auth();

        if amount <= 0 {
            return Err(Error::InvalidAmount);
        }
        if duration_days < MIN_DURATION_DAYS || duration_days > MAX_DURATION_DAYS {
            return Err(Error::InvalidDuration);
        }

        // El proposer debe ser residente DEL TERRITORIO en cuestión.
        let credential: Credential =
            raiz_common::get_entry(&env, &DataKey::Credential(proposer.clone()))
                .ok_or(Error::NotAResident)?;
        if credential.territory_id != territory_id {
            return Err(Error::NotAResident);
        }

        let now = env.ledger().timestamp();
        // Lo que esta llamada lee y además escribe se extiende una sola vez: al leerlo, con
        // `get_entry`, o al escribirlo, con `set_entry`. Dos veces subiría dos pasos.
        let id: u64 = raiz_common::get_entry(&env, &DataKey::ProposalCount).unwrap_or(0);
        // El censo del territorio en este momento. Se queda en la propuesta: su quórum se
        // calcula sobre él, pase lo que pase después con las credenciales.
        let census: u32 =
            raiz_common::get_entry(&env, &DataKey::Census(territory_id.clone())).unwrap_or(0);

        let proposal = Proposal {
            id,
            territory_id: territory_id.clone(),
            proposer: proposer.clone(),
            description,
            amount,
            recipient,
            votes_for: 0,
            votes_against: 0,
            created_at: now,
            closes_at: now + (duration_days as u64) * SECONDS_PER_DAY,
            status: ProposalStatus::Active,
            census,
        };
        raiz_common::set_entry(&env, &DataKey::Proposal(id), &proposal);
        env.storage()
            .persistent()
            .set(&DataKey::ProposalCount, &(id + 1));

        // Índice por territorio
        let index_key = DataKey::TerritoryProposals(territory_id.clone());
        let mut index: Vec<u64> = env
            .storage()
            .persistent()
            .get(&index_key)
            .unwrap_or(Vec::new(&env));
        index.push_back(id);
        raiz_common::set_entry(&env, &index_key, &index);

        ProposalCreated {
            territory: territory_id,
            proposal_id: id,
            proposer,
            amount,
            recipient: proposal.recipient,
            closes_at: proposal.closes_at,
            census,
        }
        .publish(&env);
        raiz_common::bump_shared_user(&env);
        Ok(id)
    }

    /// Vota una propuesta. Solo quien ya era residente al crearla.
    // El residente debe pertenecer al territorio de la propuesta y tener una credencial que no
    // sea posterior a ella.
    pub fn vote(
        env: Env,
        resident: Address,
        proposal_id: u64,
        support: bool,
    ) -> Result<(), Error> {
        resident.require_auth();

        let mut proposal: Proposal = raiz_common::get_entry(&env, &DataKey::Proposal(proposal_id))
            .ok_or(Error::ProposalNotFound)?;

        if proposal.status != ProposalStatus::Active {
            return Err(Error::ProposalNotActive);
        }
        if env.ledger().timestamp() >= proposal.closes_at {
            return Err(Error::ProposalClosed);
        }

        // Verifica residencia en el territorio de la propuesta.
        let credential: Credential =
            raiz_common::get_entry(&env, &DataKey::Credential(resident.clone()))
                .ok_or(Error::NotAResident)?;
        if credential.territory_id != proposal.territory_id {
            return Err(Error::NotAResident);
        }
        // Solo vota quien ya era residente cuando se creó la propuesta. Sin esto, a quien votó
        // se le podría revocar la credencial y emitir otra en una dirección nueva, y votaría
        // dos veces. Va antes de mirar si ya votó: a una credencial posterior le toca este
        // error aunque su dirección tenga un voto de antes.
        //
        // La hora es la del ledger, en segundos: todas las transacciones de un ledger llevan
        // la misma. Una credencial emitida en el mismo ledger que la propuesta no es
        // "posterior" y vota, se haya emitido antes o después de crearla. Límite conocido
        // (CT-CRED-06 y 07 se cumplen a partir del ledger siguiente): en ese ledger, y solo en
        // ese, la autoridad emisora puede emitir credenciales que votan sin contar en el censo
        // de la propuesta (tres bastan para aprobar sola una de censo 10), y revocar a quien
        // votó para emitirle otra, en otra dirección, que vota de nuevo. Los tests
        // `limit_creation_ledger_…` lo dejan a la vista.
        if credential.issued_at > proposal.created_at {
            return Err(Error::NotEligible);
        }

        // No doble voto. El voto puede archivarse: no se extiende nunca.
        let vote_key = DataKey::Vote(proposal_id, resident.clone());
        if env.storage().persistent().has(&vote_key) {
            return Err(Error::AlreadyVoted);
        }
        env.storage().persistent().set(&vote_key, &support);

        if support {
            proposal.votes_for += 1;
        } else {
            proposal.votes_against += 1;
        }
        env.storage()
            .persistent()
            .set(&DataKey::Proposal(proposal_id), &proposal);

        VoteCast {
            territory: proposal.territory_id,
            proposal_id,
            resident,
            support,
        }
        .publish(&env);
        raiz_common::bump_shared_user(&env);
        Ok(())
    }

    /// Cuenta los votos de una propuesta cerrada.
    // Idempotente: si ya está Passed/Rejected/Executed, devuelve ese estado sin modificar nada.
    // Si la propuesta aún está abierta (now < closes_at), devuelve Active. En esos dos casos
    // es una lectura: extiende la propuesta, no la instancia ni el Wasm.
    pub fn tally(env: Env, proposal_id: u64) -> Result<ProposalStatus, Error> {
        let mut proposal: Proposal = raiz_common::get_entry(&env, &DataKey::Proposal(proposal_id))
            .ok_or(Error::ProposalNotFound)?;

        // Si ya fue calculada antes, devuélvela tal cual.
        if proposal.status != ProposalStatus::Active {
            return Ok(proposal.status);
        }
        // Aún no cierra: sigue activa.
        if env.ledger().timestamp() < proposal.closes_at {
            return Ok(ProposalStatus::Active);
        }

        // Cerró: calcula quórum + mayoría simple. El quórum es sobre el censo de cuando se creó
        // la propuesta, no sobre el vigente: revocar o emitir credenciales después no lo mueve.
        let census = proposal.census;
        let total_votes = proposal.votes_for + proposal.votes_against;
        // (total * 100) >= QUORUM_PCT * census — evita división entera.
        let reached_quorum =
            census > 0 && (total_votes as u64) * 100 >= (QUORUM_PCT as u64) * (census as u64);

        let new_status = if reached_quorum && proposal.votes_for > proposal.votes_against {
            ProposalStatus::Passed
        } else {
            ProposalStatus::Rejected
        };

        proposal.status = new_status.clone();
        env.storage()
            .persistent()
            .set(&DataKey::Proposal(proposal_id), &proposal);

        ProposalTallied {
            territory: proposal.territory_id,
            proposal_id,
            status: new_status.clone(),
        }
        .publish(&env);
        raiz_common::bump_shared_user(&env);
        Ok(new_status)
    }

    /// Marca una propuesta como ejecutada. Solo el Treasury.
    // Debe ser llamado después de `tally` que devolvió Passed. No emite evento: la ejecución la
    // anuncia el Treasury con `execution_v2`.
    pub fn mark_executed(env: Env, proposal_id: u64) -> Result<(), Error> {
        raiz_common::require_auth_of(&env, &DataKey::Treasury);

        let mut proposal: Proposal = raiz_common::get_entry(&env, &DataKey::Proposal(proposal_id))
            .ok_or(Error::ProposalNotFound)?;

        if proposal.status != ProposalStatus::Passed {
            return Err(Error::ProposalNotActive);
        }
        proposal.status = ProposalStatus::Executed;
        env.storage()
            .persistent()
            .set(&DataKey::Proposal(proposal_id), &proposal);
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

    pub fn config(env: Env) -> GovernanceConfig {
        GovernanceConfig {
            admin: raiz_common::admin(&env),
            operator: raiz_common::operator(&env),
            treasury: raiz_common::stored_address(&env, &DataKey::Treasury),
        }
    }

    pub fn get_proposal(env: Env, proposal_id: u64) -> Result<Proposal, Error> {
        raiz_common::get_entry(&env, &DataKey::Proposal(proposal_id)).ok_or(Error::ProposalNotFound)
    }

    pub fn get_credential(env: Env, resident: Address) -> Result<Credential, Error> {
        raiz_common::get_entry(&env, &DataKey::Credential(resident)).ok_or(Error::NotAResident)
    }

    pub fn get_census(env: Env, territory_id: BytesN<32>) -> u32 {
        raiz_common::get_entry(&env, &DataKey::Census(territory_id)).unwrap_or(0)
    }

    pub fn list_active_proposals(env: Env, territory_id: BytesN<32>) -> Vec<Proposal> {
        let ids: Vec<u64> =
            raiz_common::get_entry(&env, &DataKey::TerritoryProposals(territory_id))
                .unwrap_or(Vec::new(&env));
        let mut out: Vec<Proposal> = Vec::new(&env);
        for id in ids.iter() {
            if let Some(p) = raiz_common::get_entry::<_, Proposal>(&env, &DataKey::Proposal(id)) {
                if p.status == ProposalStatus::Active {
                    out.push_back(p);
                }
            }
        }
        out
    }

    // ── Internos ──────────────────────────────────────────────────────────

    /// `issuer` tiene que ser la autoridad emisora del territorio (su admin si lo tiene; si
    /// no, el operador) y haber autorizado la llamada.
    fn require_issuing_authority(
        env: &Env,
        issuer: &Address,
        territory_id: &BytesN<32>,
    ) -> Result<(), Error> {
        let authority: Address =
            raiz_common::get_entry(env, &DataKey::TerritoryAdmin(territory_id.clone()))
                .unwrap_or_else(|| raiz_common::operator(env));
        if *issuer != authority {
            return Err(Error::Unauthorized);
        }
        issuer.require_auth();
        Ok(())
    }
}

#[cfg(test)]
mod test;

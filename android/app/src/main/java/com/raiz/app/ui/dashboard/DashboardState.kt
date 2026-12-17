package com.raiz.app.ui.dashboard

import com.raiz.app.data.chain.ContractsV2
import com.raiz.app.data.model.v2.Execution
import com.raiz.app.data.model.v2.Proposal
import com.raiz.app.data.model.v2.ProposalStatus
import com.raiz.app.data.model.v2.Territory
import com.raiz.app.ui.governance.passes
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.territory.TerritoryChoice

/** Lo que pasó con lo que se envió desde la tarjeta de una propuesta (cerrar la votación o ejecutar). */
sealed interface ProposalActionState {
    data object Submitting : ProposalActionState

    /** No se hizo. [text] es lo que se muestra; el detalle técnico queda en el registro. */
    data class Failed(val text: UiText) : ProposalActionState

    /**
     * La transacción salió: [text] dice qué pasó y [txHash] es el de la que envió esta app. Con
     * [settled] en `false` la propuesta no quedó resuelta: la red aún no contesta, el resultado no se
     * pudo leer o la votación sigue abierta allí. La tarjeta no ofrece repetir hasta que la persona
     * refresque.
     */
    data class Sent(val text: UiText, val txHash: String, val settled: Boolean) : ProposalActionState
}

/** En qué punto está una propuesta. */
enum class ProposalPhase {
    /** Se está votando. */
    OPEN,

    /**
     * Cerró, nadie la contó y con sus votos se aprueba. Se ejecuta tal cual: el Treasury cuenta dentro
     * de `execute_proposal`.
     */
    CLOSED_PASSING,

    /** Cerró, nadie la contó y sus votos no alcanzan: ejecutarla fallaría; solo queda cerrar la votación. */
    CLOSED_SHORT,

    /** Contada y aprobada: falta ejecutarla. */
    PASSED,
    REJECTED,
    EXECUTED,
}

/** La tarjeta de una propuesta, ya decidida: la pantalla no calcula nada. */
data class ProposalCard(
    val proposal: Proposal,
    val phase: ProposalPhase,
    /** Lo que falta para el cierre, en segundos; 0 si ya cerró. */
    val secondsToClose: Long,
    val canExecute: Boolean,
    val canCloseVoting: Boolean,
    val action: ProposalActionState?,
)

/** La tarjeta de [proposal] a las [nowSec] (segundos Unix del teléfono), con lo que se envió desde ella. */
internal fun proposalCard(proposal: Proposal, action: ProposalActionState?, nowSec: Long): ProposalCard {
    val phase = when (proposal.status) {
        ProposalStatus.PASSED -> ProposalPhase.PASSED
        ProposalStatus.REJECTED -> ProposalPhase.REJECTED
        ProposalStatus.EXECUTED -> ProposalPhase.EXECUTED
        ProposalStatus.ACTIVE -> when {
            nowSec < proposal.closesAt -> ProposalPhase.OPEN
            passes(proposal) -> ProposalPhase.CLOSED_PASSING
            else -> ProposalPhase.CLOSED_SHORT
        }
    }
    val unknown = action is ProposalActionState.Sent && !action.settled
    return ProposalCard(
        proposal = proposal,
        phase = phase,
        secondsToClose = (proposal.closesAt - nowSec).coerceAtLeast(0L),
        canExecute = !unknown && (phase == ProposalPhase.PASSED || phase == ProposalPhase.CLOSED_PASSING),
        // Si ejecutarla falló (por ejemplo, sin saldo en el fondo), al menos se puede dejar contada.
        canCloseVoting = !unknown &&
            (phase == ProposalPhase.CLOSED_SHORT || (phase == ProposalPhase.CLOSED_PASSING && action is ProposalActionState.Failed)),
        action = action,
    )
}

/**
 * Una propuesta que esta sesión ejecutó o contó, con el estado en que quedó. La red deja de listarla en
 * cuanto no está `Active`: se conserva para que su tarjeta siga a la vista con el hash de la
 * transacción. [approvedSection]: su tarjeta va con las aprobadas por ejecutar, porque estaba ahí o
 * porque su recuento la aprobó; si no, sigue donde estaba, con las activas.
 */
data class SettledProposal(val proposal: Proposal, val approvedSection: Boolean)

/** Cómo va la búsqueda de propuestas aprobadas que nadie ejecutó. */
enum class ApprovedSearch {
    SEARCHING,

    /** Se revisó todo lo que guarda el RPC (unos 7 días). */
    COMPLETE,

    /** Algo no se pudo revisar: no se puede decir que no haya ninguna. */
    INCOMPLETE,
}

/** El enlace de una ejecución a su transacción. Nunca sale de su `ref_hash`, que no es un hash de transacción. */
sealed interface ExecutionLink {
    /**
     * [txHash] es el de su transacción: el del evento `execution_v2`, el del envío de esta app o, si
     * [fromArchive], el del archivo versionado con la app.
     */
    data class Known(val txHash: String, val fromArchive: Boolean = false) : ExecutionLink

    /** Es reciente y se está buscando su evento en el RPC. */
    data object Searching : ExecutionLink

    /** Es reciente, pero la búsqueda falló o no se completó: puede tener evento. */
    data object Unavailable : ExecutionLink

    /** Su evento ya no está en el RPC: no hay enlace, y no se inventa. */
    data object Historical : ExecutionLink
}

/** Una fila de "Ejecuciones registradas": lo que guarda el Treasury y su enlace. */
data class DashboardExecution(val execution: Execution, val link: ExecutionLink)

/**
 * Estado del panel. Un dato en `null` es que no se pudo leer (o que aún no se ha leído): se muestra
 * como "—", nunca como cero.
 */
data class DashboardUiState(
    val loading: Boolean = true,
    /** La app no trae el despliegue de v2: no hay nada que leer. */
    val noDeployment: Boolean = false,
    /** Por qué no se pudo leer el territorio (o la lista); el detalle técnico queda en el registro. */
    val error: UiText? = null,
    /** Los territorios del Pool; `null` mientras no se leen. */
    val territories: List<TerritoryChoice>? = null,
    val selectedTerritoryId: String? = null,
    val territory: Territory? = null,
    val poolBalance: Long? = null,
    val merchantCount: Int? = null,
    /** Las `Active` del territorio (`list_active_proposals`). */
    val proposals: List<Proposal> = emptyList(),
    val proposalsLoadFailed: Boolean = false,
    /** Las que siguen aprobadas y sin ejecutar entre las votaciones que alguien cerró. */
    val approved: List<Proposal> = emptyList(),
    val approvedSearch: ApprovedSearch = ApprovedSearch.SEARCHING,
    /** Lo que ejecutó o contó esta sesión, de cualquier territorio. */
    val settled: List<SettledProposal> = emptyList(),
    val proposalAction: Map<Long, ProposalActionState> = emptyMap(),
    val executions: List<DashboardExecution> = emptyList(),
    /** `get_execution_log` falló: no se pinta "0 ejecuciones" como si fuera un dato. */
    val executionsLoadFailed: Boolean = false,
    /** Las participaciones del fondo en el vault (`get_vault_shares`), que no son USDC. */
    val vaultShares: Long? = null,
    /** Lo que valen hoy (`get_vault_value`), en stroops. Solo se lee si hay participaciones. */
    val vaultValue: Long? = null,
    /** Los contratos del despliegue de v2; `null` si la app no lo trae. */
    val contracts: ContractsV2? = null,
    /** La hora con la que se decidieron las tarjetas, en segundos Unix. */
    val nowSec: Long = 0L,
) {
    val totalExecuted: Long get() = executions.sumOf { it.execution.amount }

    val usedPct: Int
        get() {
            val total = territory?.totalCollected ?: 0L
            return if (total <= 0L) 0 else ((totalExecuted * 100) / total).coerceIn(0L, 100L).toInt()
        }

    /**
     * Las activas, y las que esta sesión ejecutó o contó sin que pasaran a las aprobadas. De lo que hizo
     * esta sesión manda el resultado de su transacción: un nodo atrasado puede listarla aún como activa.
     */
    val openCards: List<ProposalCard>
        get() {
            val here = settledHere()
            val listed = proposals.map { it.id }.toSet()
            return (proposals.filter { here[it.id]?.approvedSection != true }.map { here[it.id]?.proposal ?: it } +
                here.values.filter { !it.approvedSection && it.proposal.id !in listed }.map { it.proposal })
                .map(::card)
        }

    /** Las aprobadas que nadie ejecutó, y las que esta sesión aprobó con su recuento o ejecutó desde aquí. */
    val approvedCards: List<ProposalCard>
        get() {
            val mine = settledHere().values.filter { it.approvedSection }.map { it.proposal }
            val shown = openCards.map { it.proposal.id }.toSet() + mine.map { it.id }
            return (mine + approved.filter { it.id !in shown }).sortedBy { it.id }.map(::card)
        }

    /** Cuántas propuestas activas hay, para el título; `null` si no se pudieron leer: no se afirma un cero. */
    val activeCount: Int? get() = proposals.size.takeIf { !proposalsLoadFailed }

    /**
     * Cuántas hay aprobadas por ejecutar, para el título; `null` si no hay ninguna a la vista y la
     * búsqueda no lo revisó todo: no se afirma que no las haya.
     */
    val waitingCount: Int?
        get() = approvedCards.count { it.phase == ProposalPhase.PASSED }
            .takeIf { it > 0 || approvedSearch == ApprovedSearch.COMPLETE }

    private fun settledHere(): Map<Long, SettledProposal> =
        settled.filter { it.proposal.territoryId == selectedTerritoryId }.associateBy { it.proposal.id }

    private fun card(proposal: Proposal): ProposalCard = proposalCard(proposal, proposalAction[proposal.id], nowSec)
}

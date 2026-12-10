package com.raiz.app.ui.governance

import android.app.Activity
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.model.Proposal
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.stellar.PasskeyWalletManager
import com.raiz.app.data.stellar.RoleResolver
import com.raiz.app.data.stellar.SorobanClient
import com.raiz.app.data.stellar.WalletManager
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Nombres propios de los territorios sembrados en testnet (`scripts/seed_testnet.sh`). Son datos de
 * demostración, no textos de la interfaz: se muestran tal cual en los dos idiomas (excepciones
 * `const` en `android/i18n-exceptions.txt`).
 */
private object ProposalsTerritoryNames {
    const val CENTRO_HISTORICO = "Centro Histórico"
    const val BARRIO_NORTE = "Barrio Norte"
    const val COSTA_VIEJA = "Costa Vieja"
}

/** Estado del voto en curso sobre una propuesta. */
sealed interface VoteStatus {
    data object Submitting : VoteStatus
    data object Ok : VoteStatus

    /** El voto no se registró. [text] es lo que se muestra; el `message` técnico queda en el registro. */
    data class Failed(val text: UiText) : VoteStatus
}

/**
 * Estado de ProposalsScreen.
 *
 * [isRegisteredOnChain] null mientras se verifica, false si la cuenta no tiene
 * ResidentToken, true si está registrada. En modo demo se asume true para que
 * el juez pueda ver contenido completo sin un residente real.
 *
 * [residentCount] se usa junto con [Proposal.reachedQuorum] para mostrar
 * el estado de quórum de cada propuesta.
 *
 * [error] es lo que se muestra; el `message` técnico de un error queda en el registro. Quien aún no
 * es residente canjea su código de invitación en otra pantalla (`ui/invite/`).
 */
data class ProposalsUiState(
    val proposals: List<Proposal> = emptyList(),
    val loading: Boolean = true,
    val error: UiText? = null,
    val residentCount: Int = 0,
    /** null = verificando; false = no registrado; true = registrado on-chain. */
    val isRegisteredOnChain: Boolean? = null,
    val barrioId: String = "",
    /** Nombre del barrio, un dato; null mientras no se conoce (la pantalla muestra "Mi barrio"). */
    val barrioName: String? = null,
    val voteState: Map<Long, VoteStatus> = emptyMap(),
    val isDemoMode: Boolean = false,
) {
    companion object {
        const val DEMO_BARRIO_ID =
            "ce47120000000000000000000000000000000000000000000000000000000001"
        const val DEMO_BARRIO_NAME = ProposalsTerritoryNames.CENTRO_HISTORICO

        /** Mapa hex → nombre de los 3 barrios del seed (espejo de RoleResolver). */
        val BARRIOS: Map<String, String> = linkedMapOf(
            "ce47120000000000000000000000000000000000000000000000000000000001" to ProposalsTerritoryNames.CENTRO_HISTORICO,
            "bba17e0000000000000000000000000000000000000000000000000000000002" to ProposalsTerritoryNames.BARRIO_NORTE,
            "c057a9000000000000000000000000000000000000000000000000000000000a" to ProposalsTerritoryNames.COSTA_VIEJA,
        )
    }
}

/**
 * ViewModel de ProposalsScreen — pantalla exclusiva del rol RESIDENT.
 *
 * Flujo de carga:
 *   1. Si isDemoMode → carga el barrio demo + propuestas sin verificar registro
 *      (usa demoResidentKeyPair para votar).
 *   2. Si no → getResident(address) para obtener el barrioId real del residente.
 *      Si falla y la dirección canjeó su invitación en esta app → el territorio que confirmó
 *      el relayer al canjear (la lectura de v1 puede no verlo todavía).
 *      Si falla y no canjeó → isRegisteredOnChain = false (la UI ofrece canjear el código).
 *      Si ok → carga propuestas + getResidentCount del barrio en paralelo.
 *
 * Para crear propuestas se usa CreateProposalViewModel (pantalla separada).
 */
@HiltViewModel
class ProposalsViewModel @Inject constructor(
    private val walletManager: WalletManager,
    private val sorobanClient: SorobanClient,
    private val roleResolver: RoleResolver,
    private val passkeyWalletManager: PasskeyWalletManager,
) : ViewModel() {

    private val _state = MutableStateFlow(ProposalsUiState(isDemoMode = walletManager.isDemoMode))
    val state: StateFlow<ProposalsUiState> = _state.asStateFlow()

    init {
        resolveAndLoad()
    }

    private fun resolveAndLoad() {
        viewModelScope.launch {
            val address = walletManager.currentAccountId() ?: return@launch

            // En demo el turista demo no tiene ResidentToken, pero el juez
            // necesita ver las pantallas completas. Usamos el barrio demo y
            // demoResidentKeyPair() para firmar votos.
            if (walletManager.isDemoMode) {
                _state.update {
                    it.copy(
                        isRegisteredOnChain = true,
                        barrioId = ProposalsUiState.DEMO_BARRIO_ID,
                        barrioName = ProposalsUiState.DEMO_BARRIO_NAME,
                    )
                }
                loadProposalsAndCount(ProposalsUiState.DEMO_BARRIO_ID)
                return@launch
            }

            // Verificación on-chain del token de residencia.
            when (val r = sorobanClient.getResident(address)) {
                is RaizResult.Success -> {
                    val barrioId = r.data.barrioId
                    // El RoleResolver tiene el nombre del barrio en cache (o lo infiere).
                    val ctx = roleResolver.resolve(address)
                    val barrioName = ctx.barrioName ?: barrioId.take(8) + "…"
                    _state.update {
                        it.copy(
                            isRegisteredOnChain = true,
                            barrioId = barrioId,
                            barrioName = barrioName,
                        )
                    }
                    loadProposalsAndCount(barrioId)
                }
                is RaizResult.Error -> {
                    // El territorio que confirmó el relayer al canjear la invitación de esta dirección
                    // (ui/invite/). La lectura de v1 puede no verlo todavía (la red tarda en propagar)
                    // o no verlo nunca (con el esquema 2 la credencial es de Governance v2): se da por
                    // buena, como antes el barrio recién verificado, para no bloquear a la persona.
                    val redeemed = walletManager.residentTerritory(address)
                    if (redeemed != null) {
                        Log.i(TAG, "getResident falló; la dirección canjeó su invitación: se usa ese territorio.")
                        _state.update {
                            it.copy(
                                isRegisteredOnChain = true,
                                barrioId = redeemed,
                                barrioName = barrioNameFor(redeemed),
                            )
                        }
                        loadProposalsAndCount(redeemed)
                    } else {
                        Log.i(TAG, "getResident falló — cuenta no registrada como residente.")
                        _state.update { it.copy(isRegisteredOnChain = false, loading = false) }
                    }
                }
            }
        }
    }

    private fun barrioNameFor(barrioId: String): String =
        ProposalsUiState.BARRIOS[barrioId] ?: (barrioId.take(8) + "…")

    /** Carga propuestas activas y conteo de residentes en paralelo. */
    private fun loadProposalsAndCount(barrioId: String) {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }

            // Propuestas
            launch {
                when (val r = sorobanClient.listActiveProposals(barrioId)) {
                    is RaizResult.Success -> {
                        Log.i(TAG, "Propuestas activas: ${r.data.size}")
                        _state.update { it.copy(proposals = r.data, loading = false) }
                    }
                    is RaizResult.Error -> {
                        Log.e(TAG, "No se pudieron cargar las propuestas: ${r.code} — ${r.message}")
                        _state.update { it.copy(loading = false, error = r.code.toUiText()) }
                    }
                }
            }

            // Conteo de residentes (para calcular quórum).
            launch {
                when (val r = sorobanClient.getResidentCount(barrioId)) {
                    is RaizResult.Success -> {
                        Log.i(TAG, "Residentes en barrio: ${r.data}")
                        _state.update { it.copy(residentCount = r.data) }
                    }
                    is RaizResult.Error ->
                        Log.w(TAG, "getResidentCount falló: ${r.message}")
                }
            }
        }
    }

    /** Pull-to-refresh manual. */
    fun refresh() {
        val barrioId = _state.value.barrioId
            .ifEmpty { ProposalsUiState.DEMO_BARRIO_ID }
        loadProposalsAndCount(barrioId)
    }

    /**
     * Vota sobre una propuesta.
     *
     * Rama passkey: si la wallet activa es un smart account (C...), firma
     * el voto vía WebAuthn usando [PasskeyWalletManager.voteWithPasskey].
     * [activity] es obligatorio en esta rama (Credential Manager lo necesita).
     *
     * Rama demo: firma con demoResidentKeyPair (la cuenta turista demo no tiene
     * ResidentToken — el contrato rechazaría con NOT_A_RESIDENT).
     *
     * Rama clásica: firma con el KeyPair real del residente.
     */
    fun vote(proposalId: Long, support: Boolean, activity: Activity? = null) {
        viewModelScope.launch {
            _state.update {
                it.copy(voteState = it.voteState + (proposalId to VoteStatus.Submitting))
            }

            // Rama passkey: el smart account C... firma el voto vía WebAuthn.
            if (walletManager.isPasskeyWallet() && activity != null) {
                Log.i(TAG, "Voto passkey: proposalId=$proposalId support=$support")
                when (val r = passkeyWalletManager.voteWithPasskey(activity, proposalId, support)) {
                    is RaizResult.Success -> {
                        Log.i(TAG, "Voto passkey registrado on-chain")
                        _state.update {
                            it.copy(voteState = it.voteState + (proposalId to VoteStatus.Ok))
                        }
                        refresh()
                    }
                    is RaizResult.Error -> {
                        Log.e(TAG, "Voto passkey falló: ${r.code} — ${r.message}")
                        _state.update {
                            it.copy(voteState = it.voteState + (proposalId to VoteStatus.Failed(r.code.toUiText())))
                        }
                    }
                }
                return@launch
            }

            // Rama clásica / demo: firma con KeyPair ed25519.
            val signer = if (walletManager.isDemoMode) {
                walletManager.demoResidentKeyPair()
            } else {
                walletManager.currentKeyPair()
            }

            if (signer == null) {
                _state.update {
                    it.copy(
                        voteState = it.voteState + (proposalId to VoteStatus.Failed(
                            UiText.Resource(R.string.governance_card_vote_error_no_keypair),
                        )),
                    )
                }
                return@launch
            }

            Log.i(TAG, "Votando proposalId=$proposalId support=$support con ${signer.getAccountId()}")
            when (val r = sorobanClient.vote(signer, proposalId, support)) {
                is RaizResult.Success -> {
                    Log.i(TAG, "Voto registrado on-chain")
                    _state.update {
                        it.copy(voteState = it.voteState + (proposalId to VoteStatus.Ok))
                    }
                    // Refresca la lista para reflejar el nuevo conteo.
                    refresh()
                }
                // El texto de su código (strings_errors.xml): ALREADY_VOTED, NOT_A_RESIDENT y
                // PROPOSAL_CLOSED ya tienen el suyo; el resto ya no muestra el mensaje técnico.
                is RaizResult.Error -> {
                    Log.e(TAG, "Voto falló: ${r.code} — ${r.message}")
                    _state.update {
                        it.copy(voteState = it.voteState + (proposalId to VoteStatus.Failed(r.code.toUiText())))
                    }
                }
            }
        }
    }

    private companion object {
        const val TAG = "RAIZ"
    }
}

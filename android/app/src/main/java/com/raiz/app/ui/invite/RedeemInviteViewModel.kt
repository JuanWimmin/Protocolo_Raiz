package com.raiz.app.ui.invite

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.invite.InviteCode
import com.raiz.app.data.invite.ResidencyStore
import com.raiz.app.data.log.AppLog
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.relayer.InviteRedemption
import com.raiz.app.data.relayer.NotIssuingReason
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toQuantity
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Si después del canje la credencial se vio en la cadena. */
enum class CredentialOnChain {
    /** Governance v2 la devuelve: existe, y su territorio es el que quedó guardado. */
    CONFIRMED,

    /** Hay despliegue v2, pero la lectura no la encontró o no respondió: puede tardar unos segundos. */
    PENDING,

    /** La app no tiene despliegue v2: el canje lo confirma el relayer y no se lee nada en la cadena. */
    NOT_CHECKED,
}

/** En qué punto está el canje. */
sealed interface RedeemPhase {
    /** Se escribe el código (también después de un error: el código sigue escrito). */
    data object Editing : RedeemPhase

    /** El relayer está emitiendo la credencial, o la app la está releyendo en la cadena. */
    data object Redeeming : RedeemPhase

    /** La credencial está emitida: [territoryId] es su territorio, ya guardado. */
    data class Redeemed(val territoryId: String, val onChain: CredentialOnChain) : RedeemPhase
}

/**
 * Estado de la pantalla del canje.
 *
 * [typed] es el código, un secreto al portador: vive solo en la memoria de este estado, nunca en el
 * estado guardado, y [toString] no lo muestra (ni a [grouped]).
 */
data class RedeemInviteUiState(
    /** Lo que lleva escrito la persona, tal cual. */
    val typed: String = "",
    /** [typed] normalizado y en grupos de cinco; null si tiene un carácter que no puede ir en un código. */
    val grouped: String? = "",
    val phase: RedeemPhase = RedeemPhase.Editing,
    /** Lo que se muestra si el último intento no salió; el detalle técnico queda en el registro. */
    val error: UiText? = null,
    /** El último intento se puede repetir con el mismo código. */
    val retryable: Boolean = false,
    /** false si falta `raiz.relayer.url` en local.properties. */
    val relayerConfigured: Boolean = true,
) {
    override fun toString(): String =
        "RedeemInviteUiState(phase=$phase, error=$error, retryable=$retryable, relayerConfigured=$relayerConfigured)"
}

/**
 * El canje del código de invitación por la credencial de residente (plan, 6.3.5).
 *
 * El código se comprueba en el teléfono ([InviteCode]: la forma y el símbolo de control) y, si es un
 * código, el relayer emite la credencial para la wallet activa (`POST /v1/invites/redeem`). Su
 * territorio, el de la invitación, se guarda para esa dirección donde la app guarda el territorio de
 * residente ([ResidencyStore]) y, si hay despliegue v2, la credencial se relee en Governance.
 *
 * El código es un secreto al portador: vive solo en [RedeemInviteUiState.typed], mientras se edita.
 * No va al registro ([log] dice qué pasó, nunca el código), ni al estado guardado, que solo tiene el
 * canje hecho (su territorio y si se vio en la cadena), ni al portapapeles. Con el canje hecho se
 * borra de la memoria del estado.
 */
@HiltViewModel
class RedeemInviteViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
    private val relayer: RelayerClient,
    private val residency: ResidencyStore,
    private val governance: GovernanceClient,
    private val deployments: DeploymentsV2Source,
    private val log: AppLog,
) : ViewModel() {

    private val _state = MutableStateFlow(
        RedeemInviteUiState(
            phase = restored() ?: RedeemPhase.Editing,
            relayerConfigured = relayer.isConfigured(),
        ),
    )
    val state: StateFlow<RedeemInviteUiState> = _state.asStateFlow()

    /** Lo que se lleva escrito. Con el canje en curso o hecho, ya no cambia nada. */
    fun onTyped(text: String) {
        _state.update {
            if (it.phase != RedeemPhase.Editing) {
                it
            } else {
                it.copy(typed = text, grouped = InviteCode.preview(text), error = null, retryable = false)
            }
        }
    }

    /**
     * Canjea lo escrito. Primero se comprueba en el teléfono que sea un código: si no, lo dice la
     * pantalla y no se llama al relayer. Si el canje no sale, el código sigue escrito y
     * [RedeemInviteUiState.retryable] dice si repetir puede servir. Repetir manda lo mismo, y el
     * relayer responde por el canje ya hecho si lo hubo: una respuesta perdida no gasta el código dos
     * veces ni emite dos credenciales.
     *
     * Devuelve el trabajo, para que los tests esperen a que termine.
     */
    fun redeem(): Job = viewModelScope.launch {
        val current = _state.value
        if (current.phase != RedeemPhase.Editing) return@launch
        val check = InviteCode.check(current.typed)
        if (check !is InviteCode.Check.Valid) {
            log.i("RedeemInvite: lo escrito no es un código ($check); no se llama al relayer")
            _state.update { it.copy(error = checkText(check), retryable = false) }
            return@launch
        }
        if (!current.relayerConfigured) {
            _state.update { it.copy(error = UiText.Resource(R.string.common_relayer_missing), retryable = false) }
            return@launch
        }
        val address = residency.activeAddress()
        if (address == null) {
            log.w("RedeemInvite: no hay wallet activa")
            _state.update { it.copy(error = UiText.Resource(R.string.invite_redeem_error_no_wallet), retryable = false) }
            return@launch
        }

        _state.update { it.copy(phase = RedeemPhase.Redeeming, error = null, retryable = false) }
        when (val result = relayer.redeemInvite(check.normalized, address)) {
            is InviteRedemption.Failed -> {
                log.w("RedeemInvite: el canje no salió (${result.code}, se puede repetir: ${result.retryable})")
                _state.update {
                    it.copy(phase = RedeemPhase.Editing, error = failureText(result), retryable = result.retryable)
                }
            }
            is InviteRedemption.Redeemed -> finish(address, result.territoryId)
        }
    }

    /**
     * Canje hecho: guarda el territorio, relee la credencial si hay despliegue v2 y deja el canje en
     * el estado guardado. Si la cadena dice otro territorio que el relayer, vale el de la cadena.
     */
    private suspend fun finish(address: String, territoryId: String) {
        // Primero lo que confirmó el relayer: la credencial está emitida aunque la lectura falle.
        residency.saveResidentTerritory(address, territoryId)
        var territory = territoryId
        val onChain = if (deployments.load() is RaizResult.Success) {
            when (val read = governance.getCredential(address)) {
                is RaizResult.Success -> {
                    if (read.data.territoryId != territory) {
                        log.w("RedeemInvite: Governance v2 dice otro territorio que el relayer; vale el de la cadena")
                        territory = read.data.territoryId
                        residency.saveResidentTerritory(address, territory)
                    }
                    CredentialOnChain.CONFIRMED
                }
                is RaizResult.Error -> {
                    log.i("RedeemInvite: Governance v2 todavía no devuelve la credencial (${read.code})")
                    CredentialOnChain.PENDING
                }
            }
        } else {
            CredentialOnChain.NOT_CHECKED
        }
        savedStateHandle[KEY_TERRITORY] = territory
        savedStateHandle[KEY_ON_CHAIN] = onChain.name
        log.i("RedeemInvite: credencial de residente emitida (territorio ${territory.take(8)}…, cadena: $onChain)")
        _state.update {
            it.copy(typed = "", grouped = "", phase = RedeemPhase.Redeemed(territory, onChain), error = null, retryable = false)
        }
    }

    /** El canje hecho, si el estado guardado lo tiene (la pantalla vuelve tras perder el proceso). */
    private fun restored(): RedeemPhase.Redeemed? {
        val territory = savedStateHandle.get<String>(KEY_TERRITORY) ?: return null
        val onChain = savedStateHandle.get<String>(KEY_ON_CHAIN)
            ?.let { name -> CredentialOnChain.entries.firstOrNull { it.name == name } }
            ?: CredentialOnChain.NOT_CHECKED
        return RedeemPhase.Redeemed(territory, onChain)
    }

    /** Por qué lo escrito no es un código, comprobado en el teléfono. */
    private fun checkText(check: InviteCode.Check): UiText = when (check) {
        InviteCode.Check.Empty -> UiText.Resource(R.string.invite_redeem_check_empty)
        InviteCode.Check.TooLong -> UiText.Resource(R.string.invite_redeem_check_too_long)
        InviteCode.Check.BadCharacters -> UiText.Resource(R.string.invite_redeem_check_characters)
        is InviteCode.Check.WrongLength -> UiText.Plural(R.plurals.invite_redeem_check_length, check.symbols)
        InviteCode.Check.BadCheckSymbol -> UiText.Resource(R.string.invite_redeem_check_symbol)
        // No llega aquí: un código se canjea.
        is InviteCode.Check.Valid -> UiText.Resource(R.string.error_unknown)
    }

    /**
     * El texto de un canje que no salió, siempre de los recursos de la app: el del código de error,
     * afinado con lo que trae el error (los segundos de espera, el motivo) o con lo que significa en
     * el canje (la red, un relayer sin invitaciones, un territorio que no está).
     */
    private fun failureText(failed: InviteRedemption.Failed): UiText {
        val seconds = failed.retryAfterSeconds
        return when {
            failed.code == RaizErrorCode.RATE_LIMITED && seconds != null -> waitText(seconds)
            failed.code == RaizErrorCode.NOT_ISSUING_AUTHORITY && failed.reason == NotIssuingReason.TERRITORY_ADMIN ->
                UiText.Resource(R.string.invite_redeem_error_territory_admin)
            failed.code == RaizErrorCode.NOT_ISSUING_AUTHORITY && failed.reason == NotIssuingReason.OPERATOR_CHANGED ->
                UiText.Resource(R.string.invite_redeem_error_operator_changed)
            failed.code == RaizErrorCode.NETWORK_ERROR && failed.retryable -> UiText.Resource(R.string.invite_redeem_error_network)
            failed.code == RaizErrorCode.NOT_FOUND -> UiText.Resource(R.string.invite_redeem_error_unavailable)
            failed.code == RaizErrorCode.TERRITORY_NOT_FOUND -> UiText.Resource(R.string.invite_redeem_error_territory_not_found)
            else -> failed.code.toUiText()
        }
    }

    /** Cuánto esperar antes de repetir: en segundos por debajo del minuto; si no, en minutos hacia arriba. */
    private fun waitText(seconds: Long): UiText =
        if (seconds < SECONDS_PER_MINUTE) {
            UiText.Plural(R.plurals.invite_redeem_error_wait_seconds, seconds.toQuantity(), listOf(seconds))
        } else {
            val minutes = (seconds + SECONDS_PER_MINUTE - 1) / SECONDS_PER_MINUTE
            UiText.Plural(R.plurals.invite_redeem_error_wait_minutes, minutes.toQuantity(), listOf(minutes))
        }

    companion object {
        /** El territorio del canje hecho, en el estado guardado (el código no va nunca). */
        const val KEY_TERRITORY = "redeem_invite_territory"

        /** [CredentialOnChain] del canje hecho, por su nombre. */
        const val KEY_ON_CHAIN = "redeem_invite_on_chain"

        private const val SECONDS_PER_MINUTE = 60L
    }
}

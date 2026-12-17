package com.raiz.app.ui.governance

import android.app.Activity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.chain.isAccount
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.wallet.SignerWallet
import com.raiz.app.data.wallet.authorize
import com.raiz.app.ui.cobros.amountInputToStroops
import com.raiz.app.ui.cobros.sanitizeAmountInput
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class CreateProposalUiState(
    val description: String = "",
    val amountUsdc: String = "",
    val recipient: String = "",
    val durationDays: Int = 7,
    val submitting: Boolean = false,
    val success: Boolean = false,
    val successProposalId: Long? = null,
    val pending: Boolean = false,
    val txHash: String? = null,
    val error: UiText? = null,
) {
    /** El monto en stroops, sin pasar por `Double`: "0,57" son 5 700 000. */
    val amountStroops: Long get() = amountInputToStroops(amountUsdc)
    val amountValid: Boolean get() = amountStroops > 0L
    val recipientValid: Boolean get() = isAccount(recipient)
    val canSubmit: Boolean
        get() = description.trim().isNotEmpty() && amountValid && recipientValid &&
            durationDays in MIN_DAYS..MAX_DAYS && !submitting && !success && !pending

    companion object {
        const val MIN_DAYS = 3
        const val MAX_DAYS = 14
        const val MAX_DESCRIPTION = 200
    }
}

/**
 * ViewModel de CreateProposalScreen (C5): crea la propuesta en Governance v2 con la wallet del
 * teléfono (la cuenta `G…` firma; una wallet passkey autoriza por su kit). El territorio es el de la
 * credencial; sin ella no se envía nada y se dice por qué.
 */
@HiltViewModel
class CreateProposalViewModel @Inject constructor(
    private val governance: GovernanceClient,
    private val wallet: SignerWallet,
) : ViewModel() {

    private val _state = MutableStateFlow(CreateProposalUiState())
    val state: StateFlow<CreateProposalUiState> = _state.asStateFlow()

    fun updateDescription(v: String) =
        _state.update { it.copy(description = v.take(CreateProposalUiState.MAX_DESCRIPTION), error = null) }

    fun updateAmountUsdc(v: String) =
        _state.update { it.copy(amountUsdc = sanitizeAmountInput(v, it.amountUsdc), error = null) }

    fun updateRecipient(v: String) = _state.update { it.copy(recipient = v.trim().uppercase(), error = null) }

    fun updateDuration(days: Int) = _state.update {
        it.copy(durationDays = days.coerceIn(CreateProposalUiState.MIN_DAYS, CreateProposalUiState.MAX_DAYS), error = null)
    }

    fun submit(activity: Activity? = null) {
        val form = _state.value
        if (!form.canSubmit) return
        _state.update { it.copy(submitting = true, error = null) }
        viewModelScope.launch {
            val signer = wallet.signer()
            if (signer == null) {
                fail(UiText.Resource(R.string.governance_error_no_wallet))
                return@launch
            }
            // La credencial se lee al enviar: el territorio es el suyo. Sin ella el contrato
            // contestaría NotAResident (203): no se envía nada.
            val territoryId = when (val residency = resolveResidency(governance, wallet, signer.address)) {
                is Residency.OnChain -> residency.credential.territoryId
                is Residency.Redeemed, Residency.None -> {
                    fail(RaizErrorCode.NOT_A_RESIDENT.toUiText())
                    return@launch
                }
                is Residency.Unknown -> {
                    fail(residency.code.toUiText())
                    return@launch
                }
            }
            val description = form.description.trim()
            val days = form.durationDays.toLong()
            val result = signer.authorize(
                activity,
                byAccount = { governance.createProposal(it, territoryId, description, form.amountStroops, form.recipient, days) },
                bySmartAccount = { governance.createProposal(it, territoryId, description, form.amountStroops, form.recipient, days) },
            )
            when (result) {
                is RaizResult.Success -> when (val outcome = result.data) {
                    is TxOutcome.Confirmed -> _state.update {
                        it.copy(submitting = false, success = true, successProposalId = outcome.value, txHash = outcome.txHash)
                    }
                    is TxOutcome.ConfirmedUnreadable -> _state.update {
                        it.copy(submitting = false, success = true, successProposalId = null, txHash = outcome.txHash)
                    }
                    is TxOutcome.Pending -> _state.update { it.copy(submitting = false, pending = true, txHash = outcome.txHash) }
                }
                is RaizResult.Error -> fail(result.code.toUiText())
            }
        }
    }

    private fun fail(text: UiText) = _state.update { it.copy(submitting = false, error = text) }
}

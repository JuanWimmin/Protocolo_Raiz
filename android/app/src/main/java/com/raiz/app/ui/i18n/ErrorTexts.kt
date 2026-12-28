package com.raiz.app.ui.i18n

import androidx.annotation.StringRes
import com.raiz.app.R
import com.raiz.app.data.model.RaizErrorCode

/**
 * El texto que ve la persona para cada [RaizErrorCode], de `strings_errors.xml`.
 *
 * El `message` de un `RaizResult.Error` es para el registro y nunca se muestra: puede venir del
 * servidor, de una excepción o en inglés. El `when` es exhaustivo, así que un código nuevo no
 * compila hasta tener aquí su recurso; `ErrorTextsTest` comprueba que se llama
 * `error_<código en minúsculas>` y que está en los dos idiomas.
 */
@StringRes
fun RaizErrorCode.textRes(): Int = when (this) {
    RaizErrorCode.INSUFFICIENT_BALANCE -> R.string.error_insufficient_balance
    RaizErrorCode.INSUFFICIENT_POINTS -> R.string.error_insufficient_points
    RaizErrorCode.OUT_OF_STOCK -> R.string.error_out_of_stock
    RaizErrorCode.NOT_A_RESIDENT -> R.string.error_not_a_resident
    RaizErrorCode.ALREADY_VOTED -> R.string.error_already_voted
    RaizErrorCode.PROPOSAL_CLOSED -> R.string.error_proposal_closed
    RaizErrorCode.QUORUM_NOT_REACHED -> R.string.error_quorum_not_reached
    RaizErrorCode.UNAUTHORIZED -> R.string.error_unauthorized
    RaizErrorCode.NETWORK_ERROR -> R.string.error_network_error
    RaizErrorCode.SIMULATION_FAILED -> R.string.error_simulation_failed
    RaizErrorCode.PARSE_ERROR -> R.string.error_parse_error
    RaizErrorCode.NOT_FOUND -> R.string.error_not_found
    RaizErrorCode.UNKNOWN -> R.string.error_unknown
    RaizErrorCode.RATE_LIMITED -> R.string.error_rate_limited
    RaizErrorCode.NOT_ELIGIBLE -> R.string.error_not_eligible
    RaizErrorCode.TERRITORY_NOT_FOUND -> R.string.error_territory_not_found
    RaizErrorCode.MERCHANT_NOT_FOUND -> R.string.error_merchant_not_found
    RaizErrorCode.INVALID_AMOUNT -> R.string.error_invalid_amount
    RaizErrorCode.INVALID_DURATION -> R.string.error_invalid_duration
    RaizErrorCode.PROPOSAL_NOT_FOUND -> R.string.error_proposal_not_found
    RaizErrorCode.PROPOSAL_NOT_PASSED -> R.string.error_proposal_not_passed
    RaizErrorCode.REWARD_NOT_FOUND -> R.string.error_reward_not_found
    RaizErrorCode.NO_TRUSTLINE -> R.string.error_no_trustline
    RaizErrorCode.INVITE_MALFORMED -> R.string.error_invite_malformed
    RaizErrorCode.INVITE_NOT_FOUND -> R.string.error_invite_not_found
    RaizErrorCode.INVITE_REVOKED -> R.string.error_invite_revoked
    RaizErrorCode.INVITE_EXPIRED -> R.string.error_invite_expired
    RaizErrorCode.INVITE_ISSUER_RETIRED -> R.string.error_invite_issuer_retired
    RaizErrorCode.INVITE_ALREADY_REDEEMED -> R.string.error_invite_already_redeemed
    RaizErrorCode.INVITE_IN_USE -> R.string.error_invite_in_use
    RaizErrorCode.ALREADY_RESIDENT -> R.string.error_already_resident
    RaizErrorCode.NOT_ISSUING_AUTHORITY -> R.string.error_not_issuing_authority

    // C4
    RaizErrorCode.CONSENT_NOT_ALLOWED -> R.string.error_consent_not_allowed
    RaizErrorCode.MERCHANT_REGISTRATION_OFF -> R.string.error_merchant_registration_off

    // Bz
    RaizErrorCode.SEED_PHRASE_INVALID -> R.string.error_seed_phrase_invalid
    RaizErrorCode.PASSKEY_CANCELLED -> R.string.error_passkey_cancelled
    RaizErrorCode.PASSKEY_UNSUPPORTED -> R.string.error_passkey_unsupported
    RaizErrorCode.OUTCOME_UNKNOWN -> R.string.error_outcome_unknown
    RaizErrorCode.ANCHOR_UNTRUSTED -> R.string.error_anchor_untrusted
    RaizErrorCode.NO_LIQUIDITY -> R.string.error_no_liquidity
    RaizErrorCode.QUOTE_EXPIRED -> R.string.error_quote_expired
    RaizErrorCode.PAYMENT_CHANGED -> R.string.error_payment_changed
    RaizErrorCode.DEVICE_CLOCK_WRONG -> R.string.error_device_clock_wrong
    RaizErrorCode.DEPOSIT_ACCOUNT_UNREADABLE -> R.string.error_deposit_account_unreadable
    RaizErrorCode.DEPOSIT_ACCOUNT_NOT_SAVED -> R.string.error_deposit_account_not_saved

    // Pago sin señal
    RaizErrorCode.OFFLINE_PAYMENTS_OFF -> R.string.error_offline_payments_off
    RaizErrorCode.CONTRIBUTION_CHANGED -> R.string.error_contribution_changed
    RaizErrorCode.POCKET_NOT_FOUND -> R.string.error_pocket_not_found
    RaizErrorCode.POCKET_ID_TAKEN -> R.string.error_pocket_id_taken
    RaizErrorCode.ATTESTATION_REJECTED -> R.string.error_attestation_rejected
    RaizErrorCode.RECEIPTS_UNTRUSTED -> R.string.error_receipts_untrusted
    RaizErrorCode.PHONE_NOT_SUPPORTED -> R.string.error_phone_not_supported
    RaizErrorCode.KEYS_UNAVAILABLE -> R.string.error_keys_unavailable
    RaizErrorCode.POCKET_EMPTY -> R.string.error_pocket_empty
    RaizErrorCode.ENVELOPE_INVALID -> R.string.error_envelope_invalid
    RaizErrorCode.ENVELOPE_USED -> R.string.error_envelope_used
    RaizErrorCode.ENVELOPE_EXPIRED -> R.string.error_envelope_expired
    RaizErrorCode.REFUND_TOO_EARLY -> R.string.error_refund_too_early
    RaizErrorCode.POCKET_REFUNDED -> R.string.error_pocket_refunded
    RaizErrorCode.ENVELOPE_SEEN -> R.string.error_envelope_seen
    RaizErrorCode.OFFLINE_STORE_UNREADABLE -> R.string.error_offline_store_unreadable
    RaizErrorCode.OFFLINE_NOT_SAVED -> R.string.error_offline_not_saved
}

/** El texto del código, para el estado de un ViewModel. */
fun RaizErrorCode.toUiText(): UiText = UiText.Resource(textRes())

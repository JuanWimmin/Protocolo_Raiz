package com.raiz.app.data.model

/**
 * Wrapper de resultado para no propagar excepciones a la UI.
 * El SorobanClient y los repositorios devuelven RaizResult<T> en lugar de lanzar.
 */
sealed class RaizResult<out T> {
    data class Success<T>(val data: T) : RaizResult<T>()
    data class Error(val code: RaizErrorCode, val message: String) : RaizResult<Nothing>()

    inline fun <R> map(transform: (T) -> R): RaizResult<R> = when (this) {
        is Success -> Success(transform(data))
        is Error -> this
    }

    fun getOrNull(): T? = (this as? Success)?.data
}

enum class RaizErrorCode {
    /** Saldo insuficiente. Desde el relayer: `503 FAUCET_EMPTY` (el admin se quedó sin USDC para el faucet). */
    INSUFFICIENT_BALANCE,
    INSUFFICIENT_POINTS,
    OUT_OF_STOCK,
    NOT_A_RESIDENT,
    ALREADY_VOTED,
    PROPOSAL_CLOSED,
    QUORUM_NOT_REACHED,
    /**
     * Desde el relayer: `422 TRUSTLINE_DEAUTHORIZED`, `502 UNAUTHORIZED_ADMIN` y cualquier `401`
     * (mapeo defensivo: el relayer es público y hoy no lo emite; ver `RelayerClient`).
     */
    UNAUTHORIZED,
    /**
     * Fallo de red o servicio no disponible. Desde el relayer: `RPC_UNREACHABLE`,
     * `QUEUE_FULL`, `RESTORE_REQUIRED`, `TX_TIMEOUT` y los timeouts de Ktor. Ojo:
     * en los dos últimos la transacción PUEDE estar en vuelo — el mensaje lo dice
     * y el reintento debe reutilizar la misma `idempotency-key`
     * (`RelayerClient.isPendingTransactionError`).
     */
    NETWORK_ERROR,
    SIMULATION_FAILED,
    PARSE_ERROR,
    NOT_FOUND,
    UNKNOWN,

    /**
     * El relayer admin respondió 429 (`RATE_LIMITED`): cupo por IP, por address
     * (faucet) o cupo diario del endpoint agotado. El mensaje incluye el
     * `retryAfterSeconds` del relayer cuando viene en `details`. Ver
     * `data/relayer/RelayerClient.kt` y `raiz-relayer/README.md` § Límites y cupos.
     */
    RATE_LIMITED,

    // ── Errores de los contratos v2 (C1). ──
    // Sus textos, como los de arriba, están en `strings_errors.xml` (`ui/i18n/ErrorTexts.kt`); la
    // tabla número → código está en `data/chain/ContractErrors.kt`.

    /** Governance `NotEligible`: la credencial se emitió después de crear la propuesta. */
    NOT_ELIGIBLE,

    /** Pool `TerritoryNotFound`. */
    TERRITORY_NOT_FOUND,

    /** Pool `MerchantNotFound`. */
    MERCHANT_NOT_FOUND,

    /** `InvalidAmount` del Pool o de Governance, y `NegativeAmountError` del token. */
    INVALID_AMOUNT,

    /** Governance `InvalidDuration`: la votación dura entre 3 y 14 días. */
    INVALID_DURATION,

    /** Governance `ProposalNotFound`. */
    PROPOSAL_NOT_FOUND,

    /** Treasury `ProposalNotPassed`: la propuesta no está aprobada (aún abierta, rechazada o ya ejecutada). */
    PROPOSAL_NOT_PASSED,

    /** Rewards `RewardNotFound`. */
    REWARD_NOT_FOUND,

    /** Token `TrustlineMissingError` (#13): una de las cuentas no tiene línea de confianza con el activo. */
    NO_TRUSTLINE,

    // ── Relayer 0.4.0 (B3). ──

    /**
     * El relayer respondió `403 INVITE_REQUIRED`: `POST /v1/mint-resident` está retirado y la
     * credencial de residente solo se obtiene canjeando un código de invitación (el canje es C3).
     */
    INVITE_REQUIRED,

    // C4
    // Errores de `POST /v1/register-merchant` (relayer R3) que solo tienen sentido en esa ruta; los
    // traduce `RelayerClient.registerMerchant`. Textos en `strings_errors.xml`, bloque C4.

    /** `422 CONSENT_NOT_ALLOWED`: el hash del consentimiento no está en `CONSENT_HASHES` del relayer. */
    CONSENT_NOT_ALLOWED,

    /** `404 NOT_FOUND` en el registro: `CONSENT_HASHES` está vacío y el relayer tiene el registro apagado. */
    MERCHANT_REGISTRATION_OFF,
}

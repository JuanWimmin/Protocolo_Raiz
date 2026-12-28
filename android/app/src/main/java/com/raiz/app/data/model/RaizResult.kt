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

    // ── Canje del código de invitación (C3): `POST /v1/invites/redeem` del relayer. ──
    // Sus textos, en `strings_errors.xml`; la pantalla del canje (`ui/invite/`) afina algunos con lo
    // que trae `details` (los segundos de `RATE_LIMITED`, el motivo de `NOT_ISSUING_AUTHORITY`).

    /** `400 INVITE_MALFORMED`: no tiene la forma de un código o su símbolo de control no cuadra. */
    INVITE_MALFORMED,

    /** `404 INVITE_NOT_FOUND`: un código bien formado que nadie emitió. */
    INVITE_NOT_FOUND,

    /** `410 INVITE_REVOKED`: el operador revocó el código. */
    INVITE_REVOKED,

    /** `410 INVITE_EXPIRED`: el código venció. */
    INVITE_EXPIRED,

    /** `410 INVITE_ISSUER_RETIRED`: se retiró la llave del operador que lo emitió. */
    INVITE_ISSUER_RETIRED,

    /** `409 INVITE_ALREADY_REDEEMED`: lo canjeó otra dirección. */
    INVITE_ALREADY_REDEEMED,

    /** `409 INVITE_IN_USE`: otra dirección lo está canjeando ahora mismo. Reintentable. */
    INVITE_IN_USE,

    /** `409 ALREADY_RESIDENT`: la dirección ya tiene credencial. El código no se gasta. */
    ALREADY_RESIDENT,

    /**
     * `403 NOT_ISSUING_AUTHORITY` (esquema 2): el relayer no es quien emite las credenciales de ese
     * territorio (`details.reason`: `territory_admin` u `operator_changed`). El código no se gasta.
     */
    NOT_ISSUING_AUTHORITY,

    // C4
    // Errores de `POST /v1/register-merchant` (relayer R3) que solo tienen sentido en esa ruta; los
    // traduce `RelayerClient.registerMerchant`. Textos en `strings_errors.xml`, bloque C4.

    /** `422 CONSENT_NOT_ALLOWED`: el hash del consentimiento no está en `CONSENT_HASHES` del relayer. */
    CONSENT_NOT_ALLOWED,

    /** `404 NOT_FOUND` en el registro: `CONSENT_HASHES` está vacío y el relayer tiene el registro apagado. */
    MERCHANT_REGISTRATION_OFF,

    // Bz
    // Avisos de la capa de datos que, con el código genérico, perdían lo que la persona tiene que hacer.

    /** La frase escrita no es una frase BIP-39 válida (una palabra mal escrita, fuera de orden o de más). */
    SEED_PHRASE_INVALID,

    /** La persona cerró el diálogo de la passkey. No es un fallo. */
    PASSKEY_CANCELLED,

    /** Este teléfono no puede usar passkeys: Android 8 o un proveedor que no las admite. */
    PASSKEY_UNSUPPORTED,

    /** Una operación con passkey que pudo salir, sin hash con el que comprobarlo. No se invita a repetirla. */
    OUTCOME_UNKNOWN,

    /**
     * El anchor no pasó una comprobación de seguridad: el challenge SEP-10 no es válido (firma, dominio,
     * cuenta, vigencia…) o su `stellar.toml` publica direcciones sin TLS. No se firma ni se envía nada.
     */
    ANCHOR_UNTRUSTED,

    /** No hay ninguna ruta en la red para convertir el USDC del anchor en el del fondo. */
    NO_LIQUIDITY,

    /** El precio se movió más de lo tolerado entre la cotización y el envío: hay que volver a cotizar. */
    QUOTE_EXPIRED,

    /** Al ir a firmar un pago, el contrato ya no pedía el total que enseñó la pantalla. No se firmó nada. */
    PAYMENT_CHANGED,

    /** La red rechazó la transacción por su vigencia (`tx_too_late` o `tx_too_early`): la hora del teléfono no es la de la red. */
    DEVICE_CLOCK_WRONG,

    /** La cuenta de depósito guardada en el teléfono no se pudo leer o no casa con su clave. */
    DEPOSIT_ACCOUNT_UNREADABLE,

    /** La cuenta de depósito no quedó guardada en el teléfono: no se inicia un depósito que podría perderse. */
    DEPOSIT_ACCOUNT_NOT_SAVED,

    // ── Pago sin señal (SOW 3): el contrato `pocket` y las dos rutas del relayer. ──

    /** Sin contrato `pocket` o sin claves de recibos en la app, o el relayer no lo atiende. */
    OFFLINE_PAYMENTS_OFF,

    /** Un contrato ya no cobra el 2 % de aporte: la cifra que calcula la app sería otra. */
    CONTRIBUTION_CHANGED,

    /** `PocketNotFound` (601) y `404 POCKET_NOT_FOUND` del relayer al pedir los recibos. */
    POCKET_NOT_FOUND,

    /** `PocketExists` (602), y lo abrió otra cuenta. Hay que empezar con otro identificador y otras llaves. */
    POCKET_ID_TAKEN,

    /** `422 ATTESTATION_REJECTED` del relayer: las llaves de ese bolsillo no pasan la verificación. */
    ATTESTATION_REJECTED,

    /** Los recibos no los firmó el operador que trae fijado la app, o no son de este bolsillo. */
    RECEIPTS_UNTRUSTED,

    /** El teléfono no puede tener llaves de un solo uso en su hardware, o las que creó no lo son. No se separó dinero. */
    PHONE_NOT_SUPPORTED,

    /** El almacén de llaves del teléfono falló. La llave sigue ahí: se puede repetir. */
    KEYS_UNAVAILABLE,

    /** No quedan llaves con las que pagar en ese bolsillo. */
    POCKET_EMPTY,

    /** `KeyNotFound` (607), `AmountOverCap` (609) y `422 ENVELOPE_REJECTED`: ese sobre no se podrá cobrar nunca. */
    ENVELOPE_INVALID,

    /** `KeyUsed` (608) y `409 ENVELOPE_CONFLICT`: su llave ya pagó. Si fue este mismo sobre o no, lo dice `status`. */
    ENVELOPE_USED,

    /**
     * `RedeemExpired` (610) y `410 ENVELOPE_EXPIRED`. El contrato mira el plazo antes que la llave: también lo da un sobre
     * que se cobró a tiempo. Si se cobró o no, lo dice `status`.
     */
    ENVELOPE_EXPIRED,

    /** `RefundTooEarly` (611): todavía se pueden cobrar los sobres de ese bolsillo. */
    REFUND_TOO_EARLY,

    /** `AlreadyRefunded` (612). */
    POCKET_REFUNDED,

    /** Este teléfono ya tiene guardado un sobre de esa llave. */
    ENVELOPE_SEEN,

    /** Lo guardado del pago sin señal no se puede leer. No quiere decir que no haya nada. */
    OFFLINE_STORE_UNREADABLE,

    /** El disco no confirmó el guardado: no se enseña ningún QR ni se acepta ningún sobre. */
    OFFLINE_NOT_SAVED,
}

package com.raiz.app.data.chain

import com.raiz.app.data.model.RaizErrorCode
import com.soneso.stellar.sdk.xdr.SCValXdr

/** Resultado de una operación de la puerta: un valor o un fallo con su diagnóstico. */
sealed interface ChainResult<out T> {
    data class Ok<out T>(val value: T) : ChainResult<T>

    data class Failed(val failure: ChainFailure) : ChainResult<Nothing>
}

/**
 * Lo que contestó un servidor de la red, y por qué ledger iba. Detrás de una misma dirección hay varios, y alguno va
 * por detrás: lo que no dice uno lo puede decir otro.
 */
data class AtLedger<out T>(val value: T, val ledger: Long)

/**
 * Por qué no salió una llamada. [diagnostic] es para el registro: no se muestra nunca. El código
 * que ve la persona sale de [ContractErrors.code].
 */
sealed interface ChainFailure {
    val diagnostic: String

    /**
     * Un contrato rechazó la llamada con su número de error (`Error(Contract, #n)`). [contractId]
     * es el contrato que lo lanzó, si el host lo dejó en sus eventos de diagnóstico; `null` si solo
     * se conoce el número.
     */
    data class Contract(val contractId: String?, val number: Long, override val diagnostic: String) : ChainFailure

    /** El host rechazó la llamada con un error que no es de contrato. [type]: `Auth`, `Budget`, `Storage`… */
    data class Host(val type: String, override val diagnostic: String) : ChainFailure

    /** La red rechazó el envío, o la transacción entró y falló sin un error de contrato reconocible. */
    data class Rejected(override val diagnostic: String) : ChainFailure

    /** Lo que la red pide firmar no es lo que se le enseñó a la persona ([ContractCall.shown]): no se firmó nada. */
    data class NotAsShown(override val diagnostic: String) : ChainFailure

    /** La persona canceló la firma (cerró el diálogo de la passkey): no se envió nada. */
    data class Cancelled(override val diagnostic: String) : ChainFailure

    /** La transacción venció sin entrar en un ledger: no se aplicó ni puede aplicarse ya. */
    data class Expired(val txHash: String, override val diagnostic: String) : ChainFailure

    /** El RPC no respondió, tras los reintentos. */
    data class Network(override val diagnostic: String) : ChainFailure

    /** La respuesta del RPC no tiene la forma esperada. */
    data class Malformed(override val diagnostic: String) : ChainFailure

    /** La configuración de v2 (el archivo de despliegue) falta o no es válida. */
    data class Config(val code: RaizErrorCode, override val diagnostic: String) : ChainFailure
}

/**
 * Lo que pasó con una transacción enviada.
 * - [Confirmed]: entró en [Confirmed.ledger] y se aplicó; [Confirmed.value] es lo que devolvió.
 * - [ConfirmedUnreadable]: entró y se aplicó, pero su valor no tiene la forma esperada o el RPC no
 *   lo trajo. La operación ocurrió: no se repite.
 * - [Pending]: salió y no hubo veredicto en el tiempo de espera; puede entrar todavía y no se debe
 *   repetir a ciegas (el hash permite comprobarla después).
 */
sealed interface TxOutcome<out T> {
    val txHash: String

    data class Confirmed<out T>(val value: T, override val txHash: String, val ledger: Long) : TxOutcome<T>

    data class ConfirmedUnreadable(override val txHash: String, val ledger: Long) : TxOutcome<Nothing>

    data class Pending(override val txHash: String) : TxOutcome<Nothing>
}

/** Una llamada confirmada: su valor de retorno y los eventos de contrato de su transacción. */
data class SubmittedCall(val returnValue: SCValXdr, val events: List<ContractEvent>)

/** Un evento de contrato: quién lo emitió, sus temas y sus datos, en `SCVal`. */
data class ContractEvent(val contractId: String, val topics: List<SCValXdr>, val data: SCValXdr)

/**
 * Eventos de [contractId] cuyos temas son exactamente [topics] (`null` en una posición: cualquier
 * valor), entre [startLedger] y [endLedger]. Sin [startLedger], desde el inicio de la retención del
 * RPC (unos 7 días en testnet); sin [endLedger], hasta el último ledger.
 */
data class EventQuery(
    val contractId: String,
    val topics: List<SCValXdr?>,
    val startLedger: Long? = null,
    val endLedger: Long? = null,
)

/** Un evento leído de la red, con la transacción y el ledger que lo emitieron. */
data class LedgerEvent<out T>(
    val value: T,
    val id: String,
    val txHash: String,
    val ledger: Long,
    val ledgerClosedAt: String,
)

/**
 * Los eventos de un barrido, del más antiguo al más reciente. [complete] es falso si el barrido no
 * cubrió todo el rango pedido (tope de páginas, o parte del rango ya fuera de la retención del RPC).
 */
data class EventSweep<out T>(
    val events: List<LedgerEvent<T>>,
    val latestLedger: Long,
    val complete: Boolean,
)

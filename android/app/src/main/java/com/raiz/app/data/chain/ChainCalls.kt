package com.raiz.app.data.chain

import android.util.Log
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.xdr.SCValXdr

/**
 * Lo que comparten los clientes: cargar el despliegue, construir la llamada, pasarla por la
 * puerta y traducir el resultado a [RaizResult].
 *
 * Un error lleva su [RaizErrorCode] y, como mensaje, solo la etiqueta técnica de la operación
 * (`"pool.pay_merchant"`): ningún texto del host ni del SDK. El diagnóstico va al registro.
 *
 * [pocketContract] es el contrato `pocket`, que no está en el despliegue v2: hace falta para leer sus errores.
 */
internal class ChainCalls(
    private val invoker: ContractInvoker,
    private val source: DeploymentsV2Source,
    private val pocketContract: () -> String? = { null },
) {
    /** Una lectura: simula la llamada y decodifica su valor de retorno con la forma exacta. */
    suspend fun <T> read(
        label: String,
        build: (DeploymentsV2) -> ContractCall,
        decode: (SCValXdr) -> T,
    ): RaizResult<T> = readAt(label, build) { decode(it.value) }

    /** Lo mismo, cuando importa en qué ledger se leyó. */
    suspend fun <T> readAt(
        label: String,
        build: (DeploymentsV2) -> ContractCall,
        decode: (AtLedger<SCValXdr>) -> T,
    ): RaizResult<T> {
        val deployments = when (val loaded = source.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        val call = try {
            build(deployments)
        } catch (e: IllegalArgumentException) {
            return invalidInput(label, e)
        }
        return when (val result = invoker.simulate(call)) {
            is ChainResult.Failed -> failed(label, result.failure, deployments)
            is ChainResult.Ok -> try {
                RaizResult.Success(decode(result.value))
            } catch (e: ScParseException) {
                malformed(label, e)
            }
        }
    }

    /**
     * Una escritura: firma, envía y espera. Si la transacción entró pero su valor no se puede leer,
     * el resultado es [TxOutcome.ConfirmedUnreadable]: ocurrió y no se repite.
     */
    suspend fun <T> submit(
        label: String,
        signer: TxSigner,
        journal: TxJournal?,
        build: (DeploymentsV2) -> ContractCall,
        decode: (TxOutcome.Confirmed<SubmittedCall>, DeploymentsV2) -> T,
    ): RaizResult<TxOutcome<T>> {
        val deployments = when (val loaded = source.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        val call = try {
            build(deployments)
        } catch (e: IllegalArgumentException) {
            return invalidInput(label, e)
        }
        return when (val result = invoker.submit(call, signer, journal)) {
            is ChainResult.Failed -> failed(label, result.failure, deployments)
            is ChainResult.Ok -> RaizResult.Success(decoded(label, result.value, deployments, decode))
        }
    }

    /**
     * Una escritura desde una wallet passkey (C2): [account], el kit de smart accounts, la firma con
     * la passkey, la envía y espera su veredicto; después la transacción se lee aquí por su hash con
     * [ContractInvoker.transaction] y se decodifica como en [submit]. Si no se puede leer (el RPC aún
     * no la conoce o no contesta), decide lo que vio el kit: aplicada es
     * [TxOutcome.ConfirmedUnreadable]; sin veredicto, [TxOutcome.Pending]; fallida, un error sin
     * código. Nada se repite: el kit recibe la llamada una sola vez.
     */
    suspend fun <T> submitThrough(
        label: String,
        account: SmartAccountCaller,
        build: (DeploymentsV2) -> ContractCall,
        decode: (TxOutcome.Confirmed<SubmittedCall>, DeploymentsV2) -> T,
    ): RaizResult<TxOutcome<T>> {
        val deployments = when (val loaded = source.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        val call = try {
            build(deployments)
        } catch (e: IllegalArgumentException) {
            return invalidInput(label, e)
        }
        val sent = when (val submission = account.call(call)) {
            is SmartAccountSubmission.Failed -> return failed(label, submission.failure, deployments)
            is SmartAccountSubmission.Unknown -> {
                // Sin hash no hay con qué comprobarla.
                Log.w(TAG, "$label: no se sabe si el kit envió la transacción: ${submission.diagnostic}")
                return RaizResult.Error(RaizErrorCode.OUTCOME_UNKNOWN, label)
            }
            is SmartAccountSubmission.Sent -> submission
        }
        return when (val read = invoker.transaction(sent.txHash)) {
            is ChainResult.Ok -> when (val outcome = read.value) {
                is TxOutcome.Pending -> unread(label, sent, "el RPC aún no la conoce")
                else -> RaizResult.Success(decoded(label, outcome, deployments, decode))
            }
            is ChainResult.Failed -> when (val failure = read.failure) {
                is ChainFailure.Network, is ChainFailure.Malformed, is ChainFailure.Config -> unread(label, sent, failure.diagnostic)
                // Su registro dice que entró y falló: el error de la transacción, con su código.
                else -> failed(label, failure, deployments)
            }
        }
    }

    /** La transacción que envió el kit no se pudo leer aquí: decide lo que vio el kit. */
    private fun unread(label: String, sent: SmartAccountSubmission.Sent, why: String): RaizResult<TxOutcome<Nothing>> {
        Log.w(TAG, "$label: la transacción ${sent.txHash} no se pudo leer ($why); el kit vio ${sent.javaClass.simpleName}")
        return when (sent) {
            is SmartAccountSubmission.Applied -> RaizResult.Success(TxOutcome.ConfirmedUnreadable(sent.txHash, sent.ledger))
            is SmartAccountSubmission.Unconfirmed -> RaizResult.Success(TxOutcome.Pending(sent.txHash))
            // Entró y falló, y no se sabe por qué: un error sin código.
            is SmartAccountSubmission.FailedOnChain -> RaizResult.Error(RaizErrorCode.UNKNOWN, label)
        }
    }

    /** Una transacción enviada, con su valor decodificado; si no tiene la forma esperada, ilegible. */
    private fun <T> decoded(
        label: String,
        outcome: TxOutcome<SubmittedCall>,
        deployments: DeploymentsV2,
        decode: (TxOutcome.Confirmed<SubmittedCall>, DeploymentsV2) -> T,
    ): TxOutcome<T> = when (outcome) {
        is TxOutcome.Confirmed -> try {
            TxOutcome.Confirmed(decode(outcome, deployments), outcome.txHash, outcome.ledger)
        } catch (e: ScParseException) {
            Log.w(TAG, "$label: la transacción ${outcome.txHash} entró, pero su valor no se pudo leer: ${e.message}")
            TxOutcome.ConfirmedUnreadable(outcome.txHash, outcome.ledger)
        }
        is TxOutcome.ConfirmedUnreadable -> outcome
        is TxOutcome.Pending -> outcome
    }

    /**
     * Eventos de un contrato: cada uno se decodifica con la forma exacta. Uno que no cuadra es un
     * error de parseo de todo el barrido, no un evento que se salta en silencio.
     */
    suspend fun <T> events(
        label: String,
        build: (DeploymentsV2) -> EventQuery,
        decode: (ContractEvent, DeploymentsV2) -> T,
    ): RaizResult<EventSweep<T>> {
        val deployments = when (val loaded = source.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        val query = try {
            build(deployments)
        } catch (e: IllegalArgumentException) {
            return invalidInput(label, e)
        }
        return when (val result = invoker.events(query)) {
            is ChainResult.Failed -> failed(label, result.failure, deployments)
            is ChainResult.Ok -> try {
                val sweep = result.value
                val decoded = sweep.events.map { event ->
                    LedgerEvent(decode(event.value, deployments), event.id, event.txHash, event.ledger, event.ledgerClosedAt)
                }
                if (!sweep.complete) Log.w(TAG, "$label: el barrido no cubrió todo el rango pedido")
                RaizResult.Success(EventSweep(decoded, sweep.latestLedger, sweep.complete))
            } catch (e: ScParseException) {
                malformed(label, e)
            }
        }
    }

    /** El número del último ledger cerrado. */
    suspend fun latestLedger(label: String): RaizResult<Long> {
        val deployments = when (val loaded = source.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        return when (val result = invoker.latestLedger()) {
            is ChainResult.Failed -> failed(label, result.failure, deployments)
            is ChainResult.Ok -> RaizResult.Success(result.value)
        }
    }

    /** Una entrada persistente de un contrato, decodificada, o `null` si en ese ledger no estaba. */
    suspend fun <T : Any> entry(
        label: String,
        contractId: String,
        key: () -> SCValXdr,
        decode: (SCValXdr) -> T,
    ): RaizResult<AtLedger<T?>> {
        val deployments = when (val loaded = source.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        val wanted = try {
            key()
        } catch (e: IllegalArgumentException) {
            return invalidInput(label, e)
        }
        return when (val result = invoker.entry(contractId, wanted)) {
            is ChainResult.Failed -> failed(label, result.failure, deployments)
            is ChainResult.Ok -> try {
                RaizResult.Success(AtLedger(result.value.value?.let(decode), result.value.ledger))
            } catch (e: ScParseException) {
                malformed(label, e)
            }
        }
    }

    /** Una transacción que envió otro, leída por su hash y decodificada como en [submit]. */
    suspend fun <T> transaction(
        label: String,
        txHash: String,
        decode: (TxOutcome.Confirmed<SubmittedCall>) -> T,
    ): RaizResult<TxOutcome<T>> {
        val deployments = when (val loaded = source.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        return when (val result = invoker.transaction(txHash)) {
            is ChainResult.Failed -> failed(label, result.failure, deployments)
            is ChainResult.Ok -> RaizResult.Success(decoded(label, result.value, deployments) { confirmed, _ -> decode(confirmed) })
        }
    }

    private fun failed(label: String, failure: ChainFailure, deployments: DeploymentsV2): RaizResult.Error {
        val code = ContractErrors.code(failure, deployments.asset.contract, deployments.contractIds, pocketContract())
        Log.w(TAG, "$label: ${ContractErrors.describe(failure, deployments.asset.contract)} → $code")
        return RaizResult.Error(code, label)
    }

    private fun invalidInput(label: String, e: IllegalArgumentException): RaizResult.Error {
        Log.w(TAG, "$label: dato de entrada no válido: ${e.message}")
        return RaizResult.Error(RaizErrorCode.PARSE_ERROR, label)
    }

    private fun malformed(label: String, e: ScParseException): RaizResult.Error {
        Log.w(TAG, "$label: respuesta con otra forma: ${e.message}")
        return RaizResult.Error(RaizErrorCode.PARSE_ERROR, label)
    }

    companion object {
        const val TAG = "RAIZ"
    }
}

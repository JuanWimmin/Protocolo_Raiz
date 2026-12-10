package com.raiz.app.data.chain

import android.util.Log
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.xdr.SCValXdr

/**
 * Lo que comparten los cuatro clientes: cargar el despliegue, construir la llamada, pasarla por la
 * puerta y traducir el resultado a [RaizResult].
 *
 * Un error lleva su [RaizErrorCode] y, como mensaje, solo la etiqueta técnica de la operación
 * (`"pool.pay_merchant"`): ningún texto del host ni del SDK. El diagnóstico va al registro.
 */
internal class ChainCalls(
    private val invoker: ContractInvoker,
    private val source: DeploymentsV2Source,
) {
    /** Una lectura: simula la llamada y decodifica su valor de retorno con la forma exacta. */
    suspend fun <T> read(
        label: String,
        build: (DeploymentsV2) -> ContractCall,
        decode: (SCValXdr) -> T,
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
            is ChainResult.Ok -> RaizResult.Success(
                when (val outcome = result.value) {
                    is TxOutcome.Confirmed -> try {
                        TxOutcome.Confirmed(decode(outcome, deployments), outcome.txHash, outcome.ledger)
                    } catch (e: ScParseException) {
                        Log.w(TAG, "$label: la transacción ${outcome.txHash} entró, pero su valor no se pudo leer: ${e.message}")
                        TxOutcome.ConfirmedUnreadable(outcome.txHash, outcome.ledger)
                    }
                    is TxOutcome.ConfirmedUnreadable -> outcome
                    is TxOutcome.Pending -> outcome
                },
            )
        }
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

    private fun failed(label: String, failure: ChainFailure, deployments: DeploymentsV2): RaizResult.Error {
        val code = ContractErrors.code(failure, deployments.asset.contract, deployments.contractIds)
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

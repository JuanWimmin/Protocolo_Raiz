package com.raiz.app.data.chain

import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.Transaction
import com.soneso.stellar.sdk.xdr.SCValXdr

/**
 * La puerta falsa, para los tests de este bloque y de los siguientes. Registra cada llamada (contrato,
 * función, argumentos `SCVal` en orden y quién firma) y devuelve lo que el test le cargue: valores de
 * retorno, errores de contrato con su número, transacciones confirmadas con sus eventos, pendientes
 * o fallidas, y eventos leídos. Una llamada sin respuesta cargada hace fallar el test.
 *
 * Como la real, [submit] exige antes de nada un firmante `G…` ([unsupportedSigner]): con un `C…`
 * devuelve el fallo de autorización sin mirar las respuestas cargadas y lo registra como [Refused].
 *
 * [transaction] (C2) lee una transacción por su hash: la que envió el kit de una wallet passkey.
 * Contesta lo que cargue el test con [onTransaction] y la registra como [TransactionRead].
 *
 * [latestLedger] contesta [onLatestLedger], y [entry], lo que cargue el test con [onEntry]. Las lecturas se hacen en el
 * ledger [ledger], que puede ir por detrás de aquel: en la red contestan servidores distintos.
 */
class FakeContractInvoker : ContractInvoker {

    sealed interface Record

    data class Simulated(val call: ContractCall) : Record

    data class Submitted(val call: ContractCall, val signer: String, val journaled: Boolean) : Record

    /** Un envío que la puerta rechazó antes de firmar, por la cuenta que firma. */
    data class Refused(val call: ContractCall, val signer: String) : Record

    data class EventsRead(val query: EventQuery) : Record

    /** Una lectura de transacción por su hash. */
    data class TransactionRead(val txHash: String) : Record

    /** Una lectura del último ledger. */
    data object LedgerRead : Record

    /** Una lectura de una entrada guardada por un contrato. */
    data class EntryRead(val contractId: String, val key: SCValXdr) : Record

    val records = mutableListOf<Record>()

    var ledger = LEDGER

    /** Las llamadas a funciones, simuladas o enviadas, en orden (las rechazadas no salieron). */
    val calls: List<ContractCall>
        get() = records.mapNotNull {
            when (it) {
                is Simulated -> it.call
                is Submitted -> it.call
                is Refused -> null
                is EventsRead -> null
                is TransactionRead -> null
                is LedgerRead -> null
                is EntryRead -> null
            }
        }

    private val simulations = mutableMapOf<String, (ContractCall) -> ChainResult<SCValXdr>>()
    private val submissions = mutableMapOf<String, (ContractCall, TxSigner) -> ChainResult<TxOutcome<SubmittedCall>>>()

    /** Respuesta a cualquier simulación sin respuesta propia. */
    var anySimulation: ((ContractCall) -> ChainResult<SCValXdr>)? = null

    /** Respuesta a cualquier envío sin respuesta propia. */
    var anySubmission: ((ContractCall, TxSigner) -> ChainResult<TxOutcome<SubmittedCall>>)? = null

    /** Respuesta a las lecturas de eventos. */
    var onEvents: ((EventQuery) -> ChainResult<EventSweep<ContractEvent>>)? = null

    /** Respuesta a las lecturas de transacción por hash. */
    var onTransaction: ((String) -> ChainResult<TxOutcome<SubmittedCall>>)? = null

    /** Respuesta a las lecturas del último ledger. */
    var onLatestLedger: () -> ChainResult<Long> = { ChainResult.Ok(LEDGER) }

    /** Respuesta a las lecturas de entradas. */
    var onEntry: ((String, SCValXdr) -> ChainResult<SCValXdr?>)? = null

    fun onSimulate(function: String, answer: (ContractCall) -> ChainResult<SCValXdr>) {
        simulations[function] = answer
    }

    /** La respuesta cargada para simular [function], para envolverla en otra. */
    fun simulationOf(function: String): (ContractCall) -> ChainResult<SCValXdr> = simulations.getValue(function)

    fun simulateReturns(function: String, value: SCValXdr) = onSimulate(function) { ChainResult.Ok(value) }

    /** La simulación falla con `Error(Contract, #number)`, lanzado por [contractId] si se sabe. */
    fun simulateFails(function: String, number: Long, contractId: String? = null) =
        onSimulate(function) { ChainResult.Failed(contractError(number, contractId)) }

    fun onSubmit(function: String, answer: (ContractCall, TxSigner) -> ChainResult<TxOutcome<SubmittedCall>>) {
        submissions[function] = answer
    }

    fun submitConfirms(
        function: String,
        returnValue: SCValXdr,
        events: List<ContractEvent> = emptyList(),
        txHash: String = TX_HASH,
        ledger: Long = LEDGER,
    ) = onSubmit(function) { _, _ -> ChainResult.Ok(TxOutcome.Confirmed(SubmittedCall(returnValue, events), txHash, ledger)) }

    fun submitPending(function: String, txHash: String = TX_HASH) =
        onSubmit(function) { _, _ -> ChainResult.Ok(TxOutcome.Pending(txHash)) }

    fun submitFails(function: String, number: Long, contractId: String? = null) =
        onSubmit(function) { _, _ -> ChainResult.Failed(contractError(number, contractId)) }

    fun eventsReturn(events: List<LedgerEvent<ContractEvent>>, latestLedger: Long = LEDGER, complete: Boolean = true) {
        onEvents = { ChainResult.Ok(EventSweep(events, latestLedger, complete)) }
    }

    /** La transacción del hash pedido entró en [ledger], con este valor de retorno y estos eventos. */
    fun transactionConfirms(returnValue: SCValXdr, events: List<ContractEvent> = emptyList(), ledger: Long = LEDGER) {
        onTransaction = { hash -> ChainResult.Ok(TxOutcome.Confirmed(SubmittedCall(returnValue, events), hash, ledger)) }
    }

    override suspend fun simulate(call: ContractCall): ChainResult<AtLedger<SCValXdr>> {
        records += Simulated(call)
        val answer = simulations[call.function] ?: anySimulation
            ?: throw AssertionError("la puerta falsa no tiene respuesta para simular ${call.function}")
        return answer(call).at(ledger)
    }

    override suspend fun submit(call: ContractCall, signer: TxSigner, journal: TxJournal?): ChainResult<TxOutcome<SubmittedCall>> {
        unsupportedSigner(signer)?.let { refusal ->
            records += Refused(call, signer.accountId)
            return ChainResult.Failed(refusal)
        }
        records += Submitted(call, signer.accountId, journal != null)
        val answer = submissions[call.function] ?: anySubmission
            ?: throw AssertionError("la puerta falsa no tiene respuesta para enviar ${call.function}")
        val result = answer(call, signer)
        // El diario, como en la puerta real: firmada antes de enviar y cerrada si hubo veredicto. La que venció también se firmó.
        val outcome = (result as? ChainResult.Ok)?.value
        val txHash = outcome?.txHash ?: ((result as? ChainResult.Failed)?.failure as? ChainFailure.Expired)?.txHash
        if (txHash != null && journal != null) {
            journal.signed(txHash, validUntilSec = 0L, sequence = 0L)
            if (outcome !is TxOutcome.Pending) journal.settled(txHash)
        }
        return result
    }

    override suspend fun events(query: EventQuery): ChainResult<EventSweep<ContractEvent>> {
        records += EventsRead(query)
        val answer = onEvents ?: throw AssertionError("la puerta falsa no tiene eventos cargados")
        return answer(query)
    }

    override suspend fun transaction(txHash: String): ChainResult<TxOutcome<SubmittedCall>> {
        records += TransactionRead(txHash)
        val answer = onTransaction ?: throw AssertionError("la puerta falsa no tiene respuesta para leer la transacción $txHash")
        return answer(txHash)
    }

    override suspend fun latestLedger(): ChainResult<Long> {
        records += LedgerRead
        return onLatestLedger()
    }

    override suspend fun entry(contractId: String, key: SCValXdr): ChainResult<AtLedger<SCValXdr?>> {
        records += EntryRead(contractId, key)
        val answer = onEntry ?: throw AssertionError("la puerta falsa no tiene entradas cargadas")
        return answer(contractId, key).at(ledger)
    }

    companion object {
        val TX_HASH = "ab".repeat(32)
        const val LEDGER = 123_456L

        fun contractError(number: Long, contractId: String? = null) =
            ChainFailure.Contract(contractId, number, "puerta falsa: Error(Contract, #$number)")
    }
}

/** Lo mismo, leído en [ledger]. */
fun <T> ChainResult<T>.at(ledger: Long = FakeContractInvoker.LEDGER): ChainResult<AtLedger<T>> = when (this) {
    is ChainResult.Ok -> ChainResult.Ok(AtLedger(value, ledger))
    is ChainResult.Failed -> this
}

/** Un firmante de mentira: no firma nada, solo cuenta las veces que se le pidió. */
class FakeSigner(override val accountId: String) : TxSigner {
    var signatures = 0
        private set

    override suspend fun sign(transaction: Transaction) {
        signatures++
    }
}

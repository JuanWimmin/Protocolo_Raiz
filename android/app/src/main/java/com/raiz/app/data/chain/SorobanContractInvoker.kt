package com.raiz.app.data.chain

import android.util.Log
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.stellar.TxJournal
import com.soneso.stellar.sdk.Account
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.InvokeHostFunctionOperation
import com.soneso.stellar.sdk.Network
import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.TimeBounds
import com.soneso.stellar.sdk.TransactionBuilder
import com.soneso.stellar.sdk.rpc.SorobanServer
import com.soneso.stellar.sdk.rpc.exception.AccountNotFoundException
import com.soneso.stellar.sdk.rpc.exception.SorobanRpcException
import com.soneso.stellar.sdk.rpc.requests.GetEventsRequest
import com.soneso.stellar.sdk.rpc.responses.GetEventsResponse
import com.soneso.stellar.sdk.rpc.responses.GetTransactionResponse
import com.soneso.stellar.sdk.rpc.responses.GetTransactionStatus
import com.soneso.stellar.sdk.rpc.responses.SendTransactionResponse
import com.soneso.stellar.sdk.rpc.responses.SendTransactionStatus
import com.soneso.stellar.sdk.rpc.responses.SimulateTransactionResponse
import com.soneso.stellar.sdk.xdr.ContractDataDurabilityXdr
import com.soneso.stellar.sdk.xdr.ContractEventBodyXdr
import com.soneso.stellar.sdk.xdr.ContractEventTypeXdr
import com.soneso.stellar.sdk.xdr.ContractEventXdr
import com.soneso.stellar.sdk.xdr.DiagnosticEventXdr
import com.soneso.stellar.sdk.xdr.HostFunctionXdr
import com.soneso.stellar.sdk.xdr.InvokeContractArgsXdr
import com.soneso.stellar.sdk.xdr.LedgerEntryDataXdr
import com.soneso.stellar.sdk.xdr.LedgerKeyContractDataXdr
import com.soneso.stellar.sdk.xdr.LedgerKeyXdr
import com.soneso.stellar.sdk.xdr.SCSymbolXdr
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.SorobanCredentialsXdr
import com.soneso.stellar.sdk.xdr.TransactionMetaXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64
import io.ktor.client.call.NoTransformationFoundException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * La puerta real, sobre el SDK 1.6.0 y el RPC de Soroban de la red del despliegue v2.
 *
 * - [simulate]: `simulateTransaction` de una transacción con una cuenta fuente nula (no se pide la
 *   cuenta a la red ni se firma). El valor sale de `results[0].xdr`; un fallo, de los eventos de
 *   diagnóstico de la simulación. A diferencia de `ContractClient.invoke` de v1, una lectura que
 *   toca entradas archivadas no falla: la simulación devuelve el valor igual.
 * - [submit]: la secuencia de `SorobanClient.sacTransfer` (copiada, sin cambiar la de v1): cuenta,
 *   `maxTime` con la hora de la red, simulación, ensamblado, una sola firma, diario, envío del mismo
 *   sobre y espera por hash hasta un veredicto.
 * - [events]: el barrido de eventos de v1 (quitado de `SorobanClient` en C6): toda la retención del RPC,
 *   siguiendo el cursor hasta que deja de avanzar, con tope de páginas.
 * - [transaction] (C2): `getTransaction` del hash que devolvió el kit de smart accounts, con las
 *   mismas piezas que la espera de [submit]. El kit ya esperó el veredicto en su RPC; si este aún no
 *   la conoce, se lee otra vez hasta [READ_POLLS] veces y después queda pendiente.
 * - [latestLedger] y [entry]: `getLatestLedger` y `getLedgerEntries`, sin transacción.
 *
 * Los eventos de una transacción enviada salen de `getTransaction`: el campo `events` (RPC 23 o
 * posterior, eventos de contrato por operación) y, si el RPC no lo trae, los metadatos de la
 * transacción (`resultMetaXdr`: V4 por operación, V3 en `sorobanMeta`). No hace falta `getEvents`.
 *
 * [serverFor] crea el servidor de cada URL de RPC. En la app es el `SorobanServer` del SDK con su
 * cliente HTTP; `SorobanContractInvokerTest` le da uno con Ktor `MockEngine`, porque
 * `SorobanServer(url, httpClient)` acepta el cliente.
 */
@Singleton
class SorobanContractInvoker internal constructor(
    private val deployments: DeploymentsV2Source,
    private val serverFor: (rpcUrl: String) -> SorobanServer,
) : ContractInvoker {

    @Inject
    constructor(deployments: DeploymentsV2Source) : this(deployments, { SorobanServer(it) })

    private val servers = ConcurrentHashMap<String, SorobanServer>()
    private val turns = ConcurrentHashMap<String, Mutex>()

    override suspend fun simulate(call: ContractCall): ChainResult<AtLedger<SCValXdr>> = guard("simulate ${call.function}") {
        val connection = connection()
        val tx = TransactionBuilder(Account(SIMULATION_SOURCE, 0L), connection.network)
            .addOperation(call.toOperation())
            .setBaseFee(SIMULATION_BASE_FEE)
            .build()
        val simulation = withNetworkRetry { connection.server.simulateTransaction(tx) }
        when (val simulated = simulationValue(simulation)) {
            is ChainResult.Failed -> simulated
            // Un servidor que no diga su ledger cuenta como el más atrasado: con lo suyo, nada se da por vencido.
            is ChainResult.Ok -> ChainResult.Ok(AtLedger(simulated.value, simulation.latestLedger ?: 0L))
        }
    }

    /**
     * Uno a la vez por cuenta: dos a la vez llevarían el mismo número de secuencia, y la red solo admite uno. Pasa si la
     * persona paga o vota mientras se cobran solos los sobres de su comercio.
     */
    override suspend fun submit(call: ContractCall, signer: TxSigner, journal: TxJournal?): ChainResult<TxOutcome<SubmittedCall>> =
        turns.getOrPut(signer.accountId) { Mutex() }.withLock { send(call, signer, journal) }

    private suspend fun send(
        call: ContractCall,
        signer: TxSigner,
        journal: TxJournal?,
    ): ChainResult<TxOutcome<SubmittedCall>> = guard("submit ${call.function}") {
        val connection = connection()
        val server = connection.server
        unsupportedSigner(signer)?.let { return ChainResult.Failed(it) }

        // 1. Construir, simular y firmar UNA vez; fijar el hash y escribir el diario.
        val source = withNetworkRetry { server.getAccount(signer.accountId) }
        // `maxTime` desde la hora de la red: con el reloj del teléfono mal, la tx nacería vencida.
        val networkNow = withNetworkRetry { server.getLatestLedger() }.closeTime ?: (System.currentTimeMillis() / 1000L)
        val maxTime = networkNow + TX_TIMEOUT_SEC
        val unsigned = TransactionBuilder(source, connection.network)
            .addOperation(call.toOperation())
            .setBaseFee(TX_BASE_FEE)
            .addTimeBounds(TimeBounds(minTime = 0L, maxTime = maxTime))
            .build()
        val simulation = withNetworkRetry { server.simulateTransaction(unsigned) }
        val simulated = simulationValue(simulation)
        if (simulated is ChainResult.Failed) return simulated
        refusalToSign(call, simulation)?.let { return ChainResult.Failed(it) }
        val prepared = server.prepareTransaction(unsigned, simulation)
        signer.sign(prepared)
        val txHash = prepared.hashHex()
        val validUntilSec = prepared.getTimeBounds()?.maxTime?.takeIf { it > 0L } ?: maxTime
        journal?.signed(txHash, validUntilSec, prepared.sequenceNumber)

        // 2. Enviar el MISMO sobre. Una excepción aquí es ambigua (pudo llegar): se sigue al sondeo.
        var rejection: SendTransactionResponse? = null
        try {
            var attempt = 0
            while (true) {
                val sent = server.sendTransaction(prepared)
                if (sent.status == SendTransactionStatus.ERROR) {
                    rejection = sent
                    break
                }
                if (sent.status != SendTransactionStatus.TRY_AGAIN_LATER) break // PENDING / DUPLICATE
                attempt++
                if (attempt >= SEND_ATTEMPTS) break
                delay(SEND_RETRY_MS)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.w(TAG, "submit ${call.function}: sin respuesta al enviar (${e.javaClass.simpleName}); se consulta por hash $txHash")
        }
        if (rejection != null) {
            // La red no aceptó el sobre: no está en vuelo ni puede entrar.
            journal?.settled(txHash)
            return ChainResult.Failed(rejected(rejection, txHash))
        }

        // 3. Confirmar por hash.
        val verdict = awaitVerdict(server, txHash, validUntilSec)
        val status = verdict?.status
        if (verdict == null || status == null) {
            // Sin veredicto: el diario sigue abierto, la tx puede entrar todavía.
            Log.w(TAG, "submit ${call.function}: enviada sin confirmar, hash=$txHash")
            return ChainResult.Ok(TxOutcome.Pending(txHash))
        }
        journal?.settled(txHash)
        when (status) {
            GetTransactionStatus.SUCCESS -> ChainResult.Ok(confirmed(verdict, txHash))
            GetTransactionStatus.FAILED -> ChainResult.Failed(failedTransaction(verdict, txHash))
            else -> ChainResult.Failed(ChainFailure.Expired(txHash, "la transacción $txHash venció sin entrar en un ledger"))
        }
    }

    override suspend fun events(query: EventQuery): ChainResult<EventSweep<ContractEvent>> = guard("events ${query.contractId}") {
        val server = connection().server
        val health = withNetworkRetry { server.getHealth() }
        val latest = health.latestLedger ?: withNetworkRetry { server.getLatestLedger() }.sequence
        val retentionStart = (health.oldestLedger ?: (latest - EVENTS_LOOKBACK_LEDGERS).coerceAtLeast(1L)) + EVENTS_RETENTION_MARGIN
        val end = query.endLedger?.coerceAtMost(latest) ?: latest
        val wanted = query.startLedger
        if (wanted != null && wanted > end) return ChainResult.Ok(EventSweep(emptyList(), latest, complete = true))
        val filter = GetEventsRequest.EventFilter(
            type = GetEventsRequest.EventFilterType.CONTRACT,
            contractIds = listOf(query.contractId),
            topics = listOf(query.topics.map { it?.toXdrBase64() ?: "*" }),
        )

        // Ventana pedida (o toda la retención); si el RPC la rechaza, una corta como en v1.
        val windows = listOf(
            maxOf(retentionStart, wanted ?: retentionStart).coerceAtMost(latest),
            (latest - EVENTS_LOOKBACK_FALLBACK).coerceAtLeast(1L),
        ).distinct()
        var firstPage: GetEventsResponse? = null
        var firstStart = latest
        for (start in windows) {
            try {
                firstPage = withNetworkRetry {
                    server.getEvents(
                        GetEventsRequest(
                            startLedger = start,
                            endLedger = null,
                            filters = listOf(filter),
                            pagination = GetEventsRequest.Pagination(cursor = null, limit = EVENTS_PAGE_LIMIT),
                        ),
                    )
                }
                firstStart = start
                break
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val message = e.message.orEmpty().lowercase()
                val retentionError = "startledger" in message || "event retention" in message ||
                    "minimum ledger" in message || "ledger range" in message
                Log.w(TAG, "events: getEvents(startLedger=$start) falló: $message")
                if (!retentionError) throw e
            }
        }
        val page0 = firstPage ?: return ChainResult.Ok(EventSweep(emptyList(), latest, complete = false))
        // Si hubo que empezar después de lo pedido, parte del rango quedó fuera.
        var complete = firstStart <= (wanted ?: retentionStart)

        val raw = mutableListOf<GetEventsResponse.EventInfo>()
        raw += page0.events
        var cursor: String? = page0.cursor?.takeIf { it.isNotEmpty() }
        var previous: String? = null
        var pages = 1
        while (cursor != null && cursor != previous) {
            // Cursor TOID: ledger en los 32 bits altos. Si ya cubre el final, no queda nada.
            val cursorLedger = cursor.substringBefore('-').toLongOrNull()?.shr(32)
            if (cursorLedger != null && cursorLedger >= end) break
            if (pages >= EVENTS_MAX_PAGES) {
                Log.w(TAG, "events: tope de $EVENTS_MAX_PAGES páginas; puede haber eventos sin leer")
                complete = false
                break
            }
            val pageCursor = cursor
            val next = withNetworkRetry {
                server.getEvents(
                    GetEventsRequest(
                        startLedger = null, // obligatorio cuando hay cursor
                        endLedger = null,
                        filters = listOf(filter),
                        pagination = GetEventsRequest.Pagination(cursor = pageCursor, limit = EVENTS_PAGE_LIMIT),
                    ),
                )
            }
            pages++
            raw += next.events
            previous = cursor
            cursor = next.cursor?.takeIf { it.isNotEmpty() }
        }

        // El filtro es de tipo CONTRACT: no llegan eventos de diagnóstico, y los de una llamada que
        // falla no se publican (por eso no se mira `inSuccessfulContractCall`, ya obsoleto en el RPC).
        val events = raw
            .filter { it.ledger <= end && (wanted == null || it.ledger >= wanted) }
            .map { info ->
                LedgerEvent(
                    value = ContractEvent(info.contractId, info.parseTopic(), info.parseValue()),
                    id = info.id,
                    txHash = info.transactionHash,
                    ledger = info.ledger,
                    ledgerClosedAt = info.ledgerClosedAt,
                )
            }
        ChainResult.Ok(EventSweep(events, latest, complete))
    }

    override suspend fun transaction(txHash: String): ChainResult<TxOutcome<SubmittedCall>> {
        if (!TX_HASH_FORMAT.matches(txHash)) {
            return ChainResult.Failed(ChainFailure.Malformed("hash de transacción con otra forma: \"$txHash\""))
        }
        return guard("transaction $txHash") {
            val server = connection().server
            val verdict = try {
                readVerdict(server, txHash)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                // Sin lectura no se sabe qué pasó con la transacción: nunca es un rechazo.
                Log.w(TAG, "transaction: no se pudo leer $txHash (${e.javaClass.simpleName}: ${e.message})")
                return ChainResult.Failed(ChainFailure.Network("no se pudo leer la transacción $txHash (${e.javaClass.simpleName})"))
            }
            if (verdict == null) {
                Log.w(TAG, "transaction: el RPC aún no conoce $txHash")
                return ChainResult.Ok(TxOutcome.Pending(txHash))
            }
            if (verdict.status == GetTransactionStatus.SUCCESS) {
                ChainResult.Ok(confirmed(verdict, txHash))
            } else {
                ChainResult.Failed(failedTransaction(verdict, txHash))
            }
        }
    }

    override suspend fun latestLedger(): ChainResult<Long> = guard("latestLedger") {
        val server = connection().server
        ChainResult.Ok(withNetworkRetry { server.getLatestLedger() }.sequence)
    }

    override suspend fun entry(contractId: String, key: SCValXdr): ChainResult<AtLedger<SCValXdr?>> = guard("entry $contractId") {
        val server = connection().server
        val wanted = LedgerKeyContractDataXdr(Address(contractId).toSCAddress(), key, ContractDataDurabilityXdr.PERSISTENT)
        val answer = withNetworkRetry { server.getLedgerEntries(listOf(LedgerKeyXdr.ContractData(wanted))) }
        when (val data = answer.entries?.firstOrNull()?.parseXdr()) {
            null -> ChainResult.Ok(AtLedger(null, answer.latestLedger))
            is LedgerEntryDataXdr.ContractData -> ChainResult.Ok(AtLedger(data.value.`val`, answer.latestLedger))
            else -> ChainResult.Failed(ChainFailure.Malformed("la entrada de $contractId es de otra clase (${data.discriminant})"))
        }
    }

    // ── Piezas ──────────────────────────────────────────────────────────────────────────────

    private class Connection(val server: SorobanServer, val network: Network)

    private class ConfigException(val code: RaizErrorCode, message: String) : Exception(message)

    private fun connection(): Connection {
        val loaded = when (val result = deployments.load()) {
            is RaizResult.Success -> result.data
            is RaizResult.Error -> throw ConfigException(result.code, "despliegue v2: ${result.message}")
        }
        val server = servers.getOrPut(loaded.rpcUrl) { serverFor(loaded.rpcUrl) }
        return Connection(server, Network(loaded.networkPassphrase))
    }

    private fun ContractCall.toOperation() = InvokeHostFunctionOperation(
        hostFunction = HostFunctionXdr.InvokeContract(
            InvokeContractArgsXdr(
                contractAddress = Address(contractId).toSCAddress(),
                functionName = SCSymbolXdr(function),
                args = args.map { it.value },
            ),
        ),
        auth = emptyList(),
    )

    private fun simulationValue(simulation: SimulateTransactionResponse): ChainResult<SCValXdr> {
        simulation.error?.let { error ->
            val diagnostics = try {
                simulation.parseEvents()
            } catch (e: Exception) {
                null
            }
            return ChainResult.Failed(HostErrors.classify(diagnostics, error))
        }
        val result = simulation.results?.singleOrNull()
            ?: return ChainResult.Failed(ChainFailure.Malformed("la simulación no trajo un resultado"))
        val value = result.parseXdr()
            ?: return ChainResult.Failed(ChainFailure.Malformed("la simulación no trajo valor de retorno"))
        return ChainResult.Ok(value)
    }

    /**
     * Por qué no se firma lo que pide la simulación, o `null` si se puede.
     *
     * Esta puerta firma solo como cuenta fuente. Si la simulación pide la autorización de otra
     * dirección (por ejemplo, una wallet passkey `C…` como `payer`), esa entrada necesitaría su
     * propia firma. Y si a quien firma se le enseñó lo que iba a mover, solo se firma eso. En lo que puede mandar cualquiera
     * no hay nada que autorizar.
     */
    private fun refusalToSign(call: ContractCall, simulation: SimulateTransactionResponse): ChainFailure? {
        val entries = simulation.results?.singleOrNull()?.parseAuth().orEmpty()
        if (entries.any { it.credentials is SorobanCredentialsXdr.Address }) {
            return ChainFailure.Host("Auth", "la llamada pide la firma de una dirección que no es la cuenta fuente")
        }
        if (call.byAnyone && entries.isNotEmpty()) {
            return ChainFailure.Host("Auth", "la llamada no necesita permiso de nadie, y la simulación pide el de la cuenta fuente")
        }
        if (call.shown != null && entries.singleOrNull()?.let { call.isAsShown(it.rootInvocation) } != true) {
            return ChainFailure.NotAsShown("la simulación pide autorizar algo distinto de lo que se enseñó")
        }
        return null
    }

    private fun rejected(response: SendTransactionResponse, txHash: String): ChainFailure {
        val diagnostics = try {
            response.parseDiagnosticEventsXdr()
        } catch (e: Exception) {
            null
        }
        val code = try {
            response.parseErrorResultXdr()?.result?.discriminant?.name
        } catch (e: Exception) {
            null
        }
        return diagnostics?.let { HostErrors.fromDiagnostics(it) }
            ?: ChainFailure.Rejected("la red rechazó la transacción $txHash (${code ?: "sin código"})")
    }

    /**
     * Sondea `getTransaction(hash)` hasta un veredicto: `SUCCESS` / `FAILED` (está en un ledger) o
     * `NOT_FOUND` cuando la red ya cerró un ledger con hora posterior a su `maxTime` (no entró ni
     * puede entrar). `null`: se agotó la espera sin veredicto y la transacción sigue en vuelo.
     */
    private suspend fun awaitVerdict(server: SorobanServer, txHash: String, validUntilSec: Long): GetTransactionResponse? {
        repeat(AWAIT_POLLS) { poll ->
            val response = try {
                server.getTransaction(txHash)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.w(TAG, "submit: sondeo de $txHash falló (${e.javaClass.simpleName})")
                null
            }
            val status = response?.status
            if (status == GetTransactionStatus.SUCCESS || status == GetTransactionStatus.FAILED) return response
            val networkNowSec = response?.latestLedgerCloseTime
            if (status == GetTransactionStatus.NOT_FOUND && networkNowSec != null && networkNowSec > validUntilSec) return response
            if (poll < AWAIT_POLLS - 1) delay(POLL_MS)
        }
        return null
    }

    /**
     * Lee `getTransaction(hash)` de una transacción que otro envió y esperó (el kit de smart
     * accounts): `SUCCESS` / `FAILED`, o `null` si tras [READ_POLLS] lecturas este RPC aún no la
     * conoce. Un fallo de lectura, tras los reintentos de red, se lanza.
     */
    private suspend fun readVerdict(server: SorobanServer, txHash: String): GetTransactionResponse? {
        repeat(READ_POLLS) { read ->
            val response = withNetworkRetry { server.getTransaction(txHash) }
            val status = response.status
            if (status == GetTransactionStatus.SUCCESS || status == GetTransactionStatus.FAILED) return response
            if (read < READ_POLLS - 1) delay(POLL_MS)
        }
        return null
    }

    private fun confirmed(response: GetTransactionResponse, txHash: String): TxOutcome<SubmittedCall> {
        val ledger = response.ledger
        val value = try {
            response.getResultValue()
        } catch (e: Exception) {
            null
        }
        val events = try {
            transactionEvents(response)
        } catch (e: Exception) {
            Log.w(TAG, "submit: eventos de $txHash ilegibles: ${e.message}")
            null
        }
        if (ledger == null || value == null || events == null) {
            Log.w(TAG, "submit: $txHash entró, pero sin ledger, valor o eventos legibles")
            return TxOutcome.ConfirmedUnreadable(txHash, ledger ?: 0L)
        }
        return TxOutcome.Confirmed(SubmittedCall(value, events), txHash, ledger)
    }

    /** Los eventos de contrato de la transacción, en el orden en que se emitieron. */
    private fun transactionEvents(response: GetTransactionResponse): List<ContractEvent> {
        val fromRpc = response.events?.parseContractEventsXdr()?.flatten()
        val raw: List<ContractEventXdr> = fromRpc ?: when (val meta = response.parseResultMetaXdr()) {
            is TransactionMetaXdr.V4 -> meta.value.operations.flatMap { it.events }
            is TransactionMetaXdr.V3 -> meta.value.sorobanMeta?.events.orEmpty()
            else -> throw ScParseException("metadatos sin eventos de contrato (${meta?.javaClass?.simpleName})")
        }
        return raw.filter { it.type == ContractEventTypeXdr.CONTRACT }.map { it.toContractEvent() }
    }

    private fun failedTransaction(response: GetTransactionResponse, txHash: String): ChainFailure {
        val diagnostics: List<DiagnosticEventXdr>? = try {
            response.events?.parseDiagnosticEventsXdr() ?: when (val meta = response.parseResultMetaXdr()) {
                is TransactionMetaXdr.V4 -> meta.value.diagnosticEvents
                is TransactionMetaXdr.V3 -> meta.value.sorobanMeta?.diagnosticEvents
                else -> null
            }
        } catch (e: Exception) {
            null
        }
        val code = try {
            response.parseResultXdr()?.result?.discriminant?.name
        } catch (e: Exception) {
            null
        }
        return diagnostics?.let { HostErrors.fromDiagnostics(it) }
            ?: ChainFailure.Rejected("la transacción $txHash entró y falló (${code ?: "sin código"})")
    }

    /** Envuelve una operación: nunca lanza salvo la cancelación; todo lo demás es un [ChainFailure]. */
    private inline fun <T> guard(what: String, block: () -> ChainResult<T>): ChainResult<T> = try {
        block()
    } catch (ce: CancellationException) {
        throw ce
    } catch (e: ConfigException) {
        ChainResult.Failed(ChainFailure.Config(e.code, e.message.orEmpty()))
    } catch (e: AccountNotFoundException) {
        ChainResult.Failed(ChainFailure.Rejected("$what: la cuenta que firma no existe en la red"))
    } catch (e: Exception) {
        Log.w(TAG, "$what: ${e.javaClass.simpleName}: ${e.message}")
        ChainResult.Failed(
            when {
                isTransient(e) -> ChainFailure.Network("${e.javaClass.simpleName}: ${e.message}")
                e is SorobanRpcException -> ChainFailure.Rejected("RPC ${e.errorCode}: ${e.message}")
                else -> ChainFailure.Malformed("${e.javaClass.simpleName}: ${e.message}")
            },
        )
    }

    /**
     * Reintenta fallos transitorios de red, con espera 1 s → 2 s. Se mira toda la cadena de causas.
     */
    private suspend fun <T> withNetworkRetry(maxAttempts: Int = 3, block: suspend () -> T): T {
        var attempt = 0
        while (true) {
            try {
                return block()
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                if (!isTransient(e) || attempt >= maxAttempts - 1) throw e
                delay(1_000L shl attempt)
                attempt++
            }
        }
    }

    companion object {
        private const val TAG = "RAIZ"

        /** Cuenta fuente de las simulaciones: la clave pública nula (precedente: `NULL_ACCOUNT` de js-stellar-sdk). */
        const val SIMULATION_SOURCE = "GAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAWHF"
        private const val SIMULATION_BASE_FEE = 100L

        // Los mismos valores que `SorobanClient.sacTransfer` y que el barrido de eventos de v1.
        const val TX_BASE_FEE = 500_000L
        const val TX_TIMEOUT_SEC = 45L
        const val SEND_ATTEMPTS = 3
        const val SEND_RETRY_MS = 2_000L
        const val AWAIT_POLLS = 28
        const val POLL_MS = 2_500L

        /** Lecturas de una transacción que el RPC aún no conoce, antes de darla por pendiente. */
        const val READ_POLLS = 3

        /** Un hash de transacción: 32 bytes en hexadecimal. */
        private val TX_HASH_FORMAT = Regex("[0-9a-fA-F]{64}")
        const val EVENTS_LOOKBACK_LEDGERS = 8_000L
        const val EVENTS_LOOKBACK_FALLBACK = 600L
        const val EVENTS_RETENTION_MARGIN = 200L
        const val EVENTS_MAX_PAGES = 30
        const val EVENTS_PAGE_LIMIT = 100L

        /**
         * Los códigos con los que un servidor JSON-RPC dice que el fallo es suyo: el interno y los que reserva el estándar para
         * cada servidor. `stellar-rpc` contesta -32004 cuando no le cabe otra simulación. Los demás hablan de la petición, y
         * repetirla no sirve.
         */
        private const val INTERNAL_ERROR = -32603
        private val SERVER_ERRORS = -32099..-32000

        /**
         * ¿Es un fallo transitorio de red? Nunca lo es un error de contrato. Sin internet no se resuelve el nombre del servidor, y
         * Ktor lanza entonces [java.nio.channels.UnresolvedAddressException], que no es una `IOException` ni trae mensaje. Y si lo que
         * llega no es JSON, no contestó el RPC, sino lo que tiene delante: así es un 429 o un 503.
         */
        internal fun isTransient(e: Throwable): Boolean {
            val message = e.message.orEmpty().lowercase()
            if ("error(contract" in message || "error(wasm" in message) return false
            return generateSequence(e) { it.cause }.take(8).any { t ->
                val m = t.message.orEmpty().lowercase()
                t is java.io.IOException ||
                    t is java.nio.channels.UnresolvedAddressException ||
                    t is NoTransformationFoundException ||
                    t is SorobanRpcException && (t.errorCode == INTERNAL_ERROR || t.errorCode in SERVER_ERRORS) ||
                    "unable to resolve" in m ||
                    "no address associated" in m ||
                    "failed to connect" in m ||
                    "connection reset" in m ||
                    "eof" in m ||
                    "connect timed out" in m
            }
        }
    }
}

/** Un evento de contrato del XDR a [ContractEvent]. */
internal fun ContractEventXdr.toContractEvent(): ContractEvent {
    val id = this.contractId ?: throw ScParseException("evento sin contrato")
    val v0 = (this.body as? ContractEventBodyXdr.V0)?.value ?: throw ScParseException("evento con un cuerpo desconocido")
    return ContractEvent(StrKey.encodeContract(id.value.value), v0.topics, v0.data)
}

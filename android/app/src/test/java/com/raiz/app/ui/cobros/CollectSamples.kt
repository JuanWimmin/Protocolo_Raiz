package com.raiz.app.ui.cobros

import com.raiz.app.R
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.AttestationLevel
import com.raiz.app.data.pocket.Envelopes
import com.raiz.app.data.pocket.IncomingEnvelope
import com.raiz.app.data.pocket.MerchantStanding
import com.raiz.app.data.pocket.OfflineMoney
import com.raiz.app.data.pocket.OnlineCheck
import com.raiz.app.data.pocket.Pause
import com.raiz.app.data.pocket.Reading
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.data.pocket.Refusal
import com.raiz.app.data.pocket.Sending
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.data.receipts.Cobro
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.pocket.PocketSamples.HOUR
import com.raiz.app.ui.pocket.PocketSamples.OPENED_AT
import com.raiz.app.ui.pocket.PocketSamples.TX_HASH

/** Estados de ejemplo de las pantallas de quien cobra sin señal, con el pago de los vectores del contrato: 12,5 USDC con aporte. */
internal object CollectSamples {
    private const val MINUTE = 60_000L

    /** El 16 de enero de 2027 a las 14:32 en Bogotá, como en la maqueta. */
    const val ACCEPTED_AT = OPENED_AT + 4 * HOUR + 32 * MINUTE

    /** El 18 de enero a las 9:45. */
    const val COLLECT_BY = ACCEPTED_AT + 43 * HOUR + 13 * MINUTE

    private val container = Envelopes.first
    private val collected = Settlement.Collected(TX_HASH, ledger = 6_480_112, contribution = 2_500_000)

    /** Aceptado sin señal, y nada más. */
    val waiting = ReceivedEnvelope(container, ACCEPTED_AT, AttestationLevel.B, COLLECT_BY)

    /** Enviado un minuto después. */
    private val sent = waiting.copy(sending = Sending(ACCEPTED_AT + MINUTE, TX_HASH))

    /** Un pago de cada clase, visto a esta hora. */
    val everyPromise: Map<String, Pair<ReceivedEnvelope, Long>> = mapOf(
        "en camino" to (waiting to ACCEPTED_AT + MINUTE),
        "cobrando" to (sent to ACCEPTED_AT + MINUTE + 5_000),
        "sin respuesta" to (sent to ACCEPTED_AT + 10 * MINUTE),
        "con un problema" to (waiting.copy(problem = RaizErrorCode.RATE_LIMITED) to ACCEPTED_AT + MINUTE),
        "el servicio no puede" to (waiting.copy(problem = RaizErrorCode.OUTCOME_UNKNOWN) to ACCEPTED_AT + MINUTE),
        "sin poder recibir USDC" to (waiting.copy(problem = RaizErrorCode.NO_TRUSTLINE) to ACCEPTED_AT + MINUTE),
        "sin su registro de comercio" to (waiting.copy(problem = RaizErrorCode.MERCHANT_NOT_FOUND) to ACCEPTED_AT + MINUTE),
        "en pausa" to (waiting.copy(problem = RaizErrorCode.RATE_LIMITED, pause = Pause(ACCEPTED_AT, 3 * HOUR)) to ACCEPTED_AT + MINUTE),
        "pasada la hora" to (waiting to COLLECT_BY + MINUTE),
        "cobrado" to (sent.copy(settlement = collected) to ACCEPTED_AT + HOUR),
        "pagado, sin su transacción" to (sent.copy(settlement = Settlement.Paid(lost = false)) to ACCEPTED_AT + HOUR),
        "pagado, y la transacción no aparecerá" to (sent.copy(settlement = Settlement.Paid(lost = true)) to ACCEPTED_AT + 10 * 24 * HOUR),
        "vencido" to (waiting.copy(settlement = Settlement.Void(OnlineCheck.Reason.EXPIRED)) to COLLECT_BY + HOUR),
        "llave usada" to (waiting.copy(settlement = Settlement.Void(OnlineCheck.Reason.USED)) to ACCEPTED_AT + HOUR),
        "firma rechazada" to (waiting.copy(settlement = Settlement.Void(OnlineCheck.Reason.SIGNATURE)) to ACCEPTED_AT + HOUR),
    )

    fun promise(name: String): PromiseUiState = everyPromise.getValue(name).let { (promise, now) -> PromiseUiState(loading = false, promise = promise, nowMillis = now) }

    // ── Recién escaneado ────────────────────────────────────────────────────────────────────

    val offline = IncomingEnvelope(container, AttestationLevel.B, COLLECT_BY, online = false)
    private val online = offline.copy(online = true)

    private fun read(reading: Reading?) = ReceiveState(reading = reading, address = container.envelope.merchant, nowMillis = ACCEPTED_AT)

    private val another = read(Reading.Another(online)).copy(address = V2Fixtures.PAYER, merchantName = "Panadería Ejemplo")

    fun refused(reason: Refusal) = read(Reading.Refused(reason))

    /** Lo que puede salir al escanear, menos los rechazos. */
    val everyReading: Map<String, ReceiveState> = mapOf(
        "comprobando" to read(null),
        "sin poder leer lo guardado" to read(null).copy(blocked = RaizErrorCode.OFFLINE_STORE_UNREADABLE.toUiText()),
        "sin señal" to read(Reading.Mine(offline)),
        "con otro monto en Cobros" to read(Reading.Mine(offline)).copy(expected = 130_000_000),
        "sin poder guardarlo" to read(Reading.Mine(offline)).copy(problem = RaizErrorCode.OFFLINE_NOT_SAVED.toUiText()),
        "con señal" to read(Reading.Mine(online)),
        "con señal y sin nivel" to read(Reading.Mine(online.copy(level = null))),
        "ya aceptado" to read(Reading.Known(waiting)).copy(nowMillis = ACCEPTED_AT + MINUTE),
        "ya cobrado" to read(Reading.Paid(container)),
        "ya cobrado, de otro" to read(Reading.Paid(container)).copy(address = V2Fixtures.PAYER),
        "de otro comercio" to another,
        "de otro, y la red no contesta" to another.copy(problem = UiText.Resource(R.string.collect_help_no_answer)),
        "de otro, y el servicio no puede" to another.copy(problem = UiText.Resource(R.string.collect_problem_service)),
        "cobrado para otro" to another.copy(helped = true, outcome = collected),
        "enviado para otro" to another.copy(helped = true),
        "otro ya lo tenía pagado" to another.copy(helped = true, outcome = Settlement.Paid(lost = false)),
        "de otro, y ya no vale" to another.copy(helped = true, outcome = Settlement.Void(OnlineCheck.Reason.EXPIRED)),
    )

    fun reading(name: String): ReceiveState = everyReading.getValue(name)

    // ── Cobros ──────────────────────────────────────────────────────────────────────────────

    /** Puede comprobar pagos hasta mañana a las 9:40. */
    val emptyInbox = InboxState(
        loading = false,
        standing = MerchantStanding.CONFIRMED,
        checksUntil = ACCEPTED_AT + 19 * HOUR + 8 * MINUTE,
        nowMillis = ACCEPTED_AT + 10 * MINUTE,
    )

    fun inbox(vararg received: ReceivedEnvelope) = emptyInbox.copy(money = OfflineMoney(received = received.toList()))

    /** El mismo pago con otra llave, para tener varios. */
    fun ReceivedEnvelope.withKey(index: Int, amount: Long = 80_000_000) =
        copy(container = container.copy(envelope = container.envelope.copy(keyIndex = index, amount = amount)))

    val collectedPromise: ReceivedEnvelope = everyPromise.getValue("cobrado").first

    /** Uno de cada bloque. */
    val fullInbox = inbox(
        waiting,
        everyPromise.getValue("sin respuesta").first.withKey(1),
        collectedPromise.withKey(2),
        everyPromise.getValue("vencido").first.withKey(3),
    )

    val sale = Cobro(
        id = "1", price = 125_000_000, contribution = 2_500_000, territoryId = V2Fixtures.TERRITORY, territoryName = "La Candelaria",
        txHash = TX_HASH, atMillis = ACCEPTED_AT + HOUR,
    )

    val cobros = CobrosUiState(accountId = V2Fixtures.MERCHANT, loading = false)
    val cobrosWithSale = cobros.copy(ultimosCobros = listOf(sale), cobroCount = 1, totalReceivedStroops = sale.price)
    val cobrosFailed = cobros.copy(error = RaizErrorCode.NETWORK_ERROR.toUiText())
}

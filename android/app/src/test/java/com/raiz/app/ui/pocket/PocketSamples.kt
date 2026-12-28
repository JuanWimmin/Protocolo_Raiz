package com.raiz.app.ui.pocket

import com.raiz.app.data.chain.V2Fixtures.MERCHANT
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.model.MerchantCategory
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.pocket.AttestationLevel
import com.raiz.app.data.pocket.Envelope
import com.raiz.app.data.pocket.Envelopes
import com.raiz.app.data.pocket.OfflineMoney
import com.raiz.app.data.pocket.OnlineCheck
import com.raiz.app.data.pocket.OpeningQuote
import com.raiz.app.data.pocket.PocketFixtures.POCKET
import com.raiz.app.data.pocket.PocketFixtures.terms
import com.raiz.app.data.pocket.PocketStage
import com.raiz.app.data.pocket.SavedPocket
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.data.pocket.Settlement
import com.raiz.app.data.pocket.SignedReceipt

/** Estados de ejemplo de las pantallas de quien paga sin señal, con los datos de los vectores del contrato. */
internal object PocketSamples {
    /** El 16 de enero de 2027 a las 10:00 en Bogotá, como en la maqueta. */
    const val OPENED_AT = 1_800_111_600_000L
    const val HOUR = 60 * 60 * 1_000L
    const val TX_HASH = "4b83c2ffb74af22ed4d1bd6f05bb23ff33e65b8b8a08f40fd4a26ba4fa1d3f82"

    private val first = Envelopes.first

    /** Un pago, de nivel B. */
    val one: SavedPocket = SavedPocket(
        owner = PAYER,
        contract = POCKET,
        terms = terms.copy(publicKeys = terms.publicKeys.take(1)),
        locked = 265_200_000,
        createdAtMillis = OPENED_AT,
        stage = PocketStage.READY,
        receipts = listOf(SignedReceipt(first.receipt.copy(level = AttestationLevel.B), first.operatorKeyId, first.receiptSignature)),
    )

    /** El mismo, si la red no contestó al abrirlo. */
    val doubtful: SavedPocket = one.copy(stage = PocketStage.OPENING, receipts = emptyList())

    /** Cinco pagos. */
    val five: SavedPocket = one.copy(terms = terms, locked = 1_326_000_000, receipts = List(5) { one.receipts.single() })

    /** El que se pagó en la maqueta: 12,5 con aporte, a las 14:32. */
    val waiting: SentEnvelope = sent(0, 125_000_000, contribute = true)
    val collected: SentEnvelope = waiting.copy(settlement = Settlement.Collected(TX_HASH, ledger = 5_010_000, contribution = 2_500_000))

    fun sent(index: Int, amount: Long, contribute: Boolean = true, name: String? = "Panadería Ejemplo") = SentEnvelope(
        owner = PAYER,
        contract = POCKET,
        pocketId = terms.pocketId,
        envelope = Envelope(index, MERCHANT, amount, contribute),
        merchantName = name,
        createdAtMillis = OPENED_AT + 4 * HOUR + 32 * 60_000,
        signature = first.signature,
    )

    /** Un pago de cada estado, menos [SentState.OVERDUE]: a ese llega solo el que está en camino, [threeDaysLater]. */
    val everyState: Map<SentState, SentEnvelope> = mapOf(
        SentState.UNFINISHED to waiting.copy(signature = null),
        SentState.WAITING to waiting,
        SentState.COLLECTED to collected,
        SentState.PAID to waiting.copy(settlement = Settlement.Paid(lost = false)),
        SentState.PAID_LOST to waiting.copy(settlement = Settlement.Paid(lost = true)),
        SentState.EXPIRED to waiting.copy(settlement = Settlement.Void(OnlineCheck.Reason.EXPIRED)),
        SentState.LOST to waiting.copy(signature = null, lost = true),
        SentState.VOID to waiting.copy(settlement = Settlement.Void(OnlineCheck.Reason.USED)),
    )

    /** Esa misma tarde, y cuando ya se puede recuperar lo que sobra. */
    val afternoon = Moment(terms.validUntil - 10_000, OPENED_AT + 5 * HOUR)
    val threeDaysLater = Moment(terms.redeemUntil + 1, OPENED_AT + 73 * HOUR)

    /** Al día siguiente: se acabó el plazo para pagar, y el de cobrar no. */
    val nextDay = Moment(terms.validUntil + 1, OPENED_AT + 24 * HOUR)

    /** También al día siguiente, con el teléfono recién reiniciado: solo se sabe la hora. */
    val rebooted = Moment(millis = nextDay.millis)

    fun pocketState(
        pocket: SavedPocket? = one,
        sent: List<SentEnvelope> = emptyList(),
        left: Int = 1,
        now: Moment = afternoon,
        others: List<SavedPocket> = emptyList(),
    ) = PocketUiState(money = OfflineMoney(listOfNotNull(pocket) + others, sent), left = left, now = now)

    val form = OpenForm(cost = Cost.Known(OpeningQuote(265_200_000, enough = true)), checking = false)
    val newForm = pocketState(pocket = null, left = 0).copy(form = form)

    val payee = Payee(MERCHANT, "Panadería Ejemplo", MerchantCategory.RESTAURANTE, listedAtMillis = OPENED_AT - 20 * 60_000)
    val stranger = Payee(PAYER)

    fun payState(payee: Payee? = this.payee, amount: String = "12.5") = OfflinePayState(
        loading = false,
        pocket = one,
        left = 1,
        now = afternoon,
        merchants = listOf(this.payee, Payee(PAYER, "Café Prueba", MerchantCategory.CAFE, listedAtMillis = OPENED_AT)),
        payee = payee,
        amountInput = amount,
    )

    /** El bolsillo después de cobrarse [collected]: 13,77 siguen separados. */
    val oneAfter: SavedPocket = one.copy(locked = 137_700_000)

    fun envelopeState(payment: SentEnvelope, now: Moment = afternoon): EnvelopeUiState {
        val pocket = if (payment.settlement is Settlement.Collected) oneAfter else one
        return EnvelopeUiState(
            loading = false,
            payment = payment,
            pocket = pocket,
            content = pocket.container(payment)?.encode(),
            leftover = OfflineMoney(listOf(pocket), listOf(payment)).leftover(pocket),
            now = now,
        )
    }

    val failed: Cost = Cost.Failed(RaizErrorCode.NETWORK_ERROR)
}

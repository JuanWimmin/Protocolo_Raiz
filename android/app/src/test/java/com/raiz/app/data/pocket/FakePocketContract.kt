package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.ContractCall
import com.raiz.app.data.chain.ContractEvent
import com.raiz.app.data.chain.EventSweep
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeContractInvoker.Companion.contractError
import com.raiz.app.data.chain.FakeSmartAccountCaller
import com.raiz.app.data.chain.PocketTerms
import com.raiz.app.data.chain.ScRead
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.SmartAccountSubmission
import com.raiz.app.data.chain.SubmittedCall
import com.raiz.app.data.chain.TxOutcome
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.pocket.PocketFixtures.POCKET
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64

/**
 * El contrato `pocket` detrás de la puerta de mentira: guarda lo que se le abre y con eso contesta, para que lo que pasa en una
 * llamada se vea en la siguiente. Cómo contesta el de verdad está en sus vectores (`PocketClientTest`).
 */
class FakePocketContract(private val chain: FakeContractInvoker) {
    class Entry(val payer: String, val terms: PocketTerms, var remaining: Long) {
        /** Lo cobrado: la transacción y el evento de cada llave. */
        val paid = mutableMapOf<Int, Pair<String, ContractEvent>>()

        /** Y el sobre que pagó cada una. */
        val settled = mutableMapOf<Int, Envelope>()
        var refunded = false
    }

    val entries = linkedMapOf<String, Entry>()

    /** El saldo de quien abre. */
    var balance = Long.MAX_VALUE

    /** Lo que cobran de aporte el contrato y el Pool, en puntos básicos. */
    var bps = 200L

    /** La transacción entra, y la respuesta se pierde. */
    var silent = false

    /** La transacción no llega a entrar, y tampoco se sabe. */
    var lost = false

    /** Lo que pasa justo después de abrirse un bolsillo. */
    var onOpen: () -> Unit = {}

    init {
        chain.onLatestLedger = { ChainResult.Ok(chain.ledger) }
        chain.onSimulate("open") { call -> open(call, keep = false) }
        chain.onSubmit("open") { call, _ -> sent { open(call, keep = true) } }
        chain.onSimulate("status") { call -> entry(call)?.let { ChainResult.Ok(status(it)) } ?: error(601) }
        chain.onSubmit("refund") { call, _ -> sent { refund(call) } }
        chain.onSimulate("redeem") { call -> quoted(call) }
        chain.onSubmit("redeem") { call, _ -> redeemed(call) }
        chain.onEntry = { _, key -> ChainResult.Ok(entries[pocketIdOf(key)]?.let(::record)) }
        chain.onTransaction = { hash ->
            val paid = entries.values.flatMap { it.paid.values }.find { it.first == hash }
            ChainResult.Ok(
                if (paid != null) TxOutcome.Confirmed(SubmittedCall(ScWrite.i128(0), listOf(paid.second)), hash, chain.ledger)
                else sentByKit[hash]?.let { TxOutcome.Confirmed(SubmittedCall(it, emptyList()), hash, chain.ledger) } ?: TxOutcome.Pending(hash),
            )
        }
        chain.onEvents = { query ->
            val all = entries.values.flatMap { it.paid.values }.filter { (_, event) ->
                event.topics.zip(query.topics).all { (a, b) -> b == null || V2Fixtures.same(a, b) }
            }
            ChainResult.Ok(EventSweep(all.map { (hash, event) -> Envelopes.onLedger(event, hash, chain.ledger) }, chain.ledger, complete = true))
        }
    }

    private val sentByKit = mutableMapOf<String, SCValXdr>()

    /** La misma red, por el camino de una wallet passkey. */
    fun answer(kit: FakeSmartAccountCaller) {
        kit.answer = { call ->
            when (val done = if (call.function == "open") open(call, keep = !lost) else refund(call)) {
                is ChainResult.Failed -> SmartAccountSubmission.Failed(done.failure)
                is ChainResult.Ok -> when {
                    silent || lost -> SmartAccountSubmission.Unknown("se cortó")
                    else -> SmartAccountSubmission.Applied(hash(), chain.ledger).also { sentByKit[it.txHash] = done.value }
                }
            }
        }
    }

    /** [container] se cobra. Lo manda otro, y la app lo tiene que averiguar. */
    fun collect(container: EnvelopeContainer, contribution: Long = contributionOf(container.envelope)): String =
        collect(container.pocketId, container.envelope, contribution)

    private fun collect(pocketId: String, envelope: Envelope, contribution: Long): String {
        val entry = entries.getValue(pocketId)
        val hash = hash()
        entry.paid[envelope.keyIndex] = hash to event(pocketId, envelope, contribution)
        entry.settled[envelope.keyIndex] = envelope
        entry.remaining -= envelope.amount + contribution
        return hash
    }

    /** Por qué no lo cobraría, con los motivos del contrato y en su orden. `null` si lo cobra. */
    private fun refusal(pocketId: String, envelope: Envelope, signature: String): Int? {
        val entry = entries[pocketId] ?: return 601
        val key = entry.terms.publicKeys.getOrNull(envelope.keyIndex)
        return when {
            chain.ledger > entry.terms.redeemUntil -> 610
            envelope.amount <= 0 -> 604
            envelope.amount > entry.terms.cap -> 609
            key == null -> 607
            envelope.keyIndex in entry.paid || entry.refunded -> 608
            !EnvelopeSignature.verify(key, envelope.message(PocketRef(PocketFixtures.deployment.networkPassphrase, POCKET, pocketId)), signature) -> 0
            envelope.merchant !in merchants -> 104
            envelope.merchant in withoutUsdc -> 13
            else -> null
        }
    }

    /** Cobra como el contrato. Devuelve el aporte y la transacción, o el número del error. */
    fun redeem(pocketId: String, envelope: Envelope, signature: String): Redeemed {
        refusal(pocketId, envelope, signature)?.let { return Redeemed.No(it) }
        val contribution = contributionOf(envelope)
        return Redeemed.Yes(contribution, collect(pocketId, envelope, contribution))
    }

    sealed interface Redeemed {
        data class Yes(val contribution: Long, val txHash: String) : Redeemed

        /** Con 0, la firma no vale: eso lo dice la red, y no el contrato. */
        data class No(val number: Int) : Redeemed
    }

    /** Los comercios que conoce el Pool. */
    val merchants = mutableSetOf(V2Fixtures.MERCHANT)

    /** Los que no han activado el USDC del fondo. */
    val withoutUsdc = mutableSetOf<String>()

    private class Collecting(val pocketId: String, val envelope: Envelope, val signature: String)

    private fun collecting(call: ContractCall): Collecting {
        val args = call.args.associate { it.name to it.value }
        val envelope = Envelope(
            keyIndex = ScRead.u32(args.getValue("key_index"), "key_index").toInt(),
            merchant = ScRead.address(args.getValue("merchant"), "merchant"),
            amount = ScRead.amount(args.getValue("amount"), "amount"),
            contribute = ScRead.bool(args.getValue("contribute"), "contribute"),
        )
        return Collecting(ScRead.bytes32(args.getValue("pocket_id"), "pocket_id"), envelope, ScRead.bytes(args.getValue("signature"), 64, "signature"))
    }

    private fun refused(number: Int): ChainResult.Failed = when (number) {
        0 -> ChainResult.Failed(ChainFailure.Host("crypto", "la firma no vale"))
        13 -> ChainResult.Failed(contractError(13, V2Fixtures.ASSET))
        104 -> ChainResult.Failed(contractError(104, V2Fixtures.POOL))
        else -> error(number.toLong())
    }

    private fun quoted(call: ContractCall): ChainResult<SCValXdr> = with(collecting(call)) {
        refusal(pocketId, envelope, signature)?.let(::refused) ?: ChainResult.Ok(ScWrite.i128(contributionOf(envelope)))
    }

    private fun redeemed(call: ContractCall): ChainResult<TxOutcome<SubmittedCall>> {
        if (lost) return ChainResult.Ok(TxOutcome.Pending(hash()))
        val asked = collecting(call)
        val pocketId = asked.pocketId
        val envelope = asked.envelope
        return when (val done = redeem(pocketId, envelope, asked.signature)) {
            is Redeemed.No -> refused(done.number)
            is Redeemed.Yes -> {
                val event = entries.getValue(pocketId).paid.getValue(envelope.keyIndex).second
                if (silent) ChainResult.Ok(TxOutcome.Pending(done.txHash))
                else ChainResult.Ok(TxOutcome.Confirmed(SubmittedCall(ScWrite.i128(done.contribution), listOf(event)), done.txHash, chain.ledger))
            }
        }
    }

    private fun contributionOf(envelope: Envelope) = if (envelope.contribute) envelope.amount * bps / 10_000 else 0

    private fun hash() = "%064x".format(++hashes)

    private var hashes = 0xabcL

    private fun open(call: ContractCall, keep: Boolean): ChainResult<SCValXdr> {
        val (payer, terms) = opening(call)
        if (terms.pocketId in entries) return error(602)
        val locked = terms.publicKeys.size * (terms.cap + terms.cap * bps / 10_000)
        if (chain.ledger > terms.validUntil) return error(605)
        if (locked > balance) return ChainResult.Failed(contractError(10, V2Fixtures.ASSET))
        if (keep) {
            entries[terms.pocketId] = Entry(payer, terms, locked)
            if (balance != Long.MAX_VALUE) balance -= locked
            onOpen()
        }
        return ChainResult.Ok(ScWrite.i128(locked))
    }

    private fun refund(call: ContractCall): ChainResult<SCValXdr> {
        val entry = entry(call) ?: return error(601)
        if (entry.refunded) return error(612)
        if (chain.ledger <= entry.terms.redeemUntil) return error(611)
        val back = entry.remaining
        entry.refunded = true
        entry.remaining = 0
        if (balance != Long.MAX_VALUE) balance += back
        return ChainResult.Ok(ScWrite.i128(back))
    }

    private fun sent(apply: () -> ChainResult<SCValXdr>): ChainResult<TxOutcome<SubmittedCall>> {
        if (lost) return ChainResult.Ok(TxOutcome.Pending(hash()))
        return when (val done = apply()) {
            is ChainResult.Failed -> done
            is ChainResult.Ok ->
                ChainResult.Ok(if (silent) TxOutcome.Pending(hash()) else TxOutcome.Confirmed(SubmittedCall(done.value, emptyList()), hash(), chain.ledger))
        }
    }

    private fun opening(call: ContractCall): Pair<String, PocketTerms> {
        val args = call.args.associate { it.name to it.value }
        fun arg(name: String) = args.getValue(name)
        val terms = PocketTerms(
            pocketId = ScRead.bytes32(arg("pocket_id"), "pocket_id"),
            publicKeys = ScRead.vec(arg("public_keys"), "public_keys").map { ScRead.bytes(it, 65, "public_key") },
            cap = ScRead.amount(arg("cap"), "cap"),
            validUntil = ScRead.u32(arg("valid_until"), "valid_until"),
            redeemUntil = ScRead.u32(arg("redeem_until"), "redeem_until"),
            attestationHash = ScRead.bytes32(arg("attestation_hash"), "attestation_hash"),
        )
        return ScRead.address(arg("payer"), "payer") to terms
    }

    private fun entry(call: ContractCall): Entry? = entries[ScRead.bytes32(call.args.single().value, "pocket_id")]

    private fun pocketIdOf(key: SCValXdr) = ScRead.bytes32(ScRead.vec(key, "clave")[1], "clave")

    /** Del registro, la app solo lee quién lo abrió. */
    private fun record(entry: Entry) = V2Fixtures.structValue(mapOf("payer" to ScWrite.address(entry.payer)))

    private fun status(entry: Entry): SCValXdr {
        val keys = entry.terms.publicKeys.mapIndexed { index, key ->
            val event = entry.paid[index]?.second
            val state = when {
                event != null -> listOf(ScWrite.symbol("Redeemed"), ScRead.map(event.data, "evento").getValue("digest"))
                entry.refunded -> listOf(ScWrite.symbol("Refunded"))
                else -> listOf(ScWrite.symbol("Unused"))
            }
            V2Fixtures.structValue(mapOf("public_key" to ScWrite.bytes(key, 65), "state" to Scv.toVec(state)))
        }
        return V2Fixtures.structValue(
            mapOf(
                "asset" to ScWrite.address(V2Fixtures.ASSET),
                "attestation_hash" to ScWrite.bytes32(entry.terms.attestationHash),
                "cap" to ScWrite.i128(entry.terms.cap),
                "keys" to Scv.toVec(keys),
                "redeem_until" to ScWrite.u32(entry.terms.redeemUntil),
                "remaining" to ScWrite.i128(entry.remaining),
                "state" to Scv.toVec(listOf(ScWrite.symbol(if (entry.refunded) "Refunded" else "Open"))),
                "valid_until" to ScWrite.u32(entry.terms.validUntil),
            ),
        )
    }

    /** El evento con que el contrato cuenta un cobro. */
    private fun event(pocketId: String, envelope: Envelope, contribution: Long) = ContractEvent(
        POCKET,
        listOf(ScWrite.symbol("pocket_redeemed"), ScWrite.bytes32(pocketId), ScWrite.address(envelope.merchant)),
        V2Fixtures.structValue(
            mapOf(
                "amount" to ScWrite.i128(envelope.amount),
                "contribution" to ScWrite.i128(contribution),
                "digest" to ScWrite.bytes32(envelope.digest(PocketRef(PocketFixtures.deployment.networkPassphrase, POCKET, pocketId))),
                "key_index" to ScWrite.u32(envelope.keyIndex.toLong()),
            ),
        ),
    )

    private fun error(number: Long) = ChainResult.Failed(contractError(number, POCKET))
}

/** Los argumentos de una llamada, para compararla con otra. */
fun ContractCall.text(): String = "$contractId.$function(" + args.joinToString { "${it.name}=${it.value.toXdrBase64()}" } + ")"

package com.raiz.app.data.pocket

import com.raiz.app.data.chain.ContractEvent
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.LedgerEvent
import com.raiz.app.data.chain.ScRead
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.TxSigner
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.log.AppLog
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.PocketFixtures.POCKET
import com.raiz.app.data.pocket.PocketFixtures.POCKET_ID
import com.raiz.app.data.pocket.PocketFixtures.statusAfter
import com.raiz.app.data.pocket.PocketFixtures.terms
import com.raiz.app.data.pocket.PocketFixtures.text
import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import java.io.IOException

/** El disco del teléfono. Lo que hay en [entries] es lo que queda si la app se cierra ahora. */
class FakePocketStorage(val entries: MutableMap<String, String> = mutableMapOf()) : PocketStorage {
    /** El disco no confirma los guardados. */
    var full = false
    var unreadable = false

    /** Lo que pasa justo después de escribir. */
    var onWrite: () -> Unit = {}

    override fun readAll(): Map<String, String> =
        if (unreadable) throw PocketStorage.Unreadable(IOException("cifrado roto")) else entries.toMap()

    override fun write(key: String, text: String?): Boolean {
        if (full) return false
        if (text == null) entries -= key else entries[key] = text
        onWrite()
        return true
    }
}

class FakePhoneClock(var now: Long = 1_800_000_000_000L, var elapsed: Long = 5_000_000L, var boots: Int? = 7) : PhoneClock {
    override fun nowMillis(): Long = now
    override fun elapsedMillis(): Long = elapsed
    override fun bootCount(): Int? = boots
}

class FakeLedgerMarkStorage(var mark: LedgerMark? = null) : LedgerMarkStorage {
    override fun read(): LedgerMark? = mark
    override fun write(mark: LedgerMark) {
        this.mark = mark
    }
}

class FakeSettleScheduler : SettleScheduler {
    val asked = mutableListOf<String>()
    override fun schedule() {
        asked += "schedule"
    }

    override fun ensure() {
        asked += "ensure"
    }
}

/** Cuentas nuevas de mentira: cada vez, una distinta. Con [isUp] apagado, Friendbot no contesta. */
class FakeOneUseAccounts(var isUp: Boolean = true, private val hasSignal: () -> Boolean = { true }) : OneUseAccounts {
    /** Cuántas se pidieron, con las que no llegaron. */
    var asked = 0
        private set

    val created = mutableListOf<String>()

    /** Lo que pasa con cada una antes de que esté lista. */
    var before: suspend () -> Unit = {}

    override suspend fun create(): RaizResult<TxSigner> {
        asked++
        before()
        if (!isUp || !hasSignal()) return RaizResult.Error(RaizErrorCode.NETWORK_ERROR, "sin Friendbot")
        val account = StrKey.encodeEd25519PublicKey(ByteArray(32) { asked.toByte() })
        created += account
        return RaizResult.Success(FakeSigner(account))
    }
}

class MemoryLog : AppLog {
    val lines = mutableListOf<String>()
    override fun i(message: String) { lines += message }
    override fun w(message: String) { lines += message }
    override fun e(message: String) { lines += message }
}

/** Los sobres de los vectores, y cómo se ven en la red. */
object Envelopes {
    /** 12,5 con aporte y la llave 0: el que se cobra en `contract-v1.json`. */
    val first = container("account_with_contribution")

    /** El monto más pequeño, sin aporte y con la llave 1. Para el mismo comercio. */
    val second = container("smallest_amount_without_contribution")

    /** Con la llave 2, para un comercio que es una wallet passkey (`C…`). */
    val passkeyMerchant = container("contract_at_the_cap")

    fun container(name: String): EnvelopeContainer =
        checkNotNull(EnvelopeContainer.decode(PocketFixtures.valid(name).text("container"))) { name }

    fun digest(container: EnvelopeContainer): String =
        container.envelope.digest(PocketRef(PocketFixtures.deployment.networkPassphrase, POCKET, POCKET_ID))

    /** El bolsillo en la red cuando ya se cobraron [paid]. */
    fun status(vararg paid: EnvelopeContainer): SCValXdr {
        val digests = paid.associate { it.envelope.keyIndex to digest(it) }
        val keys = terms.publicKeys.mapIndexed { index, key ->
            val state = digests[index]?.let { listOf(ScWrite.symbol("Redeemed"), ScWrite.bytes32(it)) } ?: listOf(ScWrite.symbol("Unused"))
            V2Fixtures.structValue(mapOf("public_key" to ScWrite.bytes(key, 65), "state" to Scv.toVec(state)))
        }
        return V2Fixtures.structValue(ScRead.map(statusAfter("open"), "status") + ("keys" to Scv.toVec(keys)))
    }

    /** El evento con que `pocket` cuenta ese cobro. */
    fun event(container: EnvelopeContainer, contribution: Long): ContractEvent = ContractEvent(
        POCKET,
        listOf(ScWrite.symbol("pocket_redeemed"), ScWrite.bytes32(POCKET_ID), ScWrite.address(container.envelope.merchant)),
        V2Fixtures.structValue(
            mapOf(
                "amount" to ScWrite.i128(container.envelope.amount),
                "contribution" to ScWrite.i128(contribution),
                "digest" to ScWrite.bytes32(digest(container)),
                "key_index" to ScWrite.u32(container.envelope.keyIndex.toLong()),
            ),
        ),
    )

    fun onLedger(event: ContractEvent, txHash: String, ledger: Long) =
        LedgerEvent(event, "id-$txHash", txHash, ledger, "2026-12-27T00:00:00Z")
}

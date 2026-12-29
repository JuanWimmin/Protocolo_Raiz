package com.raiz.app.privacy

import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.hexToBytes
import com.raiz.app.data.pocket.EnvelopeContainer
import com.raiz.app.data.pocket.MerchantPhone
import com.raiz.app.data.pocket.PayerWorld
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import com.raiz.app.data.pocket.Reading
import com.raiz.app.data.pocket.text
import com.raiz.app.data.wallet.WalletSigner
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.xdr.toXdrBase64
import java.util.Base64
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lo que sale del teléfono de quien paga sin señal, y del que cobra: el QR, las peticiones al relayer y las llamadas a la red.
 *
 * El nombre de quien paga no puede salir, porque la app no lo pide ni lo guarda. El QR lleva sus campos y nada más, y los de cada
 * petición los fija `DeviceIdentifiersTest`. El nombre del comercio sí está en el teléfono, y tampoco sale.
 *
 * No cubre lo que se ve por diseño. Abrir el bolsillo y pedir lo que sobra son operaciones públicas de la cuenta, y con el
 * `pocket_id` de un QR cualquiera puede buscar en la red quién lo abrió. Tampoco los certificados de un teléfono de verdad, que le
 * dicen al relayer la versión de Android y la compilación.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EnvelopePrivacyTest {
    private val world = PayerWorld()
    private val shop = MerchantPhone(world)
    private val helper = MerchantPhone(world, WalletSigner.Account(FakeSigner(V2Fixtures.OTHER_MERCHANT)))

    @Test
    fun `con passkey, el QR y lo que se envia llevan pocket_id y no la cuenta ni el nombre`() = nothingTells(world.passkey)

    @Test
    fun `con frase semilla, el QR y lo que se envia llevan pocket_id y no la cuenta ni el nombre`() = nothingTells(world.seed)

    /** [TM-PKT-229] */
    private fun nothingTells(wallet: WalletSigner) = runTest {
        val account = Trace(wallet.address, Address(wallet.address).getBytes())
        val merchantName = Trace("Café")
        world.ready(count = 4, wallet)
        val opening = said()
        assertTrue("el detector ve la cuenta donde sí va: al abrir", opening.any(account::isIn))

        world.chain.records.clear()
        shop.connect()
        // Uno lo cobra el comercio, otro se lo cobra alguien, el tercero lo cobra su teléfono sin el relayer, y el cuarto no lo cobra nadie.
        val pocket = world.saved().pockets.single()
        val containers = List(4) { world.pay(pocket).second }
        suspend fun collect(container: EnvelopeContainer) {
            ok(shop.app.settler.accept((shop.scan(container) as Reading.Mine).envelope.container))
            shop.app.settler.settleAll()
        }
        collect(containers[0])
        ok(helper.app.settler.settleForAnother((helper.scan(containers[1]) as Reading.Another).envelope.container))
        world.relayerIsUp = false
        collect(containers[2])
        world.relayerIsUp = true
        val senders = world.chain.records.filterIsInstance<FakeContractInvoker.Submitted>().map { it.signer }
        assertEquals("paga una cuenta que no es de nadie", shop.accounts.created to 1, senders to senders.size)
        val watching = launch { world.app.sync.follow(flowOf(true)) }
        runCurrent()
        watching.cancel()

        val pocketId = Trace(pocket.terms.pocketId, pocket.terms.pocketId.hexToBytes())
        val merchant = Trace(V2Fixtures.MERCHANT, Address(V2Fixtures.MERCHANT).getBytes())
        val qrs = containers.map { it.encode() }
        // Con señal, la app pregunta si la cuenta abierta es de un comercio. Esa llamada no nombra el bolsillo.
        val (question, network) = said().partition(account::isIn)
        assertTrue("$question", question.isNotEmpty() && question.all { it.startsWith("${V2Fixtures.POOL}.get_merchant(") })
        assertEquals("ni de qué bolsillo es", emptyList<String>(), question.filter(pocketId::isIn))
        for ((what, texts) in mapOf("el QR" to qrs, "lo que va al relayer" to world.requests, "lo demás que va a la red" to network)) {
            for (trace in listOf(pocketId, merchant)) assertTrue("$what lleva ${trace.text}", texts.any(trace::isIn))
            for (trace in listOf(account, merchantName)) assertEquals("$what no lleva ${trace.text}", emptyList<String>(), texts.filter(trace::isIn))
        }
        assertEquals("en el QR no cabe nada más", setOf(445), qrs.map { it.length }.toSet())
        val disk = world.disk.entries.values
        assertTrue("los dos están en el teléfono", disk.any(account::isIn) && disk.any(merchantName::isIn))
    }

    /** Todo lo que se le ha dicho a la red, en texto. */
    private fun said(): List<String> = world.chain.records.map { record ->
        when (record) {
            is FakeContractInvoker.Simulated -> record.call.text()
            is FakeContractInvoker.Submitted -> "${record.signer} ${record.call.text()}"
            is FakeContractInvoker.Refused -> "${record.signer} ${record.call.text()}"
            is FakeContractInvoker.EventsRead -> "${record.query.contractId} ${record.query.topics.map { it?.toXdrBase64() }}"
            is FakeContractInvoker.TransactionRead -> record.txHash
            FakeContractInvoker.LedgerRead -> ""
            is FakeContractInvoker.EntryRead -> "${record.contractId} ${record.key.toXdrBase64()}"
        }
    }

    /** Algo que se busca: escrito, en hexadecimal, o dentro de lo que vaya en base64. */
    private class Trace(val text: String, private val bytes: ByteArray = text.toByteArray()) {
        private val hex = bytes.joinToString("") { "%02x".format(it) }

        fun isIn(said: String): Boolean = text in said || hex in said.lowercase() ||
            BASE64.findAll(said).any { PrivacyProbe.contains(Base64.getDecoder().decode(it.value.whole()), bytes) }

        /** En el alfabeto de siempre y sin lo que sobre al final. */
        private fun String.whole() = replace('-', '+').replace('_', '/').let { it.take(it.length - if (it.length % 4 == 1) 1 else 0) }
    }

    private companion object {
        val BASE64 = Regex("[A-Za-z0-9+/_-]{8,}")
    }
}

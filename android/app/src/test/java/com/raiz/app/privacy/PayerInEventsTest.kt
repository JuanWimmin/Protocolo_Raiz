package com.raiz.app.privacy

import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.arr
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.chain.V2Fixtures.str
import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.xdr.toXdrBase64
import java.util.Base64
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Frontera de privacidad (3), plan 9.4: los eventos de los contratos de RAÍZ en los vectores
 * (`raiz-v2/vectors/`, copia de `contracts/vectors/`) no contienen la dirección del pagador. Cada
 * evento se mira de tres maneras: las direcciones de sus temas y sus datos decodificados, los 32
 * bytes crudos del pagador dentro de su XDR y la dirección escrita en cualquier texto del evento.
 *
 * Lo que no cubre, porque lleva al pagador por diseño (plan, línea 1229, "el pago no es privado"):
 * - el sobre de la transacción, cuya invocación `pay_merchant` lleva `payer` como argumento y cuya
 *   autorización firma el pagador;
 * - los eventos del token (`transfer` del SAC), que llevan al pagador como origen.
 * Tampoco cubre los contratos desplegados: mira los vectores que generan los tests de los contratos.
 */
class PayerInEventsTest {

    private val events = V2Fixtures.json("vectors/events.json")
    private val payments = V2Fixtures.json("vectors/payment_v2.json")
    private val payer = V2Fixtures.PAYER
    private val raizContracts = setOf(V2Fixtures.POOL, V2Fixtures.GOVERNANCE, V2Fixtures.TREASURY, V2Fixtures.REWARDS, V2Fixtures.YIELD_ADAPTER)

    /** Un evento de los vectores: de dónde sale, su contrato, y sus temas y datos en XDR. */
    private class VectorEvent(val label: String, val json: JsonObject, val contractId: String, val xdr: List<String>)

    private fun vectorEvent(label: String, event: JsonObject) = VectorEvent(
        label = label,
        json = event,
        contractId = event.getValue("contract_id").str(),
        xdr = event.arr("topics").map { it.jsonObject.getValue("xdr").str() } + event.obj("data").getValue("xdr").str(),
    )

    /** Todos los eventos de los vectores: los de `events.json` y el de cada caso de `payment_v2.json`. */
    private val all: List<VectorEvent> =
        events.arr("events").map { it.jsonObject }.map { entry -> vectorEvent("events.json ${entry.obj("event").getValue("name").str()}", entry.obj("event")) } +
            payments.arr("cases").map { it.jsonObject }.map { case -> vectorEvent("payment_v2.json ${case.getValue("name").str()}", case.obj("event")) }

    /** Dónde aparece [address] en [event]: direcciones decodificadas, bytes crudos o texto. */
    private fun mentions(event: VectorEvent, address: String): List<String> {
        val raw = Address(address).getBytes()
        val found = mutableListOf<String>()
        for (xdr in event.xdr) {
            val value = V2Fixtures.scVal(xdr)
            if (address in PrivacyProbe.addresses(value)) found += "dirección en $xdr"
            if (PrivacyProbe.texts(value).any { address in it }) found += "texto en $xdr"
            if (PrivacyProbe.contains(Base64.getDecoder().decode(xdr), raw)) found += "bytes en $xdr"
        }
        if (address in event.json.toString()) found += "texto del vector"
        return found
    }

    @Test
    fun losEventosDeRaizNoLlevanAlPagador() {
        val raiz = all.filter { it.contractId in raizContracts }
        // Que el filtro no deje el test en vacío: los cinco contratos tienen eventos en los vectores.
        assertEquals(raizContracts, raiz.map { it.contractId }.toSet())
        assertTrue("el pagador de los vectores es un C… de 32 bytes", payer.startsWith("C") && Address(payer).getBytes().size == 32)
        for (event in raiz) {
            assertEquals(event.label, emptyList<String>(), mentions(event, payer))
        }
    }

    @Test
    fun elDetectorVeAlPagadorDondeSiEsta() {
        // En la invocación de `pay_merchant`, el pagador va como argumento: ahí lo encuentra.
        for (case in payments.arr("cases").map { it.jsonObject }) {
            val invocation = case.obj("invocation")
            val args = invocation.arr("args").map { it.jsonObject }
            val asEvent = VectorEvent("invocación ${case.getValue("name").str()}", invocation, invocation.getValue("contract_id").str(), args.map { it.getValue("xdr").str() })
            assertTrue(asEvent.label, mentions(asEvent, payer).isNotEmpty())
        }
        // El comercio sí va en los eventos de pago y de registro: las tres búsquedas lo ven.
        val merchantEvents = all.filter { it.json.getValue("name").str() in setOf("payment_v2", "merchant_registered") }
        assertTrue(merchantEvents.isNotEmpty())
        for (event in merchantEvents) {
            assertTrue(event.label, mentions(event, V2Fixtures.MERCHANT).any { it.startsWith("dirección") })
            assertTrue(event.label, mentions(event, V2Fixtures.MERCHANT).any { it.startsWith("bytes") })
        }
        // Y un evento al que se le añade el pagador como tema deja de pasar.
        val payment = all.first { it.json.getValue("name").str() == "payment_v2" }
        val payerTopic = JsonObject(mapOf("xdr" to JsonPrimitive(Address(payer).toSCVal().toXdrBase64())))
        val tampered = JsonObject(payment.json + ("topics" to JsonArray(payment.json.arr("topics") + payerTopic)))
        assertFalse(mentions(vectorEvent("alterado", tampered), payer).isEmpty())
    }
}

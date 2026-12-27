package com.raiz.app.data.pocket

import com.raiz.app.data.chain.V2Fixtures.arr
import com.raiz.app.data.chain.V2Fixtures.obj
import com.raiz.app.data.chain.V2Fixtures.str
import com.raiz.app.data.chain.hexToBytes
import com.raiz.app.data.chain.toHex
import com.soneso.stellar.sdk.KeyPair
import com.soneso.stellar.sdk.StrKey
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Los formatos del pago diferido contra `contracts/vectors/pocket/envelope-v1.json`: los mismos vectores que
 * genera Node y que pasa el contrato. Se leen del repositorio, sin copia.
 *
 * Dos cosas del archivo no se miran aquí. El aporte (`contribution`), porque la app no lo calcula: se lo
 * pregunta al contrato. Y los límites que solo hace cumplir el contrato.
 */
class PocketVectorsTest {

    private val fixture: JsonObject =
        Json.parseToJsonElement(File("../../contracts/vectors/pocket/envelope-v1.json").readText()).jsonObject
    private val pocket = fixture.obj("pocket")
    private val ref = PocketRef(pocket.text("networkPassphrase"), pocket.text("contract"), pocket.text("pocketId"))
    private val publicKeys = pocket.arr("publicKeys").map { it.str() }
    private val valid = fixture.obj("envelopes").vectors("valid")
    private val invalid = fixture.obj("envelopes").vectors("invalid")

    private fun JsonObject.text(key: String): String = getValue(key).str()
    private fun JsonObject.number(key: String): Long = text(key).toLong()

    /** Nunca vacía: un bucle sin vueltas no prueba nada. */
    private fun JsonObject.vectors(key: String): List<JsonObject> =
        arr(key).map { it.jsonObject }.also { check(it.isNotEmpty()) { "no hay vectores en $key" } }

    private fun envelope(vector: JsonObject) = Envelope(
        keyIndex = vector.number("keyIndex").toInt(),
        merchant = vector.text("merchant"),
        amount = vector.number("amount"),
        contribute = vector.text("contribute").toBooleanStrict(),
    )

    private fun receipt(vector: JsonObject) = Receipt(
        publicKey = publicKeys[vector.number("keyIndex").toInt()],
        cap = pocket.number("cap"),
        validUntil = pocket.number("validUntil"),
        redeemUntil = pocket.number("redeemUntil"),
        level = AttestationLevel.valueOf(vector.obj("receipt").text("level")),
        observedLedger = vector.obj("receipt").number("observedLedger"),
    )

    private fun reader(merchant: String, operatorKeys: List<String> = listOf(fixture.text("operatorKey"))) =
        OfflineReader(ref.networkPassphrase, ref.contract, pocket.text("asset"), merchant, operatorKeys)

    /** [TM-PKT-19] El mensaje de cada sobre, byte a byte, y su firma: vale la buena y no vale ninguna de las malas. */
    @Test
    fun envelope_fixture_v1_matches() {
        for (vector in valid) {
            val name = vector.text("name")
            val envelope = envelope(vector)
            val message = envelope.message(ref)
            assertEquals(name, vector.text("message"), message.toHex())
            assertEquals(name, vector.text("digest"), envelope.digest(ref))
            assertEquals(name, vector.text("signature"), EnvelopeSignature.fromDer(vector.text("signatureDer").hexToBytes()))
            assertTrue(name, EnvelopeSignature.verify(publicKeys[envelope.keyIndex], message, vector.text("signature")))
        }
        for (vector in invalid) {
            val name = vector.text("name")
            val envelope = envelope(vector)
            val message = envelope.message(ref)
            assertEquals(name, vector.text("message"), message.toHex())
            assertFalse(name, EnvelopeSignature.verify(publicKeys[envelope.keyIndex], message, vector.text("signature")))
        }
    }

    /** Sin esto, un sobre malo podría fallar por otra cosa: su firma es buena, pero de otro mensaje o de otra llave. */
    @Test
    fun `la firma de un sobre malo es buena para lo que de verdad se firmo`() {
        val signed = invalid.filter { it["signed"] != JsonNull }
        assertTrue(signed.isNotEmpty())
        for (vector in signed) {
            val key = publicKeys[vector.obj("signed").number("keyIndex").toInt()]
            val message = vector.obj("signed").text("message").hexToBytes()
            assertTrue(vector.text("name"), EnvelopeSignature.verify(key, message, vector.text("signature")))
        }
    }

    @Test
    fun `el recibo son los bytes que firmo el operador`() = runTest {
        for (vector in valid) {
            val statement = receipt(vector).statement(ref, pocket.text("asset"), vector.number("keyIndex").toInt())
            assertEquals(vector.text("name"), vector.obj("receipt").text("statement"), statement.toHex())
            val signature = vector.obj("receipt").text("signature").hexToBytes()
            assertTrue(vector.text("name"), KeyPair.fromAccountId(fixture.text("operatorKey")).verify(statement, signature))
        }
    }

    @Test
    fun `cada sobre bueno da su QR, y su comercio lo lee y lo acepta`() = runTest {
        for (vector in valid) {
            val container = EnvelopeContainer(
                contract = ref.contract,
                pocketId = ref.pocketId,
                envelope = envelope(vector),
                signature = vector.text("signature"),
                receipt = receipt(vector),
                operatorKeyId = OfflineReader.keyId(fixture.text("operatorKey")),
                receiptSignature = vector.obj("receipt").text("signature"),
            )
            assertEquals(vector.text("name"), vector.text("container"), container.encode())
            assertEquals(
                vector.text("name"),
                EnvelopeCheck.Accepted(container),
                reader(vector.text("merchant")).check(vector.text("container")),
            )
        }
    }

    @Test
    fun `cada QR malo se rechaza por su motivo`() = runTest {
        val containers = fixture.obj("containers")
        val reader = reader(containers.text("reader"))
        val rejected = containers.vectors("invalid")
        for (vector in rejected) {
            val reason = EnvelopeCheck.Reason.valueOf(vector.text("reason").uppercase())
            assertEquals(vector.text("name"), EnvelopeCheck.Rejected(reason), reader.check(vector.text("container")))
        }
        val reasons = rejected.map { it.text("reason").uppercase() }.toSet()
        assertEquals("hay vectores de todos los motivos", EnvelopeCheck.Reason.entries.map { it.name }.toSet(), reasons)
    }

    @Test
    fun `de DER a r y s, y ninguna otra forma de escribirlo`() {
        val der = fixture.obj("der")
        for (vector in der.vectors("valid")) {
            val signature = EnvelopeSignature.fromDer(vector.text("der").hexToBytes())
            assertEquals(vector.text("name"), vector.text("signature"), signature)
        }
        for (vector in der.vectors("invalid")) {
            assertThrows(vector.text("name"), IllegalArgumentException::class.java) {
                EnvelopeSignature.fromDer(vector.text("der").hexToBytes())
            }
        }
    }

    @Test
    fun `el reto y el paquete de la atestacion salen de sus campos`() {
        val attestation = fixture.obj("attestation")
        assertEquals(attestation.text("challenge"), Attestation.challenge(ref).toHex())
        val bundle = attestation.obj("bundle")
        val chains = bundle.arr("chains").map { chain -> chain.jsonArray.map { it.str().hexToBytes() } }
        val bytes = Attestation.bundle(chains)
        assertEquals(bundle.text("bytes"), bytes.toHex())
        assertEquals(bundle.text("sha256"), MessageDigest.getInstance("SHA-256").digest(bytes).toHex())
    }

    @Test
    fun `los limites son los de los vectores`() {
        val constants = fixture.obj("constants")
        assertEquals(constants.number("maxKeys"), EnvelopeContainer.MAX_KEY_INDEX + 1L)
        assertEquals(constants.number("minRedeemWindowLedgers"), OfflineReader.MIN_REDEEM_WINDOW)
    }

    // ── Lo que los vectores no pueden llevar ──────────────────────────────────────────────────

    /** Son 4 bytes: la app puede traer dos claves que los comparten, y el recibo lo firmó una. */
    @Test
    fun `dos claves del operador pueden tener el mismo key_id`() = runTest {
        val operatorKey = fixture.text("operatorKey")
        val twin = StrKey.encodeEd25519PublicKey(ByteArray(28) { 1 } + StrKey.decodeEd25519PublicKey(operatorKey).takeLast(4))
        assertEquals(OfflineReader.keyId(operatorKey), OfflineReader.keyId(twin))
        val vector = valid.first()
        val check = reader(vector.text("merchant"), listOf(twin, operatorKey)).check(vector.text("container"))
        assertTrue("$check", check is EnvelopeCheck.Accepted)
    }

    /** La criptografía de la JVM no distingue estas claves y la de Android falla con ellas: por eso se prueban aparte. */
    @Test
    fun `una clave tiene que ser un punto de la curva, sin comprimir`() {
        for (key in publicKeys) assertNotNull(key, EnvelopeSignature.point(key))
        val key = publicKeys.first()
        val bad = listOf(
            "05" + key.drop(2),
            "04" + key.takeLast(64) + key.drop(2).take(64),
            "04" + "00".repeat(64),
            // Dos puntos con una coordenada pequeña, a la que se suma p: cumplen la ecuación, pero no se escriben así.
            "04ffffffff00000001000000000000000000000001000000000000000000000004" +
                "459243b9aa581806fe913bce99817ade11ca503c64d9a3c533415c083248fbcc",
            "04d7325d7646cd60d80a92738ceb345f844cffaf35841022cab176f692de8de1d7" +
                "ffffffff00000001000000000000000000000001000000000000000000000004",
        )
        for (each in bad) assertNull(each, EnvelopeSignature.point(each))
    }

    @Test
    fun `lo que el formato no admite no se escribe`() {
        val envelope = envelope(valid.first())
        val multiplexed = StrKey.encodeMed25519PublicKey(ByteArray(40) { 1 })
        val messages = listOf(
            envelope.copy(amount = 0) to ref,
            envelope.copy(amount = -1) to ref,
            envelope.copy(keyIndex = -1) to ref,
            envelope.copy(merchant = multiplexed) to ref,
            envelope.copy(merchant = "GABC") to ref,
            envelope to ref.copy(pocketId = ref.pocketId.drop(2)),
            envelope to ref.copy(pocketId = ref.pocketId.uppercase()),
        )
        for ((badEnvelope, badPocket) in messages) {
            assertThrows("$badEnvelope $badPocket", IllegalArgumentException::class.java) { badEnvelope.message(badPocket) }
        }

        val container = checkNotNull(EnvelopeContainer.decode(valid.first().text("container")))
        val containers = listOf(
            container.copy(envelope = envelope.copy(keyIndex = 16)),
            container.copy(envelope = envelope.copy(amount = 0)),
            container.copy(envelope = envelope.copy(merchant = multiplexed)),
            container.copy(signature = container.signature.drop(2)),
            container.copy(operatorKeyId = "00"),
            container.copy(receipt = container.receipt.copy(publicKey = "05" + container.receipt.publicKey.drop(2))),
            container.copy(receipt = container.receipt.copy(validUntil = 1L shl 32)),
        )
        for (bad in containers) assertThrows("$bad", IllegalArgumentException::class.java) { bad.encode() }
    }
}

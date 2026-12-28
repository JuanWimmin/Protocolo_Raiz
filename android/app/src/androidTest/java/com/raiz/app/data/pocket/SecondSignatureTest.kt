package com.raiz.app.data.pocket

import android.os.Build
import android.os.Bundle
import android.security.keystore.KeyInfo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.raiz.app.data.chain.toHex
import com.raiz.app.data.log.AppLog
import com.raiz.app.data.model.RaizResult
import java.security.KeyFactory
import java.security.KeyStore
import java.security.PrivateKey
import java.security.SecureRandom
import java.security.Signature
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * En un teléfono de verdad y con las llaves que crea la app: cada una firma una vez, y la segunda firma falla. Es lo que
 * hace el teléfono, aparte de lo que diga el verificador de su atestación.
 *
 * Con otro nombre de app, para no tocar la que esté instalada, desde `android/`:
 *
 *     ./gradlew :app:installDebug :app:installDebugAndroidTest -Praiz.debug.suffix=.prueba
 *     adb shell am instrument -w -r com.raiz.app.prueba.test/androidx.test.runner.AndroidJUnitRunner
 *
 * Las líneas `raiz.…` de la salida son el informe de ese teléfono.
 */
@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
class SecondSignatureTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val keys = KeystoreEnvelopeKeys(instrumentation.targetContext, AppLog.Logcat)
    private val keystore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private val pocket = PocketRef(
        networkPassphrase = "Test SDF Network ; September 2015",
        // El contrato publicado. Aquí solo entra en el reto de la atestación.
        contract = "CB3DKXZDCHI4PPX2FOPRXAEOJ3CJMDJ6EPXOURMI7H7ZAYRKWWHCKKZ3",
        pocketId = ByteArray(32).also(SecureRandom()::nextBytes).toHex(),
    )
    private val message = "RAIZ/TEST/v1".toByteArray()

    @After
    fun cleanUp() = (0 until KEYS).forEach { keystore.deleteEntry(alias(it)) }

    /** [TM-PKT-95] */
    @Test
    fun aSecondSignatureWithTheSameKeyFails() = runBlocking {
        reportPhone()
        assertTrue("este teléfono no puede tener llaves de un solo uso", keys.supported())
        val publicKeys = ok(keys.create(pocket, KEYS))
        val used = privateKey(0)
        report("llave", KeyFactory.getInstance(used.algorithm, "AndroidKeyStore").getKeySpec(used, KeyInfo::class.java).let {
            "nivel de seguridad ${it.securityLevel}, usos ${it.remainingUsageCount}, origen ${it.origin}"
        })
        report("certificados", ok(keys.certificates(pocket.pocketId, KEYS)).map { it.size })

        // La primera vale, y con la clave que tendría el contrato.
        val first = checkNotNull(ok(keys.sign(pocket.pocketId, 0, message)))
        assertTrue(EnvelopeSignature.verify(publicKeys[0], message, EnvelopeSignature.fromDer(first)))
        // La segunda no: ni con la misma llave en memoria, ni volviendo a pedirla.
        val again = attempt { operation(used).finish() }
        report("segunda firma con la llave en memoria", again)
        assertFalse(again, again.startsWith(SIGNED))
        val reloaded = ok(keys.sign(pocket.pocketId, 0, message))
        report("segunda firma pidiendo la llave", if (reloaded == null) "la llave ya no está" else SIGNED)
        assertEquals(null, reloaded)
        assertTrue(keys.isGone(pocket.pocketId, 0))

        // Tampoco con dos firmas empezadas antes de acabar la primera.
        val (one, two) = privateKey(1).let { operation(it) to operation(it) }
        assertTrue(attempt { one.finish() }.startsWith(SIGNED))
        val second = attempt { two.finish() }
        report("segunda de dos firmas a la vez", second)
        assertFalse(second, second.startsWith(SIGNED))

        // Las demás llaves siguen valiendo.
        assertFalse(keys.isGone(pocket.pocketId, 2))
        assertTrue(ok(keys.sign(pocket.pocketId, 2, message)) != null)
    }

    private fun reportPhone() {
        report("teléfono", "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}, parche ${Build.VERSION.SECURITY_PATCH}")
        report("funciones", instrumentation.targetContext.packageManager.systemAvailableFeatures
            .filter { "keystore" in it.name.orEmpty() }.map { "${it.name} ${it.version}" })
    }

    private fun report(what: String, value: Any?) = instrumentation.sendStatus(0, Bundle().apply { putString("raiz.$what", "$value") })

    private fun <T> ok(result: RaizResult<T>): T = if (result is RaizResult.Success) result.data else throw AssertionError("$result")

    private fun alias(index: Int) = KeystoreEnvelopeKeys.alias(pocket.pocketId, index)

    private fun privateKey(index: Int) = keystore.getKey(alias(index), null) as PrivateKey

    private fun operation(key: PrivateKey): Signature = Signature.getInstance("SHA256withECDSA").apply { initSign(key) }

    private fun Signature.finish(): ByteArray {
        update(message)
        return sign()
    }

    private fun attempt(sign: () -> ByteArray): String = try {
        "$SIGNED ${sign().toHex()}"
    } catch (e: Exception) {
        generateSequence<Throwable>(e) { it.cause }.joinToString(" <- ") { "${it.javaClass.simpleName}: ${it.message}" }
    }

    private companion object {
        const val KEYS = 3
        const val SIGNED = "firmó"
    }
}

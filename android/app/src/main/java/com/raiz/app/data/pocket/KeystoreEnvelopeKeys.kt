package com.raiz.app.data.pocket

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyInfo
import android.security.keystore.KeyProperties
import androidx.annotation.ChecksSdkIntAtLeast
import androidx.annotation.RequiresApi
import com.raiz.app.data.chain.toHex
import com.raiz.app.data.log.AppLog
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import dagger.hilt.android.qualifiers.ApplicationContext
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Las llaves en el Android Keystore. */
class KeystoreEnvelopeKeys @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: AppLog,
) : EnvelopeKeys {
    private val keystore by lazy { KeyStore.getInstance(PROVIDER).apply { load(null) } }

    @ChecksSdkIntAtLeast(api = Build.VERSION_CODES.S)
    override fun supported(): Boolean {
        val keystore = context.packageManager.systemAvailableFeatures.find { it.name == PackageManager.FEATURE_HARDWARE_KEYSTORE }
        return KeyPrecheck.phone(Build.VERSION.SDK_INT, keystore?.version ?: 0)
    }

    override suspend fun create(pocket: PocketRef, count: Int): RaizResult<List<String>> {
        if (!supported()) return RaizResult.Error(RaizErrorCode.PHONE_NOT_SUPPORTED, "sin llaves de un solo uso")
        val challenge = Attestation.challenge(pocket)
        val created = onKeystore("no se crearon") { List(count) { generate(alias(pocket.pocketId, it), challenge) } }
        // Con una que no sirva no vale ninguna.
        if (created is RaizResult.Success && null !in created.data) return RaizResult.Success(created.data.filterNotNull())
        onKeystore("no se borraron") { for (index in 0 until count) keystore.deleteEntry(alias(pocket.pocketId, index)) }
        return created as? RaizResult.Error
            ?: RaizResult.Error(RaizErrorCode.PHONE_NOT_SUPPORTED, "las llaves no quedaron en el hardware, o no con un solo uso")
    }

    /** Crea una llave y devuelve su clave pública, o `null` si no quedó como debe. */
    @RequiresApi(Build.VERSION_CODES.S)
    private fun generate(alias: String, challenge: ByteArray): String? {
        val pair = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, PROVIDER).run {
            initialize(keySpec(alias, challenge))
            generateKeyPair()
        }
        val info = KeyFactory.getInstance(pair.private.algorithm, PROVIDER).getKeySpec(pair.private, KeyInfo::class.java)
        if (!KeyPrecheck.key(info.securityLevel, info.remainingUsageCount)) return null
        // En P-256, los últimos 65 bytes de la clave son el punto sin comprimir, como lo quiere el contrato.
        return pair.public.encoded.takeLast(65).toByteArray().toHex()
    }

    override suspend fun certificates(pocketId: String, count: Int): RaizResult<List<List<ByteArray>>> =
        onKeystore("no se leyeron sus certificados") {
            List(count) { index -> keystore.getCertificateChain(alias(pocketId, index)).map { it.encoded } }
        }

    override suspend fun isGone(pocketId: String, index: Int): Boolean =
        // `containsAlias` dice que no está también cuando el almacén falla. `getKey`, solo cuando no está.
        onKeystore("no se miró una") { keystore.getKey(alias(pocketId, index), null) } == RaizResult.Success(null)

    override suspend fun sign(pocketId: String, index: Int, message: ByteArray): RaizResult<ByteArray?> = onKeystore("no se firmó") {
        val key = keystore.getKey(alias(pocketId, index), null) as PrivateKey?
        key?.let {
            Signature.getInstance("SHA256withECDSA").run {
                initSign(it)
                update(message)
                sign()
            }
        }
    }

    override suspend fun keepOnly(pocketIds: Set<String>) {
        onKeystore("no se borraron") {
            keystore.aliases().toList()
                .filter { it.startsWith(PREFIX) && it.removePrefix(PREFIX).substringBefore('/') !in pocketIds }
                .forEach(keystore::deleteEntry)
        }
    }

    /** Lo que haga [block], o el fallo del almacén de llaves. Su texto no va al registro: puede decir de qué bolsillo es. */
    private suspend fun <T> onKeystore(problem: String, block: () -> T): RaizResult<T> = withContext(Dispatchers.IO) {
        try {
            RaizResult.Success(block())
        } catch (e: Exception) {
            log.e("llaves de pago: $problem (${e.javaClass.simpleName})")
            RaizResult.Error(RaizErrorCode.KEYS_UNAVAILABLE, "el almacén de llaves falló")
        }
    }

    internal companion object {
        private const val PROVIDER = "AndroidKeyStore"
        private const val PREFIX = "raiz.pocket/"

        fun alias(pocketId: String, index: Int) = "$PREFIX$pocketId/$index"

        /**
         * Sin StrongBox, que muchos teléfonos no tienen y en otros es lento. Y sin pedir la huella en cada firma: la pide
         * antes la app, como en los demás pagos.
         */
        @RequiresApi(Build.VERSION_CODES.S)
        fun keySpec(alias: String, challenge: ByteArray): KeyGenParameterSpec =
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .setAttestationChallenge(challenge)
                .setMaxUsageCount(1)
                .build()
    }
}

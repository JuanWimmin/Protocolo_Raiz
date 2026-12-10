package com.raiz.app.data.consent

import android.content.Context
import android.util.Log
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * El consentimiento que acepta un comercio al registrarse: el texto de una versión en un idioma y
 * el hash que va en cadena.
 *
 * @property manifestSha256 el SHA-256 de los bytes del manifiesto de la versión
 *   (`merchant-v<n>.json`), en hexadecimal en minúsculas: el `consent` del registro. Es el mismo en
 *   todos los idiomas, porque el manifiesto lleva el hash de cada texto.
 */
data class MerchantConsent(
    val version: Int,
    val language: String,
    val text: String,
    val manifestSha256: String,
)

/**
 * Lee el consentimiento vigente de los assets de la app (`assets/consent/`, copia byte a byte de
 * `docs/consent/`; ver `docs/consent/README.md`). Antes de dar el texto comprueba el manifiesto: su
 * `id`, su versión y el SHA-256 del texto del idioma. Un texto que no casa con el manifiesto no se
 * muestra, porque el hash que se mandaría no sería el de lo que se leyó.
 *
 * No guarda nada: la aceptación vive en el estado del registro en curso.
 */
@Singleton
class MerchantConsentSource internal constructor(
    private val open: (path: String) -> InputStream,
) {
    @Inject
    constructor(@ApplicationContext context: Context) : this({ path -> context.assets.open(path) })

    /** El texto de la versión vigente en [language], o en [DEFAULT_LANGUAGE] si no está en ese idioma. */
    fun load(language: String): RaizResult<MerchantConsent> {
        val lang = language.takeIf { it in LANGUAGES } ?: DEFAULT_LANGUAGE
        return try {
            val manifestBytes = read("$FOLDER/merchant-v$CURRENT_VERSION.json")
            val manifest = Json.parseToJsonElement(manifestBytes.decodeToString()).jsonObject
            val id = manifest["id"]?.jsonPrimitive?.contentOrNull
            val version = manifest["version"]?.jsonPrimitive?.intOrNull
            val textHash = manifest["sha256"]?.jsonObject?.get(lang)?.jsonPrimitive?.contentOrNull
            val textBytes = read("$FOLDER/merchant-v$CURRENT_VERSION.$lang.md")
            when {
                id != MANIFEST_ID || version != CURRENT_VERSION -> unusable(lang, "el manifiesto no es el de la versión $CURRENT_VERSION")
                textHash != sha256Hex(textBytes) -> unusable(lang, "el texto no casa con el manifiesto")
                else -> RaizResult.Success(
                    MerchantConsent(
                        version = CURRENT_VERSION,
                        language = lang,
                        text = textBytes.decodeToString(),
                        manifestSha256 = sha256Hex(manifestBytes),
                    ),
                )
            }
        } catch (e: IOException) {
            Log.w(TAG, "Consentimiento v$CURRENT_VERSION ($lang): no se pudo leer (${e.javaClass.simpleName})")
            RaizResult.Error(RaizErrorCode.NOT_FOUND, "No se pudo leer el consentimiento v$CURRENT_VERSION ($lang)")
        } catch (e: IllegalArgumentException) {
            // SerializationException es un IllegalArgumentException, y también lo que lanzan
            // jsonObject y jsonPrimitive con un elemento de otro tipo.
            unusable(lang, "el manifiesto no se pudo leer (${e.javaClass.simpleName})")
        }
    }

    private fun read(path: String): ByteArray = open(path).use { it.readBytes() }

    private fun unusable(language: String, reason: String): RaizResult.Error {
        Log.w(TAG, "Consentimiento v$CURRENT_VERSION ($language): $reason")
        return RaizResult.Error(RaizErrorCode.PARSE_ERROR, "Consentimiento v$CURRENT_VERSION ($language): $reason")
    }

    companion object {
        private const val TAG = "RAIZ"
        private const val FOLDER = "consent"

        /** La versión que muestra la app: la última publicada en `docs/consent/`. */
        const val CURRENT_VERSION = 1

        /** El `id` de todos los manifiestos del consentimiento de comercio. */
        const val MANIFEST_ID = "raiz-merchant-consent"

        /** El idioma del texto cuando la app está en uno que el consentimiento no tiene. */
        const val DEFAULT_LANGUAGE = "en"

        /** Los idiomas de cada versión: un texto y un hash en el manifiesto por idioma. */
        val LANGUAGES: Set<String> = setOf("en", "es")

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

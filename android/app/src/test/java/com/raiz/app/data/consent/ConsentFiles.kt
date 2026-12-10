package com.raiz.app.data.consent

import java.io.File
import java.security.MessageDigest

/**
 * Los archivos del consentimiento en el árbol: lo publicado (`docs/consent/` en la raíz del repo) y
 * la copia que lleva la app (`src/main/assets/consent/`). Gradle corre los tests desde `android/app`;
 * la raíz es la primera carpeta hacia arriba que contiene `android/app/build.gradle.kts`.
 */
object ConsentFiles {
    val repoRoot: File by lazy {
        generateSequence(File("").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "android/app/build.gradle.kts").isFile }
            ?: error("No encuentro la raíz del repo desde ${File("").absolutePath}")
    }

    /** `docs/consent/` del repo. */
    val docs: File by lazy { File(repoRoot, "docs/consent") }

    /** `android/app/src/main/assets/consent/`. */
    val assets: File by lazy { File(repoRoot, "android/app/src/main/assets/consent") }

    /** Los assets de la app, como los abre `MerchantConsentSource` (rutas `consent/…`). */
    val assetsRoot: File by lazy { File(repoRoot, "android/app/src/main/assets") }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}

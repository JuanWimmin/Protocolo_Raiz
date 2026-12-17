package com.raiz.app.ui.welcome

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Ninguna pantalla enseña ni pide la frase semilla sin [SecureWindow]. Mira el código fuente: una
 * pantalla nueva que use la frase tiene que añadirse aquí y protegerse.
 */
class SeedPhraseScreensTest {
    @Test
    fun everyScreenWithTheSeedPhraseIsHiddenFromCaptures() {
        val ui = listOf(File("src/main/java/com/raiz/app/ui"), File("app/src/main/java/com/raiz/app/ui")).firstOrNull { it.isDirectory }
            ?: throw AssertionError("no encuentro el código de las pantallas")
        val withPhrase = ui.walkTopDown().filter { it.isFile && it.name.endsWith("Screen.kt") }
            .map { it.name to it.readText() }
            .filter { (_, code) -> PHRASE.containsMatchIn(code) }
            .toList()
        assertEquals(listOf("CreateWalletScreen.kt", "ImportWalletScreen.kt"), withPhrase.map { it.first }.sorted())
        for ((name, code) in withPhrase) assertTrue("$name no llama a SecureWindow()", Regex("""(?m)^ {4}SecureWindow\(\)$""").containsMatchIn(code))
    }

    private companion object {
        /** Las palabras que genera WelcomeViewModel y la función que recibe las que se escriben. */
        val PHRASE = Regex("""generatedWords|importWallet\(""")
    }
}

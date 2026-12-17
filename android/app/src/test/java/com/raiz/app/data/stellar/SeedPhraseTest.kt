package com.raiz.app.data.stellar

import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * La frase que escribe la persona al importar su wallet. Una frase que no es BIP-39 tiene su propio
 * código, para que el mensaje hable de las palabras y no de "datos no válidos".
 */
class SeedPhraseTest {

    /** Vector 1 de SEP-5: público, sin fondos y de nadie. */
    private val phrase = "illness spike retreat truth genius clock brain pass fit cave bargain toe"

    @Test
    fun unaFraseValidaDaSuCuenta() = runTest {
        assertEquals(RaizResult.Success("GDRXE2BQUC3AZNPVFSCEZ76NJ3WWL25FYFK6RGZGIEKWE4SOOHSUJUJ6"), accountOfSeedPhrase(phrase))
    }

    @Test
    fun unaFraseMalEscritaODesordenadaTieneSuCodigo() = runTest {
        val words = phrase.split(" ")
        val wrong = listOf(
            "vacía" to "",
            "una palabra mal escrita" to phrase.replace("illness", "ilness"),
            "una palabra de otro idioma" to phrase.replace("clock", "reloj"),
            "dos palabras cambiadas de sitio" to (listOf(words[1], words[0]) + words.drop(2)).joinToString(" "),
            "una palabra de menos" to words.dropLast(1).joinToString(" "),
        )
        for ((what, text) in wrong) {
            val result = accountOfSeedPhrase(text)
            assertEquals("$what: $result", RaizErrorCode.SEED_PHRASE_INVALID, (result as? RaizResult.Error)?.code)
        }
    }

    /** El mensaje del error va al registro del teléfono: nunca lleva la frase ni una de sus palabras. */
    @Test
    fun elErrorNoRepiteLaFrase() = runTest {
        val result = accountOfSeedPhrase(phrase.replace("illness", "ilness")) as RaizResult.Error
        val leaked = (phrase.split(" ") + "ilness").filter { it.length > 3 && Regex("\\b$it\\b").containsMatchIn(result.message) }
        assertEquals("el mensaje repite palabras de la frase: ${result.message}", emptyList<String>(), leaked)
    }
}

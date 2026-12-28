package com.raiz.app.privacy

import com.raiz.app.data.model.abbreviated
import com.raiz.app.data.model.forLog
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El registro del teléfono no escribe ninguna dirección entera, ni el identificador de un bolsillo, que lleva a la
 * cuenta de quien lo abrió. Solo se lee por cable, pero se guarda y se publica como evidencia de las pruebas, y ahí
 * la dirección del pagador no debe aparecer en claro.
 *
 * Mira el código: cada llamada a `Log` o a `AppLog` que interpola algo con nombre de dirección tiene que pasarlo por
 * [abbreviated]. No ve una dirección dentro del mensaje de una excepción, salvo en las del kit de la
 * passkey, ni con un nombre que no esté en [ADDRESS].
 */
class LogAddressesTest {

    @Test
    fun ningunaLineaDelRegistroEscribeUnaDireccionEntera() {
        val sources = File("src/main/java").walkTopDown().filter { it.extension == "kt" }.toList()
        assertTrue("no encuentro el código de la app en ${File("src/main/java").absolutePath}", sources.size > 50)
        var calls = 0
        val whole = sources.flatMap { file ->
            val found = wholeAddresses(file.readText())
            calls += found.first
            found.second.map { "${file.name}: $it" }
        }
        assertTrue("solo $calls llamadas a Log: el detector no las ve", calls > 100)
        assertEquals(emptyList<String>(), whole)
    }

    /** El mensaje de un fallo del kit trae la llamada entera. Lo recorta `KitOutcomes.describe`, que prueba `KitOutcomesTest`. */
    @Test
    fun losFallosDelKitNoSeEscribenTalCual() {
        val withTheKit = File("src/main/java/com/raiz/app/data/stellar").walkTopDown().filter { it.extension == "kt" }
            .map { it.readText() }.filter { "sdk.smartaccount." in it }
        val calls = withTheKit.flatMap { logCalls(it) }.toList()
        assertTrue("solo ${calls.size} llamadas a Log", calls.size >= 5)
        assertEquals(emptyList<String>(), calls.filter { Regex("""\bmessage\b""").containsMatchIn(it) })
    }

    @Test
    fun elDetectorVeUnaDireccionEntera() {
        fun seen(code: String) = wholeAddresses(code).second
        val template = "$"
        assertEquals(listOf("${template}accountId"), seen("""Log.i(TAG, "saldo de ${template}accountId (ok)")"""))
        assertEquals(listOf("${template}{route.account}"), seen("""Log.w(\n  TAG,\n  "cuenta ${template}{route.account}: ${template}steps",\n)"""))
        assertEquals(emptyList<String>(), seen("""Log.i(TAG, "saldo de ${template}{accountId.abbreviated()}")"""))
        assertEquals(listOf("${template}{ref.pocketId}"), seen("""log.w("sobre: ${template}{ref.pocketId} no se cobró")"""))
        // Fuera de Log no mira: un enlace sí lleva la dirección entera.
        assertEquals(emptyList<String>(), seen("""val url = "https://example.org/${template}accountId""""))
    }

    @Test
    fun abreviarDejaReconocerlaYNoLaDaEntera() {
        assertEquals("GABC…WXYZ", ("GABC" + "D".repeat(48) + "WXYZ").abbreviated())
        assertEquals("corta", "corta".abbreviated())
        assertEquals("de GABC…WXYZ a 97e2…aa97", ("de GABC" + "D".repeat(48) + "WXYZ a 97e2" + "0".repeat(56) + "aa97\nel resto").forLog())
    }

    /** Cuántas llamadas a `Log` hay en [code] y qué interpolaciones escriben una dirección entera. */
    private fun wholeAddresses(code: String): Pair<Int, List<String>> {
        val calls = logCalls(code)
        val whole = calls.flatMap { call -> INTERPOLATION.findAll(call).map { it.value }.filter { ADDRESS.containsMatchIn(it) } }
        return calls.size to whole
    }

    private fun logCalls(code: String): List<String> = Regex("""\b[Ll]og\.[diwev]\(""").findAll(code).map { call(code, it.range.last) }.toList()

    /** Desde el paréntesis de [open] hasta el que lo cierra, sin contar los que van dentro de un texto. */
    private fun call(code: String, open: Int): String {
        var depth = 0
        var inText = false
        for (i in open until code.length) {
            val c = code[i]
            if (c == '"' && code[i - 1] != '\\') inText = !inText
            if (inText) continue
            if (c == '(') depth++
            if (c == ')' && --depth == 0) return code.substring(open, i + 1)
        }
        return code.substring(open)
    }

    private companion object {
        val INTERPOLATION = Regex("""\$(?:[A-Za-z_]\w*|\{[^}]*\})""")
        val ADDRESS = Regex("""(?:^\$\{?|\.)(?:accountId|owner|contractId|from|to|account|destination|target|address|publicKey|merchantAddress|primaryContract|pocketId)\}?$""")
    }
}

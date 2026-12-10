package com.raiz.app.data.invite

import java.math.BigInteger
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El código de invitación `raiz-invite-v1` (plan, 6.3.5 y Anexo A) contra los vectores del relayer.
 *
 * `src/test/resources/raiz-invite-v1.json` es la copia byte a byte de `docs/vectors/raiz-invite-v1.json`
 * del relayer en f64ca95: el blob de git (blob ede9f0fa), con LF. El checkout de Windows del relayer lo
 * deja con CRLF, porque allí ese archivo no tiene regla de fin de línea; aquí `.gitattributes` lo fija
 * en LF. El primer test fija el SHA-256 de esos bytes: si alguien edita la copia, o git la saca con
 * CRLF, falla.
 *
 * La regla de [InviteCode.normalize] es la de `normalizeInviteCode` del relayer (`src/invites/code.ts`)
 * y estos casos son los de su test (`test/invites/code.test.ts`): lo que el teléfono deja pasar, el
 * relayer lo acepta, y al revés.
 */
class InviteCodeTest {

    private val bytes: ByteArray = javaClass.classLoader!!.getResource(VECTORS)?.readBytes()
        ?: error("falta el recurso $VECTORS")
    private val doc: JsonObject = Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject

    private class Vector(val entropyHex: String, val code: String, val normalized: String)

    private val vectors: List<Vector> = doc.getValue("vectors").jsonArray.map {
        val o = it.jsonObject
        Vector(
            entropyHex = o.getValue("entropyHex").jsonPrimitive.content,
            code = o.getValue("code").jsonPrimitive.content,
            normalized = o.getValue("normalized").jsonPrimitive.content,
        )
    }

    private val equivalents: List<Pair<String, String>> = doc.getValue("equivalents").jsonArray.map {
        it.jsonObject.getValue("typed").jsonPrimitive.content to it.jsonObject.getValue("normalized").jsonPrimitive.content
    }

    // ── El archivo ────────────────────────────────────────────────────────────────────────────

    @Test
    fun `el archivo de vectores es la copia byte a byte del relayer`() {
        assertEquals("SHA-256 de $VECTORS", VECTORS_SHA256, sha256Hex(bytes))
        assertEquals("tamaño de $VECTORS", 1_485, bytes.size)
        assertFalse("$VECTORS tiene CRLF: la copia es la de LF", bytes.contains('\r'.code.toByte()))
    }

    @Test
    fun `el formato, el alfabeto y las cuentas son los del anexo`() {
        assertEquals(InviteCode.FORMAT, doc.getValue("format").jsonPrimitive.content)
        assertEquals(InviteCode.ALPHABET, doc.getValue("alphabet").jsonPrimitive.content)
        assertEquals(32, InviteCode.ALPHABET.length)
        assertEquals(InviteCode.DATA_SYMBOLS, doc.getValue("dataSymbols").jsonPrimitive.int)
        assertEquals(InviteCode.LENGTH - InviteCode.DATA_SYMBOLS, doc.getValue("checkSymbols").jsonPrimitive.int)
        assertEquals(20, InviteCode.LENGTH)
        assertEquals(5, vectors.size)
        assertEquals(3, equivalents.size)
    }

    // ── Vectores y equivalentes ───────────────────────────────────────────────────────────────

    @Test
    fun `cada vector sale de su entropia, se agrupa en cuatro de cinco y se normaliza igual`() {
        for (v in vectors) {
            // El símbolo de control lo calcula la app: el de los datos que salen de la entropía.
            assertEquals(v.entropyHex, v.normalized, codeFromEntropy(v.entropyHex))
            assertEquals(v.entropyHex, v.code, InviteCode.format(v.normalized))
            assertEquals(v.entropyHex, v.normalized, InviteCode.normalize(v.code))
            assertEquals(v.entropyHex, v.normalized, InviteCode.normalize(v.normalized))
            assertEquals(v.entropyHex, InviteCode.Check.Valid(v.normalized), InviteCode.check(v.code))
            assertEquals(v.entropyHex, v.code, InviteCode.preview(v.code))
        }
    }

    @Test
    fun `lo tecleado de los equivalentes es el mismo codigo`() {
        for ((typed, normalized) in equivalents) {
            assertEquals("\"$typed\"", normalized, InviteCode.normalize(typed))
            assertEquals("\"$typed\"", InviteCode.format(normalized), InviteCode.preview(typed))
        }
    }

    @Test
    fun `la I y la L se leen como 1 y la O como 0`() {
        val ones = withCheck("1".repeat(19))
        val typed = "Il1iL-lIi1L-1iIlL-" + ones.substring(15)
        assertEquals(ones, InviteCode.normalize(typed))
        val zeros = vectors.first().normalized
        assertEquals(zeros, InviteCode.normalize("OoO0o-oOo0O-0oOoO-o0OoO"))
    }

    // ── Lo que el símbolo de control detecta (Anexo A, línea 1280) ───────────────────────────

    /**
     * El anexo dice que en los cinco vectores detecta "las 100 sustituciones de un símbolo
     * probadas", sin decir cuáles. Se prueban todas: 31 símbolos en cada una de las 20 posiciones
     * de cada vector, 3 100, que incluyen cualquier elección de 100.
     */
    @Test
    fun `detecta toda sustitucion de un simbolo en los vectores`() {
        var tried = 0
        for (v in vectors) {
            for (i in v.normalized.indices) {
                for (symbol in InviteCode.ALPHABET) {
                    if (symbol == v.normalized[i]) continue
                    val altered = v.normalized.substring(0, i) + symbol + v.normalized.substring(i + 1)
                    assertNull("${v.normalized} → $altered", InviteCode.normalize(altered))
                    assertEquals("${v.normalized} → $altered", InviteCode.Check.BadCheckSymbol, InviteCode.check(altered))
                    tried += 1
                }
            }
        }
        assertEquals(5 * 20 * 31, tried)
    }

    @Test
    fun `detecta las 56 transposiciones adyacentes de los vectores`() {
        var tried = 0
        for (v in vectors) {
            val code = v.normalized
            for (i in 0 until code.length - 1) {
                if (code[i] == code[i + 1]) continue
                val swapped = code.substring(0, i) + code[i + 1] + code[i] + code.substring(i + 2)
                assertNull("$code → $swapped", InviteCode.normalize(swapped))
                tried += 1
            }
        }
        // Las que cuenta el anexo: los vectores de ceros y de zetas casi no aportan.
        assertEquals(56, tried)
    }

    @Test
    fun `no detecta todas las transposiciones adyacentes`() {
        // Luhn mod 32: intercambiar dos símbolos vecinos que valen 0 y 31 no cambia la suma.
        assertEquals(InviteCode.checkSymbol("0Z" + "0".repeat(17)), InviteCode.checkSymbol("Z0" + "0".repeat(17)))
    }

    // ── Lo que no es un código ────────────────────────────────────────────────────────────────

    @Test
    fun `mal formados`() {
        val cases = listOf(
            "vacío" to "",
            "solo espacios y guiones" to " - \t ",
            "corto" to "04HMA-SW9NF-6YY09-38NK",
            "largo" to "04HMA-SW9NF-6YY09-38NKM0",
            "con una U, que no está en el alfabeto" to "U4HMA-SW9NF-6YY09-38NKM",
            "con un símbolo raro" to "04HMA-SW9NF-6YY09-38NK!",
            "con una letra acentuada" to "04HMÁ-SW9NF-6YY09-38NKM",
            "con un guion largo en vez del guion" to "04HMA—SW9NF—6YY09—38NKM",
            "más de 64 caracteres tecleados" to " 04HMA-SW9NF-6YY09-38NKM" + " ".repeat(64),
        )
        for ((name, typed) in cases) {
            assertNull(name, InviteCode.normalize(typed))
            assertFalse(name, InviteCode.check(typed) is InviteCode.Check.Valid)
        }
    }

    @Test
    fun `el limite de lo tecleado es 64 caracteres`() {
        val padded = "04HMA-SW9NF-6YY09-38NKM".padEnd(InviteCode.TYPED_MAX_CHARS, ' ')
        assertEquals(64, padded.length)
        assertEquals("04HMASW9NF6YY0938NKM", InviteCode.normalize(padded))
        assertNull(InviteCode.normalize("$padded "))
        assertEquals(InviteCode.Check.TooLong, InviteCode.check("$padded "))
    }

    @Test
    fun `espacios, tabuladores y saltos de linea alrededor o en medio no cuentan`() {
        assertEquals("04HMASW9NF6YY0938NKM", InviteCode.normalize("\t04HMA SW9NF\n6YY09 38NKM\r\n"))
    }

    @Test
    fun `la pantalla sabe por que no es un codigo`() {
        assertEquals(InviteCode.Check.Empty, InviteCode.check(""))
        assertEquals(InviteCode.Check.Empty, InviteCode.check(" -\n"))
        assertEquals(InviteCode.Check.WrongLength(19), InviteCode.check("04HMA-SW9NF-6YY09-38NK"))
        assertEquals(InviteCode.Check.WrongLength(21), InviteCode.check("04HMA-SW9NF-6YY09-38NKM0"))
        assertEquals(InviteCode.Check.BadCharacters, InviteCode.check("U4HMA-SW9NF-6YY09-38NKM"))
        assertEquals(InviteCode.Check.BadCharacters, InviteCode.check("04HMA-SW9NF-6YY09-38NK!"))
        assertEquals(InviteCode.Check.BadCharacters, InviteCode.check("04HMÁ-SW9NF-6YY09-38NKM"))
        assertEquals(InviteCode.Check.BadCheckSymbol, InviteCode.check("04HMA-SW9NF-6YY09-38NKN"))
        assertEquals(InviteCode.Check.Valid("04HMASW9NF6YY0938NKM"), InviteCode.check("04hma sw9nf 6yy09 38nkm"))
    }

    @Test
    fun `la vista previa agrupa lo tecleado hasta ahora`() {
        assertEquals("", InviteCode.preview(""))
        assertEquals("04HMA", InviteCode.preview("o4hma"))
        assertEquals("04HMA-SW9", InviteCode.preview("04hma sw9"))
        assertEquals("04HMA-SW9NF-6YY09-38NKM-0", InviteCode.preview("04HMASW9NF6YY0938NKM0"))
        // La U no está en el alfabeto, pero se ve: la pantalla dice después qué le pasa.
        assertEquals("U4HMA", InviteCode.preview("u4hma"))
        // Con un carácter que no puede ir en un código no hay vista previa.
        assertNull(InviteCode.preview("04HMÁ"))
        assertNull(InviteCode.preview("04HMA SW9NF"))
    }

    @Test
    fun `el codigo no aparece en el texto de una comprobacion`() {
        val check = InviteCode.check("04HMA-SW9NF-6YY09-38NKM")
        assertTrue(check is InviteCode.Check.Valid)
        assertFalse(check.toString(), check.toString().contains("04HMA"))
        assertFalse(check.toString(), check.toString().contains("38NKM"))
    }

    // ── Solo ASCII ────────────────────────────────────────────────────────────────────────────

    /**
     * Normalizar sin mirar antes que todo sea ASCII: pasar a mayúsculas y quitar lo que `\s` de
     * JavaScript llama espacio (el relayer es JavaScript; el `\s` de Java no cuenta U+00A0 ni U+FEFF).
     */
    private fun naive(typed: String): String =
        typed.uppercase().filterNot { it.isWhitespace() || it == '﻿' || it == '-' }
            .replace('I', '1').replace('L', '1').replace('O', '0')

    @Test
    fun `solo ASCII, aunque normalizado sin mas daria un codigo valido`() {
        val vector = "04HMASW9NF6YY0938NKM"
        val doubleS = withCheck("SS" + "0".repeat(17))
        val withOne = withCheck("1" + "0".repeat(18))
        val withF1 = withCheck("F1" + "0".repeat(17))
        val cases = listOf(
            Triple("una ese larga, que en mayúsculas es una S", "04HMA-ſW9NF-6YY09-38NKM", vector),
            Triple("una eszett, que en mayúsculas son dos eses", "ß" + doubleS.substring(2), doubleS),
            Triple("una i sin punto, que en mayúsculas es una I", "ı" + withOne.substring(1), withOne),
            Triple("una ligadura fi, que en mayúsculas es FI", "ﬁ" + withF1.substring(2), withF1),
            Triple("espacios de no separación entre los grupos", "04HMA SW9NF 6YY09 38NKM", vector),
            Triple("una marca de orden de bytes delante", "﻿04HMA-SW9NF-6YY09-38NKM", vector),
            Triple("un separador de línea Unicode al final", "04HMA-SW9NF-6YY09-38NKM ", vector),
            Triple("un espacio ideográfico", "04HMA　SW9NF-6YY09-38NKM", vector),
            Triple("un tabulador vertical", "04HMA\u000BSW9NF-6YY09-38NKM", vector),
            Triple("un salto de página", "04HMA\u000CSW9NF-6YY09-38NKM", vector),
        )
        for ((name, typed, code) in cases) {
            // Control: el código es válido, y es justo el que saldría de lo tecleado sin la regla.
            assertEquals(name, code, InviteCode.normalize(code))
            assertEquals(name, code, naive(typed))
            assertNull(name, InviteCode.normalize(typed))
        }
    }

    @Test
    fun `solo ASCII, ninguna letra, digito, espacio o guion de fuera de ASCII en lugar del suyo`() {
        val typed = "04HMA-SW9NF-6YY09-38NKM"
        val lookalikes = listOf(
            "0" to "０", // dígito de ancho completo
            "4" to "٤", // dígito arábigo-índico
            "H" to "Н", // ene cirílica, que se ve como una H
            "M" to "Μ", // mi griega, que se ve como una M
            "A" to "Ａ", // A de ancho completo
            "K" to "K", // signo kelvin
            "-" to "‐", // guion tipográfico
            "-" to "–", // raya corta
            "-" to "−", // signo menos
        )
        for ((ascii, other) in lookalikes) {
            assertTrue(typed.contains(ascii))
            val altered = typed.replaceFirst(ascii, other)
            assertNull("U+%04X".format(other.codePointAt(0)), InviteCode.normalize(altered))
        }
        // Un carácter de fuera del plano básico (dos unidades UTF-16): un cero matemático de doble trazo.
        assertNull(InviteCode.normalize(typed.replaceFirst("0", "𝟘")))
    }

    // ── Ayudas ────────────────────────────────────────────────────────────────────────────────

    private fun withCheck(data: String): String = data + InviteCode.checkSymbol(data)

    /** El código de 12 bytes de azar, como el generador del relayer: sus 95 bits altos, de cinco en cinco. */
    private fun codeFromEntropy(hex: String): String {
        val entropy = BigInteger(hex, 16)
        assertEquals(24, hex.length)
        val bits = entropy.shiftRight(1)
        val data = buildString {
            for (i in InviteCode.DATA_SYMBOLS - 1 downTo 0) {
                append(InviteCode.ALPHABET[bits.shiftRight(5 * i).and(BigInteger.valueOf(31)).toInt()])
            }
        }
        return withCheck(data)
    }

    private fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    private companion object {
        const val VECTORS = "raiz-invite-v1.json"

        /** SHA-256 del blob ede9f0fa de `docs/vectors/raiz-invite-v1.json` en el relayer (f64ca95). */
        const val VECTORS_SHA256 = "12a45171a0dddc9f5099e4ed313488808dd8fab1648cedab12bfacccb348c59f"
    }
}

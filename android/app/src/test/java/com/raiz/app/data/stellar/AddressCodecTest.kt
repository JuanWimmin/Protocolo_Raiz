package com.raiz.app.data.stellar

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * El SDK de Stellar lee las direcciones con commons-codec. Android 8.0 y 8.1 traen su propia copia, muy vieja, y de las clases que están en
 * las dos cargan la suya, no la de la app. Si lo que usa el SDK llama a algo que esa no tiene, la app se cierra al abrirla: pasaba con la
 * 1.16.1, que es la que pide el SDK.
 */
class AddressCodecTest {

    @Test
    fun `lo que lee las direcciones no pasa por ninguna clase que en Android 8 sea distinta`() {
        assertEquals(ALIKE, reached("$CODEC/binary/Base32").map { it.removePrefix("$CODEC/").substringBefore('$') }.filter { it in IN_ANDROID_8 }.toSet())
    }

    /** Las clases de la librería a las que se llega desde [first]: las que nombra su código, las que nombran esas, y así. */
    private fun reached(first: String): Set<String> {
        val found = mutableSetOf(first)
        val pending = ArrayDeque(found)
        while (pending.isNotEmpty()) {
            val code = checkNotNull(javaClass.classLoader?.getResourceAsStream("${pending.removeFirst()}.class")).use { it.readBytes() }
            Regex("$CODEC/[\\w/$]+").findAll(String(code, Charsets.ISO_8859_1)).map { it.value }.filter(found::add).forEach(pending::add)
        }
        return found
    }

    private companion object {
        const val CODEC = "org/apache/commons/codec"

        /** Interfaces y excepciones: Base32 las usa, y lo que usa de ellas ya estaba en la copia de Android. */
        val ALIKE = setOf("Encoder", "Decoder", "BinaryEncoder", "BinaryDecoder", "EncoderException", "DecoderException")

        /** Todas las que trae Android 8. */
        val IN_ANDROID_8 = ALIKE + setOf(
            "StringEncoder", "StringDecoder", "StringEncoderComparator", "binary/Base64", "binary/BinaryCodec", "binary/Hex",
            "language/DoubleMetaphone", "language/Metaphone", "language/RefinedSoundex", "language/Soundex", "language/SoundexUtils",
            "net/BCodec", "net/QCodec", "net/QuotedPrintableCodec", "net/RFC1522Codec", "net/StringEncodings", "net/URLCodec",
        )
    }
}

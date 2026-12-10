package com.raiz.app.ui.become_merchant

/**
 * El nombre del comercio, con las reglas del Pool (`check_name`): es opcional y, si se da, tiene
 * de [MIN_CHARS] a [MAX_CHARS] caracteres. El contrato cuenta los bytes UTF-8 que empiezan un
 * carácter y el relayer cuenta puntos de código: es lo mismo, y es lo que cuenta [codePoints] (un
 * emoji es un carácter aunque en Kotlin ocupe dos `Char`).
 *
 * La app quita los espacios de los extremos antes de validar y de enviar: un campo con solo
 * espacios es un campo vacío, y un campo vacío no va en el cuerpo ([toRequestName]).
 */
object MerchantName {
    const val MIN_CHARS = 2
    const val MAX_CHARS = 40

    /** Los caracteres de [text] como los cuenta el contrato: puntos de código. */
    fun codePoints(text: String): Int = text.codePointCount(0, text.length)

    /** Vacío o solo espacios, o de [MIN_CHARS] a [MAX_CHARS] caracteres sin los espacios de los extremos. */
    fun isValid(text: String): Boolean = toRequestName(text)?.let { codePoints(it) in MIN_CHARS..MAX_CHARS } ?: true

    /** Lo que va en el cuerpo: el texto sin los espacios de los extremos, o `null` si no queda nada. */
    fun toRequestName(text: String): String? = text.trim().ifEmpty { null }

    /**
     * Lo que queda en el campo al escribir: sin caracteres de control ni mitades sueltas de un par
     * sustituto (no son texto Unicode bien formado, y el relayer no los acepta), y con [MAX_CHARS]
     * caracteres como mucho, sin partir un emoji.
     */
    fun sanitizeInput(text: String): String {
        val kept = StringBuilder(text.length)
        var count = 0
        var index = 0
        while (index < text.length && count < MAX_CHARS) {
            val codePoint = text.codePointAt(index)
            index += Character.charCount(codePoint)
            val type = Character.getType(codePoint)
            if (type == Character.CONTROL.toInt() || type == Character.SURROGATE.toInt()) continue
            kept.appendCodePoint(codePoint)
            count++
        }
        return kept.toString()
    }
}

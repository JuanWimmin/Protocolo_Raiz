package com.raiz.app.data.consent

/** Un bloque del texto del consentimiento, como lo muestra la pantalla. */
sealed interface ConsentBlock {
    val text: String

    /** `# ` en la primera línea: el título. */
    data class Title(override val text: String) : ConsentBlock

    /** `## `: una sección. */
    data class Heading(override val text: String) : ConsentBlock

    /** Líneas seguidas sin marca: un párrafo. */
    data class Paragraph(override val text: String) : ConsentBlock

    /** `- `: un elemento de lista. */
    data class Bullet(override val text: String) : ConsentBlock
}

/**
 * El Markdown de los textos del consentimiento (`docs/consent/README.md`, "La forma canónica"): un
 * título, secciones, elementos de lista y párrafos, y nada más. La pantalla muestra cada bloque con
 * su estilo y el texto tal cual, sin interpretar otras marcas: [problems] señala las que un lector
 * de Markdown mostraría de otra forma, y `MerchantConsentTest` no deja publicar un texto que las use.
 */
object ConsentMarkdown {
    private const val TITLE = "# "
    private const val HEADING = "## "
    private const val BULLET = "- "

    /** Los caracteres que en Markdown marcan algo (énfasis, código, enlaces, HTML, tablas, escapes). */
    private const val MARKS = "*`[]<>|\\&~"
    private val NUMBERED = Regex("""^\d+[.)]\s""")
    private val OTHER_BULLET = Regex("""^[+*]\s""")
    private val RULE = Regex("""^[-=_]{2,}$""")

    /** Los bloques del texto. Una línea en blanco cierra el bloque; una línea sin marca sigue el que está abierto. */
    fun parse(text: String): List<ConsentBlock> {
        val blocks = mutableListOf<ConsentBlock>()
        var open: ConsentBlock? = null
        fun close() {
            open?.let(blocks::add)
            open = null
        }
        for (raw in text.lines()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> close()
                line.startsWith(TITLE) -> {
                    close()
                    blocks += ConsentBlock.Title(line.removePrefix(TITLE).trim())
                }
                line.startsWith(HEADING) -> {
                    close()
                    blocks += ConsentBlock.Heading(line.removePrefix(HEADING).trim())
                }
                line.startsWith(BULLET) -> {
                    close()
                    open = ConsentBlock.Bullet(line.removePrefix(BULLET).trim())
                }
                else -> open = when (val current = open) {
                    is ConsentBlock.Bullet -> current.copy(text = "${current.text} $line")
                    is ConsentBlock.Paragraph -> current.copy(text = "${current.text} $line")
                    else -> ConsentBlock.Paragraph(line)
                }
            }
        }
        close()
        return blocks
    }

    /** Lo que el texto usa y la app no sabe mostrar, línea a línea. Vacía si el texto es publicable. */
    fun problems(text: String): List<String> {
        val found = mutableListOf<String>()
        text.lines().forEachIndexed { index, line ->
            val where = "línea ${index + 1}"
            if (line.isBlank()) return@forEachIndexed
            if (line.first().isWhitespace()) found += "$where: empieza con espacios"
            if (line.startsWith("#") && !line.startsWith(TITLE) && !line.startsWith(HEADING)) {
                found += "$where: solo hay título (# ) y secciones (## )"
            }
            if (NUMBERED.containsMatchIn(line)) found += "$where: lista numerada"
            if (OTHER_BULLET.containsMatchIn(line)) found += "$where: lista que no empieza con un guion"
            if (RULE.matches(line.trim())) found += "$where: raya o subrayado de título"
            line.filter { it in MARKS }.toSet().forEach { found += "$where: el carácter $it" }
            line.forEachIndexed { at, char ->
                val between = at > 0 && at < line.lastIndex && line[at - 1].isLetterOrDigit() && line[at + 1].isLetterOrDigit()
                if (char == '_' && !between) found += "$where: un guion bajo fuera de un identificador"
            }
        }
        val blocks = parse(text)
        if (blocks.firstOrNull() !is ConsentBlock.Title) found += "el texto no empieza con su título (# )"
        if (blocks.count { it is ConsentBlock.Title } > 1) found += "el texto tiene más de un título"
        return found
    }
}

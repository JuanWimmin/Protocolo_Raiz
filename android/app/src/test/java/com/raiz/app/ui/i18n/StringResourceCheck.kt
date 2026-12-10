package com.raiz.app.ui.i18n

import java.io.File
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.InputSource

/**
 * Comprueba los recursos de texto de la app tal como están en el disco: cada
 * `values/strings_<módulo>.xml` (inglés, el idioma por defecto) con su par de `values-es/`.
 *
 * [check] devuelve los problemas como "archivo: clave: qué pasa", o una lista vacía. Lo usan
 * `StringResourcesTest`, con los recursos de la app, y `StringResourceCheckTest`, con ejemplos
 * rotos a propósito para ver que cada regla salta.
 *
 * Reglas: el par existe en los dos sentidos; las mismas claves de cada tipo (`<string>`,
 * `<plurals>`, `<string-array>`); los mismos marcadores `%n$x` por clave; ningún marcador sin
 * posición (`%s`, `%d`); un `%` suelto solo en textos sin marcadores y `%%` solo en textos con
 * ellos; ningún valor vacío, tampoco `""` ni `"  "`; las cantidades de plural de cada idioma;
 * claves en snake_case; `translatable="false"` solo en las claves de [UNTRANSLATABLE], que no
 * aparecen en español; y los textos solo viven en archivos `strings_<módulo>.xml`.
 */
object StringResourceCheck {
    const val ENGLISH = "values"
    const val SPANISH = "values-es"

    /**
     * Las únicas claves que pueden llevar `translatable="false"`. Con el atributo, lint deja de
     * pedir la traducción: en otra clave, un texto visible se quedaría en inglés sin que nada lo
     * avise. Un texto igual en los dos idiomas va en los dos archivos.
     */
    val UNTRANSLATABLE = setOf("app_name")

    /**
     * Cantidades de plural de cada idioma, las de CLDR 42 (Android 14 y el lint de targetSdk 35).
     * Si falta una, Android usa `other`; si sobra, el idioma nunca la elige.
     */
    val QUANTITIES = mapOf(
        ENGLISH to setOf("one", "other"),
        SPANISH to setOf("one", "many", "other"),
    )

    private val FILE_NAME = Regex("strings_[a-z0-9]+(_[a-z0-9]+)*\\.xml")
    private val KEY = Regex("[a-z][a-z0-9]*(_[a-z0-9]+)*")

    // Un marcador con posición: %1$s, %2$d, %1$.2f. Va antes que el de abajo.
    private val POSITIONAL = Regex("""%(\d+)\$[-#+ 0,(]*\d*(?:\.\d+)?([a-zA-Z])""")

    // Un marcador sin posición: %s, %d, %.2f, %<s. Sin la bandera del espacio, a propósito: el
    // "2% al barrio" o "2% to" de un texto sin marcadores es un % suelto, no un "% a" de Java.
    private val UNPOSITIONED = Regex("""%[-#+0,(<]*\d*(?:\.\d+)?[a-zA-Z]""")

    enum class Kind(val tag: String) { STRING("string"), PLURALS("plurals"), ARRAY("string-array") }

    /** Un recurso de texto. [values]: (cantidad o posición, texto); en un `<string>`, uno solo. */
    class Entry(val kind: Kind, val name: String, val translatable: Boolean, val values: List<Pair<String, String>>) {
        /**
         * No se traduce: lleva `translatable="false"` y está en [UNTRANSLATABLE]. Con el atributo y
         * fuera de la lista es un fallo, y la clave se compara como las demás.
         */
        val untranslatable: Boolean get() = !translatable && name in UNTRANSLATABLE
    }

    /** La carpeta `res` del módulo app (Gradle corre los tests desde `android/app`). */
    fun resDir(): File =
        listOf(File("src/main/res"), File("app/src/main/res")).firstOrNull { it.isDirectory }
            ?: error("No encuentro src/main/res desde ${File("").absolutePath}")

    /** Los XML de `values/` y `values-es/`: "values/strings_pay.xml" → su contenido. */
    fun readFolders(res: File = resDir()): Map<String, String> =
        listOf(ENGLISH, SPANISH).flatMap { folder ->
            File(res, folder).listFiles { file -> file.isFile && file.name.endsWith(".xml") }.orEmpty()
                .sortedBy { it.name }
                .map { "$folder/${it.name}" to it.readText() }
        }.toMap()

    /** Los recursos de texto de un XML; los de otros tipos (estilos, colores…) no cuentan. */
    fun entries(xml: String): List<Entry> {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        }
        val root = factory.newDocumentBuilder().parse(InputSource(StringReader(xml))).documentElement
        return root.childElements().mapNotNull { element ->
            val kind = Kind.entries.firstOrNull { it.tag == element.localName } ?: return@mapNotNull null
            val values = when (kind) {
                Kind.STRING -> listOf("" to element.textContent)
                Kind.PLURALS -> element.childElements().map { it.getAttribute("quantity") to it.textContent }
                Kind.ARRAY -> element.childElements().mapIndexed { index, item -> index.toString() to item.textContent }
            }
            Entry(kind, element.getAttribute("name"), element.getAttribute("translatable") != "false", values)
        }
    }

    /** El texto de cada `<string>` de [path], por clave. */
    fun strings(files: Map<String, String>, path: String): Map<String, String> =
        entries(files[path] ?: error("No existe $path"))
            .filter { it.kind == Kind.STRING }
            .associate { it.name to it.values.single().second }

    fun check(files: Map<String, String>): List<String> {
        val problems = mutableListOf<String>()
        val texts = sortedMapOf<String, List<Entry>>()
        for ((path, xml) in files) {
            val parsed = try {
                entries(xml)
            } catch (e: Exception) {
                problems += "$path: no se pudo leer el XML: ${e.message}"
                continue
            }
            if (parsed.isNotEmpty()) texts[path] = parsed
        }
        for ((path, list) in texts) {
            if (!FILE_NAME.matches(path.substringAfter('/'))) {
                problems += "$path: los textos van en un archivo strings_<módulo>.xml"
            }
            list.forEach { checkEntry(path, it, problems) }
        }
        for ((path, list) in texts) {
            val folder = path.substringBefore('/')
            val pairPath = (if (folder == ENGLISH) SPANISH else ENGLISH) + "/" + path.substringAfter('/')
            val pair = texts[pairPath]
            when {
                pair == null && (folder != ENGLISH || list.any { !it.untranslatable }) ->
                    problems += "$path: falta su par $pairPath"
                pair == null -> Unit
                folder == ENGLISH -> compare(path, list, pairPath, pair, problems)
                else -> {
                    val known = pair.map { it.name }.toSet()
                    list.filter { it.name !in known }
                        .forEach { problems += "$path: ${it.name}: sobra, no está en $pairPath" }
                }
            }
        }
        return problems
    }

    private fun compare(enPath: String, english: List<Entry>, esPath: String, spanish: List<Entry>, problems: MutableList<String>) {
        val byName = spanish.associateBy { it.name }
        for (entry in english) {
            val other = byName[entry.name]
            when {
                entry.untranslatable -> if (other != null) {
                    problems += "$esPath: ${entry.name}: no se traduce (translatable=\"false\" en $enPath); quítala"
                }
                other == null -> problems += "$esPath: ${entry.name}: falta (está en $enPath)"
                other.kind != entry.kind ->
                    problems += "$esPath: ${entry.name}: es <${other.kind.tag}> y en $enPath es <${entry.kind.tag}>"
                entry.kind == Kind.ARRAY && other.values.size != entry.values.size ->
                    problems += "$esPath: ${entry.name}: tiene ${other.values.size} elementos y en $enPath ${entry.values.size}"
                entry.kind == Kind.ARRAY -> entry.values.zip(other.values).forEachIndexed { index, (en, es) ->
                    val want = markers(listOf(en)); val have = markers(listOf(es))
                    if (want != have) problems += "$esPath: ${entry.name}[$index]: marcadores $have y en $enPath $want"
                }
                else -> {
                    // En un plural, cada cantidad puede omitir alguno (one: "un punto"): cuenta la unión.
                    val want = markers(entry.values); val have = markers(other.values)
                    if (want != have) problems += "$esPath: ${entry.name}: marcadores $have y en $enPath $want"
                }
            }
        }
    }

    private fun checkEntry(path: String, entry: Entry, problems: MutableList<String>) {
        if (!KEY.matches(entry.name)) {
            problems += "$path: ${entry.name}: la clave va en snake_case y en minúsculas"
        }
        if (!entry.translatable && entry.name !in UNTRANSLATABLE) {
            problems += "$path: ${entry.name}: translatable=\"false\" solo vale para ${UNTRANSLATABLE.sorted()}; " +
                "un texto igual en los dos idiomas va en los dos archivos"
        }
        // Android formatea el texto cuando hay argumentos: en un plural, todas sus cantidades.
        val formatted = entry.kind != Kind.ARRAY && markers(entry.values).isNotEmpty()
        for ((where, text) in entry.values) {
            val label = if (where.isEmpty()) entry.name else "${entry.name}[$where]"
            if (displayed(text).isBlank()) {
                problems += "$path: $label: valor vacío"
                continue
            }
            formatProblems(text, formatted).forEach { problems += "$path: $label: $it" }
        }
        if (entry.kind == Kind.PLURALS) {
            val want = QUANTITIES.getValue(path.substringBefore('/'))
            val have = entry.values.map { it.first }.toSet()
            val missing = want - have
            val extra = have - want
            if (missing.isNotEmpty()) problems += "$path: ${entry.name}: faltan las cantidades ${missing.sorted()}"
            if (extra.isNotEmpty()) {
                problems += "$path: ${entry.name}: sobran las cantidades ${extra.sorted()}: el idioma no las usa"
            }
        }
    }

    /**
     * El texto que deja aapt2 al compilar el recurso, para saber si queda vacío: quita las comillas
     * dobles sin escapar (`""` es la cadena vacía) y resuelve los escapes con barra invertida
     * (comillas, salto de línea, tabulador y unicode de cuatro cifras).
     * No reproduce cómo aapt2 junta los espacios: para "vacío o en blanco" no hace falta.
     */
    private fun displayed(text: String): String = buildString {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            val next = text.getOrNull(i + 1)
            val unicode = if (c == '\\' && next == 'u') unicodeEscape(text, i + 2) else null
            when {
                c == '"' -> i += 1
                unicode != null -> {
                    append(unicode)
                    i += 6
                }
                c == '\\' && next != null -> {
                    append(ESCAPED[next] ?: next)
                    i += 2
                }
                else -> {
                    append(c)
                    i += 1
                }
            }
        }
    }

    private val ESCAPED = mapOf('n' to '\n', 't' to '\t')

    /** El carácter de un `\uXXXX` cuyas cuatro cifras empiezan en [start], o null si no lo es. */
    private fun unicodeEscape(text: String, start: Int): Char? {
        if (start + 4 > text.length) return null
        val hex = text.substring(start, start + 4)
        return if (hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) hex.toInt(16).toChar() else null
    }

    /** Los marcadores con posición, normalizados a `%n$x`. */
    private fun markers(values: List<Pair<String, String>>): Set<String> =
        values.flatMap { (_, text) -> POSITIONAL.findAll(text).map { "%${it.groupValues[1]}$${it.groupValues[2]}" } }
            .toSortedSet()

    private fun formatProblems(text: String, formatted: Boolean): List<String> {
        val problems = mutableListOf<String>()
        var loose = 0
        var escaped = 0
        var i = 0
        while (i < text.length) {
            if (text[i] != '%') {
                i++
                continue
            }
            if (text.startsWith("%%", i) || text.startsWith("%n", i)) {
                if (text[i + 1] == '%') escaped++
                i += 2
                continue
            }
            val positional = POSITIONAL.lengthAt(text, i)
            val unpositioned = if (positional > 0) 0 else UNPOSITIONED.lengthAt(text, i)
            when {
                positional > 0 -> i += positional
                unpositioned > 0 -> {
                    problems += "marcador sin posición \"${text.substring(i, i + unpositioned)}\": usa %1\$s, %2\$d…"
                    i += unpositioned
                }
                else -> {
                    loose++
                    i++
                }
            }
        }
        if (formatted && loose > 0) problems += "un % suelto en un texto con marcadores se escribe %%"
        if (!formatted && escaped > 0) problems += "%% solo va en textos con marcadores: aquí se vería doble"
        return problems
    }

    /** Cuántos caracteres de [text] casan con la expresión justo desde [index]; 0 si ninguno. */
    private fun Regex.lengthAt(text: String, index: Int): Int {
        val matcher = toPattern().matcher(text).region(index, text.length)
        return if (matcher.lookingAt()) matcher.end() - index else 0
    }

    private fun Element.childElements(): List<Element> =
        (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>()
}

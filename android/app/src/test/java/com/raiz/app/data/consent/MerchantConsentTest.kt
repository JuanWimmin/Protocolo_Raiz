package com.raiz.app.data.consent

import com.raiz.app.data.model.RaizResult
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.Files
import java.text.Normalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * El consentimiento del registro de comercio (plan 9.4, "Consentimiento"), contra los archivos del
 * árbol: lo publicado en `docs/consent/` y la copia que muestra la app en `src/main/assets/consent/`.
 *
 * - La copia es byte a byte la publicada, y el hash que manda la app es el SHA-256 del manifiesto.
 * - El manifiesto lleva el SHA-256 de cada texto y está en la forma canónica de
 *   `docs/consent/README.md`; los textos, también (UTF-8 sin BOM, NFC, LF, el Markdown que la app
 *   sabe mostrar).
 * - [published] es el registro de versiones: cada versión publicada con el hash de su manifiesto.
 *   Cambiar un texto cambia su hash en el manifiesto, y con él el hash del manifiesto: el test
 *   falla hasta que el cambio se publique como versión nueva, con archivos nuevos y una línea más
 *   aquí. Una versión publicada nunca cambia de hash.
 */
class MerchantConsentTest {

    /**
     * Las versiones publicadas y el SHA-256 de su manifiesto (`docs/consent/merchant-v<n>.json`).
     * Solo se añaden líneas: el hash de una versión publicada está en cadena, en el `consent` de
     * cada comercio que la aceptó, y en `CONSENT_HASHES` del relayer.
     */
    private val published = mapOf(
        1 to "d5557e806d4d67321451e89df8906b18ed92b007e3bd41726b51dca1d2ec69e8",
    )

    private val version = MerchantConsentSource.CURRENT_VERSION
    private val names = setOf("merchant-v$version.json") + MerchantConsentSource.LANGUAGES.map { "merchant-v$version.$it.md" }

    private fun docsFile(name: String) = File(ConsentFiles.docs, name)

    private fun manifest(v: Int): JsonObject = Json.parseToJsonElement(docsFile("merchant-v$v.json").readText()).jsonObject

    /** La puerta de la app sobre una carpeta: la de los assets del árbol, o una copia alterada. */
    private fun source(root: File = ConsentFiles.assetsRoot) = MerchantConsentSource { path ->
        val file = File(root, path)
        if (!file.isFile) throw FileNotFoundException(path)
        file.inputStream()
    }

    private fun loaded(result: RaizResult<MerchantConsent>): MerchantConsent = when (result) {
        is RaizResult.Success -> result.data
        is RaizResult.Error -> throw AssertionError("no cargó: ${result.code} ${result.message}")
    }

    @Test
    fun laCopiaDeLaAppEsByteAByteLaPublicada() {
        for (name in names) {
            assertTrue("falta docs/consent/$name", docsFile(name).isFile)
            val copy = File(ConsentFiles.assets, name)
            assertTrue("falta la copia de la app de $name", copy.isFile)
            assertTrue("la copia de $name no es la de docs/consent", docsFile(name).readBytes().contentEquals(copy.readBytes()))
        }
        // La app solo lleva la versión que muestra.
        assertEquals(names, ConsentFiles.assets.list().orEmpty().toSet())
    }

    @Test
    fun elManifiestoLlevaElHashDeCadaTexto() {
        val manifest = manifest(version)
        assertEquals(setOf("id", "sha256", "version"), manifest.keys)
        assertEquals(MerchantConsentSource.MANIFEST_ID, manifest.getValue("id").jsonPrimitive.content)
        assertEquals(version.toString(), manifest.getValue("version").jsonPrimitive.content)
        val hashes = manifest.getValue("sha256").jsonObject
        assertEquals(MerchantConsentSource.LANGUAGES, hashes.keys)
        for ((language, hash) in hashes) {
            val name = "merchant-v$version.$language.md"
            assertEquals("sha256 de $name", ConsentFiles.sha256Hex(docsFile(name).readBytes()), hash.jsonPrimitive.content)
        }
    }

    @Test
    fun elManifiestoEstaEnSuFormaCanonica() {
        val bytes = docsFile("merchant-v$version.json").readBytes()
        assertTrue("el manifiesto solo lleva ASCII imprimible y LF", bytes.all { it.toInt() == 0x0A || it.toInt() in 0x20..0x7E })
        val text = bytes.decodeToString()
        assertEquals(CanonicalJson.write(Json.parseToJsonElement(text)), text)
    }

    @Test
    fun losTextosEstanEnSuFormaCanonica() {
        for (language in MerchantConsentSource.LANGUAGES) {
            val name = "merchant-v$version.$language.md"
            val bytes = docsFile(name).readBytes()
            val bom = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
            assertFalse("$name empieza con BOM", bom)
            val text = String(bytes, Charsets.UTF_8)
            assertTrue("$name no es UTF-8 válido", text.toByteArray(Charsets.UTF_8).contentEquals(bytes))
            assertFalse("$name lleva CR", '\r' in text)
            assertFalse("$name lleva tabuladores", '\t' in text)
            assertTrue("$name no acaba en un solo salto de línea", text.endsWith("\n") && !text.endsWith("\n\n"))
            assertTrue("$name no está en NFC", Normalizer.isNormalized(text, Normalizer.Form.NFC))
            text.lines().forEachIndexed { i, line -> assertEquals("$name:${i + 1} acaba en espacios", line.trimEnd(), line) }
            assertEquals("$name usa marcas que la app no muestra", emptyList<String>(), ConsentMarkdown.problems(text))
        }
    }

    @Test
    fun losDosIdiomasTienenLaMismaFormaYLosMismosDatos() {
        val es = docsFile("merchant-v$version.es.md").readText()
        val en = docsFile("merchant-v$version.en.md").readText()
        // Los mismos bloques en el mismo orden: título, secciones, párrafos y elementos de lista.
        assertEquals(ConsentMarkdown.parse(es).map { it::class }, ConsentMarkdown.parse(en).map { it::class })
        assertTrue(ConsentMarkdown.parse(es).first() is ConsentBlock.Title)
        // Las mismas cifras y los mismos identificadores (la función del contrato, el lado de la celda).
        val facts = Regex("""\d+|[a-z]+(?:_[a-z]+)+""")
        assertEquals(facts.findAll(es).map { it.value }.toSet(), facts.findAll(en).map { it.value }.toSet())
    }

    @Test
    fun elHashQueMandaLaAppEsElDelManifiesto() {
        val expected = ConsentFiles.sha256Hex(docsFile("merchant-v$version.json").readBytes())
        for (language in MerchantConsentSource.LANGUAGES) {
            val consent = loaded(source().load(language))
            assertEquals(expected, consent.manifestSha256)
            assertEquals(version, consent.version)
            assertEquals(language, consent.language)
            assertEquals(docsFile("merchant-v$version.$language.md").readText(), consent.text)
        }
        // Una app en otro idioma muestra el texto inglés, con el mismo hash.
        val other = loaded(source().load("fr"))
        assertEquals(MerchantConsentSource.DEFAULT_LANGUAGE, other.language)
        assertEquals(expected, other.manifestSha256)
    }

    @Test
    fun unTextoQueNoCasaConElManifiestoNoSeMuestra() {
        val copy = Files.createTempDirectory("consent").toFile()
        try {
            ConsentFiles.assets.copyRecursively(File(copy, "consent"))
            val spanish = File(copy, "consent/merchant-v$version.es.md")
            spanish.appendText("Una frase de más.\n")
            assertTrue(source(copy).load("es") is RaizResult.Error)
            // El inglés sigue casando: se carga.
            assertTrue(source(copy).load("en") is RaizResult.Success)
            // Sin manifiesto no hay consentimiento que mostrar.
            File(copy, "consent/merchant-v$version.json").delete()
            assertTrue(source(copy).load("en") is RaizResult.Error)
        } finally {
            copy.deleteRecursively()
        }
    }

    @Test
    fun ningunaVersionPublicadaCambiaDeHash() {
        val manifestName = Regex("""merchant-v([1-9][0-9]*)\.json""")
        val manifests = ConsentFiles.docs.listFiles().orEmpty()
            .mapNotNull { file -> manifestName.matchEntire(file.name)?.let { it.groupValues[1].toInt() to file } }
            .toMap()
        assertEquals("cada manifiesto de docs/consent está en el registro, y cada versión del registro tiene manifiesto", published.keys, manifests.keys)
        for ((v, hash) in published) {
            assertEquals(
                "el manifiesto de la versión $v cambió: un texto nuevo se publica como versión nueva (docs/consent/README.md)",
                hash,
                ConsentFiles.sha256Hex(manifests.getValue(v).readBytes()),
            )
            val manifest = manifest(v)
            assertEquals(v.toString(), manifest.getValue("version").jsonPrimitive.content)
            for ((language, textHash) in manifest.getValue("sha256").jsonObject) {
                val name = "merchant-v$v.$language.md"
                assertEquals("$name cambió", textHash.jsonPrimitive.content, ConsentFiles.sha256Hex(docsFile(name).readBytes()))
            }
        }
        assertEquals("la app muestra la última versión publicada", published.keys.max(), MerchantConsentSource.CURRENT_VERSION)
    }

    /** La forma canónica de `docs/consent/README.md`, escrita a mano: la referencia del test. */
    private object CanonicalJson {
        fun write(element: JsonElement): String = value(element, "") + "\n"

        private fun value(element: JsonElement, indent: String): String = when (element) {
            is JsonObject -> if (element.isEmpty()) {
                "{}"
            } else {
                element.entries.sortedBy { it.key }.joinToString(",\n", "{\n", "\n$indent}") { (key, item) ->
                    "$indent  ${string(key)}: ${value(item, "$indent  ")}"
                }
            }
            is JsonArray -> if (element.isEmpty()) {
                "[]"
            } else {
                element.joinToString(",\n", "[\n", "\n$indent]") { "$indent  ${value(it, "$indent  ")}" }
            }
            is JsonPrimitive -> if (element.isString) string(element.content) else element.content
        }

        /** Solo ASCII imprimible sin comillas ni barras: así no hay escapes que decidir. */
        private fun string(text: String): String {
            require(text.all { it in ' '..'~' && it != '"' && it != '\\' }) { "cadena fuera de la forma canónica: $text" }
            return "\"$text\""
        }
    }
}

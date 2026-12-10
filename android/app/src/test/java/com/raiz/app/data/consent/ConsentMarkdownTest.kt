package com.raiz.app.data.consent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** El Markdown de los textos del consentimiento: lo poco que la app sabe mostrar, y nada más. */
class ConsentMarkdownTest {

    @Test
    fun leeTituloSeccionesListasYParrafos() {
        val text = "# Título\n\nUn párrafo\nen dos líneas.\n\n## Sección\n\n- uno\n- dos\n\nOtro párrafo con deregister_merchant.\n"
        assertEquals(
            listOf(
                ConsentBlock.Title("Título"),
                ConsentBlock.Paragraph("Un párrafo en dos líneas."),
                ConsentBlock.Heading("Sección"),
                ConsentBlock.Bullet("uno"),
                ConsentBlock.Bullet("dos"),
                ConsentBlock.Paragraph("Otro párrafo con deregister_merchant."),
            ),
            ConsentMarkdown.parse(text),
        )
        assertEquals(emptyList<String>(), ConsentMarkdown.problems(text))
    }

    @Test
    fun senalaLoQueLaAppNoSabeMostrar() {
        val unsupported = listOf(
            "**negrita**",
            "texto *énfasis*",
            "* lista con asterisco",
            "`código`",
            "[enlace](https://raizapp.xyz)",
            "### Subsección",
            "#Título sin espacio",
            "1. lista numerada",
            "> cita",
            "<b>html</b>",
            "| tabla |",
            "texto _énfasis_",
            "escape \\*",
            "entidad &amp;",
        )
        for (line in unsupported) {
            assertTrue("no lo señaló: $line", ConsentMarkdown.problems("# T\n\n$line\n").isNotEmpty())
        }
        // Un segundo título: el texto tiene uno solo, arriba.
        assertTrue(ConsentMarkdown.problems("# T\n\nTexto.\n\n# Otro\n").isNotEmpty())
    }
}

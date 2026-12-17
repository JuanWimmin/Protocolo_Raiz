package com.raiz.app.a11y

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull

/**
 * La regla de este paquete: lo que se puede pulsar dice qué es. Mira el árbol semántico fusionado de
 * Compose, donde un botón lleva el texto y las descripciones de lo que tiene dentro; un control dentro de
 * otro es un nodo aparte y necesita su propia etiqueta.
 *
 *  - **Se puede pulsar** lo que un lector de pantalla ofrece accionar: un botón o un enlace, un interruptor
 *    o una casilla, un campo de texto y un deslizador. También deshabilitado: el lector se para en él y lo
 *    lee.
 *  - **Su etiqueta** es un texto o una descripción. Lo que la persona escribe en un campo no lo es: no dice
 *    qué campo es, y el texto de ejemplo desaparece al escribir.
 *
 * No ve lo que se toca sin decírselo a la semántica (`pointerInput` a secas) ni las vistas nativas.
 */
object ClickableLabels {

    /** Lo que falla en [roots], dicho para encontrarlo, o `null`. [controls]: lo que se espera poder pulsar, como mínimo. */
    fun problem(where: String, roots: List<SemanticsNode>, controls: Int): String? {
        val found = roots.flatMapIndexed { index, root -> walk(root, "$index") }.withTextBefore().filter { it.node.isControl }
        val unlabeled = found.filterNot { it.node.hasLabel }
        return when {
            unlabeled.isNotEmpty() ->
                "$where: ${unlabeled.size} de ${found.size} nodos que se pueden pulsar no tienen texto ni descripción:\n" +
                    unlabeled.joinToString("\n") { "  - ${it.describe()}" }
            found.size < controls ->
                "$where: se esperaban al menos $controls nodos que se pueden pulsar y hay ${found.size}. ¿Se montó el estado entero?"
            else -> null
        }
    }

    /** Un nodo del árbol y su posición: el índice de cada hijo desde la raíz ("0.1.4"). */
    private class Placed(val node: SemanticsNode, val position: String, val textBefore: String? = null) {
        fun describe(): String {
            val tag = node.config.getOrNull(SemanticsProperties.TestTag)
            val bounds = node.boundsInRoot
            return listOfNotNull(
                if (tag != null) "testTag \"$tag\"" else "sin testTag",
                "posición $position del árbol",
                node.kind,
                textBefore?.let { "después de \"$it\"" },
                "en [${bounds.left.toInt()}, ${bounds.top.toInt()}, ${bounds.right.toInt()}, ${bounds.bottom.toInt()}] px",
            ).joinToString(", ")
        }
    }

    private fun walk(node: SemanticsNode, position: String): List<Placed> =
        listOf(Placed(node, position)) + node.children.flatMapIndexed { index, child -> walk(child, "$position.$index") }

    /** Con el último texto que aparece antes de cada nodo: en una pantalla sin `testTag`, es lo que lo sitúa. */
    private fun List<Placed>.withTextBefore(): List<Placed> {
        var last: String? = null
        return map { placed ->
            Placed(placed.node, placed.position, last).also { placed.node.texts.lastOrNull { text -> text.isNotBlank() }?.let { last = it } }
        }
    }

    private val SemanticsNode.isControl: Boolean
        get() = SemanticsActions.OnClick in config ||
            SemanticsProperties.ToggleableState in config ||
            SemanticsActions.SetText in config ||
            SemanticsActions.SetProgress in config

    private val SemanticsNode.hasLabel: Boolean get() = texts.any { it.isNotBlank() }

    /** Los textos y las descripciones del nodo, suyos o fusionados de sus hijos. */
    private val SemanticsNode.texts: List<String>
        get() = config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() +
            config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private val SemanticsNode.kind: String
        get() = when {
            SemanticsActions.SetText in config -> "campo de texto"
            SemanticsActions.SetProgress in config -> "deslizador"
            else -> config.getOrNull(SemanticsProperties.Role)?.toString() ?: "sin rol"
        } + if (SemanticsProperties.Disabled in config) " deshabilitado" else ""
}

package com.raiz.app.ui.util

import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/**
 * El nombre de un botón mientras trabaja ([busy]). Entonces enseña el indicador de progreso en lugar de
 * su texto, y sin esto un lector de pantalla diría "botón" y nada más. [label] es ese texto.
 */
fun Modifier.busyLabel(busy: Boolean, label: String): Modifier =
    if (busy) semantics { contentDescription = label } else this

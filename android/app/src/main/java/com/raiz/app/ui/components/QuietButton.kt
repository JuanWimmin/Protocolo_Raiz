package com.raiz.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role

/**
 * Un botón que no cambia al tocarlo. Con `pointerInput` a secas se ve y se toca igual, pero un lector de pantalla no sabe que
 * se puede pulsar.
 */
fun Modifier.quietButton(onClick: () -> Unit): Modifier =
    clickable(interactionSource = null, indication = null, role = Role.Button, onClick = onClick)

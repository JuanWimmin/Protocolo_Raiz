package com.raiz.app.ui.components

import androidx.annotation.StringRes
import com.raiz.app.R
import com.raiz.app.data.model.PassportLevel

/**
 * El nombre del nivel del passport en el idioma de la app. `PassportLevel.label` sigue en español en
 * la capa de datos hasta su bloque (Bz); `PassportLevelTextsTest` comprueba que el texto en español
 * de cada recurso es ese mismo `label`.
 */
@StringRes
internal fun PassportLevel.textRes(): Int = when (this) {
    PassportLevel.BROTE -> R.string.components_passport_level_sprout
    PassportLevel.SEMILLA -> R.string.components_passport_level_seed
    PassportLevel.RAIZ -> R.string.components_passport_level_root
    PassportLevel.BOSQUE -> R.string.components_passport_level_forest
}

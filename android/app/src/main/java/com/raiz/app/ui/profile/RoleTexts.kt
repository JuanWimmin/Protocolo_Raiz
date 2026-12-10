package com.raiz.app.ui.profile

import androidx.annotation.StringRes
import com.raiz.app.R
import com.raiz.app.data.model.UserRole

/**
 * El nombre del rol en el idioma de la app, para el chip de la cabecera del perfil. `UserRole.label`
 * sigue en español en la capa de datos hasta su bloque (Bz); `RoleTextsTest` comprueba que el texto
 * en español de cada recurso es ese mismo `label`.
 */
@StringRes
internal fun UserRole.textRes(): Int = when (this) {
    UserRole.TOURIST -> R.string.profile_role_tourist
    UserRole.RESIDENT -> R.string.profile_role_resident
    UserRole.MERCHANT -> R.string.profile_role_merchant
}

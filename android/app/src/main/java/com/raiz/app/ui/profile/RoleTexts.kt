package com.raiz.app.ui.profile

import androidx.annotation.StringRes
import com.raiz.app.R
import com.raiz.app.data.model.UserRole

/** El nombre del rol en el idioma de la app, para el chip de la cabecera del perfil. */
@StringRes
internal fun UserRole.textRes(): Int = when (this) {
    UserRole.TOURIST -> R.string.profile_role_tourist
    UserRole.RESIDENT -> R.string.profile_role_resident
    UserRole.MERCHANT -> R.string.profile_role_merchant
}

package com.raiz.app.ui.profile

import com.raiz.app.R
import com.raiz.app.data.model.UserRole
import com.raiz.app.ui.i18n.StringResourceCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cada rol tiene su texto en el perfil, y en español es el que la app ya mostraba. */
class RoleTextsTest {

    @Test
    fun `cada rol tiene su texto y en espanol no cambia`() {
        val names = R.string::class.java.fields.associate { it.getInt(null) to it.name }
        val files = StringResourceCheck.readFolders()
        val english = StringResourceCheck.strings(files, "values/strings_profile.xml")
        val spanish = StringResourceCheck.strings(files, "values-es/strings_profile.xml")
        val keys = UserRole.entries.map { names.getValue(it.textRes()) }
        assertEquals("una clave por rol: $keys", UserRole.entries.size, keys.toSet().size)
        val shown = listOf("Pagador", "Residente del territorio", "Comerciante")
        for ((role, key) in UserRole.entries.zip(keys)) {
            assertTrue("$role → $key", key.startsWith("profile_role_"))
            assertTrue("$key no tiene texto en inglés", english[key]?.isNotBlank() == true)
            assertEquals("$key en español", shown[role.ordinal], spanish[key])
        }
    }
}

package com.raiz.app.ui.components

import com.raiz.app.R
import com.raiz.app.data.model.PassportLevel
import com.raiz.app.ui.i18n.StringResourceCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cada nivel del passport tiene su texto, y en español es el que la app ya mostraba. */
class PassportLevelTextsTest {

    @Test
    fun `cada nivel tiene su texto y en espanol no cambia`() {
        val names = R.string::class.java.fields.associate { it.getInt(null) to it.name }
        val files = StringResourceCheck.readFolders()
        val english = StringResourceCheck.strings(files, "values/strings_components.xml")
        val spanish = StringResourceCheck.strings(files, "values-es/strings_components.xml")
        val keys = PassportLevel.entries.map { names.getValue(it.textRes()) }
        assertEquals("una clave por nivel: $keys", PassportLevel.entries.size, keys.toSet().size)
        val shown = listOf("Brote", "Semilla", "Raíz", "Bosque")
        for ((level, key) in PassportLevel.entries.zip(keys)) {
            assertTrue("$level → $key", key.startsWith("components_passport_level_"))
            assertTrue("$key no tiene texto en inglés", english[key]?.isNotBlank() == true)
            assertEquals("$key en español", shown[level.ordinal], spanish[key])
        }
    }
}

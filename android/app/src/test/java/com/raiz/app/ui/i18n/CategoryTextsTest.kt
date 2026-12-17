package com.raiz.app.ui.i18n

import com.raiz.app.R
import com.raiz.app.data.model.MerchantCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Cada categoría de comercio tiene su texto, y en español es el que la app ya mostraba. */
class CategoryTextsTest {

    @Test
    fun `cada categoria tiene su texto y en espanol no cambia`() {
        val names = R.string::class.java.fields.associate { it.getInt(null) to it.name }
        val files = StringResourceCheck.readFolders()
        val english = StringResourceCheck.strings(files, "values/strings_common.xml")
        val spanish = StringResourceCheck.strings(files, "values-es/strings_common.xml")
        val keys = MerchantCategory.entries.map { names.getValue(it.textRes()) }
        assertEquals("una clave por categoría: $keys", MerchantCategory.entries.size, keys.toSet().size)
        val shown = listOf("Café", "Restaurante", "Artesanía", "Tienda", "Cultura", "Hospedaje", "Otro")
        for ((category, key) in MerchantCategory.entries.zip(keys)) {
            assertTrue("$category → $key", key.startsWith("common_category_"))
            assertTrue("$key no tiene texto en inglés", english[key]?.isNotBlank() == true)
            assertEquals("$key en español", shown[category.ordinal], spanish[key])
        }
    }
}

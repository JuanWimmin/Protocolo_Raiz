package com.raiz.app.privacy

import com.raiz.app.ui.become_merchant.RegistrationHarness
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test

/**
 * Frontera de privacidad (2), plan 9.4: el registro no envía nombre si el campo quedó vacío. El
 * relayer de R3 acepta el cuerpo sin `name` y manda al contrato la cadena vacía; la app no manda la
 * clave. Un campo con solo espacios (o con caracteres que el campo no admite) cuenta como vacío.
 *
 * Lo que no cubre: el nombre que sí se da es público en la cadena, en los datos del comercio y en los
 * argumentos de la transacción que firma el operador; el texto del consentimiento lo dice.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class EmptyNameTest {

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun conElCampoVacioElCuerpoNoLlevaNombre() = runTest {
        for (typed in listOf("", "   ", "  ", "\t\n")) {
            val h = RegistrationHarness(this)
            h.throughInfo(name = typed)
            h.vm.onMapTapped(10.421537, -75.547812, atOpeningView = false)
            h.submit()
            val body = h.registrations.singleOrNull() ?: throw AssertionError("\"$typed\": no salió el registro")
            assertFalse("\"$typed\": el cuerpo lleva name: ${body.body}", "name" in body.json)
            assertFalse("\"$typed\": el texto del cuerpo nombra name", "\"name\"" in body.body)
        }
    }

    @Test
    fun conNombreElCuerpoLoLlevaSinEspaciosDeMas() = runTest {
        // Control: la clave sí sale cuando hay nombre, así que la ausencia de arriba no es ciega.
        val h = RegistrationHarness(this)
        h.throughInfo(name = "  Café Luna ")
        h.vm.onMapTapped(10.421537, -75.547812, atOpeningView = false)
        h.submit()
        assertEquals("Café Luna", h.registrations.single().json.getValue("name").jsonPrimitive.content)
    }
}

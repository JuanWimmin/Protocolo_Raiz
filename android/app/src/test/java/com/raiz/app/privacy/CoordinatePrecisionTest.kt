package com.raiz.app.privacy

import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.ui.become_merchant.AddressSearch
import com.raiz.app.ui.become_merchant.AddressSearchResult
import com.raiz.app.ui.become_merchant.RegistrationHarness
import java.math.BigDecimal
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Frontera de privacidad (1), plan 9.4: ningún argumento hacia un contrato ni ningún cuerpo hacia el
 * relayer lleva una coordenada con más de tres decimales. Recorre el registro entero (consentimiento,
 * datos, mapa, envío) para cada posición de una batería que incluye los bordes de celda, los dos
 * signos, el cero y los extremos, eligiendo la posición de las dos formas que tiene la pantalla:
 * tocando el mapa y buscando una dirección. Mira lo que sale (el cuerpo al relayer y los argumentos de
 * cada llamada al invocador falso) y lo que queda en el estado del registro en curso.
 *
 * Lo que no cubre:
 * - la búsqueda de direcciones: el texto que se escribe va a Mapbox (`MapboxAddressSearch`), que
 *   devuelve la posición exacta. Aquí la búsqueda es de mentira: el test solo mira qué hace la app
 *   con la respuesta;
 * - las peticiones del SDK de Mapbox (teselas del mapa, telemetría), que ven la zona que se mira;
 * - lo que el relayer haga con el cuerpo y lo que la cadena publica: la celda queda pública en el
 *   evento `merchant_registered` y en los datos del comercio.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CoordinatePrecisionTest {

    /** Posición elegida → la celda que tiene que salir, en milésimas. */
    private data class Case(val latitude: Double, val longitude: Double, val cell: GeoPointE3)

    private val battery = listOf(
        Case(10.421537, -75.547812, GeoPointE3(10_422, -75_548)),
        // Empates: la mitad lejos del cero, en los dos signos.
        Case(10.4215, -75.5475, GeoPointE3(10_422, -75_548)),
        Case(10.42149999, -75.54749999, GeoPointE3(10_421, -75_547)),
        Case(4.5965, -74.0725, GeoPointE3(4_597, -74_073)),
        // Alrededor del cero.
        Case(0.0005, -0.0005, GeoPointE3(1, -1)),
        Case(-0.00049999, 0.00049999, GeoPointE3(0, 0)),
        // Los extremos del rango.
        Case(89.9995, 179.9995, GeoPointE3(90_000, 180_000)),
        Case(-89.9995, -179.9995, GeoPointE3(-90_000, -180_000)),
        // Otros hemisferios, sin empate.
        Case(-33.448912, -70.669265, GeoPointE3(-33_449, -70_669)),
        Case(51.50735, -0.12776, GeoPointE3(51_507, -128)),
    )

    @Before
    fun setUp() = Dispatchers.setMain(StandardTestDispatcher())

    @After
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun tocandoElMapaNadaSaleNiQuedaConMasDeTresDecimales() = runTest {
        for (case in battery) {
            val h = RegistrationHarness(this)
            h.throughInfo()
            h.vm.onMapTapped(case.latitude, case.longitude, atOpeningView = false)
            h.submit()
            check(h, case)
        }
    }

    @Test
    fun buscandoUnaDireccionNadaSaleNiQuedaConMasDeTresDecimales() = runTest {
        for (case in battery) {
            val h = RegistrationHarness(this, addressSearch = AddressSearch { AddressSearchResult.Found(case.latitude, case.longitude) })
            h.throughInfo()
            h.vm.onAddressQueryChanged("Calle del Cuartel 36")
            h.vm.searchAddress()
            h.idle()
            h.submit()
            check(h, case)
        }
    }

    @Test
    fun elDetectorVeUnaCoordenadaConMasDecimales() {
        val latitude = BigDecimal("10.421537")
        // Las formas en que podría salir: millonésimas de v1, grados con decimales, una cadena, a medias.
        for (leak in listOf("""{"latE6":10421537}""", """{"lat":10.421537}""", """{"lat":"10.421537"}""", """{"latE4":104215}""")) {
            assertTrue(leak, PrivacyProbe.leaks(PrivacyProbe.numbers(Json.parseToJsonElement(leak)), latitude).isNotEmpty())
        }
        // La celda no es una fuga, tampoco cerca del cero; un hex no aporta cifras.
        assertTrue(PrivacyProbe.leaks(PrivacyProbe.numbers(Json.parseToJsonElement("""{"latE3":10422}""")), latitude).isEmpty())
        assertTrue(PrivacyProbe.leaks(listOf(BigDecimal.ONE, BigDecimal.ONE.negate(), BigDecimal(4)), BigDecimal("0.0005")).isEmpty())
        assertTrue(PrivacyProbe.leaks(listOf(BigDecimal("0.0005")), BigDecimal("0.0005")).isNotEmpty())
        assertTrue(PrivacyProbe.numbers(Json.parseToJsonElement("""{"consent":"5a5a"}""")).isEmpty())
        // Un estado que guardara el punto: el detector lo ve en sus campos, también dentro de otro objeto.
        data class Picked(val latitude: Double, val cell: GeoPointE3)
        val picked = PrivacyProbe.fieldNumbers(listOf(Picked(10.421537, GeoPointE3(10_422, -75_548))))
        assertEquals(listOf(BigDecimal("10.421537")), PrivacyProbe.leaks(picked, latitude))
        assertTrue(picked.contains(BigDecimal(10_422)))
    }

    private fun check(h: RegistrationHarness, case: Case) {
        val label = "${case.latitude}, ${case.longitude}"
        val coordinates = listOf(BigDecimal.valueOf(case.latitude), BigDecimal.valueOf(case.longitude))

        // Lo que sale hacia el relayer: un registro, con la celda y nada más que la diga.
        val body = h.registrations.singleOrNull()?.json ?: throw AssertionError("$label: no salió el registro (${h.requests.size} peticiones)")
        assertEquals(label, case.cell.latE3, body.getValue("latE3").jsonPrimitive.int)
        assertEquals(label, case.cell.lngE3, body.getValue("lngE3").jsonPrimitive.int)
        assertEquals(label, setOf("address", "territoryId", "category", "latE3", "lngE3", "consent"), body.keys)
        for (request in h.requests) {
            val numbers = PrivacyProbe.numbers(Json.parseToJsonElement(request.body))
            for (coordinate in coordinates) {
                assertEquals("$label: ${request.path} dice $coordinate", emptyList<BigDecimal>(), PrivacyProbe.leaks(numbers, coordinate))
            }
        }

        // Lo que sale hacia los contratos: los argumentos de cada llamada al invocador.
        assertTrue("$label: el registro lee los territorios de v2", h.invoker.calls.isNotEmpty())
        val arguments = h.invoker.calls.flatMap { call -> call.args.flatMap { PrivacyProbe.numbers(it.value) } }
        for (coordinate in coordinates) {
            assertEquals("$label: argumento a un contrato", emptyList<BigDecimal>(), PrivacyProbe.leaks(arguments, coordinate))
        }

        // Lo que queda en el registro en curso: la celda, no el punto.
        assertEquals(label, case.cell, h.state.cell)
        val kept = PrivacyProbe.fieldNumbers(h.state)
        assertTrue("$label: el estado guarda al menos la celda", kept.contains(BigDecimal(case.cell.latE3)))
        for (coordinate in coordinates) {
            assertEquals("$label: el estado guarda $coordinate", emptyList<BigDecimal>(), PrivacyProbe.leaks(kept, coordinate))
        }
    }
}

package com.raiz.app.data.model.v2

import java.math.BigDecimal
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * La regla de redondeo de la posición elegida en el mapa (plan 9.4, "Registro de comercio"; D-45):
 * a la milésima de grado, la mitad lejos del cero, sobre el decimal más corto del `Double`. La
 * batería recorre los bordes de celda en los dos signos, el cero, los polos y el antimeridiano.
 */
class GeoCellTest {

    private fun lat(degrees: Double): Int? = GeoCell.fromDegrees(degrees, 0.0)?.latE3

    private fun lng(degrees: Double): Int? = GeoCell.fromDegrees(0.0, degrees)?.lngE3

    /** Grados → milésimas esperadas, para la latitud y para la longitud. */
    private val battery = listOf(
        // Dentro de una celda, lejos de los bordes.
        10.421537 to 10_422,
        -75.547812 to -75_548,
        4.597 to 4_597,
        // Los dos bordes de la celda 10 422: [10,4215; 10,4225).
        10.4215 to 10_422,
        10.42149999 to 10_421,
        10.42249999 to 10_422,
        10.4225 to 10_423,
        // Los dos bordes de la celda -75 548: (-75,5485; -75,5475]. Empates lejos del cero.
        -75.5475 to -75_548,
        -75.54749999 to -75_547,
        -75.54849999 to -75_548,
        -75.5485 to -75_549,
        // El cero: la celda 0 es (-0,0005; 0,0005).
        0.0 to 0,
        -0.0 to 0,
        0.00049999 to 0,
        -0.00049999 to 0,
        0.0005 to 1,
        -0.0005 to -1,
        // Un decimal que en binario queda por debajo del empate (4,5965 = 4,59649999…): cuenta el decimal.
        4.5965 to 4_597,
        -4.5965 to -4_597,
        1.0005 to 1_001,
        // Cerca de los polos.
        89.9995 to 90_000,
        -89.9995 to -90_000,
        89.99949999 to 89_999,
        90.0 to 90_000,
        -90.0 to -90_000,
    )

    @Test
    fun laLatitudSeRedondeaALaMilesimaConLaMitadLejosDelCero() {
        for ((degrees, expected) in battery) {
            assertEquals("latitud $degrees", expected, lat(degrees))
        }
    }

    @Test
    fun laLongitudSigueLaMismaRegla() {
        for ((degrees, expected) in battery) {
            assertEquals("longitud $degrees", expected, lng(degrees))
        }
        assertEquals(180_000, lng(179.9995))
        assertEquals(-180_000, lng(-179.9995))
        assertEquals(180_000, lng(180.0))
        assertEquals(-180_000, lng(-180.0))
    }

    @Test
    fun unaLongitudFueraDeRangoDaLaVueltaAlMundo() {
        // El mapa repite el mundo a los lados: el mismo meridiano, con 360° de más o de menos.
        assertEquals(-75_548, lng(-75.547812 + 360.0))
        assertEquals(-75_548, lng(-75.547812 - 360.0))
        assertEquals(-179_000, lng(181.0))
        assertEquals(179_000, lng(-181.0))
        assertEquals(180_000, lng(540.0))
        assertEquals(-180_000, lng(-540.0))
        // 180,0004 es -179,9996, que redondea a -180,000: el mismo meridiano que 180.
        assertEquals(-180_000, lng(180.0004))
    }

    @Test
    fun unaPosicionImposibleNoDaCelda() {
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 90.0001, -90.0001, 120.0)) {
            assertNull("latitud $bad", GeoCell.fromDegrees(bad, 0.0))
        }
        for (bad in listOf(Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY)) {
            assertNull("longitud $bad", GeoCell.fromDegrees(0.0, bad))
        }
    }

    @Test
    fun laCeldaDibujadaContieneElPuntoElegido() {
        val random = Random(20261209L)
        repeat(2_000) {
            val latitude = -89.0 + random.nextDouble() * 178.0
            val longitude = -179.0 + random.nextDouble() * 358.0
            val cell = GeoCell.fromDegrees(latitude, longitude)!!
            val corners = GeoCell.corners(cell)
            assertEquals(5, corners.size)
            assertEquals("el anillo se cierra", corners.first(), corners.last())
            val south = corners.minOf { it.latitude }
            val north = corners.maxOf { it.latitude }
            val west = corners.minOf { it.longitude }
            val east = corners.maxOf { it.longitude }
            assertTrue("$latitude en [$south, $north]", latitude in south..north)
            assertTrue("$longitude en [$west, $east]", longitude in west..east)
            // Una milésima de grado de lado, centrada en la celda.
            assertEquals(0.001, north - south, 1e-9)
            assertEquals(0.001, east - west, 1e-9)
            assertEquals(cell.latitude.toDouble(), (north + south) / 2, 1e-9)
            assertEquals(cell.longitude.toDouble(), (east + west) / 2, 1e-9)
        }
    }

    @Test
    fun laCeldaEsLaQueSeEnviaConTresDecimales() {
        val cell = GeoCell.fromDegrees(10.421537, -75.547812)!!
        assertEquals(GeoPointE3(10_422, -75_548), cell)
        assertEquals(BigDecimal("10.422"), cell.latitude)
        assertEquals(BigDecimal("-75.548"), cell.longitude)
    }
}

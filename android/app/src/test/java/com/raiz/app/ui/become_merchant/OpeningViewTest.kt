package com.raiz.app.ui.become_merchant

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [OpeningView]: dónde abre el mapa del registro y cuándo la cámara sigue ahí. */
class OpeningViewTest {

    @Test
    fun laCamaraComoAbrioElMapaSigueAhi() {
        assertTrue(OpeningView.isAt(OpeningView.LATITUDE, OpeningView.LONGITUDE, OpeningView.ZOOM))
        // El redondeo de la cámara, de décimas de milímetro, no cuenta como moverla.
        assertTrue(OpeningView.isAt(OpeningView.LATITUDE + 1e-9, OpeningView.LONGITUDE - 1e-9, OpeningView.ZOOM + 1e-6))
    }

    @Test
    fun moverOAcercarElMapaYaNoEsComoAbrio() {
        val metro = 1e-5 // algo más de un metro, en grados
        val movidas = listOf(
            Triple(OpeningView.LATITUDE + metro, OpeningView.LONGITUDE, OpeningView.ZOOM),
            Triple(OpeningView.LATITUDE, OpeningView.LONGITUDE - metro, OpeningView.ZOOM),
            Triple(OpeningView.LATITUDE, OpeningView.LONGITUDE, OpeningView.ZOOM + 0.5),
            Triple(OpeningView.LATITUDE, OpeningView.LONGITUDE, OpeningView.ZOOM - 1.0),
            // La cámara de quien movió el mapa hasta su negocio en La Candelaria, en Bogotá.
            Triple(4.597, -74.072, 17.0),
        )
        for ((latitude, longitude, zoom) in movidas) {
            assertFalse("($latitude, $longitude, zoom $zoom)", OpeningView.isAt(latitude, longitude, zoom))
        }
    }
}

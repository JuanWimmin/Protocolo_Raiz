package com.raiz.app.ui.become_merchant

import kotlin.math.abs

/**
 * Dónde abre el mapa del paso 3 mientras no hay celda: el Centro Histórico de Cartagena, como el
 * primer territorio de la demo de v1, a zoom 15.
 *
 * Un toque con la cámara todavía ahí no elige celda ([BecomeMerchantViewModel.onMapTapped]): quien
 * toca sin haber movido el mapa casi nunca tiene el negocio en ese cuadro. Así quedó en Cartagena
 * un comercio de La Candelaria, que está en Bogotá.
 */
internal object OpeningView {
    const val LATITUDE = 10.4215
    const val LONGITUDE = -75.5478
    const val ZOOM = 15.0

    // Holgura para el redondeo de la cámara: una millonésima de grado son 11 cm, y mover el mapa a
    // mano lo desplaza metros. Un cambio de zoom, por pequeño que sea, también cuenta como moverlo.
    private const val DEGREES_TOLERANCE = 1e-6
    private const val ZOOM_TOLERANCE = 1e-3

    /** Si la cámara sigue donde abrió el mapa: sin moverla ni acercarla o alejarla. */
    fun isAt(latitude: Double, longitude: Double, zoom: Double): Boolean =
        abs(latitude - LATITUDE) <= DEGREES_TOLERANCE &&
            abs(longitude - LONGITUDE) <= DEGREES_TOLERANCE &&
            abs(zoom - ZOOM) <= ZOOM_TOLERANCE
}

package com.raiz.app.data.model.v2

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * La celda de una ubicación: la posición redondeada a la milésima de grado, como la guarda el Pool
 * (`lat_e3` y `lng_e3`). Una milésima de grado son unos 111 m de norte a sur (plan, línea 1231) y
 * como mucho otro tanto de este a oeste. Es lo único de la ubicación que sale del teléfono: el
 * registro de comercio redondea aquí la posición en el momento de elegirla (tocando el mapa o
 * buscando una dirección) y no guarda la posición sin redondear.
 *
 * ## La regla de redondeo
 *
 * 1. Los grados se leen como el decimal más corto que escribe el `Double` ([BigDecimal.valueOf]):
 *    10,4215 es 10,4215, y no el valor binario que guarda el `Double` (10,42149999999999998…). Lo
 *    que se ve escrito es lo que se redondea.
 * 2. La longitud se lleva a [−180, 180] sumando o restando vueltas de 360°: 181 es −179.
 * 3. Se redondea a la milésima más cercana y **un empate se aleja del cero**
 *    ([RoundingMode.HALF_UP] de `BigDecimal`): 10,4215 da 10,422 y −75,5475 da −75,548; 0,0005 da
 *    0,001 y −0,0005 da −0,001. El redondeo es simétrico: −x da la celda opuesta a la de x.
 * 4. Una latitud fuera de [−90, 90], o un valor que no es finito, no tiene celda: `null`.
 *
 * Así, la celda de centro c (en milésimas) tiene los puntos a menos de media milésima de c, y un
 * borde exacto de media milésima es de la celda más lejana del cero. La misma regla está en
 * `docs/consent/README.md`, y la prueba `GeoCellTest` con los bordes de celda.
 */
object GeoCell {

    /** Media milésima de grado: del centro de la celda a cada borde. */
    private val HALF_CELL = BigDecimal("0.0005")
    private val LATITUDE_LIMIT = BigDecimal(90)
    private val HALF_TURN = BigDecimal(180)
    private val TURN = BigDecimal(360)

    /** Una esquina de la celda, en grados. */
    data class Corner(val latitude: Double, val longitude: Double)

    /** La celda que contiene la posición, o `null` si la posición no es posible. */
    fun fromDegrees(latitude: Double, longitude: Double): GeoPointE3? {
        if (!latitude.isFinite() || !longitude.isFinite()) return null
        val lat = BigDecimal.valueOf(latitude)
        if (lat.abs() > LATITUDE_LIMIT) return null
        return GeoPointE3(latE3 = toThousandths(lat), lngE3 = toThousandths(wrapLongitude(BigDecimal.valueOf(longitude))))
    }

    /**
     * Las esquinas de la celda para dibujarla: suroeste, sureste, noreste, noroeste y otra vez
     * suroeste (un anillo cerrado, en el sentido contrario a las agujas del reloj). Cerca de los
     * polos el borde se queda en ±90.
     */
    fun corners(cell: GeoPointE3): List<Corner> {
        val south = (cell.latitude - HALF_CELL).max(LATITUDE_LIMIT.negate()).toDouble()
        val north = (cell.latitude + HALF_CELL).min(LATITUDE_LIMIT).toDouble()
        val west = (cell.longitude - HALF_CELL).toDouble()
        val east = (cell.longitude + HALF_CELL).toDouble()
        val southWest = Corner(south, west)
        return listOf(southWest, Corner(south, east), Corner(north, east), Corner(north, west), southWest)
    }

    private fun wrapLongitude(degrees: BigDecimal): BigDecimal {
        val wrapped = degrees.remainder(TURN)
        return when {
            wrapped > HALF_TURN -> wrapped - TURN
            wrapped < HALF_TURN.negate() -> wrapped + TURN
            else -> wrapped
        }
    }

    private fun toThousandths(degrees: BigDecimal): Int =
        degrees.movePointRight(3).setScale(0, RoundingMode.HALF_UP).intValueExact()
}

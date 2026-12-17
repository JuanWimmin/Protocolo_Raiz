package com.raiz.app.data.model

/**
 * Datos del "RAÍZ Passport" del pagador, que se muestran en la WalletScreen (C7).
 *
 *  - points: saldo de puntos del contrato Rewards de v2. Es la ÚNICA medida que llamamos
 *    "puntos" en toda la app; el saldo USDC se muestra como USDC en el BalanceCard.
 *  - contributionStroops, merchantsPaid y territories salen del diario de recibos del
 *    teléfono: solo cuentan los pagos hechos desde este teléfono.
 */
data class PassportData(
    val accountTag: String,
    val level: PassportLevel,
    val points: Long,
    val pointsToNextLevel: Long,
    val contributionStroops: Long,
    val merchantsPaid: Int,
    /** Los territorios pagados, del último al primero. */
    val territories: List<PassportTerritory>,
)

/** Un territorio del pasaporte: su id y su nombre en el Pool (null si no se pudo leer). */
data class PassportTerritory(val id: String, val name: String?)

/**
 * Niveles del passport — basados en PUNTOS del contrato Rewards.
 *
 * Como 1 punto = 0.01 USDC de tip, los thresholds están calibrados para
 * tener sentido económico: subir de nivel implica haber generado un cierto
 * volumen de tips (y por tanto haber aportado al fondo del barrio).
 *
 *   BROTE   ≥   0 pts → inicio
 *   SEMILLA ≥ 100 pts → ~1 USDC en tips (≈ 1 pago razonable con tip)
 *   RAIZ    ≥ 500 pts → ~5 USDC en tips
 *   BOSQUE  ≥ 2000 pts → ~20 USDC en tips (turista frecuente)
 */
enum class PassportLevel(val label: String, val thresholdPoints: Long) {
    BROTE("Brote", 0L),
    SEMILLA("Semilla", 100L),
    RAIZ("Raíz", 500L),
    BOSQUE("Bosque", 2_000L);

    /** Pts que faltan para subir al siguiente nivel. 0 si ya estás en el top. */
    fun ptsToNext(currentPoints: Long): Long {
        val next = next() ?: return 0L
        return (next.thresholdPoints - currentPoints).coerceAtLeast(0L)
    }

    fun next(): PassportLevel? {
        val ordered = entries
        val idx = ordered.indexOf(this)
        return ordered.getOrNull(idx + 1)
    }

    companion object {
        /** Devuelve el nivel correspondiente a una cantidad de puntos. */
        fun fromPoints(points: Long): PassportLevel {
            var current = BROTE
            for (lvl in entries) {
                if (points >= lvl.thresholdPoints) current = lvl
            }
            return current
        }
    }
}

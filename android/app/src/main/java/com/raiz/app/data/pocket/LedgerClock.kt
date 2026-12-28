package com.raiz.app.data.pocket

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import com.raiz.app.data.chain.PocketClient
import com.raiz.app.data.model.RaizResult
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Los relojes del teléfono. */
interface PhoneClock {
    /** La hora. Se puede cambiar a mano: vale para enseñarla y para no insistir, y no para un plazo de la red. */
    fun nowMillis(): Long

    /** El que nadie puede mover: cuenta desde el arranque, también mientras el teléfono duerme. */
    fun elapsedMillis(): Long

    /** Cuántas veces ha arrancado el teléfono, o `null` si no lo dice. */
    fun bootCount(): Int?
}

/** El último ledger que dio la red, con lo que marcaba el reloj del arranque justo antes de pedirlo. */
data class LedgerMark(val ledger: Long, val elapsedMillis: Long, val bootCount: Int)

interface LedgerMarkStorage {
    fun read(): LedgerMark?
    fun write(mark: LedgerMark)
}

/**
 * Qué ledger es ahora, sin preguntar a la red. [estimate] va por delante de ella a propósito (especificación, sección 9.2):
 * así, un comercio rechaza un sobre antes de tiempo y no después. [reached] va por detrás, para lo que no se puede hacer
 * hasta que pasa un plazo.
 */
@Singleton
class LedgerClock @Inject constructor(
    private val phone: PhoneClock,
    private val storage: LedgerMarkStorage,
    private val pocket: PocketClient,
) {
    /**
     * Pregunta a la red y lo anota. Si no contesta, sigue valiendo lo anotado antes. El reloj se mira antes de preguntar:
     * así, lo que tarde la respuesta cuenta como tiempo pasado.
     */
    suspend fun sync(): RaizResult<Long> {
        val bootCount = phone.bootCount()
        val elapsedMillis = phone.elapsedMillis()
        val read = pocket.latestLedger()
        if (read is RaizResult.Success && bootCount != null) storage.write(LedgerMark(read.data, elapsedMillis, bootCount))
        return read
    }

    /**
     * El ledger de ahora, o `null` si no se puede estimar: el teléfono se reinició desde la última vez que se supo, o
     * hace más de [MAX_AGE_MILLIS].
     */
    fun estimate(): Long? = sinceMark()?.let { (mark, passed) ->
        (mark.ledger + (passed + LEDGER_MILLIS - 1) / LEDGER_MILLIS + MARGIN).takeIf { passed <= MAX_AGE_MILLIS }
    }

    /**
     * Un ledger por el que la red ya pasó, contando a su ritmo de siempre, o `null` si el teléfono se reinició. No caduca:
     * los días sin señal solo hacen que se quede corto.
     */
    fun reached(): Long? = sinceMark()?.let { (mark, passed) -> mark.ledger + passed / USUAL_LEDGER_MILLIS }

    /** Hasta qué hora habrá [estimate] si no vuelve la señal, o `null` si ya no la hay. */
    fun estimatesUntil(): Long? = sinceMark()?.let { (_, passed) ->
        (phone.nowMillis() + MAX_AGE_MILLIS - passed).takeIf { passed <= MAX_AGE_MILLIS }
    }

    /**
     * A qué hora de este teléfono llegaría la red a [ledger], si va por [from] y no puede ir más deprisa. Acaba siendo después, y
     * no antes.
     */
    fun hourOf(ledger: Long, from: Long): Long = phone.nowMillis() + (ledger - from) * LEDGER_MILLIS

    /** Lo último que dio la red y cuánto hace, o `null` si el teléfono se reinició después. */
    private fun sinceMark(): Pair<LedgerMark, Long>? {
        val mark = storage.read() ?: return null
        // El reloj vuelve a cero al arrancar. Mirar si va por detrás no basta: con el tiempo lo adelanta.
        if (phone.bootCount() != mark.bootCount) return null
        return (mark to phone.elapsedMillis() - mark.elapsedMillis).takeIf { (_, passed) -> passed >= 0 }
    }

    companion object {
        /** Lo más rápido que puede ir la red. */
        const val LEDGER_MILLIS = 4_000L

        /** A lo que va hoy. */
        const val USUAL_LEDGER_MILLIS = 5_000L

        /** Un minuto, por lo que pueda ir atrasado el servidor que contestó. */
        const val MARGIN = 12L

        const val MAX_AGE_MILLIS = 24 * 60 * 60 * 1_000L
    }
}

class AndroidPhoneClock @Inject constructor(@ApplicationContext private val context: Context) : PhoneClock {
    override fun nowMillis(): Long = System.currentTimeMillis()

    override fun elapsedMillis(): Long = SystemClock.elapsedRealtime()

    override fun bootCount(): Int? = try {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT)
    } catch (e: Settings.SettingNotFoundException) {
        null
    }
}

/** Tres números en un archivo propio. No son un secreto, pero en otro teléfono no querrían decir nada: no se copian. */
@Singleton
class DeviceLedgerMarkStorage @Inject constructor(@ApplicationContext context: Context) : LedgerMarkStorage {
    private val prefs by lazy { context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE) }

    override fun read(): LedgerMark? {
        if (!prefs.contains(LEDGER)) return null
        return LedgerMark(prefs.getLong(LEDGER, 0), prefs.getLong(ELAPSED, 0), prefs.getInt(BOOT_COUNT, 0))
    }

    override fun write(mark: LedgerMark) {
        prefs.edit()
            .putLong(LEDGER, mark.ledger)
            .putLong(ELAPSED, mark.elapsedMillis)
            .putInt(BOOT_COUNT, mark.bootCount)
            .apply()
    }

    companion object {
        const val FILE_NAME = "raiz_ledger"
        private const val LEDGER = "ledger"
        private const val ELAPSED = "elapsed_millis"
        private const val BOOT_COUNT = "boot_count"
    }
}

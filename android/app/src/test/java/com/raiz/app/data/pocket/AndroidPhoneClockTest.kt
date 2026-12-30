package com.raiz.app.data.pocket

import android.os.SystemClock
import android.provider.Settings
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowSystemClock

/** De dónde sale el tiempo con que se estima el ledger. Los demás tests usan un reloj de mentira. */
@RunWith(RobolectricTestRunner::class)
class AndroidPhoneClockTest {
    private val context = RuntimeEnvironment.getApplication()
    private val clock = AndroidPhoneClock(context)

    /** [TM-PKT-274] Un teléfono en el bolsillo duerme casi todo el rato. Si ese tiempo no contara, un pago vencido parecería bueno. */
    @Test
    fun `cuenta tambien el tiempo que el telefono pasa dormido`() {
        val (elapsed, awake) = clock.elapsedMillis() to SystemClock.uptimeMillis()
        ShadowSystemClock.simulateDeepSleep(Duration.ofHours(3))
        assertEquals("despierto no pasó nada", awake, SystemClock.uptimeMillis())
        assertEquals(3 * 60 * 60 * 1_000L, clock.elapsedMillis() - elapsed)
    }

    @Test
    fun `los arranques son los que cuenta Android, y si no los dice no se inventan`() {
        assertNull(clock.bootCount())
        Settings.Global.putInt(context.contentResolver, Settings.Global.BOOT_COUNT, 7)
        assertEquals(7, clock.bootCount())
    }
}

package com.raiz.app.data.pocket

import android.app.job.JobParameters
import android.os.Parcel
import com.raiz.app.data.pocket.PayerWorld.Companion.ok
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Lo que hace el servicio cuando Android lo arranca con la app cerrada. Que Android lo arranque se prueba en un teléfono. */
@RunWith(RobolectricTestRunner::class)
class SettleJobServiceTest {
    private val world = PayerWorld()
    private val shop = MerchantPhone(world)
    private val params = JobParameters.CREATOR.createFromParcel(Parcel.obtain())

    private fun service() = Robolectric.buildService(SettleJobService::class.java).get().also { it.sync = shop.app.sync }

    /** Corre el trabajo entero y devuelve si le pide a Android que lo repita. */
    private suspend fun asksAgain(): Boolean {
        shop.reopen()
        val service = service()
        assertTrue("sigue en otro hilo: si Android lo da por acabado, lo puede cortar", service.onStartJob(params))
        val job = shadowOf(service)
        withTimeout(PATIENCE) { while (!job.isJobFinished) delay(10) }
        return job.isRescheduleNeeded
    }

    /** [TM-PKT-232] */
    @Test
    fun `cobra con la app cerrada, y si queda algo pide que se repita`() = runBlocking {
        val pocket = world.ready()
        shop.connect()
        ok(shop.app.settler.accept((shop.scan(world.pay(pocket).second) as Reading.Mine).envelope.container))
        shop.hasSignal = false
        assertTrue("sin señal no se cobró", asksAgain())
        shop.hasSignal = true
        assertFalse("cobrado: no queda nada", asksAgain())
        assertTrue(shop.received().single().settlement is Settlement.Collected)
    }

    @Test
    fun `si Android lo corta, se para y pide que se repita`() = runBlocking {
        val asked = CompletableDeferred<Unit>()
        val stopped = CompletableDeferred<Unit>()
        shop.antenna.before = {
            asked.complete(Unit)
            try {
                awaitCancellation()
            } finally {
                stopped.complete(Unit)
            }
        }
        val service = service()
        service.onStartJob(params)
        withTimeout(PATIENCE) { asked.await() }
        assertTrue(service.onStopJob(params))
        withTimeout(PATIENCE) { stopped.await() }
    }

    private companion object {
        const val PATIENCE = 20_000L
    }
}

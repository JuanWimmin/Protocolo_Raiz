package com.raiz.app.ui.security

import android.app.Activity
import android.app.KeyguardManager
import android.content.ComponentName
import android.os.Build
import android.os.Looper
import androidx.activity.ComponentActivity
import com.journeyapps.barcodescanner.CaptureActivity
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController

/** El lector de QR es otra pantalla de la app y tapa la que lo abre. Las dos se mueven aquí en el orden en que las mueve Android. */
@RunWith(RobolectricTestRunner::class)
class QrReaderLockTest {

    private val app = RuntimeEnvironment.getApplication()
    private lateinit var screen: ActivityController<LockedScreen>
    private lateinit var reader: ActivityController<CaptureActivity>
    private val lock get() = screen.get().lock

    @Before
    fun open() {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, LockedScreen::class.java))
        screen = Robolectric.buildActivity(LockedScreen::class.java).setup()
        lock.unlock()
    }

    @After
    fun end() {
        screen.close()
        LockedScreen.version = Build.VERSION.SDK_INT
        // Lo que cambia en LockState deja un aviso para Compose en el hilo principal.
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun <T : Activity> cover(type: Class<T>): ActivityController<T> {
        screen.pause()
        val other = Robolectric.buildActivity(type).create().start().resume()
        screen.stop()
        return other
    }

    private fun openReader() {
        reader = cover(CaptureActivity::class.java)
    }

    /** Al leer el QR, o con el botón Atrás. */
    private fun closeReader() {
        reader.pause()
        screen.restart().resume()
        reader.stop().destroy()
    }

    /** [TM-PKT-289] Un pago con QR pedía la huella dos veces: al volver de la cámara y al confirmarlo. */
    @Test
    fun `leer un QR no es salir de la app, y al volver no se pide la huella`() {
        repeat(2) {
            openReader()
            assertFalse("con la cámara delante", lock.locked)
            closeReader()
            assertFalse("al volver", lock.locked)
        }
        screen.pause().stop()
        assertTrue("y salir de la app la bloquea, como siempre", lock.locked)
    }

    /** Hasta Android 9, con la pantalla partida, solo la app que se está tocando está del todo activa. */
    @Test
    fun `con la pantalla partida y la otra app en uso, tampoco`() {
        openReader()
        reader.pause()
        screen.restart()
        reader.stop().destroy()
        assertFalse(lock.locked)
    }

    /** [TM-PKT-289] */
    @Test
    fun `quien sale con la camara delante encuentra la app bloqueada`() {
        openReader()
        reader.pause().stop()
        assertTrue(lock.locked)

        reader.restart().resume()
        assertTrue("vuelve, y ve la cámara", lock.locked)
        closeReader()
        assertTrue("al cerrarla, la app sigue bloqueada", lock.locked)
        assertTrue("y pide la huella sola", lock.asks)
    }

    /** Las dos pantallas se paran a la vez, y Android no dice cuál va primero. */
    @Test
    fun `quien sale mientras se abre la camara, tambien`() {
        screen.pause()
        reader = Robolectric.buildActivity(CaptureActivity::class.java).create().start()
        reader.stop()
        screen.stop()
        assertTrue(lock.locked)
    }

    /** Android tarda un poco en parar la cámara que se cierra, y puede haber ya otra abierta. */
    @Test
    fun `quien cierra la camara y la abre otra vez enseguida no ha salido de la app`() {
        for (closedFirst in listOf(true, false)) {
            openReader()
            val closed = reader
            closed.pause()
            screen.restart().resume().pause()
            reader = Robolectric.buildActivity(CaptureActivity::class.java).create().start().resume()
            if (closedFirst) closed.stop().destroy()
            screen.stop()
            if (!closedFirst) closed.stop().destroy()
            assertFalse("con la segunda delante", lock.locked)
            closeReader()
            assertFalse("al volver", lock.locked)
        }
        openReader()
        reader.pause().stop()
        assertTrue("y salir desde ella bloquea la app, como siempre", lock.locked)
    }

    /** De Android 8 a 10 el PIN lo pide otra pantalla, que puede salir antes de que Android pare la cámara. */
    @Test
    fun `quien dice que no al PIN nada mas cerrar la camara no se ha ido de la app`() {
        LockedScreen.version = Build.VERSION_CODES.Q
        openReader()
        reader.pause().stop()
        reader.restart().resume().pause()
        screen.restart().resume()
        lock.ask {}
        screen.pause().stop()
        reader.stop().destroy()
        assertFalse("está poniendo el PIN", lock.left)
        lock.refuse()
        assertFalse("ha dicho que no, y no se le pide otra vez", lock.asks)
        assertTrue(lock.locked)
    }

    /** La cámara no gira, pero cambiar el teléfono al modo oscuro también la abre otra vez. */
    @Test
    fun `si Android abre la camara otra vez, no es salir de la app`() {
        openReader()
        reader.recreate()
        assertFalse(lock.locked)
        reader.pause().stop()
        assertTrue("y desde la nueva también se sale", lock.locked)
    }

    @Test
    fun `solo vale para el lector de QR`() {
        shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
        cover(ComponentActivity::class.java)
        assertTrue(lock.locked)
    }

    /** Con «No mantener actividades», o con poca memoria. */
    @Test
    fun `si Android cierra la app con la camara delante, al volver arranca bloqueada`() {
        openReader()
        val old = lock
        screen.destroy()
        reader.pause().stop()
        assertFalse("la que ya no está no se entera", old.locked)

        screen = Robolectric.buildActivity(LockedScreen::class.java).setup()
        assertTrue(lock.locked)
    }
}

package com.raiz.app.ui.security

import android.app.Activity
import android.app.ActivityManager
import android.app.KeyguardManager
import android.content.ComponentName
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.raiz.app.data.security.ACCEPTED_UNLOCKS
import com.raiz.app.data.security.AppLock
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowActivity.IntentForResult
import org.robolectric.shadows.ShadowAppTask

/**
 * La huella, el rostro o el PIN, con una Activity que se bloquea como la de la app. Hasta Android 10 los pide la pantalla del PIN del teléfono, y
 * la app espera su respuesta. Desde Android 11, un aviso del sistema. Cuál toca lo dice la versión del teléfono: aquí se da otra
 * ([LockedScreen.version]), y el sistema del test es siempre el mismo.
 */
@RunWith(RobolectricTestRunner::class)
class DeviceConfirmTest {

    private val app = RuntimeEnvironment.getApplication()
    private lateinit var screen: ActivityController<LockedScreen>
    private val activity get() = screen.get()
    private val lock get() = activity.lock
    private var done = 0

    @Before
    fun start() {
        pin(true)
        open()
    }

    private fun build(): ActivityController<LockedScreen> {
        shadowOf(app.packageManager).addActivityIfNotPresent(ComponentName(app, LockedScreen::class.java))
        return Robolectric.buildActivity(LockedScreen::class.java)
    }

    /** Lo que cambia en [LockState] deja un aviso para Compose en el hilo principal. Si se pierde, se quedan esperando los tests de pantalla que vengan detrás. */
    @After
    fun end() {
        screen.close()
        shadowOf(Looper.getMainLooper()).idle()
        LockedScreen.version = Build.VERSION.SDK_INT
    }

    /** La app, abierta y con el bloqueo encendido. */
    private fun open() {
        screen = build().setup()
        assertTrue("arranca bloqueada", lock.locked)
        lock.unlock()
        done = 0
    }

    private fun pin(set: Boolean) = shadowOf(app.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(set)

    private fun confirm(onSuccess: () -> Unit = { done++ }) = biometricConfirm(activity, "Confirmar el pago", "Con huella, rostro o PIN", onSuccess)

    /** La pantalla del PIN que se ha abierto, si se ha abierto alguna. */
    private fun pinScreen(): IntentForResult? = shadowOf(activity).nextStartedActivityForResult

    /** Pide el PIN, y su pantalla tapa la de la app. */
    private fun askAtPin(): Int {
        confirm()
        val pin = pinScreen()!!
        assertEquals("android.app.action.CONFIRM_DEVICE_CREDENTIAL", pin.intent.action)
        onTop(PIN_SCREEN)
        screen.pause().stop()
        return pin.requestCode
    }

    /** La persona se va a otra app. Con esta no queda ninguna pantalla más. */
    private fun goAway() {
        onTop(activity.componentName)
        screen.pause().stop()
    }

    /** Android cierra la app para hacer sitio, y la persona vuelve: es otra Activity, con lo que guardó la anterior. */
    private fun killAndOpen() {
        val saved = Bundle()
        screen.saveInstanceState(saved).destroy()
        screen = build().create(saved).start()
    }

    /** Lo que hay encima, en la tarea de la app. */
    private fun onTop(component: ComponentName) {
        val task = ShadowAppTask.newInstance()
        shadowOf(task).setTaskInfo(ActivityManager.RecentTaskInfo().apply { topActivity = component })
        tasks(task)
    }

    private fun tasks(vararg tasks: ActivityManager.AppTask) = shadowOf(app.getSystemService(ActivityManager::class.java)).setAppTasks(tasks.toList())

    /** La app vuelve a verse, y Android le da la respuesta de la pantalla que abrió. */
    private fun comeBack(request: Int, result: Int) {
        screen.restart()
        activity.receive(request, result)
        screen.resume()
    }

    private fun onPinScreens(block: () -> Unit) = onEach(Build.VERSION_CODES.P, Build.VERSION_CODES.Q, block = block)

    private fun onEach(vararg versions: Int, block: () -> Unit) = versions.forEach {
        screen.close()
        LockedScreen.version = it
        open()
        block()
    }

    /** [TM-PKT-284] El aviso de Android no admite en la 9 y la 10 un biométrico fuerte junto al PIN, y el bloqueo no se podía encender. */
    @Test
    fun `con PIN en el telefono, el bloqueo se puede encender tambien en Android 9 y 10`() {
        val old = listOf(26, 27, 28, 29)
        fun can() = old.filter { AppLock(app).canAuthenticate(it) }
        assertEquals(old, can())
        pin(false)
        assertEquals("y sin PIN, no", emptyList<Int>(), can())
    }

    /** [TM-PKT-285] Al taparla la pantalla del PIN la app se bloquea, como al salir. */
    @Test
    fun `el PIN se pide una vez, y con el se hace lo que se pidio y la app queda abierta`() = onPinScreens {
        val pin = askAtPin()
        assertTrue("mientras tanto está bloqueada", lock.locked)
        assertFalse("y no la pide otra vez: espera la respuesta", lock.asks)

        comeBack(pin, Activity.RESULT_OK)
        assertEquals(1, done)
        assertFalse(lock.locked)
        assertTrue("la siguiente vez que se bloquee, sí", lock.asks)
    }

    @Test
    fun `sin poner el PIN no se hace nada, y la app queda bloqueada`() = onPinScreens {
        comeBack(askAtPin(), Activity.RESULT_CANCELED)
        assertEquals(0, done)
        assertTrue(lock.locked)
        assertFalse("ha dicho que no: no se le pide otra vez sola, queda el botón", lock.asks)

        goAway()
        assertTrue("la siguiente vez que vuelva, sí", lock.asks)
    }

    @Test
    fun `si la respuesta llega antes de que la app se vea, vale igual`() = onPinScreens {
        val yes = askAtPin()
        activity.receive(yes, Activity.RESULT_OK)
        screen.restart().resume()
        assertEquals(1, done)
        assertFalse(lock.locked)

        val no = askAtPin()
        activity.receive(no, Activity.RESULT_CANCELED)
        screen.restart().resume()
        assertEquals(1, done)
        assertTrue(lock.locked)
        assertFalse("ha dicho que no", lock.asks)
    }

    /** Pasa con poca memoria, o con «No mantener actividades». */
    @Test
    fun `si Android cierra la app mientras se pone el PIN, con el se abre, pero lo que se pidio hay que pedirlo otra vez`() = onPinScreens {
        val pin = askAtPin()
        killAndOpen()
        assertTrue(lock.locked)
        activity.receive(pin, Activity.RESULT_OK)
        assertFalse("abierta, sin poner el PIN dos veces", lock.locked)
        assertEquals("el pago no sale solo", 0, done)
    }

    @Test
    fun `si Android la cierra y la persona dice que no al PIN, no se le insiste`() = onPinScreens {
        val pin = askAtPin()
        killAndOpen()
        activity.receive(pin, Activity.RESULT_CANCELED)
        assertTrue(lock.locked)
        assertFalse(lock.asks)
    }

    @Test
    fun `si la persona se va con la huella pedida en Android 10 y Android cierra la app, al volver se le pide sola`() = onEach(Build.VERSION_CODES.Q) {
        confirm()
        val notice = pinScreen()!!.requestCode
        goAway()
        killAndOpen()
        activity.receive(notice, Activity.RESULT_CANCELED)
        assertTrue(lock.locked)
        assertTrue(lock.asks)
    }

    /** Mientras arranca, Android todavía no dice que esa pantalla esté encima. Al volver sale, y tapa la app. */
    @Test
    fun `quien se va mientras sale la pantalla del PIN, vuelve y dice que no, no la ve otra vez`() = onPinScreens {
        confirm()
        val pin = pinScreen()!!.requestCode
        goAway()
        screen.restart()
        onTop(PIN_SCREEN)
        screen.stop()
        comeBack(pin, Activity.RESULT_CANCELED)
        assertTrue(lock.locked)
        assertFalse(lock.asks)
    }

    @Test
    fun `dos toques seguidos la piden una sola vez`() = onPinScreens {
        confirm()
        confirm { done += 100 }
        val pin = pinScreen()!!.requestCode
        assertNull("una sola pantalla", pinScreen())
        activity.receive(pin, Activity.RESULT_OK)
        assertEquals("y se hace lo del primer toque", 1, done)
    }

    @Test
    fun `si la respuesta no llega nunca, el boton la pide otra vez al volver a la app`() = onPinScreens {
        askAtPin()
        screen.restart().resume()
        confirm()
        assertNotNull(pinScreen())
    }

    @Test
    fun `sin PIN en el telefono no se hace nada, ni se queda esperando`() = onPinScreens {
        pin(false)
        confirm()
        assertNull(pinScreen())
        assertEquals(0, done)
        assertFalse(lock.waiting)
        pin(true)
    }

    @Test
    fun `con la app detras no se pide, ni se queda esperando`() = onEach(28, 35) {
        goAway()
        confirm()
        assertNull(pinScreen())
        assertFalse(lock.waiting)
    }

    /** [TM-PKT-287] En Android 10, con una huella puesta, sale un aviso que deja ver la app, y Android lo quita si la persona se va. */
    @Test
    fun `quien se va con la huella pedida en Android 10 no ha dicho que no, y al volver se le pide sola`() = onEach(Build.VERSION_CODES.Q) {
        confirm()
        val notice = pinScreen()!!.requestCode
        goAway()
        assertTrue(lock.locked)

        comeBack(notice, Activity.RESULT_CANCELED)
        assertEquals(0, done)
        assertTrue(lock.locked)
        assertTrue(lock.asks)
    }

    @Test
    fun `quien dice que no al aviso de Android 10 sigue donde estaba, y no se le insiste`() = onEach(Build.VERSION_CODES.Q) {
        confirm()
        screen.pause()
        activity.receive(pinScreen()!!.requestCode, Activity.RESULT_CANCELED)
        screen.resume()
        assertEquals(0, done)
        assertFalse("la app no ha dejado de verse", lock.locked)
        assertFalse(lock.asks)
    }

    @Test
    fun `si Android no dice que hay encima, a quien dice que no tampoco se le insiste`() = onPinScreens {
        confirm()
        tasks()
        screen.pause().stop()
        comeBack(pinScreen()!!.requestCode, Activity.RESULT_CANCELED)
        assertTrue(lock.locked)
        assertFalse(lock.asks)
    }

    @Test
    fun `si se quita el PIN con la app detras, al volver esta abierta`() {
        goAway()
        assertTrue(lock.locked)
        pin(false)
        screen.restart().resume()
        assertFalse(lock.locked)
    }

    @Test
    fun `desde Android 11 sale el aviso del sistema, y no la pantalla del PIN`() = onEach(30, 35) {
        confirm()
        assertNull(pinScreen())
        assertNotNull(activity.supportFragmentManager.findFragmentByTag("androidx.biometric.BiometricFragment"))
        assertTrue("espera la respuesta", lock.waiting)
        assertEquals("vale un biométrico fuerte, o el PIN", BIOMETRIC_STRONG or DEVICE_CREDENTIAL, ACCEPTED_UNLOCKS)
    }

    @Test
    fun `con el aviso, se hace lo que se pidio solo si la persona se identifica`() {
        confirm()
        notice().onAuthenticationFailed()
        assertTrue("una huella que no vale: el aviso sigue ahí", lock.waiting)
        notice().onAuthenticationError(BiometricPrompt.ERROR_USER_CANCELED, "")
        assertEquals(0, done)

        confirm()
        notice().onAuthenticationSucceeded(accepted())
        assertEquals(1, done)
    }

    /** El aviso sale encima de la app, que sigue a la vista. */
    @Test
    fun `quien dice que no con la app delante no lo vuelve a ver hasta que sale de ella`() {
        goAway()
        screen.restart().resume()
        confirm()
        notice().onAuthenticationError(BiometricPrompt.ERROR_USER_CANCELED, "")
        assertTrue(lock.locked)
        assertFalse("queda el botón", lock.asks)

        screen.recreate()
        assertFalse("ni al girar el teléfono", lock.asks)

        goAway()
        assertTrue("la siguiente vez que vuelva, sí", lock.asks)
    }

    /** A quién contesta el aviso: lo guarda la biblioteca. */
    private fun notice(): BiometricPrompt.AuthenticationCallback {
        val type = Class.forName("androidx.biometric.BiometricViewModel").asSubclass(ViewModel::class.java)
        return type.getDeclaredMethod("getClientCallback").apply { isAccessible = true }
            .invoke(ViewModelProvider(activity)[type]) as BiometricPrompt.AuthenticationCallback
    }

    private fun accepted(): BiometricPrompt.AuthenticationResult =
        BiometricPrompt.AuthenticationResult::class.java.declaredConstructors.single().apply { isAccessible = true }
            .newInstance(null, BiometricPrompt.AUTHENTICATION_RESULT_TYPE_DEVICE_CREDENTIAL) as BiometricPrompt.AuthenticationResult
}

private val PIN_SCREEN = ComponentName("com.android.settings", "com.android.settings.password.ConfirmLockPassword")

/** Una pantalla con el bloqueo encendido. Como el de la app, solo actúa si el teléfono tiene PIN. */
class LockedScreen : LockActivity() {
    override val android get() = version

    override fun locks() = getSystemService(KeyguardManager::class.java).isDeviceSecure

    /** Lo que hace Android al cerrarse la pantalla que se abrió. */
    @Suppress("DEPRECATION")
    fun receive(request: Int, result: Int) = onActivityResult(request, result, null)

    companion object {
        /** La versión del teléfono. */
        var version = Build.VERSION.SDK_INT
    }
}

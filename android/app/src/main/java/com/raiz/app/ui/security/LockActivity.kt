package com.raiz.app.ui.security

import android.app.ActivityManager
import android.os.Build
import android.os.Bundle
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import androidx.activity.viewModels
import androidx.fragment.app.FragmentActivity
import com.raiz.app.data.security.usesPinScreen

/** Una Activity que se bloquea al salir de la app, y donde se puede pedir la huella, el rostro o el PIN ([biometricConfirm]). */
abstract class LockActivity : FragmentActivity() {

    internal val lock: LockState by viewModels()

    /** La versión del teléfono. Solo la cambian los tests. */
    internal open val android: Int get() = Build.VERSION.SDK_INT

    /**
     * La pantalla del PIN y lo que contesta. Se registra al crear la Activity, y así la respuesta llega también si Android la cerró mientras
     * se ponía el PIN. Entonces la app se abre, pero lo que se había pedido se ha perdido: hay que pedirlo otra vez.
     */
    internal val pinScreen = registerForActivityResult(StartActivityForResult()) { answer ->
        if (answer.resultCode == RESULT_OK) lock.unlock() else lock.refuse()
    }

    private val qrReader = QrReader(this, ::leave)

    /** El bloqueo está activado y hay una wallet que proteger. */
    protected abstract fun locks(): Boolean

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        application.registerActivityLifecycleCallbacks(qrReader)
        lock.start(locks(), left = savedInstanceState?.getBoolean(LEFT) ?: false)
    }

    /** Si Android cierra la app con la huella pedida, la respuesta le llega a la que se abre después, y tiene que saber si la persona se había ido. */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(LEFT, lock.left)
    }

    override fun onStart() {
        super.onStart()
        lock.arrive(locks())
    }

    override fun onStop() {
        super.onStop()
        if (!qrReader.visible) leave()
    }

    private fun leave() = lock.leave(locks(), turning = isChangingConfigurations, atPin = lock.asking && atPinScreen())

    override fun onDestroy() {
        application.unregisterActivityLifecycleCallbacks(qrReader)
        super.onDestroy()
    }

    /**
     * ¿La tapa la pantalla del PIN? Si encima no hay nada, la persona se ha ido. Pasa en Android 10: con una huella puesta sale antes un aviso,
     * que deja ver la app y que Android quita al irse. Si no se sabe qué hay, es la del PIN: pedirlo otra vez a quien dice que no sería peor.
     */
    private fun atPinScreen(): Boolean {
        if (!usesPinScreen(android)) return false
        val top = runCatching { getSystemService(ActivityManager::class.java).appTasks.first().taskInfo.topActivity }.getOrNull()
        return top != componentName
    }

    private companion object {
        const val LEFT = "lock_left"
    }
}

package com.raiz.app.ui.security

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.journeyapps.barcodescanner.CaptureActivity

/**
 * El lector de QR es otra Activity de la app, de una biblioteca, y tapa la que lo abre. Abrirlo no es salir de la app: la persona sigue en ella.
 * Salir con el lector delante, sí.
 *
 * @param app La Activity de la app. Mientras el lector se ve, está parada.
 * @param onLeave La persona ha salido de la app con el lector delante.
 */
internal class QrReader(private val app: LifecycleOwner, private val onLeave: () -> Unit) : Application.ActivityLifecycleCallbacks {
    /** El que se ve. Quien lo cierra y lo abre otra vez enseguida tiene dos un momento: Android aún no ha parado el primero. */
    private var shown: Activity? = null

    /** El lector se ve. */
    val visible: Boolean get() = shown != null

    override fun onActivityStarted(activity: Activity) {
        if (activity is CaptureActivity) shown = activity
    }

    override fun onActivityStopped(activity: Activity) {
        if (activity !== shown || activity.isChangingConfigurations) return
        shown = null
        // Al cerrarlo, Android enseña antes la pantalla de debajo.
        if (!app.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) onLeave()
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivityResumed(activity: Activity) = Unit
    override fun onActivityPaused(activity: Activity) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit
}

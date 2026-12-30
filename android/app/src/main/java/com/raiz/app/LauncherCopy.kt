package com.raiz.app

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent

/**
 * ¿Sobra esta pantalla? Si la app se abrió con el botón «Abrir» del instalador, de Android 8 a 10 el icono no trae la que estaba: pone otra encima,
 * y la persona pierde la pantalla en la que estaba. La que sobra se cierra, y queda la de debajo.
 *
 * Solo si la de debajo es de RAÍZ. Otra app puede abrirla en su propia tarea, y ahí cerrarse sería no abrirse nunca.
 */
@Suppress("DEPRECATION") // Lo que sustituye a `id` no está hasta Android 10.
internal fun Activity.isLauncherCopy(): Boolean {
    if (isTaskRoot || intent.action != Intent.ACTION_MAIN || !intent.hasCategory(Intent.CATEGORY_LAUNCHER)) return false
    return runCatching { getSystemService(ActivityManager::class.java).appTasks.any { it.taskInfo.id == taskId } }.getOrDefault(false)
}

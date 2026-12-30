package com.raiz.app

import android.app.Activity
import android.app.ActivityManager
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowAppTask
import java.io.File

/** Qué pantalla sobra: la que el icono pone encima de otra de la app. */
@RunWith(RobolectricTestRunner::class)
class LauncherCopyTest {

    private val icon = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)

    /** [onTop]: hay otra pantalla debajo. [tasks]: las tareas de la app que da Android. La de esta pantalla es la 0; `null`, si no dice cuál. */
    private fun isCopy(intent: Intent = icon, onTop: Boolean = true, tasks: List<Int?> = listOf(0)): Boolean {
        val activity = Robolectric.buildActivity(Activity::class.java, intent).get()
        shadowOf(activity).setIsTaskRoot(!onTop)
        shadowOf(activity.getSystemService(ActivityManager::class.java)).setAppTasks(tasks.map(::task))
        return activity.isLauncherCopy()
    }

    @Suppress("DEPRECATION")
    private fun task(number: Int?): ActivityManager.AppTask = ShadowAppTask.newInstance().also {
        if (number != null) shadowOf(it).setTaskInfo(ActivityManager.RecentTaskInfo().apply { id = number })
    }

    /** [TM-PKT-290] De Android 8 a 10, con la app abierta desde el instalador, cada vuelta por el icono ponía otra copia encima. */
    @Test
    fun `sobra la que el icono pone encima de otra de la app`() {
        assertEquals(true, isCopy())
        assertEquals("con la app en otra tarea además", true, isCopy(tasks = listOf(7, 0)))
    }

    @Test
    fun `la primera no sobra`() = assertEquals(false, isCopy(onTop = false))

    /** Hay apps que abren otras dentro de su propia tarea. Si RAÍZ se cerrara, no se abriría nunca desde ellas. */
    @Test
    fun `si debajo hay otra app, no sobra`() {
        assertEquals(false, isCopy(tasks = listOf(7)))
        assertEquals("sin saber qué hay debajo, tampoco", listOf(false, false), listOf(emptyList(), listOf(null)).map { isCopy(tasks = it) })
    }

    @Test
    fun `solo sobra si la abre el icono`() {
        assertEquals(false, isCopy(Intent(Intent.ACTION_MAIN)))
        assertEquals(false, isCopy(Intent(Intent.ACTION_VIEW).addCategory(Intent.CATEGORY_LAUNCHER)))
    }

    /** [MainActivity] no se puede abrir en un test: necesita la app entera. */
    @Test
    fun `la pantalla principal cierra la que sobra antes de ensenar nada`() {
        val start = File("src/main/java/com/raiz/app/MainActivity.kt").readText().substringAfter("override fun onCreate(").substringBefore("setContent {")
        assertTrue(Regex("""if \(isLauncherCopy\(\)\) \{\s+finish\(\)\s+return\s+}""").containsMatchIn(start))
    }
}

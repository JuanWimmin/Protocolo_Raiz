package com.raiz.app.data.pocket

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.net.NetworkCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Lo que se le pide a Android para cobrar con la app cerrada. Que de verdad lo haga se prueba en un teléfono. */
@RunWith(RobolectricTestRunner::class)
class SettleSchedulerTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val jobs = context.getSystemService(JobScheduler::class.java)
    private val scheduler = JobSettleScheduler(context, MemoryLog())

    private fun job(): JobInfo = jobs.allPendingJobs.single()

    /** [TM-PKT-75] */
    @Test
    fun `espera a que haya señal, y sigue pedido tras reiniciar`() {
        scheduler.schedule()
        assertTrue("con señal", checkNotNull(job().requiredNetwork).hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET))
        assertTrue("tras reiniciar", job().isPersisted)
        assertEquals(30_000L, job().initialBackoffMillis)
        assertEquals(JobInfo.BACKOFF_POLICY_EXPONENTIAL, job().backoffPolicy)
        assertEquals(ComponentName(context, SettleJobService::class.java), job().service)
    }

    @Test
    fun `pedirlo otra vez no deja dos`() {
        scheduler.ensure()
        val asked = job()
        scheduler.ensure()
        assertTrue("sigue el mismo: pedirlo de nuevo cortaría el que esté en marcha", asked === job())
        scheduler.schedule()
        assertEquals(1, jobs.allPendingJobs.size)
    }

    /** Sin esto, Android no arranca el servicio o rechaza el trabajo, y solo se vería en un teléfono. */
    @Test
    fun `el manifiesto lo permite, y nadie mas que Android puede arrancarlo`() {
        val packages = context.packageManager
        val service = packages.getServiceInfo(ComponentName(context, SettleJobService::class.java), 0)
        assertEquals("android.permission.BIND_JOB_SERVICE", service.permission)
        val asked = packages.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toSet()
        val needed = setOf(Manifest.permission.RECEIVE_BOOT_COMPLETED, Manifest.permission.ACCESS_NETWORK_STATE)
        assertEquals(needed, needed intersect asked)
    }
}

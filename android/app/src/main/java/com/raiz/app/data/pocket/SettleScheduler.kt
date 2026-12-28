package com.raiz.app.data.pocket

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import com.raiz.app.data.log.AppLog
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject

/** Pide al teléfono que cobre los sobres cuando haya señal, aunque la app esté cerrada. */
interface SettleScheduler {
    /** Lo pide desde cero, sin la espera que llevara acumulada. Si se estaba cobrando, lo corta y lo empieza otra vez. */
    fun schedule()

    /** Lo pide si no estaba pedido. */
    fun ensure()
}

/** Con el planificador de Android. Lo hace [SettleJobService]. */
class JobSettleScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: AppLog,
) : SettleScheduler {
    private val jobs: JobScheduler get() = context.getSystemService(JobScheduler::class.java)

    override fun schedule() {
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, SettleJobService::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            // También después de reiniciar el teléfono.
            .setPersisted(true)
            .setBackoffCriteria(FIRST_RETRY_MILLIS, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
            .build()
        // Sin él, los sobres se cobran al abrir la app.
        if (jobs.schedule(job) != JobScheduler.RESULT_SUCCESS) log.e("sobre: el teléfono no admitió el cobro en segundo plano")
    }

    override fun ensure() {
        if (jobs.getPendingJob(JOB_ID) == null) schedule()
    }

    private companion object {
        const val JOB_ID = 1

        /** Lo que espera al primer reintento. Android va doblando la espera, hasta 5 horas. */
        const val FIRST_RETRY_MILLIS = 30_000L
    }
}

package com.raiz.app.data.pocket

import android.app.job.JobParameters
import android.app.job.JobService
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Cobra los sobres pendientes con la app cerrada. Lo arranca Android cuando hay señal ([JobSettleScheduler]). */
@AndroidEntryPoint
class SettleJobService : JobService() {
    @Inject lateinit var sync: PocketSync

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var work: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        // Si queda algo, Android lo repite más tarde. No se cancela ni se pide otra vez desde aquí: eso cortaría este.
        work = scope.launch { jobFinished(params, sync.settle()) }
        return true
    }

    /** Se acabó el tiempo o se fue la señal. Lo que se envió ya está anotado. */
    override fun onStopJob(params: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}

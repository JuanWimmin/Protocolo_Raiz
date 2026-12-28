package com.raiz.app.data.pocket

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest

/** Lo que hace la app con los pagos sin señal en cuanto tiene señal, sin que nadie se lo pida. */
@Singleton
class PocketSync @Inject constructor(
    private val clock: LedgerClock,
    private val settler: EnvelopeSettler,
    private val signer: EnvelopeSigner,
    private val keeper: PocketKeeper,
    private val scheduler: SettleScheduler,
) {
    /**
     * Con la app abierta: ahora, si hay señal, y cada vez que vuelva. Mientras la haya, el reloj de la red se pone en hora cada
     * minuto: al perderla se estima desde la última vez, y cuanto más vieja sea, más pagos buenos se rechazan.
     */
    suspend fun follow(online: Flow<Boolean>) {
        // Un pago a medias tiene que verse también sin señal.
        signer.review()
        online.collectLatest { hasSignal ->
            if (!hasSignal) return@collectLatest
            // Si la app se cierra a mitad, sigue el trabajo de fondo. Android lo olvida si alguien fuerza el cierre.
            if (settler.hasWork() == true) scheduler.ensure()
            settle()
            keeper.refresh()
            while (true) {
                delay(CLOCK_MILLIS)
                clock.sync()
            }
        }
    }

    /**
     * Pone en hora el reloj de la red, cobra lo pendiente y borra las llaves que ya no sirven. Devuelve si hay que intentar cobrar
     * otra vez. Si lo guardado no se puede leer, también: puede ser pasajero, y hay dinero de por medio.
     */
    suspend fun settle(): Boolean {
        val ledger = clock.sync().getOrNull()
        val left = settler.settleAll() ?: true
        if (ledger != null) signer.tidy(ledger)
        return left
    }

    private companion object {
        const val CLOCK_MILLIS = 60_000L
    }
}

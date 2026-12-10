package com.raiz.app.data.chain

/**
 * La costura sobre el kit de smart accounts (C2): firma y envía una llamada desde una wallet
 * passkey, el smart account `C…` [accountId], que la autoriza con su passkey. La transacción no la
 * firma ni la paga una cuenta del teléfono, así que no pasa por [ContractInvoker.submit]: el kit la
 * simula, pide la passkey, la envía, espera su veredicto y devuelve su hash. El kit no da el valor de
 * retorno ni los eventos; la app los lee después de la transacción, por ese hash, con
 * [ContractInvoker.transaction].
 *
 * En la app es el kit de OpenZeppelin (`PasskeyWalletManager.smartAccountCaller`); en los tests, uno
 * de mentira que guarda la llamada tal cual se la pasaría al kit: contrato, función y argumentos.
 */
interface SmartAccountCaller {
    /** El smart account `C…` que autoriza la llamada. En un pago, es el `payer`. */
    val accountId: String

    /** Firma y envía [call]. No lanza, salvo la cancelación de la corrutina. */
    suspend fun call(call: ContractCall): SmartAccountSubmission
}

/** Lo que pasó al pedirle una llamada al kit. */
sealed interface SmartAccountSubmission {

    /** El kit envió la transacción [txHash]: lo que pasó con ella se lee por ese hash. */
    sealed interface Sent : SmartAccountSubmission {
        val txHash: String
    }

    /** El kit la vio entrar y aplicarse en [ledger]. */
    data class Applied(override val txHash: String, val ledger: Long) : Sent

    /** El kit la vio entrar y fallar: el motivo, si se puede, sale de la transacción. */
    data class FailedOnChain(override val txHash: String) : Sent

    /** El kit la envió y no vio su veredicto: puede entrar todavía. */
    data class Unconfirmed(override val txHash: String) : Sent

    /**
     * La llamada no se aplicó: el kit no la envió (la persona canceló la passkey, o fallaron la
     * simulación o la firma) o la red la rechazó al recibirla. [failure] dice por qué.
     */
    data class Failed(val failure: ChainFailure) : SmartAccountSubmission

    /** No se sabe si salió: el kit falló sin un hash con que comprobarla. No se repite a ciegas. */
    data class Unknown(val diagnostic: String) : SmartAccountSubmission
}

package com.raiz.app.data.stellar

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.HostErrors
import com.raiz.app.data.chain.SmartAccountSubmission
import com.raiz.app.data.model.forLog
import com.soneso.stellar.sdk.smartaccount.core.IndexerException
import com.soneso.stellar.sdk.smartaccount.core.SmartAccountException
import com.soneso.stellar.sdk.smartaccount.core.TransactionException
import com.soneso.stellar.sdk.smartaccount.core.ValidationException
import com.soneso.stellar.sdk.smartaccount.core.WebAuthnException
import com.soneso.stellar.sdk.smartaccount.oz.TransactionResult
import com.soneso.stellar.sdk.xdr.TransactionResultXdr
import com.soneso.stellar.sdk.xdr.fromXdrBase64

/**
 * Lo que devuelve o lanza el kit de smart accounts al hacer una llamada desde una wallet passkey,
 * como [SmartAccountSubmission]. Ningún texto del kit llega a la pantalla: queda en el diagnóstico, recortado ([describe]).
 *
 * Comprobado en el bytecode del kit instalado (Soneso 1.6.0, `OZTransactionOperations.contractCall`,
 * que simula, firma, envía y sondea `getTransaction` hasta 30 veces):
 * - `SUCCESS`: `TransactionResult(success = true, hash, ledger, error = null)`;
 * - `FAILED`: `success = false`, con hash y ledger, y el resultado de la transacción en `error`;
 * - sin veredicto tras los sondeos: `success = false`, con hash y sin ledger;
 * - `ERROR` al enviar: `success = false`, con hash, sin ledger y el resultado de la red en XDR en
 *   `error` (o un texto fijo si no lo trae);
 * - `TRY_AGAIN_LATER` al enviar o un fallo del relayer: `success = false`, sin ledger, y a veces sin
 *   hash;
 * - el envío sin hash lanza `TransactionException.SubmissionFailed`; una simulación que falla,
 *   `SimulationFailed`; la passkey, `WebAuthnException`.
 */
internal object KitOutcomes {
    private val TX_HASH = Regex("[0-9a-fA-F]{64}")

    fun of(result: TransactionResult): SmartAccountSubmission {
        val hash = result.hash?.takeIf { TX_HASH.matches(it) }
            ?: return SmartAccountSubmission.Unknown("el kit no dio un hash válido (success=${result.success}): ${result.error?.forLog()}")
        val ledger = result.ledger?.toLong()
        return when {
            result.success && ledger != null -> SmartAccountSubmission.Applied(hash, ledger)
            result.success -> SmartAccountSubmission.Unconfirmed(hash)
            ledger != null -> SmartAccountSubmission.FailedOnChain(hash)
            else -> {
                // Con el resultado de la red en XDR, la red la rechazó al recibirla: no entró ni puede
                // entrar. Sin él (sin veredicto, o un rechazo sin resultado) puede entrar todavía.
                val code = rejection(result.error)
                if (code != null) {
                    SmartAccountSubmission.Failed(ChainFailure.Rejected("la red rechazó la transacción $hash ($code)"))
                } else {
                    SmartAccountSubmission.Unconfirmed(hash)
                }
            }
        }
    }

    fun thrown(e: Exception): SmartAccountSubmission = when (e) {
        is RefusedToSign -> SmartAccountSubmission.Failed(e.failure)
        is WebAuthnException.Cancelled -> SmartAccountSubmission.Failed(ChainFailure.Cancelled("la persona canceló la passkey"))
        is WebAuthnException -> SmartAccountSubmission.Failed(ChainFailure.Host("Auth", "passkey: ${describe(e)}"))
        is TransactionException.SimulationFailed -> SmartAccountSubmission.Failed(
            HostErrors.fromText(e.message) ?: ChainFailure.Host("Simulation", "simulación del kit: ${describe(e)}"),
        )
        is TransactionException.SigningFailed -> SmartAccountSubmission.Failed(ChainFailure.Host("Auth", "firma del kit: ${describe(e)}"))
        // El envío sin hash o la espera agotada: pudo salir y no hay con qué comprobarlo.
        is TransactionException -> SmartAccountSubmission.Unknown("envío del kit: ${describe(e)}")
        is ValidationException -> SmartAccountSubmission.Failed(ChainFailure.Malformed("el kit no aceptó la llamada: ${describe(e)}"))
        is IndexerException -> SmartAccountSubmission.Failed(ChainFailure.Network("indexador del kit: ${describe(e)}"))
        // Sesión, wallet, credencial o firmante del smart account: no se pudo autorizar.
        is SmartAccountException -> SmartAccountSubmission.Failed(ChainFailure.Host("Auth", "kit: ${describe(e)}"))
        else -> SmartAccountSubmission.Unknown("kit: ${describe(e)}")
    }

    /** Lo mismo, si la passkey todavía no había firmado: no ha podido salir nada, y lo que falló fue la red. */
    fun beforeSigning(e: Exception): SmartAccountSubmission {
        val outcome = thrown(e)
        return if (outcome is SmartAccountSubmission.Unknown) SmartAccountSubmission.Failed(ChainFailure.Network(outcome.diagnostic)) else outcome
    }

    /** El código del resultado de la red, si [error] es un `TransactionResult` en XDR. */
    private fun rejection(error: String?): String? = try {
        error?.let { TransactionResultXdr.fromXdrBase64(it).result.discriminant.name }
    } catch (e: Exception) {
        null
    }

    /** Lo que lanzó el kit, para el registro. */
    fun describe(e: Exception) = "${e.javaClass.simpleName}: ${e.message?.forLog()}"
}

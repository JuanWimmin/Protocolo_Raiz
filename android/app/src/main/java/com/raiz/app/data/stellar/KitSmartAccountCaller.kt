package com.raiz.app.data.stellar

import android.util.Log
import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ContractCall
import com.raiz.app.data.chain.SmartAccountCaller
import com.raiz.app.data.chain.SmartAccountSubmission
import com.raiz.app.data.chain.isAsShown
import com.soneso.stellar.sdk.smartaccount.oz.OZSmartAccountKit
import com.soneso.stellar.sdk.smartaccount.oz.ResolveContextRuleIds
import com.soneso.stellar.sdk.xdr.SorobanAuthorizedInvocationXdr
import kotlinx.coroutines.CancellationException

/** La app no dejó que se firmara, o que se diera por hecho lo que esta wallet no firmó. */
internal class RefusedToSign(val failure: ChainFailure) : Exception(failure.diagnostic)

/**
 * La wallet passkey [accountId], la de la passkey [credentialId], sobre la biblioteca de OpenZeppelin que da [kit]: se conecta,
 * simula la llamada, la firma con la passkey, la envía y espera. Lo que la biblioteca devuelve o lanza lo traduce [KitOutcomes].
 *
 * Si a la persona se le enseñó lo que mueve la llamada ([ContractCall.shown]), solo se firma eso, y una vez. Se mira en el
 * último momento: antes de pedir la passkey para cada cosa que va a firmar, la biblioteca pregunta aquí con qué reglas de la
 * cuenta. Si no llega a preguntarlo, la wallet no ha firmado: diga lo que diga la red, no ha pagado.
 *
 * Lo que puede mandar cualquiera ([ContractCall.byAnyone]) sale sin la passkey. Si se la piden, no sale.
 */
internal class KitSmartAccountCaller(
    override val accountId: String,
    private val credentialId: String,
    private val kit: () -> OZSmartAccountKit,
) : SmartAccountCaller {

    override suspend fun call(call: ContractCall): SmartAccountSubmission {
        var maybeSigned = false
        val outcome = try {
            val kit = kit()
            if (kit.reconnect(credentialId, accountId)?.contractId != accountId) {
                throw RefusedToSign(ChainFailure.Host("Auth", "la passkey no es la de esa wallet"))
            }
            val check: ResolveContextRuleIds = { entry, _ ->
                if (call.byAnyone) throw RefusedToSign(ChainFailure.Host("Auth", "la red pide la passkey para algo que no la necesita"))
                if (maybeSigned || !call.isAsShown(entry.rootInvocation)) {
                    throw RefusedToSign(ChainFailure.NotAsShown("la passkey iba a firmar algo distinto de lo que se enseñó"))
                }
                kit.rulesFor(entry.rootInvocation).also { maybeSigned = true }
            }
            // Si no se enseñó ninguna cifra, elige la biblioteca, y no avisa de cuándo firma ni de cuándo envía.
            if (call.shown == null) maybeSigned = true
            val result = kit.transactionOperations.contractCall(
                target = call.contractId,
                targetFn = call.function,
                targetArgs = call.args.map { it.value },
                resolveContextRuleIds = check.takeIf { call.shown != null || call.byAnyone },
            )
            if (!maybeSigned) throw RefusedToSign(ChainFailure.NotAsShown("la red no pidió la firma de esta wallet"))
            KitOutcomes.of(result)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (maybeSigned) KitOutcomes.thrown(e) else KitOutcomes.beforeSigning(e)
        }
        if (outcome is SmartAccountSubmission.Sent) Log.i(TAG, "${call.function} con passkey: $outcome")
        return outcome
    }

    /**
     * La regla de la cuenta con que se firma [asked], una vez por cada llamada que autoriza. Una wallet de RAÍZ tiene una
     * sola, y es la que elegiría la biblioteca. Con más no se sabe cuál elegiría, y no se firma.
     */
    private suspend fun OZSmartAccountKit.rulesFor(asked: SorobanAuthorizedInvocationXdr): List<UInt> {
        val rules = contextRuleManager.listContextRules()
        val rule = rules.singleOrNull()
            ?: throw RefusedToSign(ChainFailure.Host("Auth", "la cuenta tiene ${rules.size} reglas, y no se sabe con cuál firmar"))
        return List(asked.calls()) { rule.id }
    }

    /** Cuántas llamadas autoriza: ella y las de dentro. */
    private fun SorobanAuthorizedInvocationXdr.calls(): Int = 1 + subInvocations.sumOf { it.calls() }

    private companion object {
        const val TAG = "KitSmartAccountCaller"
    }
}

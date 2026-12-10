package com.raiz.app.data.chain

/**
 * La costura del kit de smart accounts, de mentira: apunta cada llamada que la app le pasaría al
 * kit (contrato, función y argumentos en `SCVal`) y contesta lo que el test le cargue. Por defecto,
 * que el kit vio la transacción [FakeContractInvoker.TX_HASH] aplicada en [FakeContractInvoker.LEDGER].
 */
class FakeSmartAccountCaller(
    override val accountId: String,
    var answer: (ContractCall) -> SmartAccountSubmission = { SmartAccountSubmission.Applied(FakeContractInvoker.TX_HASH, FakeContractInvoker.LEDGER) },
) : SmartAccountCaller {
    val calls = mutableListOf<ContractCall>()

    override suspend fun call(call: ContractCall): SmartAccountSubmission {
        calls += call
        return answer(call)
    }
}

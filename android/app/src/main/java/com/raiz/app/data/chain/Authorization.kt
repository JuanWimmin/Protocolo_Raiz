package com.raiz.app.data.chain

import com.soneso.stellar.sdk.Address
import com.soneso.stellar.sdk.xdr.InvokeContractArgsXdr
import com.soneso.stellar.sdk.xdr.SCSymbolXdr
import com.soneso.stellar.sdk.xdr.SCValXdr
import com.soneso.stellar.sdk.xdr.SorobanAuthorizationEntryXdr
import com.soneso.stellar.sdk.xdr.SorobanAuthorizedFunctionXdr
import com.soneso.stellar.sdk.xdr.SorobanAuthorizedInvocationXdr
import com.soneso.stellar.sdk.xdr.SorobanCredentialsXdr
import com.soneso.stellar.sdk.xdr.toXdrBase64

/** Dinero que se mueve dentro de una llamada: el `transfer` de un token. */
data class TokenTransfer(val token: String, val from: String, val to: String, val amount: Long)

/**
 * ¿Es lo que vio quien firma? [asked] es lo que la red le pide autorizar: la llamada y, dentro, lo que sale de su cuenta.
 * Entre que se enseña y se firma, el contrato puede haber cambiado. Si la llamada no dice qué se enseñó
 * ([ContractCall.shown]), no hay con qué comparar.
 */
internal fun ContractCall.isAsShown(asked: SorobanAuthorizedInvocationXdr): Boolean {
    val transfers = shown ?: return true
    val expected = authorized(
        contractId,
        function,
        args.map { it.value },
        transfers.map { authorized(it.token, "transfer", listOf(ScWrite.address(it.from), ScWrite.address(it.to), ScWrite.i128(it.amount))) },
    )
    return asked.encoded() == expected.encoded()
}

private fun authorized(
    contractId: String,
    function: String,
    args: List<SCValXdr>,
    inside: List<SorobanAuthorizedInvocationXdr> = emptyList(),
) = SorobanAuthorizedInvocationXdr(
    SorobanAuthorizedFunctionXdr.ContractFn(InvokeContractArgsXdr(Address(contractId).toSCAddress(), SCSymbolXdr(function), args)),
    inside,
)

/** Dos autorizaciones iguales se escriben igual. Como objetos no se pueden comparar: llevan bytes sueltos. */
private fun SorobanAuthorizedInvocationXdr.encoded(): String =
    SorobanAuthorizationEntryXdr(SorobanCredentialsXdr.Void, this).toXdrBase64()

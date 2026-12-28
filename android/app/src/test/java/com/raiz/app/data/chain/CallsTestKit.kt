package com.raiz.app.data.chain

import com.soneso.stellar.sdk.KeyPair
import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.xdr.AccountEntryExtXdr
import com.soneso.stellar.sdk.xdr.AccountEntryXdr
import com.soneso.stellar.sdk.xdr.Int64Xdr
import com.soneso.stellar.sdk.xdr.LedgerEntryDataXdr
import com.soneso.stellar.sdk.xdr.LedgerFootprintXdr
import com.soneso.stellar.sdk.xdr.SequenceNumberXdr
import com.soneso.stellar.sdk.xdr.SorobanResourcesXdr
import com.soneso.stellar.sdk.xdr.SorobanTransactionDataExtXdr
import com.soneso.stellar.sdk.xdr.SorobanTransactionDataXdr
import com.soneso.stellar.sdk.xdr.String32Xdr
import com.soneso.stellar.sdk.xdr.ThresholdsXdr
import com.soneso.stellar.sdk.xdr.Uint32Xdr
import com.soneso.stellar.sdk.xdr.toXdrBase64

/**
 * Una llamada como texto comparable (C5): contrato, función y cada argumento con su nombre y su XDR.
 * Dos llamadas son la misma si lo es su texto; si no, el fallo enseña la diferencia.
 */
fun ContractCall.asXdr(): String =
    "$contractId.$function(" + args.joinToString { "${it.name}=${it.value.toXdrBase64()}" } + ")"

/** El XDR del argumento [name] de la llamada. */
fun ContractCall.argXdr(name: String): String = args.single { it.name == name }.value.toXdrBase64()

/** Lo que guarda la red de la cuenta [accountId], con ese número de secuencia. */
fun accountEntryXdr(accountId: String, sequence: Long): String = LedgerEntryDataXdr.Account(
    AccountEntryXdr(
        accountId = KeyPair.fromAccountId(accountId).getXdrAccountId(),
        balance = Int64Xdr(1_000_000_000L),
        seqNum = SequenceNumberXdr(Int64Xdr(sequence)),
        numSubEntries = Uint32Xdr(0u),
        inflationDest = null,
        flags = Uint32Xdr(0u),
        homeDomain = String32Xdr(""),
        thresholds = ThresholdsXdr(byteArrayOf(1, 0, 0, 0)),
        signers = emptyList(),
        ext = AccountEntryExtXdr.Void,
    ),
).toXdrBase64()

/** Los recursos con que una simulación dice que se envíe la transacción. */
fun sorobanDataXdr(): String = SorobanTransactionDataXdr(
    ext = SorobanTransactionDataExtXdr.Void,
    resources = SorobanResourcesXdr(
        footprint = LedgerFootprintXdr(readOnly = emptyList(), readWrite = emptyList()),
        instructions = Uint32Xdr(1_000_000u),
        diskReadBytes = Uint32Xdr(0u),
        writeBytes = Uint32Xdr(0u),
    ),
    resourceFee = Int64Xdr(10_000L),
).toXdrBase64()

/** Un beneficiario de propuesta de mentira: una cuenta `G…` válida que no es ninguna de los vectores. */
val RECIPIENT: String = StrKey.encodeEd25519PublicKey(ByteArray(32) { 3 })

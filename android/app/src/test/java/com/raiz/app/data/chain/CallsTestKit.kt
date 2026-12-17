package com.raiz.app.data.chain

import com.soneso.stellar.sdk.StrKey
import com.soneso.stellar.sdk.xdr.toXdrBase64

/**
 * Una llamada como texto comparable (C5): contrato, función y cada argumento con su nombre y su XDR.
 * Dos llamadas son la misma si lo es su texto; si no, el fallo enseña la diferencia.
 */
fun ContractCall.asXdr(): String =
    "$contractId.$function(" + args.joinToString { "${it.name}=${it.value.toXdrBase64()}" } + ")"

/** El XDR del argumento [name] de la llamada. */
fun ContractCall.argXdr(name: String): String = args.single { it.name == name }.value.toXdrBase64()

/** Un beneficiario de propuesta de mentira: una cuenta `G…` válida que no es ninguna de los vectores. */
val RECIPIENT: String = StrKey.encodeEd25519PublicKey(ByteArray(32) { 3 })

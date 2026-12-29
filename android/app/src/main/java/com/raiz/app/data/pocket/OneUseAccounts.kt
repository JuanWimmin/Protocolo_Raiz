package com.raiz.app.data.pocket

import com.raiz.app.data.chain.KeyPairSigner
import com.raiz.app.data.chain.TxSigner
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.stellar.HorizonStream
import com.soneso.stellar.sdk.KeyPair
import javax.inject.Inject

/**
 * Las cuentas con las que el teléfono paga la comisión de un cobro cuando el relayer no lo cobra. Cada una es nueva y su clave no se
 * guarda, así que no se ve qué cobros salieron del mismo teléfono.
 */
fun interface OneUseAccounts {
    suspend fun create(): RaizResult<TxSigner>
}

/** Con el XLM de prueba que regala Friendbot. Solo existe en testnet: en la red real, esa comisión la tendría que poner alguien. */
class FriendbotAccounts(private val fund: suspend (accountId: String) -> RaizResult<Unit>) : OneUseAccounts {
    @Inject
    constructor(horizon: HorizonStream) : this(horizon::fundWithFriendbot)

    override suspend fun create(): RaizResult<TxSigner> {
        val keys = KeyPair.random()
        return fund(keys.getAccountId()).map { KeyPairSigner(keys) }
    }
}

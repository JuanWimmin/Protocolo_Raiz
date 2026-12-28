package com.raiz.app.data.pocket

import com.raiz.app.data.model.RaizResult

/** Las llaves con que se firman los pagos sin señal. Están en el hardware del teléfono, y cada una firma una sola vez. */
interface EnvelopeKeys {
    /** ¿Puede este teléfono tener llaves así? Se pregunta antes de ofrecer un bolsillo. */
    fun supported(): Boolean

    /**
     * Crea [count] llaves para [pocket] y devuelve sus claves públicas, en orden. Si alguna falla, o no quedó en el
     * hardware y con un solo uso, no deja ninguna: con ella se abriría un bolsillo que nadie daría por bueno.
     */
    suspend fun create(pocket: PocketRef, count: Int): RaizResult<List<String>>

    /** Los certificados con que el teléfono responde por cada llave, en DER. Se van con la llave, al firmar. */
    suspend fun certificates(pocketId: String, count: Int): RaizResult<List<List<ByteArray>>>

    /** ¿Dice el teléfono que esa llave ya no está, como una que ya firmó? Si no contesta, no. */
    suspend fun isGone(pocketId: String, index: Int): Boolean

    /** Firma [message] y gasta la llave. Devuelve la firma en DER, o `null` si la llave ya no estaba. */
    suspend fun sign(pocketId: String, index: Int, message: ByteArray): RaizResult<ByteArray?>

    /** Borra las llaves de todos los bolsillos menos las de [pocketIds]. */
    suspend fun keepOnly(pocketIds: Set<String>)
}

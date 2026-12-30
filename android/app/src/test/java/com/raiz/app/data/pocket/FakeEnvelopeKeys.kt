package com.raiz.app.data.pocket

import com.raiz.app.data.chain.toHex
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * El almacén de llaves de un teléfono. Las llaves son de verdad y firman en DER, y desaparecen al firmar: es lo que hacen
 * los tres teléfonos probados.
 */
class FakeEnvelopeKeys : EnvelopeKeys {
    private val pairs = linkedMapOf<String, KeyPair>()

    /** Lo que ha firmado, en orden. */
    val signed = mutableListOf<ByteArray>()

    /** El almacén no contesta. */
    var silent = false

    /** ¿Tiene el teléfono lo que hace falta? */
    var phoneIsGood = true

    /** Un teléfono modificado: las llaves no desaparecen al firmar. */
    var modified = false

    /** Lo que pasa justo antes de dar los certificados. */
    var onCertificates: () -> Unit = {}

    /** Lo que tarda en decir si una llave sigue ahí. */
    var onLook: suspend () -> Unit = {}

    /** Lo que da en lugar de la firma, ya con la llave gastada. */
    var insteadOfSignature: (() -> RaizResult<ByteArray?>)? = null

    /** Lo que pasa justo después de firmar. */
    var onSign: () -> Unit = {}

    /** Los bolsillos de los que queda alguna llave. */
    val pocketIds: Set<String> get() = pairs.keys.map { it.substringBefore('/') }.toSet()

    override fun supported(): Boolean = phoneIsGood

    override suspend fun create(pocket: PocketRef, count: Int): RaizResult<List<String>> = answer {
        List(count) { index ->
            val pair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
            pairs["${pocket.pocketId}/$index"] = pair
            publicKey(pair)
        }
    }

    override suspend fun certificates(pocketId: String, count: Int): RaizResult<List<List<ByteArray>>> {
        if (silent) return FAILED
        onCertificates()
        // Una llave gastada ya no está, y su certificado tampoco.
        val present = List(count) { pairs["$pocketId/$it"] ?: return FAILED }
        return RaizResult.Success(present.map { listOf(publicKey(it).toByteArray(), "raíz".toByteArray()) })
    }

    override suspend fun isGone(pocketId: String, index: Int): Boolean {
        onLook()
        return !silent && "$pocketId/$index" !in pairs
    }

    override suspend fun sign(pocketId: String, index: Int, message: ByteArray): RaizResult<ByteArray?> {
        if (silent) return FAILED
        val key = pairs["$pocketId/$index"] ?: return RaizResult.Success(null)
        if (!modified) pairs.remove("$pocketId/$index")
        signed += message
        onSign()
        // El de verdad cambia de hilo: si al volver ya no hay pantalla, no trae la firma, y la llave se gastó igual.
        currentCoroutineContext().ensureActive()
        insteadOfSignature?.let { return it() }
        return RaizResult.Success(
            Signature.getInstance("SHA256withECDSA").run {
                initSign(key.private)
                update(message)
                sign()
            },
        )
    }

    override suspend fun keepOnly(pocketIds: Set<String>) {
        pairs.keys.removeAll { it.substringBefore('/') !in pocketIds }
    }

    private fun publicKey(pair: KeyPair): String = pair.public.encoded.takeLast(65).toByteArray().toHex()

    private fun <T> answer(block: () -> T): RaizResult<T> = if (silent) FAILED else RaizResult.Success(block())

    companion object {
        val FAILED = RaizResult.Error(RaizErrorCode.KEYS_UNAVAILABLE, "el almacén de llaves falló")
    }
}

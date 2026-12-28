package com.raiz.app.data.pocket

import com.raiz.app.data.chain.PocketTerms
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.relayer.PocketReceipts
import com.soneso.stellar.sdk.KeyPair
import javax.inject.Inject
import kotlinx.serialization.Serializable

/** Un recibo ya comprobado, con lo que falta para armar el QR de un sobre de esa llave. */
@Serializable
data class SignedReceipt(val receipt: Receipt, val operatorKeyId: String, val signature: String)

/**
 * Quien paga, antes de guardar los recibos que le dio el relayer: ¿los aceptará un comercio sin señal? Si no, hay que
 * saberlo ahora y no delante del comercio.
 */
class ReceiptCheck @Inject constructor(private val deployment: PocketDeploymentSource) {
    /**
     * Los recibos del bolsillo de [terms], en el orden de sus llaves. Cada uno se arma con los datos con los que este
     * teléfono abrió el bolsillo. Del relayer solo se toman el nivel, el ledger en que lo vio y la firma, que tiene que
     * valer con una clave de las que trae la app. Tiene que haber uno por llave (`RECEIPTS_UNTRUSTED`).
     */
    suspend fun check(terms: PocketTerms, issued: PocketReceipts.Issued): RaizResult<List<SignedReceipt>> {
        val app = when (val loaded = deployment.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        val untrusted = RaizResult.Error(RaizErrorCode.RECEIPTS_UNTRUSTED, "receipts")
        val operators = app.receiptKeys.filter { OfflineReader.keyId(it) == issued.keyId }.map { KeyPair.fromAccountId(it) }
        val byKey = issued.receipts.associateBy { it.keyIndex }
        if (issued.receipts.size != terms.publicKeys.size) return untrusted
        val pocket = PocketRef(app.networkPassphrase, app.contract, terms.pocketId)
        val checked = terms.publicKeys.mapIndexed { index, publicKey ->
            val answer = byKey[index] ?: return untrusted
            val level = AttestationLevel.entries.find { it.name == answer.level } ?: return untrusted
            val receipt = Receipt(publicKey, terms.cap, terms.validUntil, terms.redeemUntil, level, answer.observedLedger)
            val valid = try {
                val statement = receipt.statement(pocket, app.asset, index)
                val signature = bytes(answer.signature, 64)
                operators.any { it.verify(statement, signature) }
            } catch (e: IllegalArgumentException) {
                // Un ledger o una firma que no tienen la forma de serlo.
                false
            }
            if (!valid) return untrusted
            SignedReceipt(receipt, issued.keyId, answer.signature)
        }
        return RaizResult.Success(checked)
    }
}

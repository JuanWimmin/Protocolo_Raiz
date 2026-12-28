package com.raiz.app.data.pocket

import com.raiz.app.data.chain.PocketTerms
import com.raiz.app.data.chain.toHex
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.PocketFixtures.POCKET_ID
import com.raiz.app.data.pocket.PocketFixtures.text
import com.raiz.app.data.relayer.IssuedReceipt
import com.raiz.app.data.relayer.PocketReceipts
import com.soneso.stellar.sdk.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Los recibos que da el relayer, antes de guardarlos. Los firman aquí dos operadores de prueba. */
class ReceiptCheckTest {
    private val deployment = PocketFixtures.deployment
    private val terms = PocketFixtures.terms
    private val pocket = PocketRef(deployment.networkPassphrase, deployment.contract, POCKET_ID)

    /** Claves de prueba: salen de bytes fijos y no protegen nada. */
    private suspend fun operator() = KeyPair.fromSecretSeed(ByteArray(32) { 5 })
    private suspend fun otherOperator() = KeyPair.fromSecretSeed(ByteArray(32) { 6 })

    /** Los recibos que firmaría [signer] para un bolsillo con estos datos, uno por llave. */
    private suspend fun issue(signer: KeyPair, terms: PocketTerms = this.terms, pocket: PocketRef = this.pocket, level: AttestationLevel = AttestationLevel.B) =
        PocketReceipts.Issued(
            keyId = OfflineReader.keyId(signer.getAccountId()),
            receipts = terms.publicKeys.mapIndexed { index, publicKey ->
                val receipt = Receipt(publicKey, terms.cap, terms.validUntil, terms.redeemUntil, level, observedLedger = 5_000_010L)
                val signature = signer.sign(receipt.statement(pocket, deployment.asset, index))
                IssuedReceipt(index, level.name, receipt.observedLedger, signature.toHex())
            },
        )

    private suspend fun check(issued: PocketReceipts.Issued, keys: List<String>? = null): RaizResult<List<SignedReceipt>> {
        val app = deployment.copy(receiptKeys = keys ?: listOf(operator().getAccountId()))
        return ReceiptCheck { RaizResult.Success(app) }.check(terms, issued)
    }

    private fun assertUntrusted(why: String, result: RaizResult<*>) =
        assertEquals(why, RaizErrorCode.RECEIPTS_UNTRUSTED, (result as? RaizResult.Error)?.code)

    private fun PocketReceipts.Issued.change(index: Int, change: (IssuedReceipt) -> IssuedReceipt) =
        copy(receipts = receipts.map { if (it.keyIndex == index) change(it) else it })

    @Test
    fun `salen en el orden de las llaves y con los datos del bolsillo`() = runTest {
        val issued = issue(operator(), level = AttestationLevel.A)
        val checked = (check(issued.copy(receipts = issued.receipts.reversed())) as RaizResult.Success).data
        assertEquals(terms.publicKeys, checked.map { it.receipt.publicKey })
        for ((index, signed) in checked.withIndex()) {
            assertEquals(Receipt(terms.publicKeys[index], terms.cap, terms.validUntil, terms.redeemUntil, AttestationLevel.A, 5_000_010L), signed.receipt)
            assertEquals(issued.keyId, signed.operatorKeyId)
            assertEquals(issued.receipts[index].signature, signed.signature)
        }
    }

    /** [TM-PKT-41] Lo que firmó el operador tiene que ser esto mismo, y no lo que diga la respuesta. */
    @Test
    fun `un recibo de otro bolsillo o de otra llave se rechaza`() = runTest {
        val good = issue(operator())
        assertTrue(check(good) is RaizResult.Success)
        val others = mapOf(
            "de otro bolsillo" to issue(operator(), pocket = pocket.copy(pocketId = "00".repeat(32))),
            "de otro contrato" to issue(operator(), pocket = pocket.copy(contract = deployment.pool)),
            "de otra red" to issue(operator(), pocket = pocket.copy(networkPassphrase = "otra")),
            "con otras llaves" to issue(operator(), terms.copy(publicKeys = terms.publicKeys.reversed())),
            "con otro tope" to issue(operator(), terms.copy(cap = terms.cap + 1)),
            "con otro plazo para pagar" to issue(operator(), terms.copy(validUntil = terms.validUntil + 1)),
            "con otro plazo para cobrar" to issue(operator(), terms.copy(redeemUntil = terms.redeemUntil + 1)),
            "con la firma de la llave de al lado" to good.change(0) { it.copy(signature = good.receipts[1].signature) },
            "con otro nivel" to good.change(0) { it.copy(level = "A") },
            "visto en otro ledger" to good.change(0) { it.copy(observedLedger = it.observedLedger + 1) },
        )
        for ((why, issued) in others) assertUntrusted(why, check(issued))
    }

    /** [TM-PKT-42] */
    @Test
    fun `una clave de operador que no es la fijada no vale`() = runTest {
        val mine = operator().getAccountId()
        val other = otherOperator().getAccountId()
        assertUntrusted("la firma otro", check(issue(otherOperator())))
        assertUntrusted("la firma otro y dice ser el mío", check(issue(otherOperator()).copy(keyId = OfflineReader.keyId(mine))))
        assertUntrusted("la firma el mío y dice ser otro", check(issue(operator()).copy(keyId = OfflineReader.keyId(other))))
        assertTrue("con las dos fijadas valen los de cualquiera", check(issue(otherOperator()), listOf(mine, other)) is RaizResult.Success)
    }

    @Test
    fun `tiene que haber uno por llave`() = runTest {
        val good = issue(operator())
        val last = good.receipts.last()
        assertUntrusted("falta uno", check(good.copy(receipts = good.receipts.dropLast(1))))
        assertUntrusted("sobra uno", check(good.copy(receipts = good.receipts + last.copy(keyIndex = last.keyIndex + 1))))
        assertUntrusted("uno está dos veces", check(good.copy(receipts = good.receipts + last)))
        assertUntrusted("uno está dos veces y falta otro", check(good.copy(receipts = good.receipts.drop(1) + last)))
        assertUntrusted("no hay ninguno", check(good.copy(receipts = emptyList())))
    }

    @Test
    fun `lo que no tiene la forma de un recibo se rechaza, sin caerse`() = runTest {
        val good = issue(operator())
        val changes = listOf<(IssuedReceipt) -> IssuedReceipt>(
            { it.copy(signature = "") },
            { it.copy(signature = it.signature.drop(2)) },
            { it.copy(signature = it.signature.uppercase()) },
            { it.copy(signature = "z".repeat(128)) },
            { it.copy(observedLedger = -1) },
            { it.copy(observedLedger = 1L shl 32) },
            { it.copy(level = "C") },
            { it.copy(level = "") },
        )
        for ((at, change) in changes.withIndex()) assertUntrusted("cambio $at", check(good.change(2, change)))
    }

    /** De punta a punta: con un recibo que pasa, el QR de esa llave lo acepta un comercio sin señal. */
    @Test
    fun `lo que pasa aqui lo acepta el comercio sin señal`() = runTest {
        val generator = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
        val keys = List(2) { generator.generateKeyPair() }
        val publicKeys = keys.map { pair ->
            val point = (pair.public as ECPublicKey).w
            "04" + listOf(point.affineX, point.affineY).joinToString("") { it.toString(16).padStart(64, '0') }
        }
        val mine = terms.copy(publicKeys = publicKeys)
        val app = deployment.copy(receiptKeys = listOf(operator().getAccountId()))
        val checked = ReceiptCheck { RaizResult.Success(app) }.check(mine, issue(operator(), mine))
        val merchant = PocketFixtures.valid("account_with_contribution").text("merchant")
        for ((index, receipt) in (checked as RaizResult.Success).data.withIndex()) {
            val envelope = Envelope(index, merchant, amount = 87_000L, contribute = true)
            val der = Signature.getInstance("SHA256withECDSA").run {
                initSign(keys[index].private)
                update(envelope.message(pocket))
                sign()
            }
            val container = EnvelopeContainer(
                contract = pocket.contract,
                pocketId = pocket.pocketId,
                envelope = envelope,
                signature = EnvelopeSignature.fromDer(der),
                receipt = receipt.receipt,
                operatorKeyId = receipt.operatorKeyId,
                receiptSignature = receipt.signature,
            )
            val reader = OfflineReader(app.networkPassphrase, app.contract, app.asset, merchant, app.receiptKeys)
            assertEquals(EnvelopeCheck.Accepted(container), reader.check(container.encode(), mine.validUntil) { false })
        }
    }

    @Test
    fun `sin despliegue no se comprueba nada`() = runTest {
        val off = RaizResult.Error(RaizErrorCode.OFFLINE_PAYMENTS_OFF, "sin despliegue")
        assertEquals(off, ReceiptCheck { off }.check(terms, issue(operator())))
    }
}

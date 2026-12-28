package com.raiz.app.data.pocket

import com.raiz.app.data.chain.PocketTerms
import com.raiz.app.data.chain.toHex
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * La vida de una llave: nace con su bolsillo, firma un pago y se borra cuando ya no puede pagar nada.
 *
 * Cada llave firma una sola vez, así que en un pago manda el orden: guardar lo que se va a firmar, firmar, comprobar la
 * firma y guardarla. Sin su firma guardada, un pago no se enseña a nadie. Y la app no firma nada por su cuenta: si se
 * cierra a mitad, el pago queda sin terminar hasta que la persona diga.
 */
@Singleton
class EnvelopeSigner @Inject constructor(
    private val store: PocketStore,
    private val keys: EnvelopeKeys,
    private val deployment: PocketDeploymentSource,
    private val phone: PhoneClock,
) {
    private val turn = Mutex()

    /** Las firmas que el disco no llegó a guardar. Su llave ya no existe: solo están aquí. */
    private val unsaved = mutableMapOf<String, String>()

    /**
     * Crea las llaves de un bolsillo nuevo de [owner] y lo guarda, todavía sin abrir: si la app se cierra a mitad, queda
     * con qué averiguar si se abrió. [latest] es el ledger que acaba de dar la red, y [locked], lo que se aceptó separar.
     */
    suspend fun newPocket(owner: String, cap: Long, count: Int, latest: Long, locked: Long): RaizResult<SavedPocket> = turn.withLock {
        val app = when (val loaded = deployment.load()) {
            is RaizResult.Success -> loaded.data
            is RaizResult.Error -> return loaded
        }
        val pocket = PocketRef(app.networkPassphrase, app.contract, ByteArray(32).also(SecureRandom()::nextBytes).toHex())
        val publicKeys = when (val created = keys.create(pocket, count)) {
            is RaizResult.Success -> created.data
            is RaizResult.Error -> return created
        }
        val certificates = when (val read = keys.certificates(pocket.pocketId, count)) {
            is RaizResult.Success -> read.data
            is RaizResult.Error -> return read
        }
        val terms = PocketTerms(
            pocketId = pocket.pocketId,
            publicKeys = publicKeys,
            cap = cap,
            validUntil = latest + PAY_WINDOW,
            redeemUntil = latest + REDEEM_WINDOW,
            attestationHash = sha256(Attestation.bundle(certificates)).toHex(),
        )
        store.add(SavedPocket(owner, app.contract, terms, locked, phone.nowMillis()))
    }

    /** Cuántos pagos quedan en [pocket]. */
    suspend fun left(pocket: SavedPocket): RaizResult<Int> = turn.withLock {
        when (val records = store.read()) {
            is RaizResult.Success -> RaizResult.Success(freeKeys(pocket, records.data).size)
            is RaizResult.Error -> records
        }
    }

    /** Aparta una llave para este pago y lo deja guardado, sin firmar. */
    suspend fun prepare(
        pocket: SavedPocket,
        merchant: String,
        merchantName: String?,
        amount: Long,
        contribute: Boolean,
    ): RaizResult<SentEnvelope> = turn.withLock {
        val records = when (val read = store.read()) {
            is RaizResult.Success -> read.data
            is RaizResult.Error -> return read
        }
        val index = freeKeys(pocket, records).firstOrNull()
            ?: return RaizResult.Error(RaizErrorCode.POCKET_EMPTY, "no quedan llaves")
        if (contribute && (records[pocket.key] as? SavedPocket)?.contributionChanged == true) return CONTRIBUTION_CHANGED
        val payment = SentEnvelope(
            owner = pocket.owner,
            contract = pocket.contract,
            pocketId = pocket.terms.pocketId,
            envelope = Envelope(index, merchant, amount, contribute),
            merchantName = merchantName,
            createdAtMillis = phone.nowMillis(),
        )
        require(amount <= pocket.terms.cap) { "el monto pasa del tope" }
        // Lo que no se puede firmar, como una dirección mal escrita, falla ya aquí y no con la llave apartada.
        when (val message = message(payment)) {
            is RaizResult.Success -> store.add(payment)
            is RaizResult.Error -> message
        }
    }

    /**
     * Firma [payment], que ya está guardado, y guarda la firma. Si falla el disco se puede repetir, y sale la misma firma.
     * Si la llave ya no está, el pago vuelve con [SentEnvelope.lost]. Uno con aporte no se firma si los contratos ya cobran otro.
     */
    suspend fun sign(payment: SentEnvelope): RaizResult<SentEnvelope> = turn.withLock {
        // Lo que empieza aquí termina, aunque se cierre la pantalla: la llave no firma otra vez.
        withContext(NonCancellable) { signSaved(payment) }
    }

    /** Se firma lo que hay guardado, y solo si es lo que traía la pantalla: su llave pudo quedar libre y ser ya de otro pago. */
    private suspend fun signSaved(shown: SentEnvelope): RaizResult<SentEnvelope> {
        val key = shown.key
        val records = when (val read = store.read()) {
            is RaizResult.Success -> read.data
            is RaizResult.Error -> return read
        }
        val payment = (records[key] as? SentEnvelope)?.takeIf { it.envelope == shown.envelope }
        val pocket = payment?.let { records[pocketKey(it.contract, it.pocketId)] as? SavedPocket }
        if (payment == null || pocket == null) return RaizResult.Error(RaizErrorCode.NOT_FOUND, "ese pago no está guardado")
        if (!payment.unfinished) return RaizResult.Success(payment)
        // Pudo cambiar después de apartar la llave. Lo que ya está firmado, está firmado.
        if (payment.envelope.contribute && pocket.contributionChanged && key !in unsaved) return CONTRIBUTION_CHANGED

        val signature = unsaved[key] ?: when (val signed = signature(payment, pocket)) {
            is RaizResult.Success -> signed.data ?: return store.update(payment) { it.keyGone() }
            is RaizResult.Error -> return signed
        }
        unsaved[key] = signature
        return store.update(payment) { it.signed(signature) }.also { if (it is RaizResult.Success) unsaved -= key }
    }

    /** La firma del pago, o `null` si su llave se gastó sin dar una que valga. */
    private suspend fun signature(payment: SentEnvelope, pocket: SavedPocket): RaizResult<String?> {
        val message = when (val built = message(payment)) {
            is RaizResult.Success -> built.data
            is RaizResult.Error -> return built
        }
        val index = payment.envelope.keyIndex
        val der = when (val signed = keys.sign(payment.pocketId, index, message)) {
            is RaizResult.Success -> signed.data
            // Pudo fallar después de gastar la llave. Si sigue ahí, se puede repetir.
            is RaizResult.Error -> if (keys.isGone(payment.pocketId, index)) null else return signed
        } ?: return RaizResult.Success(null)
        val signature = try {
            EnvelopeSignature.fromDer(der)
        } catch (e: IllegalArgumentException) {
            return RaizResult.Success(null)
        }
        return RaizResult.Success(signature.takeIf { EnvelopeSignature.verify(pocket.terms.publicKeys[index], message, it) })
    }

    private fun message(payment: SentEnvelope): RaizResult<ByteArray> = deployment.load().map { app ->
        payment.envelope.message(PocketRef(app.networkPassphrase, payment.contract, payment.pocketId))
    }

    /** Olvida un pago que no se llegó a firmar, y su llave queda libre. Si la llave ya no está, el pago se da por perdido. */
    suspend fun discard(payment: SentEnvelope): RaizResult<Unit> = turn.withLock {
        val records = when (val read = store.read()) {
            is RaizResult.Success -> read.data
            is RaizResult.Error -> return read
        }
        val now = records[payment.key] as? SentEnvelope ?: return RaizResult.Success(Unit)
        if (!now.unfinished) return RaizResult.Error(RaizErrorCode.ENVELOPE_USED, "ese pago ya no se puede descartar")
        if (now.key in unsaved || keyIsGone(now)) {
            store.update(now) { it.keyGone() }.map { unsaved -= now.key }
        } else {
            store.discard(now)
        }
    }

    /**
     * Da por perdidos los pagos sin firma cuya llave ya no está: la app se cerró entre firmar y guardar. Se hace al
     * abrirla, y no hace falta señal.
     */
    suspend fun review() = turn.withLock {
        for (payment in store.read().getOrNull()?.sent.orEmpty()) {
            if (payment.unfinished && payment.key !in unsaved && keyIsGone(payment)) store.update(payment) { it.keyGone() }
        }
    }

    /**
     * Borra las llaves que ya no pueden pagar nada. [ledger] lo da la red, y no una estimación: una llave borrada no
     * vuelve. Las de un bolsillo que no se sabe si se abrió se quedan hasta que pase su último plazo.
     */
    suspend fun tidy(ledger: Long) = turn.withLock {
        val records = store.read().getOrNull()
        // Lo que no se puede leer puede ser un bolsillo con dinero.
        if (records == null || records.unreadable > 0) return@withLock
        val alive = records.pockets
            .filter { it.stage != PocketStage.REFUNDED && ledger <= it.terms.redeemUntil }
            .map { it.terms.pocketId }
            .toSet()
        // Un pago que nadie firmó se olvida antes que su llave. Si no, al no encontrarla parecería que firmó y se perdió.
        val unsigned = records.sent.filter { it.unfinished && it.pocketId !in alive && it.key !in unsaved && !keyIsGone(it) }
        if (unsigned.any { store.discard(it) is RaizResult.Error }) return@withLock
        keys.keepOnly(alive)
    }

    /** Las llaves de [pocket] con las que se puede pagar: ni firmaron, ni están apartadas para otro pago. */
    private suspend fun freeKeys(pocket: SavedPocket, records: PocketRecords): List<Int> {
        val now = records[pocket.key] as? SavedPocket
        // Sin los recibos no hay QR que enseñar, y tras el reembolso no hay dinero.
        if (now == null || !now.canPay(ledger = null)) return emptyList()
        return now.terms.publicKeys.indices.filter { index ->
            sentKey(now.contract, now.terms.pocketId, index) !in records && !keys.isGone(now.terms.pocketId, index)
        }
    }

    private suspend fun keyIsGone(payment: SentEnvelope) = keys.isGone(payment.pocketId, payment.envelope.keyIndex)

    companion object {
        /** Un día a 5 segundos por ledger. Después, un comercio sin señal ya no acepta el pago. */
        const val PAY_WINDOW = 17_280L

        /** Desde que se abre hasta el último ledger para cobrar. */
        const val REDEEM_WINDOW = PAY_WINDOW + OfflineReader.MIN_REDEEM_WINDOW

        private val CONTRIBUTION_CHANGED = RaizResult.Error(RaizErrorCode.CONTRIBUTION_CHANGED, "el aporte ya no es el que calcula la app")
    }
}

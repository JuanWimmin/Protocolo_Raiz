package com.raiz.app.data.pocket

import android.content.Context
import android.content.SharedPreferences
import com.raiz.app.data.log.AppLog
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.stellar.encryptedPreferences
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json

/** Una entrada de lo guardado. Con [key] se sabe que está, aunque no se entienda lo que dice. */
@Serializable
sealed interface PocketRecord {
    val key: String

    /** ¿Se puede borrar? */
    val disposable: Boolean
}

internal fun pocketKey(contract: String, pocketId: String) = "pocket/$contract/$pocketId"

internal fun sentKey(contract: String, pocketId: String, keyIndex: Int) = "sent/$contract/$pocketId/$keyIndex"

/** La regla 11 de la especificación: contrato, bolsillo e índice, y no de qué wallet del teléfono es el comercio. */
internal fun receivedKey(contract: String, pocketId: String, keyIndex: Int) = "received/$contract/$pocketId/$keyIndex"

internal fun receivedKey(container: EnvelopeContainer) = receivedKey(container.contract, container.pocketId, container.envelope.keyIndex)

internal fun merchantKey(pool: String, address: String) = "merchant/$pool/$address"

/** Todo lo guardado en este teléfono, de cualquiera de sus wallets. */
class PocketRecords internal constructor(private val byKey: Map<String, PocketRecord?>) {
    val pockets: List<SavedPocket> get() = byKey.values.filterIsInstance<SavedPocket>()
    val sent: List<SentEnvelope> get() = byKey.values.filterIsInstance<SentEnvelope>()
    val received: List<ReceivedEnvelope> get() = byKey.values.filterIsInstance<ReceivedEnvelope>()

    /** Cuántas entradas no se entienden. Siguen guardadas, y no se tocan. */
    val unreadable: Int get() = byKey.values.count { it == null }

    /** ¿Sabe este teléfono que esa llave ya firmó un pago? Porque aceptó uno, o porque la red dijo que ya había pagado. */
    fun hasSeen(container: EnvelopeContainer): Boolean = receivedKey(container) in this

    /** El que aceptó, si se entiende lo guardado. */
    fun received(container: EnvelopeContainer): ReceivedEnvelope? = this[receivedKey(container)] as? ReceivedEnvelope

    /** Lo que dijo la red de esa llave, si dijo que ya había pagado. */
    fun spent(container: EnvelopeContainer): SpentKey? = this[receivedKey(container)] as? SpentKey

    /** Lo que dijo la red de esa cuenta, si dijo que puede cobrar. */
    fun confirmedMerchant(pool: String, address: String): ConfirmedMerchant? = this[merchantKey(pool, address)] as? ConfirmedMerchant

    internal operator fun contains(key: String): Boolean = key in byKey

    internal operator fun get(key: String): PocketRecord? = byKey[key]

    internal fun with(record: PocketRecord) = PocketRecords(byKey + (record.key to record))

    internal fun without(record: PocketRecord) = PocketRecords(byKey - record.key)
}

/**
 * Los bolsillos y los sobres de este teléfono. Lo que hay aquí puede ser dinero que nadie más sabe que existe:
 * - algo está guardado cuando lo dice el disco, y no antes;
 * - lo que no se entiende no se da por vacío, ni se pisa;
 * - cerrar sesión no borra nada. Solo se borra lo que nunca llegó a ser dinero ([PocketRecord.disposable]).
 */
@Singleton
class PocketStore internal constructor(private val storage: PocketStorage, private val disk: CoroutineContext) {
    @Inject
    constructor(storage: PocketStorage) : this(storage, Dispatchers.IO)

    private val turn = Mutex()
    private val latest = MutableStateFlow<PocketRecords?>(null)

    /** Lo guardado, y otra vez tras cada cambio. No da nada hasta la primera lectura. */
    val records: Flow<PocketRecords> = latest.filterNotNull()

    suspend fun read(): RaizResult<PocketRecords> = turn.withLock { load() }

    /** Guarda algo nuevo. Si ya hay algo con esa clave, no se toca: `ENVELOPE_SEEN`. */
    suspend fun <T : PocketRecord> add(record: T): RaizResult<T> = change { records ->
        if (record.key in records) RaizResult.Error(RaizErrorCode.ENVELOPE_SEEN, "ya hay algo guardado con esa clave") else save(records, record)
    }

    /** Aplica [step] a como esté guardado ahora ese registro, que puede haber cambiado desde que se leyó [record]. */
    suspend fun <T : PocketRecord> update(record: T, step: (T) -> T): RaizResult<T> = change { records ->
        // Lo que hay en una clave no cambia de clase: [add] no pisa nada.
        @Suppress("UNCHECKED_CAST")
        val now = records[record.key] as T? ?: return@change RaizResult.Error(RaizErrorCode.NOT_FOUND, "ese registro ya no está")
        val next = step(now)
        require(next.key == now.key) { "un registro no cambia de clave" }
        if (next == now) RaizResult.Success(now) else save(records, next)
    }

    /** Borra un bolsillo que no se abrió o un pago que no se firmó. */
    suspend fun discard(record: PocketRecord): RaizResult<Unit> = change { records ->
        val now = records[record.key] ?: return@change RaizResult.Success(Unit)
        require(now.disposable) { "eso no se borra" }
        if (!onDisk { storage.write(now.key, null) }) return@change NOT_SAVED
        latest.value = records.without(now)
        RaizResult.Success(Unit)
    }

    /** Un cambio que empezó termina, aunque se cierre la pantalla que lo pidió: el disco y [latest] dicen siempre lo mismo. */
    private suspend fun <T> change(block: suspend (PocketRecords) -> RaizResult<T>): RaizResult<T> = turn.withLock {
        withContext(NonCancellable) {
            when (val records = load()) {
                is RaizResult.Success -> block(records.data)
                is RaizResult.Error -> records
            }
        }
    }

    private suspend fun load(): RaizResult<PocketRecords> {
        latest.value?.let { return RaizResult.Success(it) }
        return try {
            val records = onDisk { PocketRecords(storage.readAll().mapValues { (key, text) -> decode(key, text) }) }
            latest.value = records
            RaizResult.Success(records)
        } catch (e: PocketStorage.Unreadable) {
            RaizResult.Error(RaizErrorCode.OFFLINE_STORE_UNREADABLE, "lo guardado del pago sin señal no se puede leer")
        }
    }

    private suspend fun <T : PocketRecord> save(records: PocketRecords, record: T): RaizResult<T> {
        val text = JSON.encodeToString(PocketRecord.serializer(), record)
        if (!onDisk { storage.write(record.key, text) }) return NOT_SAVED
        latest.value = records.with(record)
        return RaizResult.Success(record)
    }

    private suspend fun <T> onDisk(block: () -> T): T = withContext(disk) { block() }

    /** Lo que dice una entrada, o `null` si no se entiende: la guardó otra versión de la app, o se dañó. */
    private fun decode(key: String, text: String): PocketRecord? = try {
        JSON.decodeFromString(PocketRecord.serializer(), text).takeIf { it.key == key }
    } catch (e: IllegalArgumentException) {
        null
    }

    private companion object {
        val NOT_SAVED = RaizResult.Error(RaizErrorCode.OFFLINE_NOT_SAVED, "el disco no confirmó el guardado")

        // Un código de error que una versión posterior deje de usar se lee como desconocido, y no estropea el resto.
        val JSON = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    }
}

/** Un sobre se guarda como el texto de su QR. */
internal object ContainerText : KSerializer<EnvelopeContainer> {
    override val descriptor = PrimitiveSerialDescriptor("EnvelopeContainer", PrimitiveKind.STRING)

    override fun serialize(encoder: Encoder, value: EnvelopeContainer) = encoder.encodeString(value.encode())

    override fun deserialize(decoder: Decoder): EnvelopeContainer =
        EnvelopeContainer.decode(decoder.decodeString()) ?: throw SerializationException("no es un sobre")
}

/** Dónde se guarda: un texto por entrada. */
interface PocketStorage {
    /** Todas las entradas. Lanza [Unreadable] si no se pueden leer, que no es lo mismo que no haber nada. */
    fun readAll(): Map<String, String>

    /** Escribe o borra (`null`) una entrada. `true` solo si ya está en el disco. Si no, todo queda como estaba. */
    fun write(key: String, text: String?): Boolean

    class Unreadable(cause: Throwable) : Exception(cause)
}

/** El archivo cifrado del teléfono. No es el de la wallet: aquel se vacía al cerrar sesión. */
@Singleton
class DevicePocketStorage internal constructor(
    private val log: AppLog,
    open: () -> SharedPreferences,
) : PocketStorage {
    @Inject
    constructor(@ApplicationContext context: Context) : this(AppLog.Logcat, { encryptedPreferences(context, FILE_NAME) })

    private val prefs by lazy(open)

    override fun readAll(): Map<String, String> = try {
        prefs.all.mapValues { (_, value) -> value as String }
    } catch (e: Exception) {
        log.e("pago sin señal: lo guardado no se puede leer (${e.javaClass.simpleName})")
        throw PocketStorage.Unreadable(e)
    }

    override fun write(key: String, text: String?): Boolean = try {
        val before = prefs.getString(key, null)
        put(key, text) || undo(key, before)
    } catch (e: Exception) {
        log.e("pago sin señal: no se pudo guardar (${e.javaClass.simpleName})")
        false
    }

    /**
     * Un `commit()` que falla no llega al disco, pero deja el cambio en la memoria de SharedPreferences, y lo escribiría
     * el siguiente guardado. Lo que se dijo que no se guardó no puede aparecer después.
     */
    private fun undo(key: String, before: String?): Boolean {
        put(key, before)
        log.e("pago sin señal: el disco no confirmó el guardado")
        return false
    }

    /** Un archivo cifrado no borra al guardar un `null`: deja la clave, sin texto. */
    private fun put(key: String, text: String?): Boolean =
        prefs.edit().run { if (text == null) remove(key) else putString(key, text) }.commit()

    companion object {
        const val FILE_NAME = "raiz_pocket"
    }
}

package com.raiz.app.data.local

import android.content.Context
import android.content.SharedPreferences
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.Merchant
import com.raiz.app.data.model.v2.MerchantListing
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** Los comercios de un territorio, como estaban en [readAtMillis]. Desde entonces pudo entrar o salir alguno. */
@Serializable
data class SavedMerchants(val merchants: List<Merchant>, val readAtMillis: Long)

/** Las listas de comercios que leyó este teléfono, para elegir a quién pagar cuando no haya señal. */
interface MerchantCache {
    suspend fun save(territoryId: String, merchants: List<Merchant>)

    /** La última de cada territorio, por su identificador. */
    suspend fun all(): Map<String, SavedMerchants>
}

/** Lee la lista en la red y la deja guardada. */
suspend fun PoolClient.listMerchants(territoryId: String, cache: MerchantCache): RaizResult<MerchantListing> {
    val read = listMerchants(territoryId)
    if (read is RaizResult.Success) cache.save(territoryId, read.data.merchants)
    return read
}

/** En las preferencias de la app, sin cifrar: es lo que cualquiera puede leer en la red. */
class DeviceMerchantCache internal constructor(
    private val prefs: () -> SharedPreferences,
    private val deployments: DeploymentsV2Source,
    private val nowMillis: () -> Long,
) : MerchantCache {
    @Inject
    constructor(@ApplicationContext context: Context, deployments: DeploymentsV2Source) :
        this({ context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE) }, deployments, System::currentTimeMillis)

    override suspend fun save(territoryId: String, merchants: List<Merchant>) = withContext(Dispatchers.IO) {
        val prefix = prefix() ?: return@withContext
        val text = Json.encodeToString(SavedMerchants.serializer(), SavedMerchants(merchants, nowMillis()))
        prefs().edit().putString(prefix + territoryId, text).apply()
    }

    override suspend fun all(): Map<String, SavedMerchants> = withContext(Dispatchers.IO) {
        val prefix = prefix() ?: return@withContext emptyMap()
        val texts = prefs().all.filterKeys { it.startsWith(prefix) }
        // Una que no se entienda es como si no estuviera: se vuelve a leer con señal.
        texts.entries.mapNotNull { (key, text) -> (text as? String)?.let(::decode)?.let { key.removePrefix(prefix) to it } }.toMap()
    }

    private fun decode(text: String): SavedMerchants? = try {
        Json.decodeFromString(SavedMerchants.serializer(), text)
    } catch (e: IllegalArgumentException) {
        null
    }

    /** Las listas son de un Pool. Con otro despliegue no valen. */
    private fun prefix(): String? = (deployments.load() as? RaizResult.Success)?.let { "${it.data.contracts.pool.id}/" }

    private companion object {
        const val FILE_NAME = "raiz_merchants"
    }
}

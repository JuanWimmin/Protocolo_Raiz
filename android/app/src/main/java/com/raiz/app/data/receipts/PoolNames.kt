package com.raiz.app.data.receipts

import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.model.RaizResult
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Los nombres de territorios y comercios, leídos del Pool de v2 y guardados en memoria mientras
 * viva la app. Solo se guardan las lecturas que salieron bien: un fallo se vuelve a intentar.
 */
@Singleton
class PoolNames @Inject constructor(private val pool: PoolClient) {

    private val territories = ConcurrentHashMap<String, String>()
    private val merchants = ConcurrentHashMap<String, String>()

    /** El nombre del territorio [id], o null si no se pudo leer. */
    suspend fun territory(id: String): String? {
        territories[id]?.let { return it }
        val name = (pool.getTerritory(id) as? RaizResult.Success)?.data?.name?.takeIf { it.isNotBlank() } ?: return null
        territories[id] = name
        return name
    }

    /** El nombre del comercio [address], o null si no se pudo leer. */
    suspend fun merchant(address: String): String? {
        merchants[address]?.let { return it }
        val name = (pool.getMerchant(address) as? RaizResult.Success)?.data?.name?.takeIf { it.isNotBlank() } ?: return null
        merchants[address] = name
        return name
    }
}

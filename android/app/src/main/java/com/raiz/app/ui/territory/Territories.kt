package com.raiz.app.ui.territory

import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Un territorio del selector del panel y del mapa (C6). [name] es el que trae la cadena, un dato que se
 * muestra tal cual en los dos idiomas; `null` si no se pudo leer o viene vacío: el selector enseña
 * entonces el principio de [id].
 */
data class TerritoryChoice(val id: String, val name: String?)

/** Los territorios registrados en el Pool v2, o por qué no los hay. */
internal sealed interface TerritoryList {
    /** La app no trae el despliegue de v2: la pantalla lo dice y no inventa territorios. */
    data object NoDeployment : TerritoryList

    /** No se pudo leer la lista: [code] dice por qué. */
    data class Failed(val code: RaizErrorCode) : TerritoryList

    data class Ready(val territories: List<TerritoryChoice>) : TerritoryList
}

/**
 * Los territorios de `list_territories`, en orden de registro, cada uno con el nombre de su
 * `get_territory`. Un nombre que no se puede leer no esconde el territorio.
 */
internal suspend fun readTerritories(deployments: DeploymentsV2Source, pool: PoolClient): TerritoryList {
    val deployment = deployments.load()
    if (deployment is RaizResult.Error) {
        return if (deployment.code == RaizErrorCode.NOT_FOUND) TerritoryList.NoDeployment else TerritoryList.Failed(deployment.code)
    }
    return when (val ids = pool.listTerritories()) {
        is RaizResult.Error -> TerritoryList.Failed(ids.code)
        is RaizResult.Success -> coroutineScope {
            TerritoryList.Ready(
                ids.data.map { id ->
                    async { TerritoryChoice(id, pool.getTerritory(id).getOrNull()?.name?.ifBlank { null }) }
                }.awaitAll(),
            )
        }
    }
}

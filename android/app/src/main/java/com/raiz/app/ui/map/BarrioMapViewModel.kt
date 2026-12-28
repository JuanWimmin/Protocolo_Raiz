package com.raiz.app.ui.map

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.defaultTerritory
import com.raiz.app.data.local.MerchantCache
import com.raiz.app.data.local.listMerchants
import com.raiz.app.data.model.MerchantCategory
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.data.model.v2.Merchant
import com.raiz.app.data.model.v2.MerchantListing
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.textRes
import com.raiz.app.ui.i18n.toUiText
import com.raiz.app.ui.territory.TerritoryChoice
import com.raiz.app.ui.territory.TerritoryList
import com.raiz.app.ui.territory.readTerritories
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Los comercios que caen en la misma celda de una milésima de grado: el mapa dibuja un cuadro por
 * celda y, al tocarlo, la ficha los enseña a todos.
 */
data class MerchantCell(val cell: GeoPointE3, val merchants: List<Merchant>)

/** Cómo se presenta un comercio: su nombre con la categoría debajo o, sin nombre, la categoría sola. */
data class MerchantHeading(val name: String?, @StringRes val category: Int)

/** El nombre es opcional en v2 (sección 4.2 del plan): vacío es un comercio sin nombre. */
internal fun merchantHeading(merchant: Merchant): MerchantHeading =
    MerchantHeading(merchant.name.ifBlank { null }, MerchantCategory.fromSymbol(merchant.category).textRes())

/**
 * Adónde llevar la cámara: a donde quepan [cells]. [chosen]: la persona eligió ese territorio; si no, es
 * el primero con comercios, y la pantalla solo va allí si no puede seguir la ubicación del teléfono.
 * [request] distingue dos peticiones iguales: volver a tocar el mismo chip vuelve a llevar la cámara.
 */
data class CameraTarget(val cells: List<GeoPointE3>, val chosen: Boolean, val request: Int)

/** Lo que dice la píldora del mapa. */
sealed interface MapStatus {
    data object Loading : MapStatus

    /** La app no trae el despliegue de v2: no hay comercios que leer. */
    data object NoDeployment : MapStatus

    /** No se pudo leer ninguno de los que se piden: no se dice que haya 0. */
    data class Failed(val text: UiText) : MapStatus

    /** [incomplete]: puede faltar alguno (un territorio sin leer, o una lista que llegó a su tope). */
    data class Loaded(val count: Int, val incomplete: Boolean) : MapStatus
}

data class BarrioMapUiState(
    val loading: Boolean = true,
    val noDeployment: Boolean = false,
    /** Por qué no se pudo leer la lista de territorios. */
    val listError: RaizErrorCode? = null,
    /** Los territorios que registra el Pool, para elegir uno. */
    val territories: List<TerritoryChoice> = emptyList(),
    /** El territorio elegido; `null`: se ven los comercios de todos. */
    val selectedTerritoryId: String? = null,
    /** Lo que contestó la red para cada territorio: sus comercios, o por qué no se pudieron leer. */
    val listings: Map<String, RaizResult<MerchantListing>> = emptyMap(),
    val camera: CameraTarget? = null,
    /** Centro inicial del mapa (Cartagena). */
    val initialLat: Double = 10.420,
    val initialLng: Double = -75.546,
    val initialZoom: Double = 13.0,
) {
    /** Las respuestas de los territorios que se ven: la del elegido, o las de todos. */
    private val visible: Collection<RaizResult<MerchantListing>>
        get() = if (selectedTerritoryId == null) listings.values else listOfNotNull(listings[selectedTerritoryId])

    /** Lo que se dibuja: los comercios del territorio elegido, o los de todos, por celda. */
    val cells: List<MerchantCell>
        get() = visible.flatMap { it.getOrNull()?.merchants.orEmpty() }
            .groupBy { it.location }
            .map { (cell, merchants) -> MerchantCell(cell, merchants) }

    val status: MapStatus
        get() {
            val read = visible.mapNotNull { it.getOrNull() }
            val failure = visible.firstNotNullOfOrNull { it as? RaizResult.Error }?.code ?: listError
            return when {
                loading -> MapStatus.Loading
                noDeployment -> MapStatus.NoDeployment
                read.isEmpty() && failure != null -> MapStatus.Failed(failure.toUiText())
                else -> MapStatus.Loaded(
                    count = read.sumOf { it.merchants.size },
                    incomplete = failure != null || read.any { it.truncated },
                )
            }
        }
}

/**
 * Los comercios de v2 para el mapa (C6): los territorios del Pool y, de cada uno, sus comercios con su
 * celda. Al abrir se ven los de todos; elegir un territorio deja solo los suyos. Lo que no se pudo leer
 * no cuenta como cero, y tocar la píldora lo reintenta.
 */
@HiltViewModel
class BarrioMapViewModel @Inject constructor(
    private val pool: PoolClient,
    private val deployments: DeploymentsV2Source,
    private val savedMerchants: MerchantCache,
) : ViewModel() {

    private val _state = MutableStateFlow(BarrioMapUiState())
    val state: StateFlow<BarrioMapUiState> = _state.asStateFlow()

    private var loadJob: Job? = null

    init {
        reload()
    }

    /** Deja a la vista los comercios de [territoryId] y lleva allí la cámara; `null`, los de todos, sin moverla. */
    fun selectTerritory(territoryId: String?) = _state.update { state ->
        val chosen = state.copy(selectedTerritoryId = territoryId)
        if (territoryId == null) chosen else chosen.aimedAt(territoryId, chosen = true)
    }

    fun reload() {
        loadJob?.cancel()
        _state.update { it.copy(loading = true, listError = null) }
        loadJob = viewModelScope.launch {
            when (val read = readTerritories(deployments, pool)) {
                TerritoryList.NoDeployment -> _state.update { it.copy(loading = false, noDeployment = true) }
                // Los comercios que ya se leyeron siguen en el mapa.
                is TerritoryList.Failed -> _state.update { it.copy(loading = false, listError = read.code) }
                is TerritoryList.Ready -> {
                    // Lecturas independientes: en paralelo para no sumar latencias.
                    val listings = coroutineScope {
                        read.territories.map { async { it.id to pool.listMerchants(it.id, savedMerchants) } }.awaitAll().toMap()
                    }
                    _state.update { it.loaded(read.territories, listings) }
                }
            }
        }
    }

    private fun BarrioMapUiState.loaded(
        territories: List<TerritoryChoice>,
        listings: Map<String, RaizResult<MerchantListing>>,
    ): BarrioMapUiState {
        val next = copy(
            loading = false,
            territories = territories,
            listings = listings,
            selectedTerritoryId = selectedTerritoryId?.takeIf { it in listings },
        )
        return when {
            next.selectedTerritoryId != null -> next.aimedAt(next.selectedTerritoryId, chosen = true)
            camera == null -> territories.filter { next.cellsOf(it.id).isNotEmpty() }.defaultTerritory()?.let { next.aimedAt(it.id, chosen = false) } ?: next
            else -> next
        }
    }

    /** Apunta la cámara a los comercios de [territoryId]; si no hay ninguno que enseñar, se queda donde está. */
    private fun BarrioMapUiState.aimedAt(territoryId: String, chosen: Boolean): BarrioMapUiState {
        val cells = cellsOf(territoryId)
        return if (cells.isEmpty()) this else copy(camera = CameraTarget(cells, chosen, request = (camera?.request ?: 0) + 1))
    }

    private fun BarrioMapUiState.cellsOf(territoryId: String): List<GeoPointE3> =
        listings[territoryId]?.getOrNull()?.merchants.orEmpty().map { it.location }.distinct()
}

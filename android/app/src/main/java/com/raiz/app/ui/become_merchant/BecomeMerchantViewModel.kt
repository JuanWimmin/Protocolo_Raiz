package com.raiz.app.ui.become_merchant

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.raiz.app.R
import com.raiz.app.data.chain.DeploymentsV2Source
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.defaultTerritory
import com.raiz.app.data.consent.ConsentBlock
import com.raiz.app.data.consent.ConsentMarkdown
import com.raiz.app.data.consent.MerchantConsent
import com.raiz.app.data.consent.MerchantConsentSource
import com.raiz.app.data.model.MerchantCategory
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.model.v2.GeoCell
import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.data.relayer.RelayerClient
import com.raiz.app.data.stellar.RoleResolver
import com.raiz.app.data.stellar.WalletManager
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.toUiText
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Los pasos del registro: el consentimiento primero, luego los datos y por último la ubicación. */
enum class OnboardingStep { CONSENT, INFO, LOCATION }

/** El texto del consentimiento vigente, en el idioma de la app. */
sealed interface ConsentState {
    data object Loading : ConsentState

    /** No se pudo mostrar: sin texto no hay consentimiento que aceptar, y el registro no sigue. */
    data class Failed(val error: UiText) : ConsentState

    data class Ready(val consent: MerchantConsent, val blocks: List<ConsentBlock>) : ConsentState
}

/** Un territorio de v2 que se puede elegir: su id (hex de 64) y su nombre en cadena. */
data class TerritoryOption(val id: String, val name: String)

/** Los territorios del Pool de v2 (`list_territories` y `get_territory`). */
sealed interface TerritoriesState {
    data object Loading : TerritoriesState

    /** La app no trae el despliegue de v2: la pantalla lo dice y no deja registrar. */
    data object NoDeployment : TerritoriesState

    data class Failed(val error: UiText) : TerritoriesState

    data class Ready(val options: List<TerritoryOption>) : TerritoriesState
}

/**
 * El registro en curso. Nada de esto se guarda fuera del ViewModel: la aceptación del
 * consentimiento, el nombre y la celda se pierden al salir de la pantalla.
 */
data class BecomeMerchantUiState(
    val step: OnboardingStep = OnboardingStep.CONSENT,
    val consent: ConsentState = ConsentState.Loading,
    /** La aceptación del consentimiento de [consent]. Solo se puede dar con el texto a la vista. */
    val consentAccepted: Boolean = false,
    /** El campo del nombre, ya saneado ([MerchantName.sanitizeInput]). */
    val name: String = "",
    val category: MerchantCategory = MerchantCategory.CAFE,
    val territories: TerritoriesState = TerritoriesState.Loading,
    val territoryId: String? = null,
    /**
     * La celda elegida, ya redondeada a la milésima de grado ([GeoCell]). La posición tocada o
     * encontrada sin redondear no se guarda.
     */
    val cell: GeoPointE3? = null,
    val addressQuery: String = "",
    val geocodingLoading: Boolean = false,
    val submitting: Boolean = false,
    val success: Boolean = false,
    /** Lo que se muestra cuando algo falla: un texto propio, nunca el mensaje del servidor. */
    val error: UiText? = null,
    /** false si falta `raiz.relayer.url` en local.properties. */
    val relayerConfigured: Boolean = true,
    /** Hash de la transacción de registro, solo tras el éxito (null si ya estaba registrado). */
    val txHash: String? = null,
    /**
     * `idempotency-key` del intento en curso (H1). Se genera al enviar, se conserva en los
     * reintentos con el mismo cuerpo (el relayer devuelve el mismo resultado en vez de firmar dos
     * veces) y se descarta con el éxito o cuando cambia el cuerpo ([attemptFingerprint]).
     */
    val attemptKey: String? = null,
    /** Huella del cuerpo enviado con [attemptKey]; si cambia, el próximo envío estrena llave. */
    val attemptFingerprint: String? = null,
    /** Nota bajo el éxito: "ya estaba registrado" (409 MERCHANT_EXISTS, H3). */
    val successNote: UiText? = null,
) {
    /** El nombre vacío vale; si no, de 2 a 40 caracteres contados como el contrato. */
    val nameValid: Boolean get() = MerchantName.isValid(name)

    /** De los datos a la ubicación: consentimiento aceptado, nombre válido y un territorio de v2. */
    val canGoNext: Boolean
        get() = consentAccepted && nameValid && territories is TerritoriesState.Ready && territoryId != null

    /** El botón final: todo lo anterior, la celda y nada en curso. */
    val canSubmit: Boolean
        get() = consent is ConsentState.Ready && canGoNext && cell != null && !submitting && !success && relayerConfigured
}

/**
 * El registro de comercio contra v2 (plan 9.4, "Registro de comercio").
 *
 * - **El consentimiento va primero** y no se salta: sin el texto a la vista no se puede aceptar, y
 *   sin aceptarlo no se avanza ni se envía nada. El hash que se manda es el del manifiesto que se
 *   mostró ([MerchantConsent.manifestSha256]).
 * - **Los territorios** salen del Pool de v2. Sin despliegue de v2 la pantalla lo dice y no deja
 *   registrar.
 * - **La ubicación** se redondea a la celda en el momento de elegirla ([GeoCell]); la posición sin
 *   redondear no se guarda ni se envía.
 * - **El envío** va al relayer con el cuerpo de R3 ([RelayerClient.registerMerchant]). Un nombre
 *   vacío no va en el cuerpo. Los errores llegan como códigos con texto propio.
 * - **Los registros** (Logcat) no llevan el nombre, la celda ni la búsqueda.
 */
@HiltViewModel
class BecomeMerchantViewModel internal constructor(
    private val accountId: () -> String?,
    private val onRegistered: () -> Unit,
    private val relayerClient: RelayerClient,
    private val poolClient: PoolClient,
    private val deployments: DeploymentsV2Source,
    private val consentSource: MerchantConsentSource,
    private val addressSearch: AddressSearch,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {

    @Inject
    constructor(
        walletManager: WalletManager,
        roleResolver: RoleResolver,
        relayerClient: RelayerClient,
        poolClient: PoolClient,
        deployments: DeploymentsV2Source,
        consentSource: MerchantConsentSource,
        addressSearch: MapboxAddressSearch,
    ) : this(
        accountId = { walletManager.currentAccountId() },
        // Que RoleResolver vuelva a mirar el rol de la cuenta.
        onRegistered = { roleResolver.invalidate() },
        relayerClient = relayerClient,
        poolClient = poolClient,
        deployments = deployments,
        consentSource = consentSource,
        addressSearch = addressSearch,
    )

    private val _state = MutableStateFlow(BecomeMerchantUiState(relayerConfigured = relayerClient.isConfigured()))
    val state: StateFlow<BecomeMerchantUiState> = _state.asStateFlow()

    private var consentLanguage: String? = null
    private var consentJob: Job? = null
    private var territoriesJob: Job? = null

    init {
        loadTerritories()
    }

    // ── Paso 1: consentimiento ──────────────────────────────────────────────────────────────

    /**
     * Carga el texto en el idioma de la app. Si cambia el idioma, la aceptación sigue en pie solo si
     * el texto nuevo es de la misma versión (el mismo hash); si no, se vuelve al consentimiento.
     */
    fun onConsentLanguage(language: String) {
        if (language == consentLanguage) return
        consentLanguage = language
        consentJob?.cancel()
        consentJob = viewModelScope.launch {
            val result = withContext(ioDispatcher) { consentSource.load(language) }
            _state.update { current ->
                when (result) {
                    is RaizResult.Success -> {
                        val shown = (current.consent as? ConsentState.Ready)?.consent?.manifestSha256
                        val accepted = current.consentAccepted && shown == result.data.manifestSha256
                        current.copy(
                            consent = ConsentState.Ready(result.data, ConsentMarkdown.parse(result.data.text)),
                            consentAccepted = accepted,
                            step = if (accepted) current.step else OnboardingStep.CONSENT,
                        )
                    }
                    is RaizResult.Error -> {
                        Log.w(TAG, "Registro de comercio: sin texto del consentimiento (${result.code})")
                        current.copy(
                            consent = ConsentState.Failed(UiText.Resource(R.string.become_merchant_consent_failed)),
                            consentAccepted = false,
                            step = OnboardingStep.CONSENT,
                        )
                    }
                }
            }
        }
    }

    /** Marca o desmarca la aceptación. Sin el texto a la vista no hay nada que aceptar. */
    fun setConsentAccepted(accepted: Boolean) = _state.update {
        if (it.consent is ConsentState.Ready) it.copy(consentAccepted = accepted) else it
    }

    fun goToInfoStep() = _state.update {
        if (it.consent is ConsentState.Ready && it.consentAccepted) it.copy(step = OnboardingStep.INFO, error = null) else it
    }

    fun backToConsentStep() = _state.update { it.copy(step = OnboardingStep.CONSENT, error = null) }

    // ── Paso 2: datos del negocio ───────────────────────────────────────────────────────────

    fun updateName(value: String) = _state.update { it.copy(name = MerchantName.sanitizeInput(value), error = null) }

    fun selectCategory(category: MerchantCategory) = _state.update { it.copy(category = category) }

    /** Elige un territorio de la lista de v2; uno que no está en ella no se elige. */
    fun selectTerritory(territoryId: String) = _state.update { current ->
        val options = (current.territories as? TerritoriesState.Ready)?.options.orEmpty()
        if (options.any { it.id == territoryId }) current.copy(territoryId = territoryId, error = null) else current
    }

    fun retryTerritories() {
        if (_state.value.territories !is TerritoriesState.Loading) loadTerritories()
    }

    fun goToLocationStep() = _state.update {
        if (it.canGoNext) it.copy(step = OnboardingStep.LOCATION, error = null) else it
    }

    fun backToInfoStep() = _state.update { it.copy(step = OnboardingStep.INFO, error = null) }

    /**
     * Los territorios del Pool de v2, todos o ninguno: si uno no se puede leer, no se enseña una
     * lista a medias. Se conserva el elegido si sigue en la lista; si no, queda el de por defecto.
     */
    private fun loadTerritories() {
        territoriesJob?.cancel()
        _state.update { it.copy(territories = TerritoriesState.Loading) }
        territoriesJob = viewModelScope.launch {
            val loaded = withContext(ioDispatcher) { readTerritories() }
            _state.update { current ->
                if (loaded is TerritoriesState.Ready) {
                    val kept = current.territoryId?.takeIf { id -> loaded.options.any { it.id == id } }
                    current.copy(territories = loaded, territoryId = kept ?: loaded.options.defaultTerritory()?.id)
                } else {
                    current.copy(territories = loaded, territoryId = null)
                }
            }
        }
    }

    private suspend fun readTerritories(): TerritoriesState {
        val deployment = deployments.load()
        if (deployment is RaizResult.Error) {
            Log.w(TAG, "Registro de comercio: despliegue v2 no disponible (${deployment.code})")
            return if (deployment.code == RaizErrorCode.NOT_FOUND) {
                TerritoriesState.NoDeployment
            } else {
                TerritoriesState.Failed(deployment.code.toUiText())
            }
        }
        val ids = when (val listed = poolClient.listTerritories()) {
            is RaizResult.Success -> listed.data
            is RaizResult.Error -> return territoriesFailed(listed.code)
        }
        val options = ids.map { id ->
            when (val territory = poolClient.getTerritory(id)) {
                is RaizResult.Success -> TerritoryOption(territory.data.id, territory.data.name)
                is RaizResult.Error -> return territoriesFailed(territory.code)
            }
        }
        return TerritoriesState.Ready(options)
    }

    private fun territoriesFailed(code: RaizErrorCode): TerritoriesState {
        Log.w(TAG, "Registro de comercio: los territorios no se pudieron leer ($code)")
        return TerritoriesState.Failed(code.toUiText())
    }

    // ── Paso 3: ubicación ───────────────────────────────────────────────────────────────────

    /**
     * El punto tocado en el mapa: se queda su celda y el punto se descarta aquí mismo.
     *
     * Con [atOpeningView] (la cámara sigue donde abrió el mapa, [OpeningView]) el toque no elige nada:
     * quien toca sin haber movido el mapa casi nunca tiene el negocio ahí, y el error le dice que lo
     * mueva o que busque la dirección.
     */
    fun onMapTapped(latitude: Double, longitude: Double, atOpeningView: Boolean) {
        if (atOpeningView) {
            _state.update { it.copy(error = UiText.Resource(R.string.become_merchant_location_move_map_first)) }
            return
        }
        val cell = GeoCell.fromDegrees(latitude, longitude) ?: return
        _state.update { it.copy(cell = cell, error = null) }
    }

    fun onAddressQueryChanged(query: String) = _state.update { it.copy(addressQuery = query, error = null) }

    /**
     * Busca la dirección escrita (el texto va a Mapbox, como dice el consentimiento). De la posición
     * encontrada se queda la celda; un fallo deja la celda que hubiera.
     */
    fun searchAddress() {
        val current = _state.value
        val query = current.addressQuery.trim()
        if (query.isEmpty() || current.geocodingLoading) return
        _state.update { it.copy(geocodingLoading = true, error = null) }
        viewModelScope.launch {
            val found = addressSearch.search(query)
            val cell = (found as? AddressSearchResult.Found)?.let { GeoCell.fromDegrees(it.latitude, it.longitude) }
            val error = when (found) {
                is AddressSearchResult.Found -> if (cell == null) UiText.Resource(R.string.become_merchant_location_address_not_found) else null
                AddressSearchResult.NotFound -> UiText.Resource(R.string.become_merchant_location_address_not_found)
                is AddressSearchResult.HttpError -> UiText.Resource(R.string.become_merchant_location_geocoding_failed, listOf(found.status))
                AddressSearchResult.NetworkError -> UiText.Resource(R.string.become_merchant_location_geocoding_network_error)
            }
            _state.update { it.copy(geocodingLoading = false, cell = cell ?: it.cell, error = error) }
        }
    }

    // ── Envío ───────────────────────────────────────────────────────────────────────────────

    fun submit() {
        val s = _state.value
        if (!s.canSubmit) return
        val consent = (s.consent as? ConsentState.Ready)?.consent ?: return
        val territoryId = s.territoryId ?: return
        val cell = s.cell ?: return
        _state.update { it.copy(submitting = true, error = null) }
        viewModelScope.launch {
            val account = accountId()
            if (account == null) {
                _state.update { it.copy(submitting = false, error = UiText.Resource(R.string.become_merchant_location_no_wallet)) }
                return@launch
            }
            val requestName = MerchantName.toRequestName(s.name)

            // H1: la idempotency-key es por intento. Con el mismo cuerpo que el último intento
            // fallido se reutiliza (el relayer devuelve el resultado que guardó, también un
            // TX_TIMEOUT); con otro cuerpo, llave nueva (la misma daría 422 IDEMPOTENCY_MISMATCH).
            val fingerprint = listOf(
                account, requestName.orEmpty(), territoryId, s.category.symbol, cell.latE3, cell.lngE3, consent.manifestSha256,
            ).joinToString("|")
            val attemptKey = s.attemptKey?.takeIf { s.attemptFingerprint == fingerprint } ?: RelayerClient.newIdempotencyKey()
            _state.update { it.copy(attemptKey = attemptKey, attemptFingerprint = fingerprint) }

            // El registro no lleva el nombre, la celda ni la dirección de la cuenta.
            Log.i(TAG, "Registro de comercio: intento=${attemptKey.take(8)} territorio=${territoryId.take(8)} consentimiento=v${consent.version}")

            val result = relayerClient.registerMerchant(
                address = account,
                territoryId = territoryId,
                name = requestName,
                category = s.category.symbol,
                location = cell,
                consent = consent.manifestSha256,
                idempotencyKey = attemptKey,
            )
            when (result) {
                is RaizResult.Success -> {
                    // H3: Success(null) es el 409 MERCHANT_EXISTS, éxito sin transacción nueva.
                    val alreadyRegistered = result.data == null
                    if (alreadyRegistered) {
                        Log.i(TAG, "Registro de comercio: ya estaba registrado (MERCHANT_EXISTS)")
                    } else {
                        Log.i(TAG, "Registro de comercio: hecho, tx=${result.data}")
                    }
                    onRegistered()
                    _state.update {
                        it.copy(
                            submitting = false,
                            success = true,
                            txHash = result.data,
                            successNote = if (alreadyRegistered) UiText.Resource(R.string.become_merchant_success_already_registered) else null,
                            attemptKey = null,
                            attemptFingerprint = null,
                        )
                    }
                }
                // Se conserva attemptKey: volver a pulsar sin tocar el formulario reutiliza la llave.
                // En pantalla, el texto del código; el mensaje del relayer no se muestra ni se registra.
                is RaizResult.Error -> {
                    Log.w(TAG, "Registro de comercio: falló con ${result.code}, intento=${attemptKey.take(8)}")
                    _state.update { it.copy(submitting = false, error = result.code.toUiText()) }
                }
            }
        }
    }

    private companion object {
        const val TAG = "RAIZ"
    }
}

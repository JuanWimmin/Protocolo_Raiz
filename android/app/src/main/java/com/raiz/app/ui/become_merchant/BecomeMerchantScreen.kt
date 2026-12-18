package com.raiz.app.ui.become_merchant

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.extension.compose.MapEffect
import com.mapbox.maps.extension.compose.MapboxMap
import com.mapbox.maps.extension.compose.animation.viewport.rememberMapViewportState
import com.mapbox.maps.extension.compose.annotation.generated.PolygonAnnotation
import com.mapbox.maps.plugin.gestures.gestures
import com.raiz.app.R
import com.raiz.app.data.consent.ConsentBlock
import com.raiz.app.data.model.MerchantCategory
import com.raiz.app.data.model.v2.GeoCell
import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.textRes
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizPurple
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow
import com.raiz.app.ui.util.StellarExpert
import com.raiz.app.ui.util.busyLabel
import java.text.NumberFormat

/**
 * Pantalla "Soy comerciante": el registro de comercio contra v2, en tres pasos.
 *
 *   Paso 1 (CONSENT):  el texto del consentimiento vigente, en el idioma de la app. Sin aceptarlo no
 *                      se avanza ni se envía nada; la aceptación vive solo en el registro en curso.
 *   Paso 2 (INFO):     nombre (opcional y público), categoría y territorio de v2.
 *   Paso 3 (LOCATION): la ubicación, tocando el mapa o buscando una dirección. El ViewModel la
 *                      redondea a la milésima de grado al elegirla (`GeoCell`) y el mapa dibuja la
 *                      celda que se envía, no el punto. Un toque sin haber movido el mapa desde donde
 *                      abre (`OpeningView`) no elige nada.
 */
@Composable
fun BecomeMerchantScreen(
    onBack: () -> Unit,
    onSuccess: () -> Unit,
    viewModel: BecomeMerchantViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()

    // El texto del consentimiento va en el idioma en que la app muestra sus textos: el recurso dice
    // cuál es (en un idioma sin traducción, el inglés de values/).
    val consentLanguage = stringResource(R.string.become_merchant_consent_language)
    LaunchedEffect(consentLanguage) { viewModel.onConsentLanguage(consentLanguage) }

    // El botón Atrás del sistema retrocede un paso en lugar de cerrar la pantalla (se conservan los
    // datos); desde el consentimiento, sale.
    BackHandler(enabled = !state.success && state.step != OnboardingStep.CONSENT) {
        if (state.step == OnboardingStep.LOCATION) viewModel.backToInfoStep() else viewModel.backToConsentStep()
    }
    // Ya registrado, salir con Atrás es lo mismo que con el botón: la app guarda que es un comercio.
    BackHandler(enabled = state.success, onBack = onSuccess)

    BecomeMerchantContent(
        state = state,
        onBack = onBack,
        onDone = onSuccess,
        onAcceptConsent = viewModel::setConsentAccepted,
        onGoToInfo = viewModel::goToInfoStep,
        onBackToConsent = viewModel::backToConsentStep,
        onUpdateName = viewModel::updateName,
        onSelectCategory = viewModel::selectCategory,
        onSelectTerritory = viewModel::selectTerritory,
        onRetryTerritories = viewModel::retryTerritories,
        onGoToLocation = viewModel::goToLocationStep,
        onBackToInfo = viewModel::backToInfoStep,
        onAddressQueryChanged = viewModel::onAddressQueryChanged,
        onSearchAddress = viewModel::searchAddress,
        onSubmit = viewModel::submit,
        map = { cell -> LocationMap(cell = cell, onMapTapped = viewModel::onMapTapped) },
    )
}

/**
 * La pantalla sin ViewModel: lo que muestra sale de [state]. El mapa del paso 3 llega en [map], con la celda
 * elegida: es una vista nativa de Mapbox, que un test en la JVM no puede montar.
 */
@Composable
internal fun BecomeMerchantContent(
    state: BecomeMerchantUiState,
    onBack: () -> Unit,
    onDone: () -> Unit,
    onAcceptConsent: (Boolean) -> Unit,
    onGoToInfo: () -> Unit,
    onBackToConsent: () -> Unit,
    onUpdateName: (String) -> Unit,
    onSelectCategory: (MerchantCategory) -> Unit,
    onSelectTerritory: (String) -> Unit,
    onRetryTerritories: () -> Unit,
    onGoToLocation: () -> Unit,
    onBackToInfo: () -> Unit,
    onAddressQueryChanged: (String) -> Unit,
    onSearchAddress: () -> Unit,
    onSubmit: () -> Unit,
    map: @Composable (cell: GeoPointE3?) -> Unit,
) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        when {
            state.success -> SuccessContent(
                padding = padding,
                onDone = onDone,
                txHash = state.txHash,
                note = state.successNote,
            )
            state.step == OnboardingStep.CONSENT -> StepConsent(
                state = state,
                padding = padding,
                onBack = onBack,
                onAccept = onAcceptConsent,
                onNext = onGoToInfo,
            )
            state.step == OnboardingStep.INFO -> StepInfo(
                state = state,
                padding = padding,
                onBack = onBackToConsent,
                onUpdateName = onUpdateName,
                onSelectCategory = onSelectCategory,
                onSelectTerritory = onSelectTerritory,
                onRetryTerritories = onRetryTerritories,
                onNext = onGoToLocation,
            )
            else -> StepLocation(
                state = state,
                padding = padding,
                onBack = onBackToInfo,
                onAddressQueryChanged = onAddressQueryChanged,
                onSearchAddress = onSearchAddress,
                onSubmit = onSubmit,
                map = map,
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Paso 1: Consentimiento
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun StepConsent(
    state: BecomeMerchantUiState,
    padding: PaddingValues,
    onBack: () -> Unit,
    onAccept: (Boolean) -> Unit,
    onNext: () -> Unit,
) {
    val consent = state.consent
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Header(onBack = onBack)

        Text(
            stringResource(R.string.become_merchant_consent_step),
            style = MaterialTheme.typography.labelMedium,
            color = RaizGreen,
        )

        Text(
            text = stringResource(R.string.become_merchant_consent_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )

        // El texto, con scroll propio: el botón de aceptar queda siempre a la vista.
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(RaizBlack.copy(alpha = 0.04f))
                .verticalScroll(rememberScrollState())
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (consent) {
                ConsentState.Loading -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CircularProgressIndicator(color = RaizGreen, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                    Text(
                        stringResource(R.string.become_merchant_consent_loading),
                        style = MaterialTheme.typography.bodySmall,
                        color = RaizBlack.copy(alpha = 0.7f),
                    )
                }
                is ConsentState.Failed -> Text(
                    consent.error.resolve(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ErrorRed,
                )
                is ConsentState.Ready -> consent.blocks.forEach { block -> ConsentBlockText(block) }
            }
        }

        // Aceptar: la casilla y su texto son un solo control, la fila entera. La casilla sola no diría qué se acepta.
        val ready = consent is ConsentState.Ready
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(
                    value = state.consentAccepted,
                    enabled = ready,
                    role = Role.Checkbox,
                    onValueChange = onAccept,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = state.consentAccepted,
                onCheckedChange = null,
                // Sin acción propia, la casilla perdería su tamaño de siempre.
                modifier = Modifier.minimumInteractiveComponentSize(),
                enabled = ready,
                colors = CheckboxDefaults.colors(checkedColor = RaizGreen),
            )
            Text(
                stringResource(R.string.become_merchant_consent_accept),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack,
            )
        }

        Button(
            onClick = onNext,
            enabled = ready && state.consentAccepted,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            colors = greenButtonColors(),
            shape = RoundedCornerShape(14.dp),
        ) {
            Text(stringResource(R.string.become_merchant_consent_next), style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Un bloque del texto del consentimiento: título, sección, párrafo o elemento de lista. */
@Composable
private fun ConsentBlockText(block: ConsentBlock) {
    when (block) {
        is ConsentBlock.Title -> Text(
            block.text,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
            color = RaizBlack,
        )
        is ConsentBlock.Heading -> Text(
            block.text,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            color = RaizBlack,
            modifier = Modifier.padding(top = 6.dp),
        )
        is ConsentBlock.Paragraph -> Text(
            block.text,
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.85f),
        )
        is ConsentBlock.Bullet -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .size(5.dp)
                    .clip(CircleShape)
                    .background(RaizGreen),
            )
            Text(
                block.text,
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.85f),
            )
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Paso 2: Datos del negocio
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun StepInfo(
    state: BecomeMerchantUiState,
    padding: PaddingValues,
    onBack: () -> Unit,
    onUpdateName: (String) -> Unit,
    onSelectCategory: (MerchantCategory) -> Unit,
    onSelectTerritory: (String) -> Unit,
    onRetryTerritories: () -> Unit,
    onNext: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Header(onBack = onBack)

        Text(
            stringResource(R.string.become_merchant_info_step),
            style = MaterialTheme.typography.labelMedium,
            color = RaizGreen,
        )

        Text(
            text = stringResource(R.string.become_merchant_info_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )

        // ── Nombre: opcional y público ─────────────────────────────────
        OutlinedTextField(
            value = state.name,
            onValueChange = onUpdateName,
            label = { Text(stringResource(R.string.become_merchant_info_name_label)) },
            placeholder = { Text(stringResource(R.string.become_merchant_info_name_placeholder)) },
            supportingText = {
                Text(
                    stringResource(
                        if (state.nameValid) R.string.become_merchant_info_name_public else R.string.become_merchant_info_name_invalid,
                    ),
                )
            },
            isError = !state.nameValid,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Words,
            ),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = RaizGreen,
                cursorColor = RaizGreen,
                focusedLabelColor = RaizGreen,
            ),
        )

        // ── Categoría ──────────────────────────────────────────────────
        Text(
            stringResource(R.string.become_merchant_info_category_label),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(MerchantCategory.entries.toList()) { c ->
                ChipChoice(
                    label = stringResource(c.textRes()),
                    selected = state.category == c,
                    onClick = { onSelectCategory(c) },
                )
            }
        }

        // ── Territorio: los de v2 ──────────────────────────────────────
        Text(
            stringResource(R.string.become_merchant_info_territory_label),
            style = MaterialTheme.typography.labelLarge,
            color = RaizBlack,
        )
        when (val territories = state.territories) {
            TerritoriesState.Loading -> Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(color = RaizGreen, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                Text(
                    stringResource(R.string.become_merchant_info_territories_loading),
                    style = MaterialTheme.typography.bodySmall,
                    color = RaizBlack.copy(alpha = 0.7f),
                )
            }
            TerritoriesState.NoDeployment -> Notice(stringResource(R.string.become_merchant_info_no_deployment))
            is TerritoriesState.Failed -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Notice(stringResource(R.string.become_merchant_info_territories_failed, territories.error.resolve()))
                TextButton(onClick = onRetryTerritories) {
                    Text(stringResource(R.string.become_merchant_form_retry), color = RaizGreen)
                }
            }
            is TerritoriesState.Ready -> if (territories.options.isEmpty()) {
                Notice(stringResource(R.string.become_merchant_info_territories_empty))
            } else {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(territories.options) { option ->
                        ChipChoice(
                            label = option.name,
                            selected = state.territoryId == option.id,
                            onClick = { onSelectTerritory(option.id) },
                        )
                    }
                }
            }
        }

        state.error?.let { error ->
            Text(
                text = error.resolve(),
                style = MaterialTheme.typography.bodyMedium,
                color = ErrorRed,
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        DemoNote()

        // Avanza al paso de ubicación: aún no se envía nada.
        Button(
            onClick = onNext,
            enabled = state.canGoNext,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            colors = greenButtonColors(),
            shape = RoundedCornerShape(14.dp),
        ) {
            Icon(Icons.Outlined.LocationOn, contentDescription = null)
            Spacer(modifier = Modifier.size(8.dp))
            Text(stringResource(R.string.become_merchant_info_next), style = MaterialTheme.typography.labelLarge)
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Paso 3: Ubicación del negocio
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun StepLocation(
    state: BecomeMerchantUiState,
    padding: PaddingValues,
    onBack: () -> Unit,
    onAddressQueryChanged: (String) -> Unit,
    onSearchAddress: () -> Unit,
    onSubmit: () -> Unit,
    map: @Composable (cell: GeoPointE3?) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val cell = state.cell

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Header(onBack = onBack)

        Text(
            stringResource(R.string.become_merchant_location_step),
            style = MaterialTheme.typography.labelMedium,
            color = RaizGreen,
        )

        Text(
            text = stringResource(R.string.become_merchant_location_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )

        // ── Búsqueda por dirección (el texto va a Mapbox) ──────────────
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = state.addressQuery,
                onValueChange = onAddressQueryChanged,
                label = { Text(stringResource(R.string.become_merchant_location_address_label)) },
                placeholder = { Text(stringResource(R.string.become_merchant_location_address_placeholder)) },
                singleLine = true,
                modifier = Modifier.weight(1f),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        focusManager.clearFocus()
                        onSearchAddress()
                    },
                ),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = RaizGreen,
                    cursorColor = RaizGreen,
                    focusedLabelColor = RaizGreen,
                ),
            )
            Button(
                onClick = {
                    focusManager.clearFocus()
                    onSearchAddress()
                },
                enabled = state.addressQuery.isNotBlank() && !state.geocodingLoading,
                modifier = Modifier.busyLabel(state.geocodingLoading, stringResource(R.string.become_merchant_location_search)),
                colors = ButtonDefaults.buttonColors(
                    containerColor = RaizGreen,
                    contentColor = RaizWhite,
                    disabledContainerColor = RaizGreen.copy(alpha = 0.35f),
                    disabledContentColor = RaizWhite.copy(alpha = 0.6f),
                ),
                shape = RoundedCornerShape(12.dp),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 14.dp),
            ) {
                if (state.geocodingLoading) {
                    CircularProgressIndicator(
                        color = RaizWhite,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                } else {
                    Icon(Icons.Outlined.Search, contentDescription = stringResource(R.string.become_merchant_location_search))
                }
            }
        }

        // ── Mapa: se toca para elegir; se dibuja la celda ──────────────
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(260.dp)
                .clip(RoundedCornerShape(16.dp)),
        ) {
            map(cell)

            // Aviso flotante mientras no hay celda elegida.
            if (cell == null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 12.dp)
                        .clip(RoundedCornerShape(20.dp))
                        .background(RaizBlack.copy(alpha = 0.65f))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(
                        stringResource(R.string.become_merchant_location_map_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = RaizWhite,
                    )
                }
            }
        }

        // ── La celda elegida, con tres decimales, y que será pública ────
        if (cell != null) {
            val locale = LocalConfiguration.current.locales[0]
            val degrees = remember(locale) {
                NumberFormat.getNumberInstance(locale).apply {
                    minimumFractionDigits = 3
                    maximumFractionDigits = 3
                    isGroupingUsed = false
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    Icons.Outlined.LocationOn,
                    contentDescription = stringResource(R.string.become_merchant_location_pinned),
                    tint = RaizGreen,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(
                        R.string.become_merchant_location_cell,
                        degrees.format(cell.latitude),
                        degrees.format(cell.longitude),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = RaizGreen,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                stringResource(R.string.become_merchant_location_cell_notice),
                style = MaterialTheme.typography.bodySmall,
                color = RaizBlack.copy(alpha = 0.7f),
            )
        }

        state.error?.let { error ->
            Text(
                text = error.resolve(),
                style = MaterialTheme.typography.bodyMedium,
                color = ErrorRed,
            )
        }

        // ── Relayer no configurado (local.properties incompleto) ───────
        if (!state.relayerConfigured) {
            Notice(stringResource(R.string.become_merchant_location_relayer_missing))
        }

        // ── Enviando al relayer ────────────────────────────────────────
        if (state.submitting) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CircularProgressIndicator(
                    color = RaizGreen,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    stringResource(R.string.become_merchant_location_verifying),
                    style = MaterialTheme.typography.bodySmall,
                    color = RaizBlack.copy(alpha = 0.7f),
                )
            }
        }

        Spacer(modifier = Modifier.weight(1f))

        DemoNote()

        Button(
            onClick = onSubmit,
            enabled = state.canSubmit,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .busyLabel(state.submitting, stringResource(R.string.become_merchant_location_submit)),
            colors = greenButtonColors(),
            shape = RoundedCornerShape(14.dp),
        ) {
            if (state.submitting) {
                CircularProgressIndicator(color = RaizWhite, strokeWidth = 2.dp)
            } else {
                Icon(Icons.Outlined.Storefront, contentDescription = null)
                Spacer(modifier = Modifier.size(8.dp))
                Text(stringResource(R.string.become_merchant_location_submit), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

/** El mapa del paso 3: se toca para elegir y dibuja la celda elegida ([cell]). */
@Composable
private fun LocationMap(
    cell: GeoPointE3?,
    onMapTapped: (latitude: Double, longitude: Double, atOpeningView: Boolean) -> Unit,
) {
    // El mapa abre en la celda elegida o, si aún no hay, donde dice OpeningView.
    val viewportState = rememberMapViewportState {
        setCameraOptions {
            center(cell?.let(::cellCenter) ?: Point.fromLngLat(OpeningView.LONGITUDE, OpeningView.LATITUDE))
            zoom(OpeningView.ZOOM)
            pitch(0.0)
            bearing(0.0)
        }
    }

    MapboxMap(
        modifier = Modifier.fillMaxSize(),
        mapViewportState = viewportState,
    ) {
        // El listener de tap se registra una vez. El punto tocado pasa al ViewModel, que lo
        // redondea a la celda en el acto y no lo guarda. Con él va si la cámara sigue donde abrió
        // el mapa: entonces el ViewModel no acepta el toque.
        MapEffect(Unit) { mapView ->
            mapView.gestures.addOnMapClickListener { tappedPoint ->
                val camera = mapView.mapboxMap.cameraState
                val atOpeningView = OpeningView.isAt(camera.center.latitude(), camera.center.longitude(), camera.zoom)
                onMapTapped(tappedPoint.latitude(), tappedPoint.longitude(), atOpeningView)
                true // consume el evento: evita acciones secundarias del SDK
            }
        }

        // Centra el mapa en la celda cada vez que cambia (tap o búsqueda).
        MapEffect(cell) { mapView ->
            val chosen = cell ?: return@MapEffect
            mapView.mapboxMap.setCamera(
                CameraOptions.Builder()
                    .center(cellCenter(chosen))
                    .zoom(17.0)
                    .build(),
            )
        }

        // La celda que se envía: un cuadrado de una milésima de grado de lado.
        if (cell != null) {
            PolygonAnnotation(listOf(cellRing(cell))) {
                fillColor = RaizGreen
                fillOpacity = 0.25
                fillOutlineColor = RaizGreen
            }
        }
    }
}

/** El centro de la celda, para la cámara. */
private fun cellCenter(cell: GeoPointE3): Point = Point.fromLngLat(cell.longitude.toDouble(), cell.latitude.toDouble())

/** El contorno de la celda como anillo cerrado de Mapbox (longitud, latitud). */
private fun cellRing(cell: GeoPointE3): List<Point> = GeoCell.corners(cell).map { Point.fromLngLat(it.longitude, it.latitude) }

// ─────────────────────────────────────────────────────────────────────────────
// Componentes reutilizables
// ─────────────────────────────────────────────────────────────────────────────

/** Rojo de los mensajes de error, el de antes de C4. */
private val ErrorRed = Color(0xFFB00020)


@Composable
private fun Header(onBack: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) {
            Icon(Icons.Outlined.ArrowBack, contentDescription = stringResource(R.string.common_back), tint = RaizBlack)
        }
        Text(
            stringResource(R.string.become_merchant_form_title),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = RaizBlack,
        )
    }
}

@Composable
private fun greenButtonColors() = ButtonDefaults.buttonColors(
    containerColor = RaizGreen,
    contentColor = RaizWhite,
    disabledContainerColor = RaizGreen.copy(alpha = 0.4f),
    disabledContentColor = RaizWhite.copy(alpha = 0.7f),
)

/** Aviso de modo demo, en los tres pasos. */
@Composable
private fun DemoNote() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(RaizYellow.copy(alpha = 0.18f))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            stringResource(R.string.become_merchant_form_demo_note),
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 11.sp),
            color = RaizBlack.copy(alpha = 0.7f),
        )
    }
}

/** Un aviso que bloquea el paso (sin despliegue v2, sin territorios, relayer sin URL). */
@Composable
private fun Notice(text: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(ErrorRed.copy(alpha = 0.08f))
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodySmall,
            color = ErrorRed,
        )
    }
}

@Composable
private fun ChipChoice(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    androidx.compose.material3.AssistChip(
        onClick = onClick,
        // Lo elegido se ve por el color; a un lector de pantalla hay que decírselo.
        modifier = Modifier.semantics { this.selected = selected },
        label = {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected) RaizWhite else RaizBlack,
            )
        },
        colors = androidx.compose.material3.AssistChipDefaults.assistChipColors(
            containerColor = if (selected) RaizGreen else RaizBlack.copy(alpha = 0.08f),
        ),
        border = null,
    )
}

/**
 * Pantalla de éxito. [txHash] es null cuando el relayer respondió `409 MERCHANT_EXISTS` (éxito
 * idempotente, H3): entonces [note] explica que el comercio ya estaba registrado y no hay
 * transacción nueva que enlazar.
 */
@Composable
private fun SuccessContent(
    padding: PaddingValues,
    onDone: () -> Unit,
    txHash: String? = null,
    note: UiText? = null,
) {
    val context = LocalContext.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(96.dp)
                .clip(CircleShape)
                .background(RaizGreen.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.Outlined.CheckCircle,
                contentDescription = null,
                tint = RaizGreen,
                modifier = Modifier.size(56.dp),
            )
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            stringResource(R.string.become_merchant_success_title),
            style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
            color = RaizBlack,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            stringResource(R.string.become_merchant_success_message),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
            modifier = Modifier.fillMaxWidth(),
        )
        // Éxito idempotente (ya estaba registrado): nota en vez de enlace a la tx.
        if (note != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = note.resolve(),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizPurple,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        // Hash de la tx del relayer: evidencia en cadena del registro.
        if (txHash != null) {
            Spacer(modifier = Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.become_merchant_success_view_tx),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizGreen,
                modifier = Modifier.clickable { StellarExpert.open(context, StellarExpert.txUrl(txHash)) },
            )
        }
        Spacer(modifier = Modifier.height(32.dp))
        Button(
            onClick = onDone,
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = RaizGreen,
                contentColor = RaizWhite,
            ),
            shape = RoundedCornerShape(14.dp),
        ) {
            Text(stringResource(R.string.become_merchant_success_done), style = MaterialTheme.typography.labelLarge)
        }
    }
}

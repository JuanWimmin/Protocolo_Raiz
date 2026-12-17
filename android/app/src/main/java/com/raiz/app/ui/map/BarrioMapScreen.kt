package com.raiz.app.ui.map

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.QrCodeScanner
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.mapbox.geojson.Point
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.extension.compose.MapEffect
import com.mapbox.maps.extension.compose.MapboxMap
import com.mapbox.maps.extension.compose.animation.viewport.rememberMapViewportState
import com.mapbox.maps.extension.compose.annotation.generated.PolygonAnnotationGroup
import com.mapbox.maps.extension.compose.annotation.generated.PolylineAnnotationGroup
import com.mapbox.maps.plugin.annotation.generated.PolygonAnnotationOptions
import com.mapbox.maps.plugin.annotation.generated.PolylineAnnotationOptions
import com.mapbox.maps.plugin.locationcomponent.createDefault2DPuck
import com.mapbox.maps.plugin.locationcomponent.location
import com.mapbox.maps.plugin.viewport.data.FollowPuckViewportStateOptions
import com.raiz.app.R
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.model.v2.GeoCell
import com.raiz.app.data.model.v2.GeoPointE3
import com.raiz.app.data.model.v2.Merchant
import com.raiz.app.ui.components.RaizBottomNav
import com.raiz.app.ui.components.RaizDestination
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.territory.TerritoryChips
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite

/** El acercamiento máximo al llevar la cámara a un territorio: una celda mide unos 93 dp de lado. */
private const val TERRITORY_MAX_ZOOM = 16.0

/**
 * Cuarta pantalla del spec: mapa de los comercios RAÍZ, los que registra el Pool de v2 (C6).
 *
 * - MapboxMap centrado en Cartagena por defecto (~10.42, -75.55) con zoom 13.
 * - Al entrar se solicita ACCESS_FINE_LOCATION en tiempo de ejecución.
 *   Si el usuario lo concede, se activa el location puck nativo de Mapbox
 *   (sin Play Services) y la cámara se anima a la posición real del
 *   dispositivo mediante transitionToFollowPuckState (zoom 14).
 *   Si el permiso es denegado, la cámara va a los comercios del primer territorio
 *   que los tenga; si no hay ninguno, el mapa permanece en el centro de Cartagena.
 * - Un chip por territorio: elegir uno deja solo sus comercios y lleva allí la cámara.
 * - Un cuadro verde por celda con comercios. La red guarda la celda de una milésima de
 *   grado (`GeoCell`), no la puerta del local: se dibuja el cuadrado entero, no un punto.
 * - Tap a un cuadro abre ModalBottomSheet con los comercios de esa celda: nombre (o su
 *   categoría, si no dio nombre) y botón "Pagar aquí" que navega a PayScreen con el
 *   address pre-cargado.
 *
 * El bottom nav comparte el patrón de las otras pantallas; tab "Mapa"
 * permanece activo aquí.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BarrioMapScreen(
    onPayMerchant: (merchantAddress: String) -> Unit,
    onNavigateHome: () -> Unit = {},
    onNavigateProfile: () -> Unit = {},
    onNavigateRewards: () -> Unit = {},
    onNavigateProposals: () -> Unit = {},
    onNavigateCobros: () -> Unit = {},
    currentRole: UserRole = UserRole.TOURIST,
    viewModel: BarrioMapViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    var selectedCell by remember { mutableStateOf<MerchantCell?>(null) }
    var selectedNav by remember { mutableStateOf(RaizDestination.Map) }
    val sheetState = rememberModalBottomSheetState()

    // --- Permisos de ubicación en tiempo de ejecución ---
    val context = LocalContext.current

    // Comprueba el estado actual del permiso sin volver a pedirlo si ya fue
    // concedido en una sesión anterior.
    var locationPermissionGranted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.ACCESS_FINE_LOCATION,
            ) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ) == PackageManager.PERMISSION_GRANTED,
        )
    }

    // Lanzador del diálogo nativo de permisos.
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { permisos ->
        // Basta con que ACCESS_FINE_LOCATION o ACCESS_COARSE_LOCATION sea concedido.
        locationPermissionGranted =
            permisos.getOrDefault(Manifest.permission.ACCESS_FINE_LOCATION, false) ||
                permisos.getOrDefault(Manifest.permission.ACCESS_COARSE_LOCATION, false)
    }

    // Solicitar permiso la primera vez que se abre la pantalla.
    // Si ya fue concedido (locationPermissionGranted = true), no se muestra diálogo.
    LaunchedEffect(Unit) {
        if (!locationPermissionGranted) {
            permissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
        }
    }
    // --- Fin permisos de ubicación ---

    val viewportState = rememberMapViewportState {
        setCameraOptions {
            center(Point.fromLngLat(state.initialLng, state.initialLat))
            zoom(state.initialZoom)
            pitch(0.0)
            bearing(0.0)
        }
    }

    // Lleva la cámara a donde quepan las celdas del territorio elegido. Sin elegir ninguno, solo si
    // la cámara no va a seguir la ubicación del teléfono (sin permiso).
    val camera = state.camera
    val cameraMargin = with(LocalDensity.current) { 72.dp.toPx().toDouble() }
    LaunchedEffect(camera) {
        if (camera != null && (camera.chosen || !locationPermissionGranted)) {
            viewportState.flyTo(
                viewportState.cameraForCoordinates(
                    coordinates = camera.cells.flatMap(::cellRing),
                    coordinatesPadding = EdgeInsets(cameraMargin, cameraMargin, cameraMargin, cameraMargin),
                    maxZoom = TERRITORY_MAX_ZOOM,
                ),
            )
        }
    }

    Scaffold(
        bottomBar = {
            RaizBottomNav(
                selected = selectedNav,
                role = currentRole,
                onSelect = { dest ->
                    selectedNav = dest
                    when (dest) {
                        RaizDestination.Home      -> onNavigateHome()
                        RaizDestination.Rewards   -> onNavigateRewards()
                        RaizDestination.Profile   -> onNavigateProfile()
                        RaizDestination.Proposals -> onNavigateProposals()
                        RaizDestination.Cobros    -> onNavigateCobros()
                        else -> Unit
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            MapboxMap(
                modifier = Modifier.fillMaxSize(),
                mapViewportState = viewportState,
            ) {
                // Location puck nativo de Mapbox (sin play-services-location).
                // MapEffect re-corre cuando locationPermissionGranted cambia; el
                // bloque recibe el MapView ya inicializado (post-estilo cargado).
                // transitionToFollowPuckState NO es suspend — se llama directamente
                // y anima la cámara para seguir el puck del dispositivo a zoom 14.
                // Si el permiso es denegado este bloque no se ejecuta y el mapa
                // se queda en Cartagena o en el primer territorio con comercios.
                MapEffect(locationPermissionGranted) { mapView ->
                    if (locationPermissionGranted) {
                        // Habilitar el componente de ubicación del SDK de Mapbox.
                        mapView.location.updateSettings {
                            locationPuck = createDefault2DPuck(withBearing = false)
                            enabled = true
                            pulsingEnabled = true
                        }
                        // Animar la cámara para que siga la posición real del dispositivo.
                        // API: MapViewportState.transitionToFollowPuckState(options, transitionOpts, listener?)
                        viewportState.transitionToFollowPuckState(
                            FollowPuckViewportStateOptions.Builder()
                                .zoom(14.0)
                                .build(),
                        )
                    }
                }

                // Un cuadro verde por celda con comercios: el fondo en una capa y
                // el borde en otra, de grosor fijo, para que se vea aunque el mapa
                // esté lejos (a zoom 13 una celda mide unos 12 dp de lado).
                val cells = state.cells
                if (cells.isNotEmpty()) {
                    val fills = remember(cells) {
                        cells.map { PolygonAnnotationOptions().withPoints(listOf(cellRing(it.cell))) }
                    }
                    val borders = remember(cells) {
                        cells.map { PolylineAnnotationOptions().withPoints(cellRing(it.cell)) }
                    }
                    PolygonAnnotationGroup(annotations = fills) {
                        fillColor = RaizGreen
                        fillOpacity = 0.35
                        // El callback retorna true para consumir el tap y evitar
                        // que el mapa lo procese como gesto adicional.
                        interactionsState.onClicked { tapped ->
                            selectedCell = cells.firstOrNull { listOf(cellRing(it.cell)) == tapped.points }
                            true
                        }
                    }
                    PolylineAnnotationGroup(annotations = borders) {
                        lineColor = RaizGreen
                        lineWidth = 2.0
                    }
                }
            }

            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                StatusPill(status = state.status, onRetry = viewModel::reload)
                if (state.territories.isNotEmpty()) {
                    TerritoryChips(
                        territories = state.territories,
                        selected = state.selectedTerritoryId,
                        onSelect = viewModel::selectTerritory,
                        unselectedColor = RaizWhite,
                        // Con un solo territorio, "todos" es ese.
                        allLabel = if (state.territories.size > 1) stringResource(R.string.map_territory_all) else null,
                    )
                }
            }
        }
    }

    // Bottom sheet con los comercios de la celda tocada.
    selectedCell?.let { cell ->
        ModalBottomSheet(
            onDismissRequest = { selectedCell = null },
            sheetState = sheetState,
            containerColor = RaizWhite,
        ) {
            MerchantSheet(
                merchants = cell.merchants,
                onPayHere = { address ->
                    selectedCell = null
                    onPayMerchant(address)
                },
            )
        }
    }
}

/** El contorno de la celda, cerrado, en el orden longitud, latitud de Mapbox. */
private fun cellRing(cell: GeoPointE3): List<Point> = GeoCell.corners(cell).map { Point.fromLngLat(it.longitude, it.latitude) }

/** La píldora de arriba a la izquierda: cuántos comercios hay, o por qué no se sabe. */
@Composable
private fun StatusPill(status: MapStatus, onRetry: () -> Unit) {
    when (status) {
        MapStatus.Loading -> Pill(RaizWhite) {
            CircularProgressIndicator(
                color = RaizGreen,
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp),
            )
            Spacer(modifier = Modifier.size(10.dp))
            PillText(stringResource(R.string.map_loading), RaizBlack)
        }
        MapStatus.NoDeployment -> Pill(RaizWhite) { PillText(stringResource(R.string.map_no_deployment), RaizBlack) }
        is MapStatus.Failed -> Pill(RaizWhite, onClick = onRetry) {
            PillText(stringResource(R.string.map_load_failed, status.text.resolve()), RaizBlack)
        }
        is MapStatus.Loaded -> {
            Pill(RaizBlack, padding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                Icon(
                    Icons.Outlined.LocationOn,
                    contentDescription = null,
                    tint = RaizGreen,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.size(6.dp))
                PillText(pluralStringResource(R.plurals.map_merchant_count, status.count, status.count), RaizWhite)
            }
            if (status.incomplete) {
                Pill(RaizWhite, onClick = onRetry) { PillText(stringResource(R.string.map_load_partial), RaizBlack) }
            }
        }
    }
}

@Composable
private fun Pill(
    color: Color,
    onClick: (() -> Unit)? = null,
    padding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
    content: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(24.dp))
            .background(color)
            .then(if (onClick == null) Modifier else Modifier.clickable(onClick = onClick))
            .padding(padding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        content()
    }
}

@Composable
private fun PillText(text: String, color: Color) = Text(text, style = MaterialTheme.typography.bodyMedium, color = color)

/** La ficha de una celda: cada comercio con su botón de pago, y qué significa el cuadro del mapa. */
@Composable
private fun MerchantSheet(
    merchants: List<Merchant>,
    onPayHere: (merchantAddress: String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val single = merchants.singleOrNull()
        if (single != null) {
            MerchantHeader(single)
            MerchantNotes()
            PayHereButton(onClick = { onPayHere(single.address) })
        } else {
            merchants.forEach { merchant ->
                MerchantHeader(merchant)
                PayHereButton(onClick = { onPayHere(merchant.address) })
            }
            MerchantNotes()
        }

        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun MerchantHeader(merchant: Merchant) {
    val heading = merchantHeading(merchant)
    val category = stringResource(heading.category)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(RaizGreen.copy(alpha = 0.15f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Outlined.LocationOn, contentDescription = null, tint = RaizGreen)
        }
        Spacer(modifier = Modifier.size(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                heading.name ?: category,
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.Bold,
                ),
                color = RaizBlack,
            )
            if (heading.name != null) {
                Text(
                    category,
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack.copy(alpha = 0.6f),
                )
            }
        }
    }
}

@Composable
private fun MerchantNotes() {
    listOf(R.string.map_sheet_info, R.string.map_sheet_cell).forEach { note ->
        Text(
            text = stringResource(note),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
    }
}

@Composable
private fun PayHereButton(onClick: () -> Unit) {
    Button(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = RaizGreen,
            contentColor = RaizWhite,
        ),
        shape = RoundedCornerShape(14.dp),
    ) {
        Icon(Icons.Outlined.QrCodeScanner, contentDescription = null)
        Spacer(modifier = Modifier.size(10.dp))
        Text(stringResource(R.string.map_sheet_pay_here), style = MaterialTheme.typography.labelLarge)
    }
}

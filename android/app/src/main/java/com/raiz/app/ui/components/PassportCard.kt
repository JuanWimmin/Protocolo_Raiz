package com.raiz.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Apartment
import androidx.compose.material.icons.outlined.BeachAccess
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Park
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.raiz.app.R
import com.raiz.app.data.model.PassportData
import com.raiz.app.data.model.PassportLevel
import com.raiz.app.data.model.PassportTerritory
import com.raiz.app.ui.i18n.toQuantity
import com.raiz.app.ui.i18n.usdcText
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGrayLight
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizTheme
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow

/**
 * RAÍZ Passport — card grande con la identidad de viajer@ del pagador.
 *
 * Estructura (de arriba a abajo):
 *   1. Header verde: "RAÍZ Passport" + nombre + el último territorio pagado + chip
 *      "Nivel X" + saldo en pts + "X pts para [siguiente nivel]".
 *   2. Banda de stats con fondo verde y 3 tiles amarillo-claro
 *      (aportado al territorio / comercios pagados / territorios visitados).
 *   3. "Sellos coleccionados": un sello por territorio pagado (los más recientes) y uno con
 *      candado que invita a los que vendrán.
 *
 * Los stats y los sellos salen del diario de recibos (C7): solo los pagos hechos desde este
 * teléfono. [PassportData.accountTag] trae solo la seña de la cuenta: el card le antepone
 * "Viajer@" en el idioma de la app (`components_passport_name`).
 *
 * No incluye scroll propio — debe ir dentro de un Column o LazyColumn padre.
 */
@Composable
fun PassportCard(
    data: PassportData,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(RaizGreen),
    ) {
        // Header
        PassportHeader(data = data)
        // Stats con fondo amarillo claro casi transparente sobre el verde
        StatsRow(data = data)
        // Sellos
        StampsBlock(territories = data.territories)
    }
}

@Composable
private fun PassportHeader(data: PassportData) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.components_passport_title),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizWhite.copy(alpha = 0.85f),
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = stringResource(R.string.components_passport_name, data.accountTag),
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 22.sp,
                ),
                color = RaizWhite,
                maxLines = 1,
            )
            // El último territorio pagado, si hay pagos en el diario y se pudo leer su nombre.
            data.territories.firstOrNull()?.name?.let { territory ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.components_passport_subtitle, territory),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizWhite.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Column(horizontalAlignment = Alignment.End) {
            NivelChip(level = data.level)
            Spacer(modifier = Modifier.height(6.dp))
            // Puntos del contrato Rewards — única fuente de "puntos" en la app.
            // El saldo USDC se ve en el BalanceCard negro arriba; aquí no se
            // repite para no confundir.
            Text(
                text = pluralStringResource(
                    R.plurals.components_passport_points,
                    data.points.toQuantity(),
                    data.points,
                ),
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 24.sp,
                ),
                color = RaizWhite,
            )
            val next = data.level.next()
            if (next != null) {
                Text(
                    text = pluralStringResource(
                        R.plurals.components_passport_points_to_next,
                        data.pointsToNextLevel.toQuantity(),
                        data.pointsToNextLevel,
                        stringResource(next.textRes()),
                    ),
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
                    color = RaizWhite.copy(alpha = 0.85f),
                )
            }
        }
    }
}

@Composable
private fun NivelChip(level: PassportLevel) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .border(1.dp, RaizWhite.copy(alpha = 0.5f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Text(
            text = stringResource(R.string.components_passport_level, stringResource(level.textRes())),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = RaizWhite,
        )
    }
}

@Composable
private fun StatsRow(data: PassportData) {
    val territories = data.territories.size
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StatTile(
            // Siempre con dos decimales, como antes: la suma de los aportes de los recibos del diario.
            valueText = usdcText(data.contributionStroops, minDecimals = 2),
            label = stringResource(R.string.components_passport_stat_contributed),
            modifier = Modifier.weight(1f),
        )
        StatTile(
            valueText = data.merchantsPaid.toString(),
            label = pluralStringResource(R.plurals.components_passport_stat_merchants, data.merchantsPaid),
            modifier = Modifier.weight(1f),
        )
        StatTile(
            valueText = territories.toString(),
            label = pluralStringResource(R.plurals.components_passport_stat_territories, territories),
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun StatTile(
    valueText: String,
    label: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(14.dp))
            // Amarillo claro casi transparente sobre el verde — como pediste.
            .background(RaizYellow.copy(alpha = 0.18f))
            .padding(vertical = 14.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = valueText,
            style = MaterialTheme.typography.headlineMedium.copy(
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
            ),
            color = RaizWhite,
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
            color = RaizWhite.copy(alpha = 0.85f),
        )
    }
}

/** Iconos de los sellos, por orden: se repiten si hay más territorios que iconos. */
private val STAMP_ICONS: List<ImageVector> = listOf(
    Icons.Outlined.Apartment,
    Icons.Outlined.Park,
    Icons.Outlined.BeachAccess,
    Icons.Outlined.Star,
)

/** Cuántos territorios caben en la fila de sellos, además del sello con candado. */
private const val MAX_STAMPS = 4

@Composable
private fun StampsBlock(territories: List<PassportTerritory>) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.components_passport_stamps_title),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizWhite.copy(alpha = 0.85f),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            territories.take(MAX_STAMPS).forEachIndexed { i, territory ->
                // El nombre es un dato del Pool, igual en los dos idiomas; sin nombre, el id recortado.
                Stamp(label = territory.name ?: "${territory.id.take(6)}…", icon = STAMP_ICONS[i % STAMP_ICONS.size], visited = true)
            }
            Stamp(label = stringResource(R.string.components_passport_stamp_more), icon = Icons.Outlined.Lock, visited = false)
        }
    }
}

@Composable
private fun Stamp(label: String, icon: ImageVector, visited: Boolean) {
    val outline = if (visited) RaizWhite else RaizGrayLight.copy(alpha = 0.4f)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier.width(66.dp),
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(Color.Transparent)
                .border(2.dp, outline, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (visited) RaizWhite else RaizGrayLight.copy(alpha = 0.6f),
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(fontSize = 11.sp),
            color = if (visited) RaizWhite else RaizWhite.copy(alpha = 0.5f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Datos de muestra del preview de Android Studio: no llegan a la app (excepción `const` en
 * `android/i18n-exceptions.txt`).
 */
private object PassportPreviewData {
    const val ACCOUNT_TAG = "XYZ4"
}

@Preview(showBackground = true, backgroundColor = 0xFFFAFAF7)
@Composable
private fun PassportPreview() {
    RaizTheme {
        PassportCard(
            data = PassportData(
                accountTag = PassportPreviewData.ACCOUNT_TAG,
                level = PassportLevel.SEMILLA,
                points = 240L,                          // Semilla (≥100)
                pointsToNextLevel = 260L,               // 500 - 240 = 260 para Raíz
                contributionStroops = 4_800_000L,       // $0.48
                merchantsPaid = 3,
                territories = listOf(
                    PassportTerritory("1".repeat(64), name = null),
                    PassportTerritory("2".repeat(64), name = null),
                ),
            ),
            modifier = Modifier.padding(16.dp),
        )
    }
}

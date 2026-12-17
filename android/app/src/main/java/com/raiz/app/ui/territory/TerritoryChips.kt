package com.raiz.app.ui.territory

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.raiz.app.R
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite

/**
 * El selector de territorio del panel y del mapa: un chip por territorio, verde el elegido. La lista la
 * pone la cadena, así que puede no caber en una fila: se desplaza.
 *
 * [unselectedColor] es el fondo de los demás: gris claro en el panel, blanco sobre el mapa. [allLabel],
 * si viene, es un primer chip para no elegir ninguno (en el mapa, los comercios de todos): [selected] y
 * el argumento de [onSelect] son entonces `null`.
 */
@Composable
internal fun TerritoryChips(
    territories: List<TerritoryChoice>,
    selected: String?,
    onSelect: (String?) -> Unit,
    unselectedColor: Color,
    modifier: Modifier = Modifier,
    allLabel: String? = null,
) {
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (allLabel != null) {
            TerritoryChip(allLabel, selected == null, unselectedColor) { onSelect(null) }
        }
        territories.forEach { territory ->
            TerritoryChip(
                label = territory.name ?: stringResource(R.string.common_territory_unnamed, territory.id.take(8)),
                selected = territory.id == selected,
                unselectedColor = unselectedColor,
                onClick = { onSelect(territory.id) },
            )
        }
    }
}

@Composable
private fun TerritoryChip(label: String, selected: Boolean, unselectedColor: Color, onClick: () -> Unit) {
    AssistChip(
        onClick = onClick,
        label = {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                color = if (selected) RaizWhite else RaizBlack,
            )
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = if (selected) RaizGreen else unselectedColor,
        ),
        border = null,
    )
}

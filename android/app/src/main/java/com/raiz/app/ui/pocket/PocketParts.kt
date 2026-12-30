package com.raiz.app.ui.pocket

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.raiz.app.R
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow
import com.raiz.app.ui.util.busyLabel

// Las piezas de las pantallas del pago sin señal. Los colores de fondo son los de la paleta, aclarados.

internal val SoftGreen = Color(0xFFE3EBE6)
internal val SoftYellow = Color(0xFFFEF3D0)
internal val SoftRed = Color(0xFFF8E1E5)
internal val DarkRed = Color(0xFF8E0019)
internal val SoftPurple = Color(0xFFE4E2F5)
internal val DarkPurple = Color(0xFF3F378F)
internal val Line = Color(0xFFE2E2DC)
internal val MidText = Color(0xFF3D3D3D)
internal val SoftText = Color(0xFF666666)
private val Disabled = Color(0xFFE9E9E4)
private val DisabledText = Color(0xFF5C5C5C)

/** La escala de letra de Android desde la que un dato largo ya no cabe al lado de su rótulo. */
private const val BIG_LETTERS = 1.3f

/** Un párrafo. */
internal val paragraph: TextStyle
    @Composable get() = MaterialTheme.typography.bodyMedium.copy(fontSize = 15.sp, lineHeight = 21.sp)

/** Una nota, más pequeña. */
internal val note: TextStyle
    @Composable get() = MaterialTheme.typography.bodyMedium.copy(fontSize = 13.sp, lineHeight = 18.sp)

/** Lo de arriba se desplaza si no cabe. Los botones, [actions], quedan siempre a la vista, también con el teclado abierto. */
@Composable
internal fun PocketPage(
    actions: @Composable ColumnScope.() -> Unit = {},
    spacing: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding(),
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(start = 20.dp, top = 16.dp, end = 20.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(spacing),
                content = content,
            )
            Column(
                modifier = Modifier.padding(start = 20.dp, top = 10.dp, end = 20.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = actions,
            )
        }
    }
}

@Composable
internal fun PageTitle(text: String, modifier: Modifier = Modifier, tag: @Composable () -> Unit = {}) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.headlineMedium,
            color = RaizBlack,
            modifier = modifier
                .weight(1f)
                .semantics { heading() },
        )
        tag()
    }
}

/** Una etiqueta pequeña: un nivel o un estado. */
@Composable
internal fun Tag(text: String, background: Color, color: Color, modifier: Modifier = Modifier, border: Color = Color.Transparent) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
        color = color,
        modifier = modifier
            .clip(CircleShape)
            .background(background)
            .border(1.dp, border, CircleShape)
            .padding(horizontal = 10.dp, vertical = 3.dp),
    )
}

/** Cómo está un pago. Solo uno cobrado va en verde: los demás no son dinero confirmado. */
@Composable
internal fun StateTag(state: SentState) {
    val text = stringResource(state.label)
    when (state) {
        SentState.COLLECTED -> Tag(text, background = RaizGreen, color = RaizWhite)
        SentState.WAITING -> Tag(text, background = RaizYellow, color = RaizBlack)
        SentState.PAID, SentState.PAID_LOST -> Tag(text, background = SoftGreen, color = RaizGreen)
        SentState.UNFINISHED, SentState.OVERDUE -> Tag(text, background = RaizWhite, color = RaizBlack, border = RaizBlack)
        SentState.EXPIRED, SentState.LOST, SentState.VOID -> Tag(text, background = SoftRed, color = DarkRed)
    }
}

@Composable
internal fun PocketCard(
    modifier: Modifier = Modifier,
    background: Color = RaizWhite,
    spacing: Dp = 10.dp,
    padding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(background)
            .then(modifier)
            .padding(padding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/**
 * Un dato y su valor, que un lector de pantalla dice juntos. Con la letra grande el valor va debajo: a su lado, el rótulo se queda
 * sin sitio y sale partido por letras. Con [onExplain], tocar la fila cuenta qué quiere decir el valor.
 */
@Composable
internal fun DetailRow(
    label: String,
    value: String,
    valueColor: Color = RaizBlack,
    strong: Boolean = false,
    onExplain: (() -> Unit)? = null,
) {
    val whole = Modifier
        .fillMaxWidth()
        .then(
            if (onExplain == null) {
                Modifier.semantics(mergeDescendants = true) {}
            } else {
                Modifier.clickable(onClickLabel = stringResource(R.string.risks_explain), role = Role.Button, onClick = onExplain)
            },
        )
    val shown: @Composable (Modifier) -> Unit = { modifier ->
        if (onExplain == null) RowValue(value, valueColor, strong, modifier) else ExplainedValue(value, modifier)
    }
    if (LocalDensity.current.fontScale > BIG_LETTERS) {
        Column(modifier = whole) {
            RowLabel(label, strong)
            shown(Modifier)
        }
    } else {
        Row(modifier = whole, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            RowLabel(
                text = label,
                strong = strong,
                modifier = Modifier
                    .weight(1f)
                    .alignByBaseline(),
            )
            shown(Modifier.alignByBaseline())
        }
    }
}

@Composable
private fun RowLabel(text: String, strong: Boolean, modifier: Modifier = Modifier) {
    Text(text = text, style = MaterialTheme.typography.bodyMedium, color = if (strong) RaizBlack else SoftText, modifier = modifier)
}

@Composable
private fun RowValue(text: String, color: Color, strong: Boolean, modifier: Modifier = Modifier) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = if (strong) FontWeight.Bold else FontWeight.Medium),
        color = color,
        modifier = modifier,
    )
}

/** Un valor que se puede tocar: como los enlaces, en verde. */
@Composable
private fun ExplainedValue(text: String, modifier: Modifier) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text = text, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = RaizGreen)
        Icon(Icons.Outlined.Info, contentDescription = null, tint = RaizGreen, modifier = Modifier.size(16.dp))
    }
}

/** Cómo acabó algo, o por qué no se puede. Un lector de pantalla lo dice en cuanto aparece. */
@Composable
internal fun Notice(text: String, good: Boolean = false) {
    Text(
        text = text,
        style = paragraph,
        color = if (good) RaizBlack else DarkRed,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(if (good) SoftGreen else SoftRed)
            .padding(horizontal = 18.dp, vertical = 14.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** Lo que pasa mientras se espera. */
@Composable
internal fun Progress(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MidText,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}

/** El botón de lo que se viene a hacer. Con [locked], además de apagado enseña un candado: todavía no se puede. */
@Composable
internal fun MainButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    busy: Boolean = false,
    locked: Boolean = false,
    icon: ImageVector? = null,
) {
    Button(
        onClick = onClick,
        enabled = enabled && !busy && !locked,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .busyLabel(busy, text),
        shape = RoundedCornerShape(18.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = RaizGreen,
            contentColor = RaizWhite,
            disabledContainerColor = Disabled,
            disabledContentColor = DisabledText,
        ),
    ) {
        if (busy) {
            CircularProgressIndicator(color = RaizGreen, strokeWidth = 2.dp, modifier = Modifier.size(24.dp))
        } else {
            ButtonContent(text, if (locked) Icons.Outlined.Lock else icon)
        }
    }
}

/** Un botón secundario. */
@Composable
internal fun SideButton(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    outlined: Boolean = false,
    icon: ImageVector? = null,
) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        shape = RoundedCornerShape(18.dp),
        border = if (outlined) BorderStroke(1.5.dp, if (enabled) RaizGreen else Line) else null,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = RaizGreen),
    ) {
        ButtonContent(text, icon)
    }
}

/** Un botón pequeño, dentro de una tarjeta. */
@Composable
internal fun CardButton(text: String, onClick: () -> Unit, enabled: Boolean = true, filled: Boolean = false) {
    OutlinedButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.heightIn(min = 44.dp),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.5.dp, if (enabled) RaizGreen else Line),
        colors = ButtonDefaults.outlinedButtonColors(
            containerColor = if (filled) RaizGreen else Color.Transparent,
            contentColor = if (filled) RaizWhite else RaizGreen,
        ),
        contentPadding = PaddingValues(horizontal = 18.dp),
    ) {
        Text(text = text, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
    }
}

@Composable
private fun ButtonContent(text: String, icon: ImageVector?) {
    if (icon != null) {
        Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(22.dp))
        Spacer(modifier = Modifier.width(10.dp))
    }
    Text(text = text, style = MaterialTheme.typography.labelLarge)
}

/** Un monto en USDC que se escribe. */
@Composable
internal fun AmountField(label: String, value: String, onChange: (String) -> Unit, enabled: Boolean = true) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text(label) },
        suffix = { Text(stringResource(R.string.common_usdc_suffix), color = SoftText) },
        singleLine = true,
        textStyle = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Medium),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = RaizWhite,
            unfocusedContainerColor = RaizWhite,
            disabledContainerColor = RaizWhite,
            focusedBorderColor = RaizGreen,
            unfocusedBorderColor = RaizGreen,
            focusedLabelColor = RaizGreen,
            unfocusedLabelColor = RaizGreen,
            disabledTextColor = RaizBlack,
        ),
    )
}

package com.raiz.app.ui.rewards

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CardGiftcard
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.LocalCafe
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Storefront
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.raiz.app.R
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.model.v2.Reward
import com.raiz.app.ui.components.RaizBottomNav
import com.raiz.app.ui.components.RaizDestination
import com.raiz.app.ui.i18n.UiText
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.i18n.toQuantity
import com.raiz.app.ui.theme.RaizBlack
import com.raiz.app.ui.theme.RaizGrayLight
import com.raiz.app.ui.theme.RaizGreen
import com.raiz.app.ui.theme.RaizPurple
import com.raiz.app.ui.theme.RaizWhite
import com.raiz.app.ui.theme.RaizYellow
import com.raiz.app.ui.util.StellarExpert

/**
 * Pantalla de Premios — quinta de las 6 spec (C5: Rewards v2).
 *
 * Estructura:
 *   - Header: ícono regalo + "Tus puntos" (los de la wallet, `get_points`) + valor en grande.
 *   - LazyColumn agrupada por territorio (`list_territories` y `list_rewards`). Cada reward es una card con:
 *       ícono según el nombre (heurística cafe/artesanía/genérico),
 *       nombre + barra de progreso (mis puntos / costo),
 *       costo en pts y stock,
 *       botón "Canjear" si tienes puntos Y stock > 0, o:
 *         "Te faltan X pts" si no alcanzas,
 *         "Agotado" si stock = 0.
 *   - Feedback post-canje: ✓ verde, X error en rojo (auto-dismiss al
 *     tocar la card de nuevo).
 *
 * Bottom nav comparte el patrón de WalletScreen / ProfileScreen.
 */
@Composable
fun RewardsScreen(
    onNavigateHome: () -> Unit = {},
    onNavigateProfile: () -> Unit = {},
    onNavigateMap: () -> Unit = {},
    onNavigateProposals: () -> Unit = {},
    onNavigateCobros: () -> Unit = {},
    currentRole: UserRole = UserRole.TOURIST,
    viewModel: RewardsViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    var selectedNav by remember { mutableStateOf(RaizDestination.Rewards) }
    // Una wallet passkey canjea con su passkey: el Credential Manager necesita la Activity.
    val context = LocalContext.current

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.refresh() }
    // Si se saliera mientras se envía un canje, se perdería su número.
    BackHandler(enabled = state.redeemState.containsValue(RedeemStatus.Submitting)) {}

    Scaffold(
        bottomBar = {
            RaizBottomNav(
                selected = selectedNav,
                role = currentRole,
                onSelect = { dest ->
                    selectedNav = dest
                    when (dest) {
                        RaizDestination.Home      -> onNavigateHome()
                        RaizDestination.Profile   -> onNavigateProfile()
                        RaizDestination.Map       -> onNavigateMap()
                        RaizDestination.Proposals -> onNavigateProposals()
                        RaizDestination.Cobros    -> onNavigateCobros()
                        else -> Unit
                    }
                },
            )
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding ->
        val error = state.error
        when {
            state.loading -> LoadingContent(padding)
            error != null -> ErrorContent(error, padding, onRetry = viewModel::refresh)
            state.sections.isEmpty() -> EmptyContent(padding)
            else -> RewardsList(
                state = state,
                contentPadding = padding,
                onRedeem = { reward -> viewModel.redeem(reward, context as? Activity) },
                onDismissFeedback = viewModel::dismissRedeem,
                onOpenTx = { hash -> StellarExpert.open(context, StellarExpert.txUrl(hash)) },
            )
        }
    }
}

@Composable
private fun RewardsList(
    state: RewardsUiState,
    contentPadding: PaddingValues,
    onRedeem: (Reward) -> Unit,
    onDismissFeedback: (Long) -> Unit,
    onOpenTx: (String) -> Unit,
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("header") { Header(points = state.points) }

        state.sections.forEach { section ->
            item(section.territoryId) {
                Text(
                    text = section.territoryName
                        ?: stringResource(R.string.rewards_section_unnamed, section.territoryId.take(8)),
                    style = MaterialTheme.typography.labelLarge,
                    color = RaizBlack,
                    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
                )
            }
            items(
                items = section.rewards,
                key = { it.id },
            ) { reward ->
                RewardCard(
                    reward = reward,
                    userPoints = state.points,
                    feedback = state.redeemState[reward.id],
                    onRedeem = { onRedeem(reward) },
                    onDismissFeedback = { onDismissFeedback(reward.id) },
                    onOpenTx = onOpenTx,
                )
            }
        }
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Header
// ─────────────────────────────────────────────────────────────────────────────

/** [points]: `null` si no se pudieron leer (se muestra una raya, no un cero). */
@Composable
private fun Header(points: Long?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(RaizBlack)
            .padding(20.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.CardGiftcard,
            contentDescription = null,
            tint = RaizYellow,
            modifier = Modifier.size(40.dp),
        )
        Spacer(modifier = Modifier.size(16.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.rewards_header_title),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizGrayLight,
            )
            Text(
                text = if (points != null) {
                    stringResource(R.string.rewards_header_points, points)
                } else {
                    stringResource(R.string.rewards_header_points_unknown)
                },
                style = MaterialTheme.typography.headlineMedium.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 32.sp,
                ),
                color = RaizWhite,
            )
        }
        Text(
            text = stringResource(R.string.rewards_header_points_unit),
            style = MaterialTheme.typography.labelLarge,
            color = RaizPurple,
            modifier = Modifier.padding(end = 4.dp),
        )
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// RewardCard
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun RewardCard(
    reward: Reward,
    userPoints: Long?,
    feedback: RedeemStatus?,
    onRedeem: () -> Unit,
    onDismissFeedback: () -> Unit,
    onOpenTx: (String) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(RaizWhite)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Icono placeholder por nombre del reward
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(RaizGreen.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = iconFor(reward.name),
                    contentDescription = null,
                    tint = RaizGreen,
                )
            }
            Spacer(modifier = Modifier.size(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = reward.name,
                    style = MaterialTheme.typography.labelLarge,
                    color = RaizBlack,
                )
                Text(
                    text = if (reward.outOfStock) {
                        stringResource(R.string.rewards_card_out_of_stock)
                    } else {
                        pluralStringResource(R.plurals.rewards_card_stock, reward.stock.toQuantity(), reward.stock)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (reward.outOfStock) {
                        Color(0xFFB00020)
                    } else {
                        RaizBlack.copy(alpha = 0.6f)
                    },
                )
            }
            Text(
                text = pluralStringResource(
                    R.plurals.rewards_card_cost,
                    reward.pointsCost.toQuantity(),
                    reward.pointsCost,
                ),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = RaizPurple,
            )
        }

        LinearProgressIndicator(
            progress = { reward.progressFrom(userPoints) },
            modifier = Modifier
                .fillMaxWidth()
                .height(6.dp)
                .clip(RoundedCornerShape(3.dp)),
            color = RaizGreen,
            trackColor = RaizBlack.copy(alpha = 0.08f),
        )

        // Feedback de canje (si hay)
        when (feedback) {
            is RedeemStatus.Submitting -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    color = RaizGreen,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(modifier = Modifier.size(8.dp))
                Text(
                    stringResource(R.string.rewards_card_redeeming),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack.copy(alpha = 0.7f),
                )
            }
            is RedeemStatus.Ok -> Column {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(
                        Icons.Outlined.CheckCircle,
                        contentDescription = null,
                        tint = RaizGreen,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.size(8.dp))
                    Text(
                        stringResource(R.string.rewards_card_redeemed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = RaizGreen,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = stringResource(R.string.rewards_card_ok),
                        style = MaterialTheme.typography.labelLarge,
                        color = RaizGreen,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .padding(8.dp),
                    )
                }
                TransactionLink(feedback.txHash, onOpenTx)
            }
            is RedeemStatus.Pending -> Column {
                Text(
                    text = stringResource(R.string.rewards_card_pending),
                    style = MaterialTheme.typography.bodyMedium,
                    color = RaizBlack.copy(alpha = 0.7f),
                )
                TransactionLink(feedback.txHash, onOpenTx)
            }
            is RedeemStatus.Failed -> Text(
                text = feedback.text.resolve(),
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFB00020),
            )
            null -> Unit
        }

        // Botón: sin ofrecer otro canje mientras uno se envía, después de uno hecho o con uno pendiente.
        val canRedeem = reward.canAffordWith(userPoints) && feedback !is RedeemStatus.Submitting
            && feedback !is RedeemStatus.Ok && feedback !is RedeemStatus.Pending

        Button(
            onClick = {
                if (feedback is RedeemStatus.Failed) onDismissFeedback() else onRedeem()
            },
            enabled = canRedeem || feedback is RedeemStatus.Failed,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(
                containerColor = RaizGreen,
                contentColor = RaizWhite,
                disabledContainerColor = RaizGreen.copy(alpha = 0.4f),
                disabledContentColor = RaizWhite.copy(alpha = 0.7f),
            ),
            shape = RoundedCornerShape(12.dp),
        ) {
            Text(
                text = when {
                    feedback is RedeemStatus.Ok -> stringResource(R.string.rewards_card_enjoy)
                    feedback is RedeemStatus.Pending -> stringResource(R.string.rewards_card_redeeming)
                    feedback is RedeemStatus.Failed -> stringResource(R.string.rewards_card_retry)
                    reward.outOfStock -> stringResource(R.string.rewards_card_out_of_stock)
                    userPoints != null && !reward.canAffordWith(userPoints) -> {
                        val shortfall = reward.shortfallFrom(userPoints)
                        pluralStringResource(R.plurals.rewards_card_shortfall, shortfall.toQuantity(), shortfall)
                    }
                    else -> stringResource(R.string.rewards_card_redeem)
                },
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

/** El enlace a la transacción del canje en el explorador de testnet que ya usa la app. */
@Composable
private fun TransactionLink(txHash: String, onOpenTx: (String) -> Unit) {
    TextButton(onClick = { onOpenTx(txHash) }) {
        Icon(
            imageVector = Icons.Outlined.OpenInNew,
            contentDescription = null,
            modifier = Modifier
                .padding(end = 6.dp)
                .size(16.dp),
            tint = RaizGreen,
        )
        Text(
            text = stringResource(R.string.rewards_card_view_tx),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizGreen,
        )
    }
}

/**
 * Palabras que se buscan en el nombre de un premio (un dato del contrato, en el idioma en que lo
 * escribió el comercio) para elegir su icono. No se muestran (excepciones `const` en
 * `android/i18n-exceptions.txt`).
 */
private object RewardIconKeywords {
    const val CAFE = "café"
    const val CAFE_UNACCENTED = "cafe"
}

/** Heurística: icono según el texto del reward. */
private fun iconFor(name: String): ImageVector {
    val lower = name.lowercase()
    return when {
        RewardIconKeywords.CAFE in lower || RewardIconKeywords.CAFE_UNACCENTED in lower -> Icons.Outlined.LocalCafe
        else -> Icons.Outlined.Storefront
    }
}

// ─────────────────────────────────────────────────────────────────────────────
// Estados auxiliares
// ─────────────────────────────────────────────────────────────────────────────

@Composable
private fun LoadingContent(padding: PaddingValues) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding),
        contentAlignment = Alignment.Center,
    ) { CircularProgressIndicator(color = RaizGreen) }
}

@Composable
private fun ErrorContent(error: UiText, padding: PaddingValues, onRetry: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
    ) {
        Text(
            stringResource(R.string.rewards_list_error, error.resolve()),
            style = MaterialTheme.typography.bodyMedium,
            color = RaizBlack.copy(alpha = 0.7f),
        )
        TextButton(onClick = onRetry) {
            Text(stringResource(R.string.rewards_card_retry), color = RaizGreen)
        }
    }
}

@Composable
private fun EmptyContent(padding: PaddingValues) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(padding)
            .padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Outlined.CardGiftcard,
                contentDescription = null,
                tint = RaizBlack.copy(alpha = 0.3f),
                modifier = Modifier.size(48.dp),
            )
            Spacer(modifier = Modifier.size(8.dp))
            Text(
                stringResource(R.string.rewards_list_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = RaizBlack.copy(alpha = 0.6f),
            )
        }
    }
}

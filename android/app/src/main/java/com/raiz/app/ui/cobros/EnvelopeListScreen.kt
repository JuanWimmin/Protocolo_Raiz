package com.raiz.app.ui.cobros

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.raiz.app.R
import com.raiz.app.data.model.UserRole
import com.raiz.app.data.pocket.ReceivedEnvelope
import com.raiz.app.ui.components.RaizBottomNav
import com.raiz.app.ui.components.RaizDestination
import com.raiz.app.ui.i18n.resolve
import com.raiz.app.ui.pocket.MidText
import com.raiz.app.ui.pocket.Notice
import com.raiz.app.ui.pocket.PageTitle
import com.raiz.app.ui.theme.RaizBlack

/** Los pagos que aceptó este teléfono sin señal: los que faltan por cobrar, y cómo acabaron los últimos. */
@Composable
fun EnvelopeListScreen(
    onPromise: (ReceivedEnvelope) -> Unit,
    onTab: (RaizDestination) -> Unit,
    role: UserRole = UserRole.MERCHANT,
    viewModel: EnvelopeInboxViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) { viewModel.watch() } }

    Scaffold(
        bottomBar = { RaizBottomNav(selected = RaizDestination.Cobros, role = role, onSelect = onTab) },
        containerColor = MaterialTheme.colorScheme.background,
    ) { padding -> EnvelopeList(state, onPromise, padding) }
}

/** La lista sin ViewModel: lo que muestra sale de [state]. */
@Composable
internal fun EnvelopeList(state: InboxState, onPromise: (ReceivedEnvelope) -> Unit, padding: PaddingValues = PaddingValues()) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 20.dp,
            top = padding.calculateTopPadding() + 16.dp,
            end = 20.dp,
            bottom = padding.calculateBottomPadding() + 16.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { PageTitle(stringResource(R.string.collect_list_title)) }
        if (state.blocked != null) {
            item { Notice(state.blocked.resolve()) }
            return@LazyColumn
        }
        if (state.loading) return@LazyColumn
        item {
            Text(
                text = stringResource(if (state.waiting.isEmpty()) R.string.collect_list_none else R.string.collect_list_intro),
                style = MaterialTheme.typography.bodyMedium,
                color = MidText,
            )
        }
        items(state.waiting, key = { it.key }) { PromiseCard(it, state.nowMillis) { onPromise(it) } }
        if (state.finished.isNotEmpty()) {
            item {
                Text(
                    text = stringResource(R.string.collect_list_finished),
                    style = MaterialTheme.typography.labelLarge,
                    color = RaizBlack,
                    modifier = Modifier.semantics { heading() },
                )
            }
        }
        items(state.finished, key = { it.key }) { PromiseCard(it, state.nowMillis) { onPromise(it) } }
    }
}

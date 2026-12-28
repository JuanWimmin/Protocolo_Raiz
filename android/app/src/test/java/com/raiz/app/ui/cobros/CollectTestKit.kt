package com.raiz.app.ui.cobros

import androidx.lifecycle.SavedStateHandle
import com.raiz.app.data.chain.PoolClient
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.network.ConnectivityMonitor
import com.raiz.app.data.network.phoneHasSignal
import com.raiz.app.data.pocket.EnvelopeContainer
import com.raiz.app.data.pocket.MerchantPhone
import com.raiz.app.data.receipts.PoolNames
import org.robolectric.RuntimeEnvironment

// Las pantallas del pago sin señal de quien cobra, montadas sobre su teléfono ([MerchantPhone]), la red y el relayer.

/** Con señal o sin ella: lo que se encuentra la app al preguntar, y lo que le dice Android. */
internal fun MerchantPhone.signal(reaches: Boolean) {
    hasSignal = reaches
    phoneHasSignal(reaches)
}

private fun MerchantPhone.connectivity() = ConnectivityMonitor(RuntimeEnvironment.getApplication(), log)

internal fun MerchantPhone.receiveViewModel(text: String, amount: Long = 0) = ReceiveEnvelopeViewModel(
    saved = SavedStateHandle(mapOf("signed_envelope" to text, "amount_stroops" to amount)),
    receiver = app.receiver,
    settler = app.settler,
    wallet = app.wallet,
    names = PoolNames(PoolClient(antenna, V2Fixtures.source)),
    connectivity = connectivity(),
    phone = phone,
)

internal fun MerchantPhone.promiseViewModel(container: EnvelopeContainer) = PromiseViewModel(
    savedStateHandle = SavedStateHandle(mapOf("pocket_id" to container.pocketId, "key_index" to container.envelope.keyIndex)),
    inbox = app.inbox,
    settler = app.settler,
    connectivity = connectivity(),
    phone = phone,
)

internal fun MerchantPhone.inboxViewModel() = EnvelopeInboxViewModel(app.inbox, app.settler, app.merchants, app.wallet, app.clock, phone)

/** Pasa un rato, en los dos relojes del teléfono. */
internal fun MerchantPhone.waits(millis: Long) {
    phone.now += millis
    phone.elapsed += millis
}

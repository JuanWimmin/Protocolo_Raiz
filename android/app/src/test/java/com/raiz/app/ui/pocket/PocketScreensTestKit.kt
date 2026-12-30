package com.raiz.app.ui.pocket

import androidx.lifecycle.SavedStateHandle
import com.raiz.app.data.model.RaizResult
import com.raiz.app.data.pocket.EnvelopeInbox
import com.raiz.app.data.pocket.OfflineMoney
import com.raiz.app.data.pocket.PayerWorld
import com.raiz.app.data.pocket.SavedPocket
import com.raiz.app.data.pocket.SentEnvelope
import com.raiz.app.data.wallet.FakeSignerWallet
import com.raiz.app.data.wallet.WalletSigner
import com.raiz.app.ui.pay.FakePayerWallet

// Las pantallas del pago sin señal, montadas sobre el teléfono, la red y el relayer de [PayerWorld].

internal fun PayerWorld.inbox(wallet: WalletSigner? = passkey) = EnvelopeInbox(app.store, FakeSignerWallet(wallet))

internal fun PayerWorld.pocketViewModel(wallet: WalletSigner? = passkey, unlock: Boolean = false) = PocketViewModel(
    inbox = inbox(wallet),
    wallet = FakeSignerWallet(wallet),
    payer = FakePayerWallet(payer = null, unlock = unlock),
    opener = app.opener,
    keeper = app.keeper,
    signer = app.signer,
    keys = keys,
    clock = app.clock,
    phone = phone,
)

internal fun PayerWorld.payViewModel(
    merchant: String? = null,
    amount: Long? = null,
    wallet: WalletSigner? = passkey,
    unlock: Boolean = false,
) = OfflinePayViewModel(
    savedStateHandle = SavedStateHandle(mapOf("merchant_address" to merchant, "amount_stroops" to (amount ?: 0L))),
    inbox = inbox(wallet),
    merchants = merchants,
    signer = app.signer,
    clock = app.clock,
    phone = phone,
    wallet = FakePayerWallet(payer = null, unlock = unlock),
)

internal fun PayerWorld.envelopeViewModel(payment: SentEnvelope, wallet: WalletSigner? = passkey) = EnvelopeViewModel(
    savedStateHandle = SavedStateHandle(mapOf("pocket_id" to payment.pocketId, "key_index" to payment.envelope.keyIndex)),
    inbox = inbox(wallet),
    keeper = app.keeper,
    clock = app.clock,
    phone = phone,
)

/** Lo guardado de esa wallet. */
internal suspend fun PayerWorld.mine(wallet: WalletSigner = passkey): OfflineMoney = PayerWorld.ok(inbox(wallet).now())

/** Pasan [ledgers] ledgers, en la red y en el reloj del teléfono, al ritmo con que los cuenta la app. */
internal fun PayerWorld.passes(ledgers: Long) {
    chain.ledger += ledgers
    phone.elapsed += ledgers * 4_000
    phone.now += ledgers * 4_000
}

/** Pasa el tiempo hasta que ya no se puede cobrar nada de [pocket]. */
internal suspend fun PayerWorld.afterTheDeadline(pocket: SavedPocket) {
    passes(pocket.terms.redeemUntil - chain.ledger + 1)
    check(app.clock.sync() is RaizResult.Success)
}

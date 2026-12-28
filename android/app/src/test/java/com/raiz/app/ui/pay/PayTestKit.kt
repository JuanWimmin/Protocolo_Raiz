package com.raiz.app.ui.pay

import androidx.lifecycle.SavedStateHandle
import com.ionspin.kotlin.bignum.integer.BigInteger
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.PaymentVectors
import com.raiz.app.data.chain.ScWrite
import com.raiz.app.data.chain.V2Fixtures
import com.soneso.stellar.sdk.scval.Scv
import com.soneso.stellar.sdk.xdr.SCValXdr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.rules.TestWatcher
import org.junit.runner.Description

/**
 * `viewModelScope` corre en `Dispatchers.Main`, que en la JVM no existe: durante el test es un
 * despachador de prueba sin cola, así que cada paso del ViewModel termina antes de volver al test
 * salvo que la puerta falsa lo haga esperar.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class MainDispatcherRule(private val dispatcher: TestDispatcher = UnconfinedTestDispatcher()) : TestWatcher() {
    override fun starting(description: Description) = Dispatchers.setMain(dispatcher)

    override fun finished(description: Description) = Dispatchers.resetMain()

    /** Deja pasar la pausa con la que la pantalla espera a que se termine de escribir el monto. */
    fun waitForQuote() = dispatcher.scheduler.advanceTimeBy(1_000L)
}

/** La wallet del teléfono, de mentira: el pagador que cargue el test y si pide desbloqueo. */
class FakePayerWallet(private val payer: Payer?, private val unlock: Boolean = false) : PayerWallet {
    override suspend fun payer(): Payer? = payer

    override fun requiresUnlock(): Boolean = unlock
}

/** Lo que la pantalla de pago lee del Pool además del pago: el comercio y el territorio de los vectores. */
object PayFixtures {
    const val MERCHANT_NAME = "Tienda de prueba"

    fun amount(value: Long): SCValXdr = Scv.toInt128(BigInteger.fromLong(value))

    /** `MerchantData` del comercio de los vectores, en su territorio. */
    val merchantValue: SCValXdr = merchant(V2Fixtures.MERCHANT)

    fun merchant(address: String): SCValXdr = V2Fixtures.structValue(
        mapOf(
            "address" to ScWrite.address(address),
            "category" to Scv.toSymbol("cafe"),
            "consent" to Scv.toBytes(ByteArray(32) { 1 }),
            "lat_e3" to Scv.toInt32(4_598),
            "lng_e3" to Scv.toInt32(-74_076),
            "name" to Scv.toString(MERCHANT_NAME),
            "registered_at" to Scv.toUint64(42uL),
            "territory_id" to ScWrite.bytes32(V2Fixtures.TERRITORY),
        ),
    )

    /** `TerritoryData` del territorio de los vectores, con su nombre. */
    val territoryValue: SCValXdr = V2Fixtures.structValue(
        mapOf(
            "id" to ScWrite.bytes32(V2Fixtures.TERRITORY),
            "name" to Scv.toString(PaymentVectors.territoryName),
            "payment_count" to Scv.toUint64(3uL),
            "pool_balance" to amount(840_000L),
            "total_collected" to amount(840_000L),
        ),
    )

    /** La puerta falsa contesta el comercio y el territorio. */
    fun seed(fake: FakeContractInvoker) {
        fake.simulateReturns("get_merchant", merchantValue)
        fake.simulateReturns("get_territory", territoryValue)
    }

    /** Los argumentos de la ruta: el comercio de los vectores y, si viene de una orden de cobro, el monto. */
    fun handle(price: Long? = null): SavedStateHandle = SavedStateHandle(
        buildMap<String, Any> {
            put("merchant_address", V2Fixtures.MERCHANT)
            if (price != null) put("amount_stroops", price)
        },
    )
}

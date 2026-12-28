package com.raiz.app.data.wallet

import com.raiz.app.data.chain.FakeSigner
import com.raiz.app.data.chain.FakeSmartAccountCaller
import com.raiz.app.data.chain.TxSigner
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.model.RaizResult
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * C5, apartado 1: quién firma con la wallet del teléfono. Una wallet passkey nunca pide la clave de
 * la frase semilla (en un build de depuración cae a la de demostración) y solo escribe por el kit de
 * su propio smart account; una wallet de frase semilla firma con su cuenta `G…`.
 */
class DeviceSignerWalletTest {

    private val noSeed: suspend () -> TxSigner? = { throw AssertionError("aquí no se pide la clave de la frase semilla") }

    private fun device(
        passkey: Boolean,
        accountId: String?,
        seedSigner: suspend () -> TxSigner? = noSeed,
        redeemed: Map<String, String> = emptyMap(),
    ) = DeviceSignerWallet(
        isPasskey = { passkey },
        accountId = { accountId },
        seedSigner = seedSigner,
        kit = { throw AssertionError("sin Activity no se abre el kit") },
        redeemed = { redeemed[it] },
    )

    @Test
    fun `una wallet passkey es su smart account y nunca pide la clave de la frase semilla`() = runTest {
        val signer = device(passkey = true, accountId = PAYER).signer()

        assertTrue("se esperaba el smart account: $signer", signer is WalletSigner.SmartAccount)
        assertEquals(PAYER, signer!!.address)
        // Sin Activity no hay kit, y no se intenta abrirlo.
        assertNull((signer as WalletSigner.SmartAccount).caller(null))
    }

    @Test
    fun `una wallet de frase semilla firma con su cuenta G`() = runTest {
        val account = FakeSigner(SIGNER)
        val signer = device(passkey = false, accountId = SIGNER, seedSigner = { account }).signer()

        assertTrue("se esperaba la cuenta: $signer", signer is WalletSigner.Account)
        assertSame(account, (signer as WalletSigner.Account).signer)
        assertEquals(SIGNER, signer.address)
    }

    @Test
    fun `sin wallet no hay quien firme`() = runTest {
        assertNull(device(passkey = false, accountId = null, seedSigner = { null }).signer())
        assertNull(device(passkey = true, accountId = null).signer())
    }

    /** Con una frase semilla, sacar la clave tarda. */
    @Test
    fun `para saber la direccion no se saca la clave`() = runTest {
        assertEquals(SIGNER, device(passkey = false, accountId = SIGNER).address())
        assertEquals(PAYER, device(passkey = true, accountId = PAYER).address())
        assertNull(device(passkey = false, accountId = null).address())
    }

    @Test
    fun `el territorio canjeado es el de la invitacion de esa direccion`() {
        val wallet = device(passkey = false, accountId = SIGNER, redeemed = mapOf(SIGNER to TERRITORY))
        assertEquals(TERRITORY, wallet.redeemedTerritory(SIGNER))
        assertNull(wallet.redeemedTerritory(PAYER))
    }

    @Test
    fun `cada wallet escribe por su camino`() = runTest {
        val account = FakeSigner(SIGNER)
        val byAccount = WalletSigner.Account(account).authorize(
            activity = null,
            byAccount = { RaizResult.Success(it) },
            bySmartAccount = { throw AssertionError("una cuenta G no pasa por el kit") },
        )
        assertEquals(RaizResult.Success(account), byAccount)

        val kit = FakeSmartAccountCaller(PAYER)
        val bySmartAccount = WalletSigner.SmartAccount(PAYER) { kit }.authorize<Any>(
            activity = null,
            byAccount = { throw AssertionError("una wallet passkey no firma con una cuenta") },
            bySmartAccount = { RaizResult.Success(it) },
        )
        assertEquals(RaizResult.Success(kit), bySmartAccount)
    }

    @Test
    fun `una wallet passkey sin su kit o con el de otra cuenta no escribe nada`() = runTest {
        val other = FakeSmartAccountCaller(SIGNER)
        for (open in listOf<(android.app.Activity?) -> FakeSmartAccountCaller?>({ null }, { other })) {
            val result = WalletSigner.SmartAccount(PAYER, open).authorize<Unit>(
                activity = null,
                byAccount = { throw AssertionError("una wallet passkey no firma con una cuenta") },
                bySmartAccount = { throw AssertionError("sin su propio kit no se escribe") },
            )
            assertEquals(RaizErrorCode.UNAUTHORIZED, (result as RaizResult.Error).code)
        }
        assertTrue(other.calls.isEmpty())
    }
}

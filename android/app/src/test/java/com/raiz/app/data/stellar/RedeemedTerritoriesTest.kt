package com.raiz.app.data.stellar

import com.raiz.app.data.chain.ChainFailure
import com.raiz.app.data.chain.ChainResult
import com.raiz.app.data.chain.FakeContractInvoker
import com.raiz.app.data.chain.GovernanceClient
import com.raiz.app.data.chain.V2Fixtures
import com.raiz.app.data.chain.V2Fixtures.GOVERNANCE
import com.raiz.app.data.chain.V2Fixtures.PAYER
import com.raiz.app.data.chain.V2Fixtures.SIGNER
import com.raiz.app.data.chain.V2Fixtures.TERRITORY
import com.raiz.app.data.model.RaizErrorCode
import com.raiz.app.data.wallet.DeviceSignerWallet
import com.raiz.app.ui.governance.Residency
import com.raiz.app.ui.governance.resolveResidency
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * C6, apartado 4: el canje guardado en el teléfono caduca. Vale una hora como respaldo de la credencial
 * que la red aún no muestra; pasada la hora manda la red. Sin esto, a quien le revocan la credencial
 * después de canjear la app le dice para siempre que su credencial todavía no aparece.
 */
class RedeemedTerritoriesTest {

    private val hour = 3_600_000L
    private val redeemedAt = 1_800_000_000_000L
    private var now = redeemedAt

    private fun territories(prefs: FakeSharedPreferences) = RedeemedTerritories({ prefs }, "territory:", "at:", now = { now })

    @Test
    fun `el canje vale hasta una hora despues y no mas`() {
        val prefs = FakeSharedPreferences()
        val territories = territories(prefs)
        territories.save(SIGNER, TERRITORY)

        assertEquals(TERRITORY, territories.recent(SIGNER))
        now = redeemedAt + hour - 1
        assertEquals(TERRITORY, territories.recent(SIGNER))
        now = redeemedAt + hour
        assertEquals("justo a la hora todavía vale", TERRITORY, territories.recent(SIGNER))
        now = redeemedAt + hour + 1
        assertNull("un milisegundo después ya no", territories.recent(SIGNER))
        now = redeemedAt + 365 * 24 * hour
        assertNull(territories.recent(SIGNER))

        // Caducar no borra nada: el territorio sigue en el almacén, sin valer como respaldo.
        assertEquals(TERRITORY, prefs.values["territory:$SIGNER"])
    }

    @Test
    fun `un canje guardado sin hora cuenta como caducado`() {
        val prefs = FakeSharedPreferences("territory:$SIGNER" to TERRITORY)
        assertNull(territories(prefs).recent(SIGNER))
        assertEquals(TERRITORY, prefs.values["territory:$SIGNER"])
    }

    @Test
    fun `una hora por delante del reloj del telefono no vale`() {
        val territories = territories(FakeSharedPreferences())
        territories.save(SIGNER, TERRITORY)
        now = redeemedAt - 1
        assertNull("si no, atrasar el reloj lo dejaría valer para siempre", territories.recent(SIGNER))
    }

    @Test
    fun `cada direccion tiene su canje y volver a canjear renueva la hora`() {
        val territories = territories(FakeSharedPreferences())
        territories.save(SIGNER, TERRITORY)
        assertNull(territories.recent(PAYER))

        now = redeemedAt + 2 * hour
        territories.save(PAYER, TERRITORY)
        assertNull(territories.recent(SIGNER))
        assertEquals(TERRITORY, territories.recent(PAYER))

        territories.save(SIGNER, "a1".repeat(32))
        assertEquals("a1".repeat(32), territories.recent(SIGNER))
    }

    @Test
    fun `guardar el canje no toca nada mas del almacen`() {
        val prefs = FakeSharedPreferences("account_id" to SIGNER, "preferred_role" to "RESIDENT")
        territories(prefs).save(SIGNER, TERRITORY)
        assertEquals(
            mapOf("account_id" to SIGNER, "preferred_role" to "RESIDENT", "territory:$SIGNER" to TERRITORY, "at:$SIGNER" to redeemedAt),
            prefs.values,
        )
        assertEquals("el territorio y su hora van en la misma escritura", 1, prefs.edits)
    }

    /** La gobernanza (C5) con la wallet de verdad sobre este almacén: lo que decide `Residency.kt`. */
    @Test
    fun `pasada la hora la residencia es la que diga la red`() = runTest {
        val territories = territories(FakeSharedPreferences())
        territories.save(SIGNER, TERRITORY)
        val wallet = DeviceSignerWallet(
            isPasskey = { false },
            accountId = { SIGNER },
            seedSigner = { null },
            kit = { null },
            redeemed = territories::recent,
        )
        val fake = FakeContractInvoker()
        suspend fun residency() = resolveResidency(GovernanceClient(fake, V2Fixtures.source), wallet, SIGNER)
        val down = { _: Any -> ChainResult.Failed(ChainFailure.Network("sin red")) }

        fake.simulateFails("get_credential", 203L, GOVERNANCE)
        assertEquals(Residency.Redeemed(TERRITORY), residency())
        fake.onSimulate("get_credential", down)
        assertEquals(Residency.Redeemed(TERRITORY), residency())

        now = redeemedAt + hour + 1
        assertEquals("la red no contesta: no se sabe", Residency.Unknown(RaizErrorCode.NETWORK_ERROR), residency())
        fake.simulateFails("get_credential", 203L, GOVERNANCE)
        assertEquals("la red dice que no hay credencial: no es residente", Residency.None, residency())
    }
}

package com.raiz.app.data.pocket

import android.security.keystore.KeyProperties
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Lo que se le pide al Keystore. Que lo cumpla lo mira [SecondSignatureTest], que va en un teléfono. */
@RunWith(RobolectricTestRunner::class)
class KeySpecTest {
    /** [TM-PKT-93] */
    @Test
    fun `P-256, solo para firmar, un uso, el reto del bolsillo y sin StrongBox`() {
        val pocket = PocketRef(PocketFixtures.deployment.networkPassphrase, PocketFixtures.POCKET, PocketFixtures.POCKET_ID)
        val alias = KeystoreEnvelopeKeys.alias(PocketFixtures.POCKET_ID, 3)
        val spec = KeystoreEnvelopeKeys.keySpec(alias, Attestation.challenge(pocket))
        assertEquals("raiz.pocket/${PocketFixtures.POCKET_ID}/3", spec.keystoreAlias)
        assertEquals("secp256r1", (spec.algorithmParameterSpec as ECGenParameterSpec).name)
        assertEquals(KeyProperties.PURPOSE_SIGN, spec.purposes)
        assertEquals(listOf(KeyProperties.DIGEST_SHA256), spec.digests.toList())
        assertEquals(1, spec.maxUsageCount)
        assertArrayEquals(Attestation.challenge(pocket), spec.attestationChallenge)
        assertFalse(spec.isStrongBoxBacked)
        assertFalse("la huella la pide la app", spec.isUserAuthenticationRequired)
    }
}

package com.raiz.app.data.pocket

import android.security.keystore.KeyProperties
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lo que se mira antes de separar dinero en un teléfono que no podría usarlo. */
class KeyPrecheckTest {
    /** [TM-PKT-91] */
    @Test
    fun `sin Android 12 o con un almacen de llaves viejo no se ofrece`() {
        assertTrue(KeyPrecheck.phone(sdk = 31, keystoreVersion = 100))
        // Los tres teléfonos probados: moto g04, OPPO y Samsung.
        for ((sdk, keystore) in listOf(34 to 200, 36 to 200, 36 to 300)) assertTrue(KeyPrecheck.phone(sdk, keystore))
        assertFalse("Android 11", KeyPrecheck.phone(sdk = 30, keystoreVersion = 100))
        assertFalse("Keymaster 4.1", KeyPrecheck.phone(sdk = 34, keystoreVersion = 41))
        assertFalse("sin almacén en el hardware", KeyPrecheck.phone(sdk = 34, keystoreVersion = 0))
    }

    /** [TM-PKT-92] */
    @Test
    fun `una llave de software o sin limite de usos no vale`() {
        assertTrue(KeyPrecheck.key(KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT, 1))
        assertTrue(KeyPrecheck.key(KeyProperties.SECURITY_LEVEL_STRONGBOX, 1))
        for (level in listOf(
            KeyProperties.SECURITY_LEVEL_SOFTWARE,
            KeyProperties.SECURITY_LEVEL_UNKNOWN,
            KeyProperties.SECURITY_LEVEL_UNKNOWN_SECURE,
        )) assertFalse("$level", KeyPrecheck.key(level, 1))
        for (uses in listOf(KeyProperties.UNRESTRICTED_USAGE_COUNT, 0, 2)) {
            assertFalse("$uses", KeyPrecheck.key(KeyProperties.SECURITY_LEVEL_TRUSTED_ENVIRONMENT, uses))
        }
    }
}

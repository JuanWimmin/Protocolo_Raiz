package com.raiz.build

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * La versión de la app que sale del tag (plan del SOW 2, 9.2). [ReleaseVersion] es la clase de
 * android/buildSrc que usa app/build.gradle.kts: este test la compila desde la misma carpeta.
 */
class ReleaseVersionTest {

    @Test
    fun `una beta, una candidata y la final`() {
        assertVersion("0.5.0-beta.1", 50_021, ReleaseVersion.fromTag("v0.5.0-beta.1"))
        assertVersion("0.5.0-rc.2", 50_062, ReleaseVersion.fromTag("v0.5.0-rc.2"))
        assertVersion("0.5.0", 50_099, ReleaseVersion.fromTag("v0.5.0"))
        assertVersion("1.12.7-beta.19", 1_120_739, ReleaseVersion.fromTag("v1.12.7-beta.19"))
    }

    @Test
    fun `sin tag, la de desarrollo es la 0_5_0-dev con el código de la primera beta menos uno`() {
        val firstBeta = ReleaseVersion.fromTag("v0.5.0-beta.1")
        for (tag in listOf(null, "")) {
            val dev = ReleaseVersion.resolve(tag)
            assertVersion("0.5.0-dev", firstBeta.code - 1, dev)
        }
        assertEquals("v0.5.0-beta.1", ReleaseVersion.DEV_BASE_TAG)
        assertVersion("0.5.0-rc.1", 50_061, ReleaseVersion.resolve("v0.5.0-rc.1"))
    }

    @Test
    fun `el versionCode crece de la beta a la candidata y a la final, y sigue en la versión siguiente`() {
        val ordered = listOf(
            ReleaseVersion.development(),
            ReleaseVersion.fromTag("v0.5.0-beta.1"),
            ReleaseVersion.fromTag("v0.5.0-beta.2"),
            ReleaseVersion.fromTag("v0.5.0-beta.19"),
            ReleaseVersion.fromTag("v0.5.0-rc.1"),
            ReleaseVersion.fromTag("v0.5.0-rc.19"),
            ReleaseVersion.fromTag("v0.5.0"),
            ReleaseVersion.fromTag("v0.5.1-beta.1"),
            ReleaseVersion.fromTag("v0.5.1"),
            ReleaseVersion.fromTag("v0.5.99"),
            ReleaseVersion.fromTag("v0.6.0-beta.1"),
            ReleaseVersion.fromTag("v0.99.99"),
            ReleaseVersion.fromTag("v1.0.0-beta.1"),
            ReleaseVersion.fromTag("v1.0.0"),
        )
        ordered.zipWithNext { lower, higher ->
            assertTrue("$lower va antes que $higher", lower.code < higher.code)
        }
    }

    @Test
    fun `todas quedan por encima del versionCode 4 de la 0_4_0`() {
        val versionCode040 = 4
        for (version in listOf(ReleaseVersion.development(), ReleaseVersion.fromTag("v0.5.0-beta.1"))) {
            assertTrue("$version tiene que pasar del $versionCode040 de la 0.4.0", version.code > versionCode040)
        }
    }

    @Test
    fun `un tag con otra forma no da versión`() {
        val wrong = listOf(
            "v0.5.0-alpha.1", // el alpha es de los contratos: no compila APK
            "0.5.0", "V0.5.0", "v0.5", "v0.5.0.1", "v0.5.0-beta", "v0.5.0-beta.", "v0.5.0-rc",
            "v0.5.0-beta.1-rc.1", "v0.5.0+1", "v0.5.0-BETA.1", " v0.5.0", "v0.5.0 ", "v0.5.0\n",
            "v00.5.0", "v0.05.0", "v0.5.00", "v0.5.0-beta.01", "v-1.5.0", "dev",
        )
        for (tag in wrong) {
            assertThrows("\"$tag\" no es un tag de la app", IllegalArgumentException::class.java) {
                ReleaseVersion.resolve(tag)
            }
        }
    }

    @Test
    fun `N de 1 a 19, menor y parche de 0 a 99 y el tope de Google Play`() {
        val outOfRange = listOf(
            "v0.5.0-beta.0", "v0.5.0-beta.20", "v0.5.0-rc.0", "v0.5.0-rc.20", "v0.5.0-rc.123456",
            "v0.100.0", "v0.5.100", "v2100.0.0", "v99999999999.0.0",
        )
        for (tag in outOfRange) {
            assertThrows("\"$tag\" se sale del versionCode", IllegalArgumentException::class.java) {
                ReleaseVersion.fromTag(tag)
            }
        }
        assertVersion("2099.99.99", 2_099_999_999, ReleaseVersion.fromTag("v2099.99.99"))
        assertTrue(ReleaseVersion.fromTag("v2099.99.99").code <= ReleaseVersion.MAX_VERSION_CODE)
    }

    private fun assertVersion(name: String, code: Int, version: ReleaseVersion) {
        assertEquals("versionName", name, version.name)
        assertEquals("versionCode de $name", code, version.code)
    }
}

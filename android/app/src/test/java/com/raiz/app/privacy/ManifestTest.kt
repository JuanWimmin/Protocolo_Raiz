package com.raiz.app.privacy

import java.io.File
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

/**
 * Lo que la app le pide al teléfono y lo que deja abierto a otras apps, en el manifiesto ya fusionado con los de las bibliotecas. Si
 * una actualización añade algo, este test lo dice, y lo decide una persona.
 *
 * Mira la app de desarrollo. La del Release sale del mismo manifiesto, sin `PreviewActivity`.
 */
class ManifestTest {
    private val manifest = File(
        javaClass.classLoader!!.getResourceAsStream("com/android/tools/test_config.properties")
            .use { Properties().apply { load(it) } }.getProperty("android_merged_manifest"),
    ).let { DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(it).documentElement }

    private fun all(tag: String, inside: Element = manifest): List<Element> =
        inside.getElementsByTagName(tag).run { List(length) { item(it) as Element } }

    /** Cada uno, con quién lo puede abrir: nadie más que la app, cualquiera, o solo quien tenga ese permiso. */
    private fun components(tag: String): Map<String, String> = all(tag).associate {
        val access = when {
            it.getAttribute("android:exported") != "true" -> "la app"
            it.getAttribute("android:permission").isEmpty() -> "cualquiera"
            else -> it.getAttribute("android:permission").substringAfterLast('.')
        }
        it.getAttribute("android:name") to access
    }

    /** [TM-PKT-230] */
    @Test
    fun `los permisos y servicios son estos y ninguno mas`() {
        assertEquals(
            setOf(
                "android.permission.INTERNET",
                "android.permission.CAMERA",
                // La biblioteca del mapa pinta dónde está la persona, si ella lo permite.
                "android.permission.ACCESS_FINE_LOCATION",
                "android.permission.ACCESS_COARSE_LOCATION",
                "android.permission.ACCESS_WIFI_STATE",
                "android.permission.USE_BIOMETRIC",
                "android.permission.USE_FINGERPRINT",
                // Saber si hay señal, y cobrar lo pendiente también después de reiniciar.
                "android.permission.ACCESS_NETWORK_STATE",
                "android.permission.RECEIVE_BOOT_COMPLETED",
                // De AndroidX: solo la tiene la propia app.
                "com.raiz.app.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
            ),
            (all("uses-permission") + all("uses-permission-sdk-23")).map { it.getAttribute("android:name") }.toSet(),
        )
        assertEquals(
            mapOf(
                "com.raiz.app.data.pocket.SettleJobService" to "BIND_JOB_SERVICE",
                "androidx.credentials.playservices.CredentialProviderMetadataHolder" to "la app",
                "com.google.android.gms.auth.api.signin.RevocationBoundService" to "REVOCATION_NOTIFICATION",
                "com.mapbox.common.LifecycleService" to "la app",
            ),
            components("service"),
        )
        assertEquals(
            mapOf("com.mapbox.common.location.LocationUpdatesReceiver" to "la app", "androidx.profileinstaller.ProfileInstallReceiver" to "DUMP"),
            components("receiver"),
        )
        assertEquals(mapOf("androidx.startup.InitializationProvider" to "la app"), components("provider"))
    }

    @Test
    fun `desde fuera solo se abre la pantalla principal`() {
        val screens = components("activity") + components("activity-alias")
        assertEquals(setOf(MAIN), screens.filterValues { it != "la app" }.keys - "androidx.compose.ui.tooling.PreviewActivity")
        val main = all("activity").single { it.getAttribute("android:name") == MAIN }
        val ways = listOf("action", "category", "data").flatMap { tag -> all(tag, main).map { "$tag ${it.getAttribute("android:name")}" } }
        assertEquals("desde el menú, y no con un enlace", listOf("action android.intent.action.MAIN", "category android.intent.category.LAUNCHER"), ways)
    }

    /** La biblioteca lo pide tumbado, también con el teléfono de pie. */
    @Test
    fun `el lector de QR se abre como este el telefono`() {
        val reader = all("activity").single { it.getAttribute("android:name") == "com.journeyapps.barcodescanner.CaptureActivity" }
        assertEquals("unspecified", reader.getAttribute("android:screenOrientation"))
    }

    /** Lo que dicen esos archivos lo miran [BackupRulesTest] y `NetworkTrustTest`. Aquí, que la app los usa. */
    @Test
    fun `sus datos no se copian a otro telefono y solo cree a las autoridades de Android`() {
        val used = listOf("allowBackup", "dataExtractionRules", "fullBackupContent", "networkSecurityConfig")
        assertEquals(
            listOf("false", "@xml/data_extraction_rules", "@xml/backup_rules", "@xml/network_security_config"),
            used.map { all("application").single().getAttribute("android:$it") },
        )
    }

    private companion object {
        const val MAIN = "com.raiz.app.MainActivity"
    }
}

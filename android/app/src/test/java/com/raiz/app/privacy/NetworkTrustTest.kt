package com.raiz.app.privacy

import com.raiz.app.copyAuthorities
import java.io.File
import java.security.KeyStore
import java.security.cert.CertificateFactory
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

/**
 * La app solo cree a las autoridades de certificados que trae Android. Con una instalada en el teléfono (por su dueño, por una
 * empresa o por alguien que lo tuvo en la mano) se podría leer y cambiar lo que la app habla con la red. En depuración valen,
 * para poder mirar el tráfico.
 */
class NetworkTrustTest {

    private fun Element.all(tag: String): List<Element> = getElementsByTagName(tag).let { found -> (0 until found.length).map { found.item(it) as Element } }

    private fun Element.anchors(): List<String> = all("certificates").map { it.getAttribute("src") }

    @Test
    fun `la configuracion de red no confia en las autoridades del usuario`() {
        val config = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/network_security_config.xml")).documentElement

        assertEquals("versión publicada", listOf("system"), config.all("base-config").single().anchors())
        assertEquals("depuración", listOf("user"), config.all("debug-overrides").single().anchors())
        assertEquals("ninguna otra regla", listOf("system", "user"), config.anchors())
    }

    @Test
    fun `el almacen de la app tampoco las copia`() {
        val authority = File("src/main/res/raw/sectigo_intermediate.pem").inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) }
        fun store() = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null, null) }
        val android = store().apply { listOf("system:00673b5b.0", "user:9a5ba575.0", "otra").forEach { setCertificateEntry(it, authority) } }
        fun copied(user: Boolean) = store().also { copyAuthorities(android, it, user) }.aliases().toList().sorted()

        assertEquals("versión publicada", listOf("system:00673b5b.0"), copied(user = false))
        assertEquals("depuración", listOf("system:00673b5b.0", "user:9a5ba575.0"), copied(user = true))
    }
}

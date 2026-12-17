package com.raiz.app.privacy

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

/**
 * Las copias de seguridad y el paso a otro teléfono dejan fuera los tres archivos cifrados. Su clave no sale del teléfono: en otro
 * no se podrían abrir, y los dos primeros guardan la wallet.
 */
class BackupRulesTest {

    private val encrypted = setOf("raiz_wallet.xml", "raiz_deposit.xml", "stellar_smart_account_prefs.xml")

    private fun excluded(file: String, section: String): Set<String> {
        val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/$file")).documentElement
        val rules = if (root.tagName == section) root else root.getElementsByTagName(section).item(0) as Element
        val excludes = rules.getElementsByTagName("exclude")
        return (0 until excludes.length).map { excludes.item(it) as Element }
            .onEach { assertEquals("sharedpref", it.getAttribute("domain")) }
            .map { it.getAttribute("path") }.toSet()
    }

    @Test
    fun `ninguna copia lleva los archivos cifrados`() {
        assertEquals("Android 11 o anterior", encrypted, excluded("backup_rules.xml", "full-backup-content"))
        assertEquals("copia en la nube", encrypted, excluded("data_extraction_rules.xml", "cloud-backup"))
        assertEquals("paso a otro teléfono", encrypted, excluded("data_extraction_rules.xml", "device-transfer"))
    }
}

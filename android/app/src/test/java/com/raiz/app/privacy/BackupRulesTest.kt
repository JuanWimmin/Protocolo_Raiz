package com.raiz.app.privacy

import com.raiz.app.data.pocket.DeviceLedgerMarkStorage
import com.raiz.app.data.pocket.DevicePocketStorage
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element

/**
 * Las copias de seguridad y el paso a otro teléfono dejan fuera los archivos cifrados. Su clave no sale del teléfono: en otro no se
 * podrían abrir, y los dos primeros guardan la wallet. Tampoco llevan el ledger y el reloj del pago sin señal, que solo valen en
 * este.
 */
class BackupRulesTest {

    private val onlyHere = setOf(
        "raiz_wallet.xml", "raiz_deposit.xml", "stellar_smart_account_prefs.xml", "raiz_pocket.xml", "raiz_ledger.xml",
    )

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
        assertEquals("Android 11 o anterior", onlyHere, excluded("backup_rules.xml", "full-backup-content"))
        assertEquals("copia en la nube", onlyHere, excluded("data_extraction_rules.xml", "cloud-backup"))
        assertEquals("paso a otro teléfono", onlyHere, excluded("data_extraction_rules.xml", "device-transfer"))
    }

    /** Un archivo que cambie de nombre quedaría en las copias sin que nadie lo notara. */
    @Test
    fun `los nombres son los que usa la app`() {
        val used = listOf(DevicePocketStorage.FILE_NAME, DeviceLedgerMarkStorage.FILE_NAME)
        assertEquals(emptyList<String>(), used.filter { "$it.xml" !in onlyHere })
    }
}

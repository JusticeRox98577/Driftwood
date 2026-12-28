package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** Android's backups leave out secrets and what stays on the car (res/xml/backup_rules.xml, data_extraction_rules.xml). */
class BackupRulesTest {
    private fun excluded(file: String, section: String): Set<String> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/xml/$file"))
        val el = doc.getElementsByTagName(section).also { assertEquals(1, it.length) }.item(0) as org.w3c.dom.Element
        val ex = el.getElementsByTagName("exclude")
        return (0 until ex.length).map { ex.item(it) as org.w3c.dom.Element }
            .map { "${it.getAttribute("domain")}/${it.getAttribute("path")}" }.toSet()
    }

    private val old = excluded("backup_rules.xml", "full-backup-content")

    @Test fun secretsAndPlacesStayOut() {
        val must = listOf("chargers", "copilot", "nova", org.oceanlive.nova.send.SendSecret.PREFS, "nova_route", org.oceanlive.nova.media.PlayedStore.FILE, "open_parts", "car_health").map { "sharedpref/$it.xml" } +
            listOf("file/profiles/", "file/adbkey/", "file/trips.json", "file/trips_open.json", "file/service.json")
        for (m in must) assertTrue(m, m in old)
    }

    @Test fun bothRuleFilesAgree() {
        assertEquals(old, excluded("data_extraction_rules.xml", "cloud-backup"))
        assertEquals(old, excluded("data_extraction_rules.xml", "device-transfer"))
    }

    @Test fun manifestUsesThem() {
        val m = File("src/main/AndroidManifest.xml").readText()
        assertTrue(m.contains("android:fullBackupContent=\"@xml/backup_rules\""))
        assertTrue(m.contains("android:dataExtractionRules=\"@xml/data_extraction_rules\""))
    }
}

package org.oceanlive.nova.icc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkFileTest {
    private val info = ApkFile.Info("org.videolan.vlc", "VLC", "3.7.2", 13070200, 51_460_280)

    @Test fun updateOrNewInstall() {
        assertEquals(ApkFile.Kind.NEW, ApkFile.kind(null, 5))
        assertEquals(ApkFile.Kind.UPDATE, ApkFile.kind(4, 5))
        assertEquals(ApkFile.Kind.SAME, ApkFile.kind(5, 5))
        assertEquals(ApkFile.Kind.OLDER, ApkFile.kind(6, 5))
    }

    @Test fun actionText() {
        assertEquals("Install", ApkFile.actionText(ApkFile.Kind.NEW))
        assertEquals("Update", ApkFile.actionText(ApkFile.Kind.UPDATE))
        assertEquals("Reinstall", ApkFile.actionText(ApkFile.Kind.SAME))
        assertEquals("Try anyway", ApkFile.actionText(ApkFile.Kind.OLDER))
    }

    @Test fun sizeText() {
        assertEquals("512 B", ApkFile.sizeText(512))
        assertEquals("850 KB", ApkFile.sizeText(850_400))
        assertEquals("51.5 MB", ApkFile.sizeText(51_460_280))
        assertEquals("1.2 GB", ApkFile.sizeText(1_200_000_000))
    }

    @Test fun versionAndLabelText() {
        assertEquals("3.7.2 (13070200)", ApkFile.versionText("3.7.2", 13070200))
        assertEquals("build 42", ApkFile.versionText(null, 42))
        assertEquals("build 42", ApkFile.versionText("  ", 42))
        assertEquals("VLC", ApkFile.labelText(" VLC ", "org.videolan.vlc"))
        assertEquals("org.videolan.vlc", ApkFile.labelText(null, "org.videolan.vlc"))
        assertEquals("org.videolan.vlc", ApkFile.labelText("", "org.videolan.vlc"))
    }

    @Test fun summarySaysNewOrUpdate() {
        assertEquals("Version 3.7.2 (13070200) · 51.5 MB\nNew install.", ApkFile.summary(info, null, null))
        assertEquals("Version 3.7.2 (13070200) · 51.5 MB\nUpdates the installed 3.6.0 (13060000).",
            ApkFile.summary(info, 13060000, "3.6.0"))
        assertTrue(ApkFile.summary(info, 13070200, "3.7.2").endsWith("Same version as installed: reinstalls it."))
        assertTrue(ApkFile.summary(info, 13080000, null).contains("Older than the installed build 13080000"))
    }

    @Test fun zipHeader() {
        assertTrue(ApkFile.looksLikeZip(byteArrayOf(0x50, 0x4B, 3, 4, 20)))
        assertFalse(ApkFile.looksLikeZip("%PDF".toByteArray()))
        assertFalse(ApkFile.looksLikeZip(byteArrayOf(0x50, 0x4B)))
    }

    @Test fun pickerOffersApksThenAnyFile() {
        assertEquals(listOf("application/vnd.android.package-archive", "*/*"), ApkFile.PICK_TYPES.toList())
    }
}

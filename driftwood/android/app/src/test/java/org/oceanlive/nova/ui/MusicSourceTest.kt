package org.oceanlive.nova.ui

import org.junit.Assert.*
import org.junit.Test

class MusicSourceTest {
    @Test fun onlyAnUnambiguousPlayerCanLaunchAutomatically() {
        val apps = mapOf("a" to "Internet Radio", "b" to "Radio", "files" to "USB Files", "music" to "USB Music")
        assertNull(MusicSource.RADIO.resolve(apps, null))
        assertEquals("a", MusicSource.RADIO.resolve(apps, "a"))
        assertNull(MusicSource.RADIO.resolve(apps, "removed"))
        assertEquals("music", MusicSource.USB.resolve(apps, null))
        assertNull(MusicSource.PODCASTS.resolve(apps, null))
    }
    @Test fun customChoiceOverridesAutomaticSelectionAndRemovalRestoresIt() {
        val players = mapOf("de.danoeh.antennapod" to "AntennaPod", "other" to "Preferred player")
        assertEquals("other", MusicSource.PODCASTS.resolve(players, "other"))
        assertEquals("de.danoeh.antennapod", MusicSource.PODCASTS.resolve(players - "other", "other"))
        assertFalse(MusicSource.COAST.matches("another", "CoastPlay"))
        assertTrue(MusicSource.COAST.matches("com.coastplay", "Player"))
    }
}

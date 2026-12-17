package org.oceanlive.nova.update

import org.junit.Assert.assertEquals
import org.junit.Test

class InstallResultTextTest {
    private val own = "org.oceanlive.nova"

    @Test fun novaAndCoastPlayKeepTheirWording() {
        assertEquals("Driftwood app updated", installResultText(own, own, "Driftwood", ok = true, why = null))
        assertEquals("Driftwood app updated", installResultText(null, own, null, ok = true, why = null))
        assertEquals("Driftwood app update failed: declined", installResultText(own, own, "Driftwood", ok = false, why = null))
        assertEquals("CoastPlay updated", installResultText("com.coastplay", own, "CoastPlay", ok = true, why = null))
        assertEquals("CoastPlay update failed: INSTALL_FAILED_X",
            installResultText("com.coastplay.hudtest", own, null, ok = false, why = "INSTALL_FAILED_X"))
    }

    @Test fun anyOtherAppIsNamedByItsLabelOrPackage() {
        assertEquals("VLC installed", installResultText("org.videolan.vlc", own, "VLC", ok = true, why = null))
        assertEquals("org.videolan.vlc didn't install: Session was abandoned",
            installResultText("org.videolan.vlc", own, null, ok = false, why = "Session was abandoned"))
        assertEquals("com.coastplayer installed", installResultText("com.coastplayer", own, null, ok = true, why = null))
    }
}

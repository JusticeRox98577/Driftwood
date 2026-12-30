package org.oceanlive.nova.icc

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppMarginTest {
    @Test fun onlyOtherAppsGetTheMargin() {
        val nova = "org.oceanlive.nova"
        assertTrue(AppMargin.ownLayout(nova, nova))
        assertTrue(AppMargin.ownLayout("com.tomtom.ivi.fisker.product.fiskerapp", nova))
        assertTrue(AppMargin.ownLayout("com.android.settings", nova))
        assertTrue("no jump between CoastPlay and Driftwood", AppMargin.ownLayout("com.coastplay", nova))
        assertFalse(AppMargin.ownLayout("app.organicmaps", nova))
        assertFalse(AppMargin.ownLayout("com.iternio.abrpapp", nova))
        assertFalse(AppMargin.ownLayout("org.mozilla.firefox", nova))
        assertFalse(AppMargin.ownLayout("com.android.chrome", nova))        // an app like any other, whatever its name
    }

    @Test fun marginMatchesTheDock() {
        org.junit.Assert.assertEquals(35, AppMargin.marginPx(44, 0.8f))     // the ICC: 128 dpi, dock 44 dp
        org.junit.Assert.assertEquals(0, AppMargin.marginPx(0, 0.8f))
    }
}

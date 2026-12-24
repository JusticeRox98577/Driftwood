package org.oceanlive.nova

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The owner's preview features (the redesigned Road view, the mini radar) ship only in the owner's build (iccFast):
 * off by default, on in iccFast, and explicitly off again in iccPublic (which copies iccFast with initWith).
 */
class OwnerPreviewGateTest {
    private val gradle: String by lazy { listOf(File("build.gradle.kts"), File("app/build.gradle.kts")).first { it.exists() }.readText() }

    private fun block(name: String): String {
        val start = gradle.indexOf(name)
        assertTrue("$name in build.gradle.kts", start >= 0)
        var depth = 0
        var i = gradle.indexOf('{', start)
        val from = i
        while (i < gradle.length) {
            if (gradle[i] == '{') depth++
            if (gradle[i] == '}') { depth--; if (depth == 0) return gradle.substring(from, i + 1) }
            i++
        }
        error("unclosed $name")
    }

    private fun flag(b: String): String? =
        Regex("""buildConfigField\("boolean", "OWNER_PREVIEW_FEATURES", "(true|false)"\)""").find(b)?.groupValues?.get(1)

    @Test fun onlyTheOwnerBuildHasThem() {
        assertEquals("false", flag(block("defaultConfig")))
        assertEquals("true", flag(block("create(\"iccFast\")")))
        assertEquals("false", flag(block("create(\"iccPublic\")")))
        assertTrue(block("create(\"iccPublic\")").contains("initWith(getByName(\"iccFast\"))"))
    }

    @Test fun theTestersBuildIsThePublicOneWithThePreviewFeatures() {
        val b = block("create(\"iccTester\")")
        assertTrue(b.contains("initWith(getByName(\"iccPublic\"))"))
        assertEquals("true", flag(b))
        // nothing of the owner's: the key, the device id and the update target stay the public build's
        for (own in listOf("NOVA_OWNER_KEY", "NOVA_ICC_TEST", "signingConfig", "update_app_target")) assertTrue(own, !b.contains(own))
    }

    @Test fun untriedCarCommandsNeedTheOwnersOwnBuild() {
        assertEquals(BuildConfig.OWNER_PREVIEW_FEATURES && BuildConfig.NOVA_ICC_TEST, OwnerPreview.untriedCommands)
        val base = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val gated = File(base, "org/oceanlive/nova/icc/GatedWrites.kt").readText()
        assertEquals(2, Regex("ownerBuild(: \\(\\) -> Boolean)? = \\{ org\\.oceanlive\\.nova\\.OwnerPreview\\.untriedCommands }").findAll(gated).count())
    }

    @Test fun theScreensAskTheGate() {
        val base = listOf(File("src/main/java"), File("app/src/main/java")).first { it.exists() }
        val road = File(base, "org/oceanlive/nova/ui/RoadScreen.kt").readText()
        assertTrue(road.contains("ownerDesign: Boolean = org.oceanlive.nova.OwnerPreview.enabled"))
        val mini = File(base, "org/oceanlive/nova/icc/MiniRadarOverlay.kt").readText()
        assertTrue(mini.contains("org.oceanlive.nova.OwnerPreview.enabled && "))
        val pref = File(base, "org/oceanlive/nova/ui/RadarScreen.kt").readText()
        assertTrue(pref.contains("on && org.oceanlive.nova.OwnerPreview.enabled"))
        assertEquals(BuildConfig.OWNER_PREVIEW_FEATURES, OwnerPreview.enabled)
    }
}

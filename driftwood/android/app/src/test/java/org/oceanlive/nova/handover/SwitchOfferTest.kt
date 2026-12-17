package org.oceanlive.nova.handover

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.oceanlive.nova.link.Gear
import org.oceanlive.nova.update.isUpdateServer

class SwitchOfferTest {
    private val sha = "a".repeat(64)
    private fun manifest(
        pkg: String = "org.oceanlive.nova", versionCode: Long = 10_000_007, signer: String = SwitchPins.PUBLIC_CERT,
        url: String = "https://hardware.oceanlive.org/api/updates/file/91", size: Long = 101_000_000, sha256: String = sha, minSdk: Int = 26,
    ) = JSONObject().put("format", 1).put("package", pkg).put("target", "app-icc-public").put("channel", "stable")
        .put("versionCode", versionCode).put("versionName", "1.0.0").put("build", 7).put("url", url).put("sha256", sha256)
        .put("size", size).put("minSdk", minSdk).put("signer", signer).put("notes", "").put("published", "2026-12-01")

    private fun answer(m: JSONObject?) = JSONObject().put("update", JSONObject.NULL)
        .apply { if (m != null) put("switch", JSONObject().put("manifest", m)) }.toString()

    @Test fun readsTheSwitchManifest() {
        val m = SwitchOffer.parse(answer(manifest()))
        assertNotNull(m)
        assertEquals("org.oceanlive.nova", m!!.pkg)
        assertEquals(10_000_007L, m.versionCode)
        assertEquals(101_000_000L, m.size)
        assertEquals(SwitchPins.PUBLIC_CERT, m.signer)
        assertNull(SwitchOffer.problem(m, 27, ::isUpdateServer))
    }

    @Test fun noSwitchMeansNoOffer() {
        assertNull(SwitchOffer.parse(answer(null)))
        assertNull(SwitchOffer.parse("""{"update":null}"""))
        assertNull(SwitchOffer.parse("not json"))
        assertNull(SwitchOffer.parse(""))
        assertNull(SwitchOffer.parse("""{"update":null,"switch":{}}"""))
        assertNull(SwitchOffer.parse("""{"update":null,"switch":{"manifest":{"package":"org.oceanlive.nova"}}}"""))
    }

    @Test fun anUpdateWithASwitchIsTheOwnersChannel() {
        val o = JSONObject(answer(manifest())).put("update", JSONObject().put("id", 1).put("target", "app-icc"))
        assertNull(SwitchOffer.parse(o.toString()))
    }

    @Test fun refusesAManifestThatIsntPublicNova() {
        fun problem(m: JSONObject) = SwitchOffer.problem(SwitchOffer.parse(answer(m))!!, 27, ::isUpdateServer)
        assertNotNull(problem(manifest(pkg = "org.oceanlive.other")))
        assertNotNull(problem(manifest(signer = "bdbb0240218880c56bf70897e4f9ffe1baf00bfd7d54ee373773d3a4224107e1")))
        assertNotNull(problem(manifest(versionCode = 101_089)))
        assertNotNull(problem(manifest(versionCode = 9_999_999)))
        assertNull(problem(manifest(versionCode = 10_000_000)))
        assertNotNull(problem(manifest(sha256 = "")))
        assertNotNull(problem(manifest(sha256 = "xyz")))
        assertNotNull(problem(manifest(size = 0)))
        assertNotNull(problem(manifest(size = SwitchPins.MAX_APK_BYTES + 1)))
        assertNotNull(problem(manifest(url = "http://hardware.oceanlive.org/api/updates/file/91")))
        assertNotNull(problem(manifest(url = "https://example.com/nova.apk")))
        assertNotNull(problem(manifest(url = "https://hardware.oceanlive.org@example.com/nova.apk")))
        assertNotNull(problem(manifest(minSdk = 30)))
    }

    @Test fun signerWithColonsAndCapitalsIsTheSame() {
        val colons = SwitchPins.PUBLIC_CERT.uppercase().chunked(2).joinToString(":")
        assertNull(SwitchOffer.problem(SwitchOffer.parse(answer(manifest(signer = colons)))!!, 27, ::isUpdateServer))
    }

    @Test fun roundTripsThroughItsSavedForm() {
        val m = SwitchOffer.parse(answer(manifest()))!!
        assertEquals(m, PublicManifest.fromJson(m.toJson()))
    }

    /* ---- the card ---- */

    private val now = 1_800_000_000_000L
    private fun card(test: Boolean = true, system: Boolean = false, offered: Boolean = true, gear: Gear? = Gear.P,
                     speed: Int? = 0, later: Long = 0) = SwitchDecision.card(test, system, offered, gear, speed, later, now)

    @Test fun showsOnlyInTheTestBuildWithAnOfferInPark() {
        assertEquals(SwitchCard.SHOW, card())
        assertEquals(SwitchCard.SHOW, card(speed = null))
        assertEquals(SwitchCard.HIDE, card(test = false))
        assertEquals(SwitchCard.HIDE, card(offered = false))
        assertEquals(SwitchCard.HIDE, card(system = true))
    }

    @Test fun neverOutsidePark() {
        for (g in listOf(Gear.D, Gear.R, Gear.N, Gear.UNKNOWN, null)) assertEquals("$g", SwitchCard.WAIT_PARK, card(gear = g))
        assertEquals(SwitchCard.WAIT_PARK, card(speed = 1))
        assertEquals(SwitchCard.WAIT_PARK, card(speed = 500))
        // never shown on the owner's car, in any gear
        for (g in listOf(Gear.P, Gear.D, null)) assertEquals(SwitchCard.HIDE, card(offered = false, gear = g))
    }

    @Test fun laterWaitsADay() {
        val until = SwitchDecision.laterUntil(now)
        assertEquals(now + 24L * 3600 * 1000, until)
        assertEquals(SwitchCard.HIDE, card(later = until))
        assertEquals(SwitchCard.SHOW, SwitchDecision.card(true, false, true, Gear.P, 0, until, until))
        assertEquals(SwitchCard.SHOW, SwitchDecision.card(true, false, true, Gear.P, 0, until, until + 1))
        // a "Later" far in the future (a clock that jumped back) doesn't hide it for ever
        assertEquals(SwitchCard.SHOW, card(later = now + 10L * 24 * 3600 * 1000))
    }

    /* ---- APK checks ---- */

    private val pub = SwitchPins.PUBLIC_CERT
    private val test = "bdbb0240218880c56bf70897e4f9ffe1baf00bfd7d54ee373773d3a4224107e1"

    @Test fun publicNovaApk() {
        assertNull(ApkCheck.publicNova("org.oceanlive.nova", listOf(pub), 10_000_001))
        assertNull(ApkCheck.publicNova("org.oceanlive.nova", listOf(pub.uppercase()), 10_000_001))
        assertNotNull(ApkCheck.publicNova(null, listOf(pub), 10_000_001))
        assertNotNull(ApkCheck.publicNova("org.oceanlive.novaswitch", listOf(pub), 10_000_001))
        assertNotNull(ApkCheck.publicNova("org.oceanlive.nova", listOf(test), 10_000_001))
        assertNotNull(ApkCheck.publicNova("org.oceanlive.nova", listOf(pub, test), 10_000_001))
        assertNotNull(ApkCheck.publicNova("org.oceanlive.nova", emptyList(), 10_000_001))
        assertNotNull(ApkCheck.publicNova("org.oceanlive.nova", null, 10_000_001))
        assertNotNull(ApkCheck.publicNova("org.oceanlive.nova", listOf(pub), 101_089))
    }

    @Test fun helperApk() {
        assertNull(ApkCheck.helper("org.oceanlive.novaswitch", listOf(pub), 1))
        assertNotNull(ApkCheck.helper("org.oceanlive.novaswitch", listOf(test), 1))
        assertNotNull(ApkCheck.helper("org.oceanlive.nova", listOf(pub), 1))
        assertNotNull(ApkCheck.helper("org.oceanlive.novaswitch", null, 1))
        assertNotNull(ApkCheck.helper("org.oceanlive.novaswitch", listOf(pub), 0))
    }

    @Test fun sameFile() {
        assert(ApkCheck.sameFile(sha, 10, sha.uppercase(), 10))
        assert(!ApkCheck.sameFile(sha, 10, sha, 11))
        assert(!ApkCheck.sameFile(sha, 10, "b".repeat(64), 10))
        assert(!ApkCheck.sameFile(sha, 0, sha, 0))
    }

    @Test fun systemApps() {
        assert(isSystemApp(0x1))
        assert(isSystemApp(0x80))
        assert(isSystemApp(0x81 or 0x8000))
        assert(!isSystemApp(0))
        assert(!isSystemApp(0x8000 or 0x4))
    }

    @Test fun theAdbStepsAreTheContractsAndOnlyForNovaSwitch() {
        assertEquals(listOf(
            "appops set org.oceanlive.novaswitch REQUEST_INSTALL_PACKAGES allow",
            "pm grant org.oceanlive.novaswitch android.car.permission.CAR_SPEED",
            "pm enable org.oceanlive.novaswitch/org.oceanlive.novaswitch.HomeAlias",
            "cmd package set-home-activity org.oceanlive.novaswitch/org.oceanlive.novaswitch.HomeAlias",
        ), SwitchPins.ADB_COMMANDS)
        // the home commands are the last ones, and the only ones that touch the home screen
        assertEquals(SwitchPins.ADB_COMMANDS.takeLast(2), SwitchPins.HOME_COMMANDS)
        assert(SwitchPins.PREP_COMMANDS.none { "HomeAlias" in it || "home" in it })
    }

    /* ---- the last steps, in order ---- */

    private class Rec(val parked: Boolean = true, val offered: Boolean = true, val adb: Boolean = true,
                      val settingsFail: Boolean = false, val handOverFail: Boolean = false) : SwitchFinish.Steps {
        val calls = mutableListOf<String>()
        override fun prepare() { calls += "prepare" }
        override fun writeSettings() { calls += "settings"; if (settingsFail) throw java.io.IOException("disk full") }
        override fun parked(): Boolean { calls += "parked"; return parked }
        override fun offered(): Boolean { calls += "offered"; return offered }
        override fun makeHelperHome(): Boolean { calls += "home"; return adb }
        override fun handOver() { calls += "handOver"; if (handOverFail) throw IllegalStateException("no activity") }
        override fun restoreNovaHome() { calls += "restore" }
    }

    @Test fun homeCommandsRunLastRightBeforeTheHandOver() {
        val r = Rec()
        assertNull(SwitchFinish.run(r))
        assertEquals(listOf("prepare", "settings", "parked", "offered", "home", "handOver"), r.calls)
    }

    @Test fun nothingTouchesTheHomeWhenALastCheckStops() {
        val notParked = Rec(parked = false)
        assertEquals(SwitchFinish.PARK_FIRST, SwitchFinish.run(notParked))
        assert("home" !in notParked.calls && "handOver" !in notParked.calls)
        val withdrawn = Rec(offered = false)
        assertEquals(SwitchFinish.NO_OFFER, SwitchFinish.run(withdrawn))
        assert("home" !in withdrawn.calls && "handOver" !in withdrawn.calls)
        val noSettings = Rec(settingsFail = true)
        assert(runCatching { SwitchFinish.run(noSettings) }.isFailure)
        assertEquals(listOf("prepare", "settings"), noSettings.calls)
    }

    @Test fun aFailedHandOverGivesTheHomeBack() {
        val r = Rec(handOverFail = true)
        assert(runCatching { SwitchFinish.run(r) }.isFailure)
        assertEquals(listOf("prepare", "settings", "parked", "offered", "home", "handOver", "restore"), r.calls)
        // without the car's ADB the home was never changed: nothing to give back
        val noAdb = Rec(handOverFail = true, adb = false)
        assert(runCatching { SwitchFinish.run(noAdb) }.isFailure)
        assert("restore" !in noAdb.calls)
    }

    @Test fun homeComesBackAtStartOnlyWhenNovaSwitchIsDoneWithIt() {
        // handedOver, wasHome, novaIsHome, helperInstalled, aliasEnabled
        assert(SwitchDecision.restoreHome(true, true, false, true, false))     // "Not now" / refused hand-over: entry off
        assert(SwitchDecision.restoreHome(true, true, false, false, false))    // Nova Switch gone
        assert(!SwitchDecision.restoreHome(true, true, false, true, true))     // a move is running: left alone
        assert(!SwitchDecision.restoreHome(true, false, false, true, false))   // Nova wasn't the home before
        assert(!SwitchDecision.restoreHome(true, true, true, true, false))     // Nova is the home already
        assert(!SwitchDecision.restoreHome(false, true, false, true, false))   // test Nova never changed the home
        assert(SwitchDecision.homeSettled(true, true, false))
        assert(!SwitchDecision.homeSettled(true, true, true))
        assert(!SwitchDecision.homeSettled(false, false, false))
    }

    /* ---- the owner's own car, and the update row ---- */

    @Test fun ownerOverrideNeverShowsTheCard() {
        for (g in listOf(Gear.P, Gear.D, null))
            assertEquals(SwitchCard.HIDE, SwitchDecision.card(true, false, true, g, 0, 0, now, ownerOverride = true))
        assertEquals(SwitchCard.SHOW, SwitchDecision.card(true, false, true, Gear.P, 0, 0, now, ownerOverride = false))
    }

    @Test fun anySwitchPausesUpdatesVisibly() {
        assert(SwitchOffer.switchSent(answer(manifest())))
        // even one whose manifest the app refuses: the server has still put this car off the list
        assert(SwitchOffer.switchSent(answer(manifest(signer = test))))
        assert(SwitchOffer.switchSent("""{"update":null,"switch":{}}"""))
        assert(!SwitchOffer.switchSent("""{"update":null}"""))
        assert(!SwitchOffer.switchSent("""{"update":{"id":1},"switch":{"manifest":{}}}"""))
        assert(!SwitchOffer.switchSent("not json"))
    }
}

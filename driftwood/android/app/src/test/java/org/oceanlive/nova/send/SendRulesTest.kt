package org.oceanlive.nova.send

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SendRulesTest {
    private fun ip(vararg b: Int) = ByteArray(4) { b[it].toByte() }

    @Test fun tokensAre128RandomBits() {
        val a = SendToken.generate(); val b = SendToken.generate()
        assertEquals(32, a.length)
        assertTrue(SendToken.wellFormed(a))
        assertNotEquals(a, b)
        assertEquals(1000, (1..1000).map { SendToken.generate() }.toSet().size)
    }

    @Test fun tokenShapeAndCompare() {
        val t = "0123456789abcdef0123456789abcdef"
        assertTrue(SendToken.matches(t, t))
        assertFalse(SendToken.matches(t, t.dropLast(1) + "0"))
        assertFalse(SendToken.matches(t, t.uppercase()))
        assertFalse(SendToken.matches(t, null))
        assertFalse(SendToken.matches(t, t + "0"))
        assertFalse(SendToken.wellFormed("0123456789ABCDEF0123456789abcdef"))
        assertFalse(SendToken.wellFormed("../../etc/passwd"))
        assertFalse(SendToken.wellFormed(""))
        assertFalse(SendToken.wellFormed(null))
    }

    @Test fun sessionExpiresIdlesAndCounts() {
        val s = SendSession("a".repeat(32), 1_000)
        assertFalse(s.expired(1_000 + SendLimits.TOKEN_TTL_MS - 1))
        assertTrue(s.expired(1_000 + SendLimits.TOKEN_TTL_MS))
        assertTrue(s.expired(999))                     // a clock going back isn't trusted
        assertFalse(s.idle(1_000 + SendLimits.IDLE_MS - 1))
        s.touch(5_000)
        assertFalse(s.idle(1_000 + SendLimits.IDLE_MS))
        assertTrue(s.idle(5_000 + SendLimits.IDLE_MS))
        repeat(SendLimits.MAX_FILES) { assertTrue(s.reserve()) }
        assertFalse(s.reserve())
        s.release(false)                                // one didn't arrive: its place is free again
        assertTrue(s.reserve())
        repeat(SendLimits.MAX_FILES) { s.release(true) }
        assertEquals(SendLimits.MAX_FILES, s.count)
        assertFalse(s.reserve())
    }

    @Test fun onlyTheExactPathAndTokenExist() {
        val t = SendToken.generate()
        val s = SendSession(t, 0)
        assertEquals(SendRoute.PAGE, SendRouter.route("GET", "/s/$t", s, 1))
        assertEquals(SendRoute.PAGE, SendRouter.route("GET", "/s/$t?x=1", s, 1))
        assertEquals(SendRoute.UPLOAD, SendRouter.route("POST", "/s/$t", s, 1))
        assertEquals(SendRoute.NOT_FOUND, SendRouter.route("PUT", "/s/$t", s, 1))
        assertEquals(SendRoute.NOT_FOUND, SendRouter.route("DELETE", "/s/$t", s, 1))
        assertEquals(SendRoute.NOT_FOUND, SendRouter.route("GET", "/", s, 1))
        assertEquals(SendRoute.NOT_FOUND, SendRouter.route("GET", "/s/", s, 1))
        assertEquals(SendRoute.NOT_FOUND, SendRouter.route("GET", "/s/${SendToken.generate()}", s, 1))
        assertEquals(SendRoute.NOT_FOUND, SendRouter.route("GET", "/s/$t/", s, 1))
        assertEquals(SendRoute.NOT_FOUND, SendRouter.route("GET", "/s/$t/../x", s, 1))
        assertEquals(SendRoute.NOT_FOUND, SendRouter.route("GET", "/S/$t", s, 1))
        assertEquals(SendRoute.NOT_FOUND, SendRouter.route("GET", "/s/${t.uppercase()}", s, 1))
        assertEquals(SendRoute.NOT_FOUND, SendRouter.route("GET", "/x/s/$t", s, 1))
        assertEquals(SendRoute.EXPIRED, SendRouter.route("GET", "/s/$t", s, SendLimits.TOKEN_TTL_MS))
        // the wrong token after expiry still says nothing
        assertEquals(SendRoute.NOT_FOUND, SendRouter.route("GET", "/s/${SendToken.generate()}", s, SendLimits.TOKEN_TTL_MS))
    }

    @Test fun namesAreSafe() {
        assertEquals("photo 1.jpg", SendNames.sanitize("photo 1.jpg"))
        assertEquals("passwd", SendNames.sanitize("../../etc/passwd"))
        assertEquals("evil.apk", SendNames.sanitize("C:\\Users\\me\\evil.apk"))
        assertEquals("file", SendNames.sanitize(".."))
        assertEquals("file", SendNames.sanitize("."))
        assertEquals("file", SendNames.sanitize(""))
        assertEquals("file", SendNames.sanitize(null))
        assertEquals("bashrc", SendNames.sanitize(".bashrc"))               // never hidden
        assertEquals("x_script_.html", SendNames.sanitize("x<script>.html"))
        assertEquals("a_b", SendNames.sanitize("a\u0000b").replace(' ', '_'))
        assertEquals("file_con.txt", SendNames.sanitize("con.txt"))
        assertEquals("caf_.txt", SendNames.sanitize("café.txt"))
        assertEquals("a_b.txt", SendNames.sanitize("a\nb.txt"))
        assertEquals("file", SendNames.sanitize("/"))
        val long = SendNames.sanitize("a".repeat(300) + ".apk")
        assertEquals(120, long.length)
        assertTrue(long.endsWith(".apk"))
        for (raw in listOf("../x", "..\\x", "/abs/x", "x/..", "....", " . . ", "\u202Egnp.apk")) {
            val n = SendNames.sanitize(raw)
            assertFalse(raw, n.contains('/') || n.contains('\\') || n.startsWith(".") || n == ".." || n.isEmpty())
        }
    }

    @Test fun uniqueNames() {
        val taken = setOf("a.apk", "a (2).apk", "notes")
        assertEquals("b.apk", SendNames.unique("b.apk") { it in taken })
        assertEquals("a (3).apk", SendNames.unique("a.apk") { it in taken })
        assertEquals("notes (2)", SendNames.unique("notes") { it in taken })
        assertTrue(SendNames.isApk("X.APK"))
        assertFalse(SendNames.isApk("x.apk.txt"))
    }

    @Test fun listensOnlyOnLocalPrivateAddresses() {
        val ifs = listOf(
            SendInterfaces.Iface("lo", true, true, false, listOf(ip(127, 0, 0, 1))),
            SendInterfaces.Iface("rmnet_data0", true, false, false, listOf(ip(10, 1, 2, 3))),
            SendInterfaces.Iface("ccmni0", true, false, false, listOf(ip(192, 168, 0, 9))),
            SendInterfaces.Iface("tun0", true, false, false, listOf(ip(10, 8, 0, 2))),
            SendInterfaces.Iface("ap0", true, false, false, listOf(ip(192, 168, 43, 1))),
            SendInterfaces.Iface("wlan0", true, false, false, listOf(ip(172, 20, 10, 3), ip(8, 8, 8, 8))),
            SendInterfaces.Iface("wlan1", false, false, false, listOf(ip(192, 168, 1, 5))),
            SendInterfaces.Iface("eth0", true, false, false, listOf(ip(100, 64, 0, 1))),
        )
        val got = SendInterfaces.pick(ifs).map { SendInterfaces.text(it) }
        assertEquals(listOf("172.20.10.3", "192.168.43.1"), got)
        assertTrue(SendInterfaces.pick(emptyList()).isEmpty())
        assertTrue(SendInterfaces.pick(listOf(SendInterfaces.Iface("wlan0", true, false, false, listOf(ip(0, 0, 0, 0))))).isEmpty())
        assertTrue(SendInterfaces.privateV4(ip(10, 0, 0, 1)))
        assertTrue(SendInterfaces.privateV4(ip(172, 31, 0, 1)))
        assertFalse(SendInterfaces.privateV4(ip(172, 32, 0, 1)))
        assertFalse(SendInterfaces.privateV4(ip(100, 64, 0, 1)))   // carrier-grade NAT: a mobile network's
    }

    @Test fun wifiAlwaysBeforeDongleAndHotspotBeforeEthernet() {
        // a USB LTE dongle in HiLink mode (eth0, 192.168.8.x) listed before Wi-Fi must never take the QR code
        val ifs = listOf(
            SendInterfaces.Iface("usb0", true, false, false, listOf(ip(192, 168, 42, 129))),
            SendInterfaces.Iface("eth0", true, false, false, listOf(ip(192, 168, 8, 100))),
            SendInterfaces.Iface("swlan0", true, false, false, listOf(ip(192, 168, 50, 1))),
            SendInterfaces.Iface("wlan0", true, false, false, listOf(ip(192, 168, 1, 20))),
        )
        assertEquals(listOf("192.168.1.20", "192.168.50.1", "192.168.8.100", "192.168.42.129"), SendInterfaces.pick(ifs).map { SendInterfaces.text(it) })
        assertEquals(0, SendInterfaces.rank("wlan0")); assertEquals(1, SendInterfaces.rank("ap0")); assertEquals(1, SendInterfaces.rank("softap0"))
        assertEquals(2, SendInterfaces.rank("eth0")); assertEquals(3, SendInterfaces.rank("rndis0")); assertEquals(3, SendInterfaces.rank("br0"))
    }

    @Test fun spaceKeepsAMargin() {
        val gb = 1024L * 1024 * 1024
        assertTrue(SendSpace.fits(3 * gb, gb))
        assertTrue(SendSpace.fits(2 * gb, gb))
        assertFalse(SendSpace.fits(2 * gb - 1, gb))
        assertFalse(SendSpace.fits(500L * 1024 * 1024, 1))          // under the 1 GB that always stays free
        assertTrue(SendSpace.fits(10, 10, keepFree = 0))
        assertFalse(SendSpace.fits(-1, 0, keepFree = 0))
    }

    @Test fun deadlineInputCutsSlowHeaders() {
        var now = 0L
        val lefts = ArrayList<Int>()
        val d = DeadlineInput(java.io.ByteArrayInputStream("GET / HTTP/1.1\r\n\r\n".toByteArray()), 100, { now }) { lefts += it }
        assertEquals('G'.code, d.read())
        now = 60
        assertEquals('E'.code, d.read())
        assertEquals(listOf(100, 40), lefts)
        now = 100
        assertEquals(408, runCatching { d.read() }.exceptionOrNull().let { (it as SendHttpException).status })
        var live = true; var reads = 0
        val l = LiveInput(java.io.ByteArrayInputStream(byteArrayOf(1, 2, 3)), { live }) { reads++ }
        assertEquals(1, l.read()); assertEquals(1, reads)
        live = false
        assertTrue(runCatching { l.read() }.exceptionOrNull() is SendHttpException)
    }

    @Test fun pageEscapesAndLocksDown() {
        assertEquals("&lt;b&gt; &amp; &quot;x&quot; &#39;", SendPage.escape("<b> & \"x\" '"))
        val p = SendPage.upload("<img src=x onerror=alert(1)>", "n0nce")
        assertFalse(p.contains("<img src=x"))
        assertTrue(p.contains("&lt;img src=x onerror=alert(1)&gt;"))
        assertTrue(p.contains("<script nonce=\"n0nce\">"))
        assertFalse(p.contains("innerHTML"))
        val h = SendPage.securityHeaders("n0nce")
        assertTrue(h["Content-Security-Policy"]!!.contains("default-src 'none'"))
        assertTrue(h["Content-Security-Policy"]!!.contains("'nonce-n0nce'"))
        assertEquals("DENY", h["X-Frame-Options"])
    }

    @Test fun serverModeRules() {
        assertEquals(ServerSendRules.OPEN_POLL_MS, ServerSendRules.nextPoll(true, null, 0))
        assertNull(ServerSendRules.nextPoll(false, null, 0))
        assertEquals(ServerSendRules.AFTER_POLL_MS, ServerSendRules.nextPoll(false, 0, ServerSendRules.AFTER_MS - 1))
        assertNull(ServerSendRules.nextPoll(false, 0, ServerSendRules.AFTER_MS))
        val id = "0123456789abcdef0123456789abcdef"; val t = "a".repeat(32)
        assertTrue(ServerSendRules.ownKey(id, "car-send/$id/$t/x.apk"))
        assertFalse(ServerSendRules.ownKey(id, "car-send/${"f".repeat(32)}/$t/x.apk"))
        assertFalse(ServerSendRules.ownKey(id, "car-send/$id/$t/.."))
        assertFalse(ServerSendRules.ownKey(id, "car-send/$id/$t/a/b"))
    }

    @Test fun serverFilesAreSavedOnceAndDeleted() {
        val id = "0123456789abcdef0123456789abcdef"; val t = "b".repeat(32); val key = "car-send/$id/$t/x.pdf"
        assertEquals(ServerSendRules.Action.FETCH, ServerSendRules.action(id, key, 10, saved = false))
        // saved already, only its DELETE failed: never downloaded and saved again, only deleted
        assertEquals(ServerSendRules.Action.DELETE_ONLY, ServerSendRules.action(id, key, 10, saved = true))
        // too big for the car: deleted, so it isn't listed on every poll for a day
        assertEquals(ServerSendRules.Action.DELETE_ONLY, ServerSendRules.action(id, key, ServerSendRules.MAX_FILE + 1, saved = false))
        assertEquals(ServerSendRules.Action.SKIP, ServerSendRules.action(id, "car-send/${"f".repeat(32)}/$t/x.pdf", 10, saved = false))
        assertEquals(t, ServerSendRules.tokenOf(key))
        assertNull(ServerSendRules.tokenOf("car-send/$id/nope/x"))
    }

    @Test fun serverLinkGoesWhenExpiredOrUsed() {
        val t = "c".repeat(32)
        assertTrue(ServerSendRules.slotLive(t, 1_000, 999, emptySet()))
        assertFalse(ServerSendRules.slotLive(t, 1_000, 1_000, emptySet()))
        assertFalse(ServerSendRules.slotLive(t, 1_000, 10, setOf(t)))
        assertEquals(1_766_140_200_000L, ServerSendRules.expiresAt("2025-12-19T10:30:00.000Z", 5))
        assertEquals(5L, ServerSendRules.expiresAt("soon", 5))
        assertEquals(5L, ServerSendRules.expiresAt(null, 5))
    }

    @Test fun serverLinkLivesByTheServersClock() {
        val sent = 1_766_140_200_000L - ServerSendRules.AFTER_MS   // 30 minutes before the expiry below
        val expires = "2025-12-19T10:30:00.000Z"
        assertEquals(ServerSendRules.AFTER_MS, ServerSendRules.lifeMs(expires, sent))
        assertEquals(60_000L, ServerSendRules.lifeMs(expires, 1_766_140_200_000L - 60_000))
        // never longer than a slot lives, never negative
        assertEquals(ServerSendRules.AFTER_MS, ServerSendRules.lifeMs(expires, sent - 3_600_000))
        assertEquals(0L, ServerSendRules.lifeMs(expires, 1_766_140_200_000L + 1))
        // no Date header, or no readable expiry: the slot's own 30 minutes
        assertEquals(ServerSendRules.AFTER_MS, ServerSendRules.lifeMs(expires, 0))
        assertEquals(ServerSendRules.AFTER_MS, ServerSendRules.lifeMs("soon", sent))
        assertEquals(ServerSendRules.AFTER_MS, ServerSendRules.lifeMs("", sent))
    }

    @Test fun serverSlotMadeAfterTheScreenClosedIsStillPolled() {
        // the screen closed while the server was asked: 30 minutes of looking once a minute start now
        val closedAt = ServerSendRules.closedAtFor(open = false, now = 5_000)
        assertEquals(ServerSendRules.AFTER_POLL_MS, ServerSendRules.nextPoll(false, closedAt, 6_000))
        assertNull(ServerSendRules.nextPoll(false, closedAt, 5_000 + ServerSendRules.AFTER_MS))
        assertNull(ServerSendRules.closedAtFor(open = true, now = 5_000))
    }

    @Test fun failedDownloadsWaitLongerAndThenStop() {
        assertEquals(listOf(15_000L, 30_000L, 60_000L, 120_000L, null), (1..5).map { ServerSendRules.retryWait(it) })
        assertNull(ServerSendRules.retryWait(ServerSendRules.MAX_TRIES + 40))
    }

    @Test fun serverDownloadCountsOnlyWhenWhole() {
        val f = java.io.File.createTempFile("send", ".part")
        try {
            val data = ByteArray(100_000) { it.toByte() }
            assertTrue(ServerSend.save(data.inputStream(), f, 100_000))
            assertTrue(data.contentEquals(f.readBytes()))
            assertFalse(ServerSend.save(data.inputStream(), f, 100_001))   // cut short
            assertFalse(ServerSend.save(data.inputStream(), f, 99_999))    // more than the server listed
            assertFalse(ServerSend.save(ByteArray(0).inputStream(), f, 0))
            // each piece is told as it is written, and "no room left" stops it
            var told = 0L
            assertTrue(ServerSend.save(data.inputStream(), f, 100_000) { told += it; true })
            assertEquals(100_000L, told)
            assertFalse(ServerSend.save(data.inputStream(), f, 100_000) { false })
            assertTrue(f.length() < 100_000)
        } finally { f.delete() }
    }

    @Test fun carSecretIsLongAndTheServerKnowsOnlyItsHash() {
        val a = SendSecret.generate()
        assertTrue(Regex("[0-9a-f]{64}").matches(a))
        assertFalse(a == SendSecret.generate())
        // the same pair as in hardware/test/carsend.test.ts
        assertEquals("a8ae6e6ee929abea3afcfc5258c8ccd6f85273e0d4626d26c7279f3250f77c8e", ServerSendRules.carId("0123456789abcdef".repeat(4)))
        val id = ServerSendRules.carId(a)
        assertTrue(ServerSendRules.ownKey(id, "car-send/$id/${"a".repeat(32)}/x.apk"))
    }

    @Test fun receivedListKeepsNewestFirst() {
        var l = ReceivedList.decode(null)
        l = ReceivedList.add(l, "/d/a", 1); l = ReceivedList.add(l, "/d/b", 2); l = ReceivedList.add(l, "/d/a", 3)
        assertEquals(listOf("/d/a" to 3L, "/d/b" to 2L), l)
        assertEquals(l, ReceivedList.decode(ReceivedList.encode(l)))
        assertEquals(listOf("/d/b" to 2L), ReceivedList.remove(l, "/d/a"))
        assertTrue(ReceivedList.decode("not json").isEmpty())
        var big = emptyList<Pair<String, Long>>()
        repeat(ReceivedList.MAX + 5) { big = ReceivedList.add(big, "/d/$it", it.toLong()) }
        assertEquals(ReceivedList.MAX, big.size)
    }

    @Test fun oneAddressCantTakeEveryPlace() {
        val s = SendSlots(total = 8, perAddress = 3)
        assertTrue(s.take("a")); assertTrue(s.take("a")); assertTrue(s.take("a"))
        assertFalse(s.take("a"))
        assertTrue(s.take("b")); assertTrue(s.take("b")); assertTrue(s.take("b"))
        assertTrue(s.take("c"))
        assertFalse("the last place is for a new address", s.take("c"))
        assertTrue(s.take("phone"))
        assertFalse(s.take("d"))                                       // full
        s.release("a"); s.release("phone"); s.release("nobody")
        assertTrue(s.take("phone"))
    }

    @Test fun theLinkBelongsToTheFirstPhone() {
        val s = SendSession(SendToken.generate(), 0)
        assertTrue(s.claim("192.168.1.5")); assertTrue(s.claim("192.168.1.5"))
        assertFalse(s.claim("192.168.1.6"))
        assertTrue(SendPage.inUse().contains(SendPage.IN_USE_TEXT))
    }

    @Test fun roomForRunningUploadsIsCounted() {
        assertEquals(0L, SendSpace.promised)
        val a = SendSpace.hold(1_600, 500, keepFree = 1_000)!!
        assertNull("600 free above the reserve, 500 of it promised", SendSpace.hold(1_600, 500, keepFree = 1_000))
        a.wrote(300)                                                   // on the disk: the free space went down instead
        assertEquals(200L, SendSpace.promised)
        val b = SendSpace.hold(1_300, 100, keepFree = 1_000)!!
        assertNull(SendSpace.hold(1_300, 1, keepFree = 1_000))
        a.wrote(10_000); a.close(); a.close(); b.close()
        assertEquals(0L, SendSpace.promised)
    }

    @Test fun leftoverPartsAreFoundWhicheverWayTheClockWasSet() {
        val now = 1_000_000_000L
        val n = SendParts.name()
        assertFalse(SendParts.leftover(n, now, now))
        assertFalse(SendParts.leftover(n, now - SendParts.STALE_MS, now))
        assertTrue(SendParts.leftover(n, now - SendParts.STALE_MS - 1, now))
        assertTrue(SendParts.leftover(n, now + SendParts.STALE_MS + 1, now))
        assertTrue(SendParts.leftover(n, 0, now))
        // nothing else in Downloads
        for (other in listOf("photo.jpg", "holiday.part", ".send-x.jpg", ".send-x.part", "$n.jpg", "a$n", n.uppercase(), ".nomedia", ""))
            assertFalse(other, SendParts.leftover(other, 0, now))
        val dir = java.nio.file.Files.createTempDirectory("parts").toFile()
        try {
            val old = java.io.File(dir, SendParts.name()).apply { writeText("x"); setLastModified(System.currentTimeMillis() - 3_600_000) }
            val live = java.io.File(dir, SendParts.name()).apply { writeText("x") }
            val mine = java.io.File(dir, "photo.jpg").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 3_600_000) }
            SendParts.clean(dir)
            assertFalse(old.exists()); assertTrue(live.exists()); assertTrue(mine.exists())
        } finally { dir.deleteRecursively() }
    }

    @Test fun filmsPhotosAndPagesOpenInPark() {
        for (n in listOf("trip.mp4", "Trip.MKV", "photo.jpg", "page.html")) assertTrue(n, SendNames.isParkOnly(n))
        for (n in listOf("song.mp3", "app.apk", "mp4", "notes")) assertFalse(n, SendNames.isParkOnly(n))
    }
}

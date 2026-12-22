package org.oceanlive.novasetup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.net.URL;

import org.junit.Test;

public class LatestLinkTest {
    private static void refused(URL from, String location, int hops) throws Exception {
        try {
            LatestLink.next(from, location, hops);
            fail("followed " + location);
        } catch (IOException expected) { }
    }

    @Test public void startsAtTheShownLink() throws Exception {
        URL u = LatestLink.start();
        assertEquals("https://oceanlive.org/latest", u.toString());
        assertEquals("https://" + LatestLink.SHOWN, LatestLink.LINK);
    }

    @Test public void followsTheRedirectToTheUpdateServer() throws Exception {
        URL u = LatestLink.next(LatestLink.start(), "https://hardware.oceanlive.org/api/updates/file/303", 0);
        assertEquals("hardware.oceanlive.org", u.getHost());
        assertEquals("/api/updates/file/303", u.getPath());
    }

    @Test public void resolvesRelativeLocations() throws Exception {
        URL u = LatestLink.next(new URL("https://hardware.oceanlive.org/api/x"), "/api/updates/file/7", 1);
        assertEquals("https://hardware.oceanlive.org/api/updates/file/7", u.toString());
    }

    @Test public void hostsAreOceanLiveOnly() {
        assertTrue(LatestLink.allowedHost("oceanlive.org"));
        assertTrue(LatestLink.allowedHost("HARDWARE.oceanlive.org"));
        assertFalse(LatestLink.allowedHost("evil.org"));
        assertFalse(LatestLink.allowedHost("oceanlive.org.evil.org"));
        assertFalse(LatestLink.allowedHost("xoceanlive.org"));
        assertFalse(LatestLink.allowedHost("www.oceanlive.org"));
        assertFalse(LatestLink.allowedHost(null));
    }

    @Test public void refusesOtherHostsHttpAndOddAddresses() throws Exception {
        URL from = LatestLink.start();
        refused(from, "http://hardware.oceanlive.org/api/updates/file/1", 0);
        refused(from, "https://evil.example/nova.apk", 0);
        refused(from, "https://oceanlive.org.evil.example/x", 0);
        refused(from, "https://hardware.oceanlive.org:8443/x", 0);
        refused(from, "https://user@hardware.oceanlive.org/x", 0);
        refused(from, "ftp://hardware.oceanlive.org/x", 0);
        refused(from, "", 0);
        refused(from, null, 0);
    }

    @Test public void atMostThreeRedirects() throws Exception {
        URL from = LatestLink.start();
        String to = "https://hardware.oceanlive.org/api/updates/file/1";
        LatestLink.next(from, to, 2);                 // the third
        refused(from, to, LatestLink.MAX_HOPS);       // a fourth
        assertEquals(3, LatestLink.MAX_HOPS);
    }
}

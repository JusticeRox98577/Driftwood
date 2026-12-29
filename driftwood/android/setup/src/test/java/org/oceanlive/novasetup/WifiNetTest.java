package org.oceanlive.novasetup;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

public class WifiNetTest {
    private static WifiNet net(String name, String caps, int level) { return new WifiNet(name, WifiNet.lockOf(caps), level); }

    @Test public void locks() {
        assertEquals(WifiNet.Lock.WPA, WifiNet.lockOf("[WPA2-PSK-CCMP][ESS]"));
        assertEquals(WifiNet.Lock.WPA, WifiNet.lockOf("[RSN-SAE-CCMP][ESS]"));
        assertEquals(WifiNet.Lock.WEP, WifiNet.lockOf("[WEP][ESS]"));
        assertEquals(WifiNet.Lock.OPEN, WifiNet.lockOf("[ESS]"));
        assertEquals(WifiNet.Lock.OPEN, WifiNet.lockOf(null));
    }

    @Test public void strongestFirstAndOncePerNameAndLock() {
        List<WifiNet> l = WifiNet.list(Arrays.asList(net("Home", "[WPA2-PSK]", -70), net("Phone", "[WPA2-PSK]", -40), net("Home", "[WPA2-PSK]", -50),
            net("Home", "[ESS]", -60), net("", "[ESS]", -10), net(null, "[ESS]", -10)), 8);
        assertEquals(Arrays.asList("Phone", "Home", "Home"), l.stream().map(n -> n.name).collect(Collectors.toList()));
        assertEquals(Arrays.asList(-40, -50, -60), l.stream().map(n -> n.level).collect(Collectors.toList()));
        assertEquals(1, WifiNet.list(l, 1).size());
    }

    @Test public void passwords() {
        assertNull(net("a", "[ESS]", 0).refuses(""));
        assertNotNull(net("a", "[WPA2-PSK]", 0).refuses("")); assertNotNull(net("a", "[WPA2-PSK]", 0).refuses("1234567"));
        assertNull(net("a", "[WPA2-PSK]", 0).refuses("12345678")); assertNull(net("a", "[WEP]", 0).refuses("12345"));
    }

    @Test public void names() {
        assertEquals("\"My phone\"", WifiNet.quote("My phone"));
        assertEquals("My phone", WifiNet.unquote("\"My phone\"")); assertEquals("x", WifiNet.unquote("x")); assertEquals("", WifiNet.unquote(null));
    }
}

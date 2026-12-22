package org.oceanlive.novasetup;

import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.Locale;

/**
 * The fallback download link, oceanlive.org/latest: it redirects (302) to hardware.oceanlive.org/api/updates/file/&lt;id&gt;,
 * the newest public Driftwood. Used when the update API can't be reached or read. The link gives no SHA-256, so the
 * file must then pass the release-key check (and be org.oceanlive.nova) before it is installed.
 * Pure Java (no Android), so it is unit tested on the JVM.
 */
final class LatestLink {
    static final String LINK = "https://oceanlive.org/latest";
    /** What the Setup screen shows as the address to type on any device. */
    static final String SHOWN = "oceanlive.org/latest";
    /** At most this many redirects are followed. */
    static final int MAX_HOPS = 3;

    private LatestLink() { }

    /** Only Ocean Live's own hosts, the whole way. */
    static boolean allowedHost(String host) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.US);
        return h.equals("oceanlive.org") || h.equals("hardware.oceanlive.org");
    }

    /** Throws unless [u] is https on an Ocean Live host (default port, no user info). */
    static URL check(URL u) throws IOException {
        if (!"https".equalsIgnoreCase(u.getProtocol())) throw new IOException("not https");
        if (!allowedHost(u.getHost())) throw new IOException("not an Ocean Live address");
        if (u.getUserInfo() != null || (u.getPort() != -1 && u.getPort() != 443)) throw new IOException("not an Ocean Live address");
        return u;
    }

    /** The first address to ask. */
    static URL start() throws IOException { return check(new URL(LINK)); }

    /**
     * Where a redirect from [from] (its Location header [location]) leads, after [hops] redirects already followed.
     * Throws when there are too many, there's no Location, or it leaves https or Ocean Live's hosts.
     */
    static URL next(URL from, String location, int hops) throws IOException {
        if (hops >= MAX_HOPS) throw new IOException("too many redirects");
        if (location == null || location.trim().isEmpty()) throw new IOException("redirect without a Location");
        URL to;
        try { to = new URL(from, location.trim()); } catch (MalformedURLException e) { throw new IOException("bad redirect"); }
        return check(to);
    }
}

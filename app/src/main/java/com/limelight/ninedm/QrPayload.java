package com.limelight.ninedm;

import java.io.UnsupportedEncodingException;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 9D Mobile: pairing data from the QR code shown by the 9D launcher (contract v1):
 * <pre>
 * ninedm://pair?v=1&amp;h=&lt;ip1&gt;[,&lt;ip2&gt;,&lt;ip3&gt;]&amp;p=&lt;httpPort&gt;&amp;pin=&lt;4 digits&gt;&amp;n=&lt;url-escaped PC name&gt;
 * </pre>
 * The scheme was "9dm" before launcher 13/12 (iOS needs a scheme that starts with a letter);
 * both are accepted.
 * Plain Java (no Android classes) so it can be unit tested on the JVM.
 * java.net.URI is not used because the legacy scheme "9dm" starts with a digit.
 */
public final class QrPayload {
    public static final String SCHEME = "ninedm";
    public static final String LEGACY_SCHEME = "9dm";
    public static final String HOST = "pair";
    public static final int SUPPORTED_VERSION = 1;
    public static final int DEFAULT_PORT = 47989;
    public static final int MAX_HOSTS = 3;
    private static final int MAX_RAW_LENGTH = 2048;
    private static final int MAX_NAME_LENGTH = 64;

    private static final Pattern IPV4_PATTERN =
            Pattern.compile("(0|[1-9]\\d{0,2})\\.(0|[1-9]\\d{0,2})\\.(0|[1-9]\\d{0,2})\\.(0|[1-9]\\d{0,2})");
    private static final Pattern PIN_PATTERN = Pattern.compile("\\d{4}");
    private static final Pattern NUMBER_PATTERN = Pattern.compile("\\d{1,9}");

    /** Why a QR code was rejected (the UI picks the message) */
    public enum Reason {
        /** Not a 9D Mobile pairing code, or a field is broken */
        INVALID,
        /** A newer launcher made it ("v" is not 1): the app must be updated */
        UNSUPPORTED_VERSION
    }

    public static final class ParseException extends IllegalArgumentException {
        public final Reason reason;

        ParseException(Reason reason, String detail) {
            super(detail);
            this.reason = reason;
        }
    }

    /** Hosts in the launcher's order (best first), 1..3 entries */
    public final List<String> hosts;
    public final int port;
    public final String pin;
    /** For display only; never empty (falls back to the first host) */
    public final String pcName;

    private QrPayload(List<String> hosts, int port, String pin, String pcName) {
        this.hosts = Collections.unmodifiableList(hosts);
        this.port = port;
        this.pin = pin;
        this.pcName = pcName;
    }

    public static QrPayload parse(String raw) throws ParseException {
        if (raw == null) {
            throw new ParseException(Reason.INVALID, "empty");
        }
        raw = raw.trim();
        if (raw.isEmpty() || raw.length() > MAX_RAW_LENGTH) {
            throw new ParseException(Reason.INVALID, "length");
        }

        // Scheme and host are case-insensitive; ninedm:// or the legacy 9dm://
        String lower = raw.toLowerCase(Locale.ROOT);
        String prefix = SCHEME + "://" + HOST;
        if (!lower.startsWith(prefix)) {
            prefix = LEGACY_SCHEME + "://" + HOST;
            if (!lower.startsWith(prefix)) {
                throw new ParseException(Reason.INVALID, "not a ninedm://pair link");
            }
        }
        String rest = raw.substring(prefix.length());
        if (rest.startsWith("/")) {
            rest = rest.substring(1);
        }
        if (!rest.startsWith("?")) {
            throw new ParseException(Reason.INVALID, "no query");
        }
        String query = rest.substring(1);
        int hash = query.indexOf('#');
        if (hash >= 0) {
            query = query.substring(0, hash);
        }

        String v = null, h = null, p = null, pinStr = null, n = null;
        for (String part : query.split("&")) {
            if (part.isEmpty()) {
                continue;
            }
            int eq = part.indexOf('=');
            String key = decode(eq >= 0 ? part.substring(0, eq) : part);
            String value = eq >= 0 ? decode(part.substring(eq + 1)) : "";
            // First value wins; unknown parameters are ignored
            switch (key) {
                case "v": if (v == null) v = value; break;
                case "h": if (h == null) h = value; break;
                case "p": if (p == null) p = value; break;
                case "pin": if (pinStr == null) pinStr = value; break;
                case "n": if (n == null) n = value; break;
                default: break;
            }
        }

        if (v == null || !NUMBER_PATTERN.matcher(v).matches()) {
            throw new ParseException(Reason.INVALID, "bad version");
        }
        if (Integer.parseInt(v) != SUPPORTED_VERSION) {
            throw new ParseException(Reason.UNSUPPORTED_VERSION, "version " + v);
        }

        if (pinStr == null || !PIN_PATTERN.matcher(pinStr).matches()) {
            throw new ParseException(Reason.INVALID, "bad pin");
        }

        int port = DEFAULT_PORT;
        if (p != null && !p.isEmpty()) {
            if (!NUMBER_PATTERN.matcher(p).matches()) {
                throw new ParseException(Reason.INVALID, "bad port");
            }
            port = Integer.parseInt(p);
            if (port < 1 || port > 65535) {
                throw new ParseException(Reason.INVALID, "port out of range");
            }
        }

        List<String> hosts = new ArrayList<>();
        if (h != null) {
            for (String host : h.split(",")) {
                host = host.trim();
                // Only LAN IPv4 literals (what the launcher puts in the code). A link can be
                // fired by any web page, so never let it point the phone at an outside host.
                if (isLanIPv4(host) && !hosts.contains(host)) {
                    hosts.add(host);
                    if (hosts.size() == MAX_HOSTS) {
                        break;
                    }
                }
            }
        }
        if (hosts.isEmpty()) {
            throw new ParseException(Reason.INVALID, "no valid host");
        }

        String name = n != null ? stripControl(n).trim() : "";
        if (name.length() > MAX_NAME_LENGTH) {
            name = name.substring(0, MAX_NAME_LENGTH);
        }
        if (name.isEmpty()) {
            name = hosts.get(0);
        }

        return new QrPayload(hosts, port, pinStr, name);
    }

    private static String decode(String s) throws ParseException {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (UnsupportedEncodingException | IllegalArgumentException e) {
            throw new ParseException(Reason.INVALID, "bad escape");
        }
    }

    /**
     * True for a dotted IPv4 literal in a private (RFC 1918), CGNAT / Tailscale (100.64/10)
     * or link-local (169.254/16) range. Host names and public addresses are refused.
     */
    static boolean isLanIPv4(String host) {
        java.util.regex.Matcher m = IPV4_PATTERN.matcher(host);
        if (!m.matches()) {
            return false;
        }
        int[] b = new int[4];
        for (int i = 0; i < 4; i++) {
            b[i] = Integer.parseInt(m.group(i + 1));
            if (b[i] > 255) {
                return false;
            }
        }
        return b[0] == 10
                || (b[0] == 172 && b[1] >= 16 && b[1] <= 31)
                || (b[0] == 192 && b[1] == 168)
                || (b[0] == 100 && b[1] >= 64 && b[1] <= 127)
                || (b[0] == 169 && b[1] == 254);
    }

    /** True for a dotted IPv4 literal in 100.64/10 (the range Tailscale gives its devices) */
    public static boolean isTailscaleIPv4(String host) {
        if (host == null || !isLanIPv4(host)) {
            return false;
        }
        String[] parts = host.split("\\.");
        int b0 = Integer.parseInt(parts[0]);
        int b1 = Integer.parseInt(parts[1]);
        return b0 == 100 && b1 >= 64 && b1 <= 127;
    }

    /**
     * The first Tailscale (100.64/10) host of this code that is not foundHost, or null.
     * Returns null when foundHost is itself a Tailscale address: that one is already stored.
     */
    public String tailscaleHostBesides(String foundHost) {
        if (isTailscaleIPv4(foundHost)) {
            return null;
        }
        for (String host : hosts) {
            if (!host.equals(foundHost) && isTailscaleIPv4(host)) {
                return host;
            }
        }
        return null;
    }

    private static String stripControl(String s) {
        StringBuilder sb = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!Character.isISOControl(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** All hosts joined for display, e.g. "192.168.1.23, 10.0.0.5" */
    public String hostsForDisplay() {
        StringBuilder sb = new StringBuilder();
        for (String host : hosts) {
            if (sb.length() > 0) {
                sb.append(", ");
            }
            sb.append(host);
        }
        return sb.toString();
    }
}

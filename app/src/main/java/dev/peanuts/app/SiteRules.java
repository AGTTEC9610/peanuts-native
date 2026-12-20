package dev.peanuts.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * The rules of the peanuts-native.dev device link and reports that need no phone (BuildConfig.NX_SITE_LINK): the signed request's text, the request target,
 * what each answer of the site means for a waiting report, the device profile's hash, the RAM class, the report's JSON and the log's extra privacy pass.
 * Plain Java: tests/test_site_link.py runs SiteJvmTest on it. The site's side is peanuts-web config/README.md ("Signed requests").
 */
final class SiteRules {
    private SiteRules() {}

    // ---- Signed requests ----

    /** The request target as sent on the wire: the URL without its scheme, host and fragment; "/" when nothing is left. A bare "?" is kept */
    static String target(String url) {
        String t = url.replaceFirst("^[a-zA-Z][a-zA-Z0-9+.-]*://[^/?#]*", "");
        int h = t.indexOf('#');
        if (h >= 0) t = t.substring(0, h);
        return t.isEmpty() ? "/" : t;
    }

    static String hex(byte[] b) {
        StringBuilder s = new StringBuilder(b.length * 2);
        for (byte x : b) s.append(String.format(Locale.ROOT, "%02x", x & 0xff));
        return s.toString();
    }

    static byte[] sha256(byte[] b) {
        try { return MessageDigest.getInstance("SHA-256").digest(b); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    /** What the phone's key signs: METHOD \n target \n unix seconds \n hex sha256 of the exact body bytes (an empty body for a GET) */
    static byte[] message(String method, String target, long ts, byte[] body) {
        return (method.toUpperCase(Locale.ROOT) + "\n" + target + "\n" + ts + "\n" + hex(sha256(body == null ? new byte[0] : body))).getBytes(StandardCharsets.UTF_8);
    }

    /** X-Peanuts-Sig: the seconds, a dot, the DER signature as base64url without padding */
    static String sigHeader(long ts, byte[] der) { return ts + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(der); }

    // ---- What an answer means for a waiting report ----

    enum Act {
        DONE,         // sent
        PUT_DEVICE,   // the site has no phone for this account: send the device profile again, then the report once more
        DROP_TELL,    // unknown_game: the site does not list this game; dropped, the player is told
        DROP,         // any other refusal (422, 400, 413, 403): dropped, the site's message is shown
        BACK_OFF,     // 429 rate limit, 5xx, no network, a clock or signature error: later, with a growing wait
        WAIT_DAY,     // 429 daily_cap: tomorrow
        PAUSED,       // 403 while the site has linking switched off: much later
        RELINK        // 401 revoked: the player links again, the report waits
    }

    /** status: the HTTP status, or a negative number when no answer came; code: the site's code word ("" none); error: its text */
    static Act act(int status, String code, String error) {
        if (status == 200 || status == 201) return Act.DONE;
        if (status < 0 || status >= 500) return Act.BACK_OFF;
        if (status == 429) return "daily_cap".equals(code) ? Act.WAIT_DAY : Act.BACK_OFF;
        // revoked (unknown or revoked token, a banned account), no_token, or an older site's 401 without a code: link again.
        // bad_time, bad_signature, replayed: never a re-link
        if (status == 401) return code == null || code.isEmpty() || code.equals("revoked") || code.equals("no_token") ? Act.RELINK : Act.BACK_OFF;
        if (status == 403 && error != null && error.contains("paused")) return Act.PAUSED;
        if (status == 422 && "no_device".equals(code)) return Act.PUT_DEVICE;
        if (status == 422 && "unknown_game".equals(code)) return Act.DROP_TELL;
        return Act.DROP;
    }

    static final int MAX_TRIES = 8;

    /** The wait before the next try (ms): 1, 2, 4 ... minutes up to 6 hours, at least the site's Retry-After; a day for the daily cap, 12 hours while paused */
    static long waitMs(Act a, int tries, long retryAfterS) {
        if (a == Act.WAIT_DAY) return 24L * 3600_000;
        if (a == Act.PAUSED) return 12L * 3600_000;
        long ms = Math.min(6L * 3600_000, 60_000L << Math.min(Math.max(tries, 0), 9));
        return Math.max(ms, retryAfterS * 1000);
    }

    // ---- The device profile ----

    /** The RAM class in GB from Android's total memory: the smallest common size at or above it (an 8 GB phone reports 7.0 to 7.3 GiB) */
    static int ramClass(long bytes) {
        double gib = bytes / (double) (1L << 30);
        for (int s : new int[] {2, 3, 4, 6, 8, 10, 12, 16, 18, 20, 24, 32, 48, 64}) if (gib <= s) return s;
        return 64;
    }

    /** A hash of the profile, the same for the same values in any order: the profile goes to the site again only when it changes */
    static String deviceHash(Map<String, Object> profile) { return hex(sha256(json(new TreeMap<>(profile)).getBytes(StandardCharsets.UTF_8))); }

    // ---- The report ----

    /** The body of POST /api/v1/reports; empty values are left out */
    static Map<String, Object> report(String titleId, String appVersion, int rating, String deviceId, String gameVersion, Double fps, String kind, String when,
                                      String often, String regression, String notes, String logId, String reportUuid) {
        Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("title_id", titleId);
        m.put("app_version", appVersion);
        m.put("rating", rating);
        put(m, "device_id", deviceId);
        put(m, "game_version", gameVersion);
        if (fps != null && fps > 0) m.put("fps", Math.round(fps * 10) / 10.0);
        put(m, "kind", kind); put(m, "when", when); put(m, "often", often); put(m, "regression", regression);
        m.put("notes", notes == null ? "" : notes.trim());
        put(m, "log_id", logId);
        m.put("report_uuid", reportUuid);
        return m;
    }

    private static void put(Map<String, Object> m, String k, String v) { if (v != null && !v.trim().isEmpty()) m.put(k, v.trim()); }

    /** JSON text of maps, lists, strings, numbers, booleans and null */
    static String json(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v);
        return b.toString();
    }

    private static void write(StringBuilder b, Object v) {
        if (v == null) b.append("null");
        else if (v instanceof String) str(b, (String) v);
        else if (v instanceof Number || v instanceof Boolean) b.append(v);
        else if (v instanceof Map) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : ((Map<?, ?>) v).entrySet()) {
                if (!first) b.append(',');
                first = false;
                str(b, String.valueOf(e.getKey()));
                b.append(':');
                write(b, e.getValue());
            }
            b.append('}');
        } else if (v instanceof Iterable) {
            b.append('[');
            boolean first = true;
            for (Object o : (Iterable<?>) v) { if (!first) b.append(','); first = false; write(b, o); }
            b.append(']');
        } else str(b, v.toString());
    }

    private static void str(StringBuilder b, String s) {
        b.append('"');
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') b.append('\\').append(c);
            else if (c == '\n') b.append("\\n");
            else if (c == '\r') b.append("\\r");
            else if (c == '\t') b.append("\\t");
            else if (c < 0x20) b.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            else b.append(c);
        }
        b.append('"');
    }

    // ---- The log's size ----

    /** The log's text the app sends at most (the site inflates up to 64 MiB and refuses more), and its gzip body at most (the site takes 20 MB) */
    static final long LOG_UNPACKED_MAX = 48L << 20, LOG_GZ_MAX = 19_000_000L;

    /** The text cap for another try when the gzip came out at gzBytes from cap: scaled down with a tenth to spare */
    static long logCap(long cap, long gzBytes) { return gzBytes <= LOG_GZ_MAX ? cap : Math.max(1L << 20, (long) (cap * 0.9 * LOG_GZ_MAX / gzBytes)); }

    // ---- The site's lists (GET /api/v1/options) ----

    /**
     * The site's choices from its options answer: {kinds, whens, oftens, regressions, the rating labels by value 1 to 3}; null when the answer does not
     * read (the bundled copy is used then)
     */
    static String[][] options(Object answer) {
        if (!(answer instanceof Map)) return null;
        Map<?, ?> m = (Map<?, ?>) answer;
        String[][] out = new String[5][];
        String[] keys = {"kinds", "whens", "oftens", "regressions"};
        for (int i = 0; i < keys.length; i++) {
            Object v = m.get(keys[i]);
            if (!(v instanceof java.util.List) || ((java.util.List<?>) v).isEmpty()) return null;
            java.util.List<?> l = (java.util.List<?>) v;
            out[i] = new String[l.size()];
            for (int k = 0; k < l.size(); k++) {
                if (!(l.get(k) instanceof String) || ((String) l.get(k)).isEmpty()) return null;
                out[i][k] = (String) l.get(k);
            }
        }
        out[4] = new String[3];
        Object r = m.get("ratings");
        if (!(r instanceof java.util.List)) return null;
        for (Object o : (java.util.List<?>) r) {
            if (!(o instanceof Map)) return null;
            Object v = ((Map<?, ?>) o).get("value"), label = ((Map<?, ?>) o).get("label");
            if (!(v instanceof Number) || !(label instanceof String)) return null;
            int n = ((Number) v).intValue();
            if (n >= 1 && n <= 3) out[4][n - 1] = (String) label;
        }
        for (String l : out[4]) if (l == null) return null;
        return out;
    }

    // ---- The log's privacy pass (after LogDigest.redact: paths, long hex) ----

    private static final Pattern EMAIL = Pattern.compile("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}");
    private static final Pattern IPV4 = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}\\b");
    private static final Pattern SERIAL = Pattern.compile("(?i)(serial(?:no|_number| number)?\\s*[:=]\\s*)\\S+");

    /** E-mail addresses, IPv4 addresses and serial numbers out of one log line */
    static String scrub(String line) {
        String s = EMAIL.matcher(line).replaceAll("<e-mail>");
        s = IPV4.matcher(s).replaceAll("<ip>");
        return SERIAL.matcher(s).replaceAll("$1<serial>");
    }
}

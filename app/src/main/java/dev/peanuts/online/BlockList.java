package dev.peanuts.online;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The host's blocked players (SPEC 4): player IDs (PlayerId's 32 lowercase hex digits) with the name they had, device-wide. Kept in Peanuts' preferences as
 * "id TAB name" lines (OnlinePrefs.BLOCKED); the node gets the IDs alone (Bridge.onlineBlock). Plain Java: OnlineTextJvmTest.
 */
public final class BlockList {
    private BlockList() {}

    /** At most this many: the oldest goes first */
    public static final int MAX = 200;

    /** The stored lines as id to name, in the order they were blocked; bad lines are left out */
    public static Map<String, String> parse(String stored) {
        Map<String, String> m = new LinkedHashMap<>();
        if (stored == null) return m;
        for (String line : stored.split("\n")) {
            int tab = line.indexOf('\t');
            String id = tab < 0 ? line : line.substring(0, tab);
            if (id.matches("[0-9a-f]{32}")) m.put(id, tab < 0 ? "" : clean(line.substring(tab + 1)));
        }
        return m;
    }

    public static String format(Map<String, String> m) {
        StringBuilder s = new StringBuilder();
        for (Map.Entry<String, String> e : m.entrySet()) s.append(e.getKey()).append('\t').append(clean(e.getValue())).append('\n');
        return s.toString();
    }

    /** id added at the end (blocked again: moved there), the oldest dropped past MAX */
    public static String add(String stored, String id, String name) {
        Map<String, String> m = parse(stored);
        if (id == null || !id.matches("[0-9a-f]{32}")) return format(m);
        m.remove(id);
        m.put(id, name == null ? "" : name);
        while (m.size() > MAX) m.remove(m.keySet().iterator().next());
        return format(m);
    }

    public static String remove(String stored, String id) {
        Map<String, String> m = parse(stored);
        m.remove(id);
        return format(m);
    }

    /** The IDs alone, one per line, for the node */
    public static String ids(String stored) {
        StringBuilder s = new StringBuilder();
        for (String id : parse(stored).keySet()) s.append(id).append('\n');
        return s.toString();
    }

    private static String clean(String name) { return name.replaceAll("[\\t\\n\\r]", " ").trim(); }
}

package dev.peanuts.online;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import dev.peanuts.local.LocalText;
import dev.peanuts.local.RoomCompat;

/**
 * Peanuts Online's public rooms (SPEC 2, 3.1, 4): the lobby's list for this game, as the Players tab shows it (fitting rooms first, then by ms, 20 rows,
 * then Show more; each with its mark) and as the game's own room list gets it (A5: same build, same mods, under 150 ms, at most what the game shows,
 * by ms). Plain Java: OnlineRoomsJvmTest.
 */
public final class OnlineRooms {
    private OnlineRooms() {}

    /** The online protocol generation, as the lobby's "peanuts" field carries it ("4"): rooms of another one cannot be joined (Other Peanuts) */
    public static final int PEANUTS = 4;
    public static final int FAR_MS = 150, ROWS = 20;
    /** shortcut: the game's own list takes this many fed rooms for every game; a per-game count when a game is found that shows fewer */
    public static final int FED = 8;

    /** One public room from the lobby (GET /v1/rooms), checked: every field fits or the room is left out (Lobby) */
    public static final class Room {
        public final String title, build, mods, name, code, info;   // build and mods 16 lowercase hex, code 16 symbols (the room's identity), info base64
        public final String hostKey;                                 // the host's X25519 public key, 64 lowercase hex: the node accepts only that host; "" none listed
        public final int peanuts, count, max, hostMs;                // peanuts: the protocol, -1 when the lobby's value is none; hostMs: the host's RTT to the relay, -1 not known
        public final boolean closed;

        public Room(String title, String build, String mods, int peanuts, String name, int count, int max, boolean closed, String code, String info, int hostMs) {
            this(title, build, mods, peanuts, name, count, max, closed, code, info, hostMs, "");
        }

        public Room(String title, String build, String mods, int peanuts, String name, int count, int max, boolean closed, String code, String info, int hostMs,
                    String hostKey) {
            this.title = title; this.build = build; this.mods = mods; this.peanuts = peanuts; this.name = name; this.count = count; this.max = max;
            this.closed = closed; this.code = code; this.info = info; this.hostMs = hostMs; this.hostKey = hostKey;
        }

        public boolean full() { return max > 0 && count >= max; }

        /** The connection through the relay: this device's RTT to it and the host's; -1 when either is not known */
        public int ms(int ownMs) { return ownMs < 0 || hostMs < 0 ? -1 : ownMs + hostMs; }
    }

    /** A NetworkInfo as the lobby carries it: 0x480 bytes, base64 with padding (1536 symbols) */
    static final int INFO_CHARS = 1536;

    /**
     * A room from the lobby, checked (whatever the lobby sends is untrusted): null when a field does not fit. title must be titleId (the query's); build
     * and mods 16 hex (taken in lower case), code 16 symbols of the module's alphabet, count 0..max, max 1..8, the name 1 to 32 bytes of UTF-8 (control
     * characters as a space), info empty or a whole NetworkInfo, hostMs 0..60000 (else not known); peanuts the protocol in digits (anything else: not one
     * this device speaks)
     */
    public static Room room(String title, String build, String mods, String peanuts, String name, int count, int max, boolean closed, String code,
                            String info, int hostMs, String titleId) {
        return room(title, build, mods, peanuts, name, count, max, closed, code, info, hostMs, null, titleId);
    }

    /** The same with the host's key as the lobby lists it: none (null or "") is fine, anything but 64 hex digits leaves the room out */
    public static Room room(String title, String build, String mods, String peanuts, String name, int count, int max, boolean closed, String code,
                            String info, int hostMs, String hostKey, String titleId) {
        if (hostKey != null && !hostKey.isEmpty() && !hostKey.matches("[0-9A-Fa-f]{64}")) return null;
        if (title == null || !title.matches("[0-9A-Fa-f]{16}") || !title.equalsIgnoreCase(titleId)) return null;
        if (build == null || !build.matches("[0-9A-Fa-f]{16}") || mods == null || !mods.matches("[0-9A-Fa-f]{16}")) return null;
        if (code == null || !code.matches("[0-9A-HJKMNP-TV-Z]{16}") || max < 1 || max > 8 || count < 0 || count > max) return null;
        if (info == null || !(info.isEmpty() || info.length() == INFO_CHARS && info.matches("[A-Za-z0-9+/]+={0,2}"))) return null;
        if (name == null || name.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 32) return null;
        String n = name.replaceAll("[\\p{Cc}\\u200B\\u200C\\u200E\\u200F\\u202A-\\u202E\\u2060-\\u2064\\u2066-\\u2069\\uFEFF\\u061C]", " ").trim();   // controls, zero-width and direction marks (a ZWJ in an emoji stays)
        if (n.isEmpty()) return null;
        int p = peanuts != null && peanuts.matches("[0-9]{1,4}") ? Integer.parseInt(peanuts) : -1;
        return new Room(title.toUpperCase(Locale.ROOT), build.toLowerCase(Locale.ROOT), mods.toLowerCase(Locale.ROOT), p, n, count, max, closed, code,
                info, hostMs >= 0 && hostMs <= 60000 ? hostMs : -1, hostKey == null ? "" : hostKey.toLowerCase(Locale.ROOT));
    }

    /** Whether this device can play in the room (RoomCompat's order: protocol, built, version, mods); the game is the lobby query's */
    public static RoomCompat compat(Room r, RoomCompat.Local here) {
        if (r.peanuts != PEANUTS) return RoomCompat.OTHER_PROTOCOL;
        if (!here.built || here.build == null) return RoomCompat.NOT_BUILT;
        if (!r.build.equals(here.build)) return RoomCompat.OTHER_VERSION;
        if (!r.mods.equals(here.mods)) return RoomCompat.OTHER_MODS;
        return RoomCompat.OK;
    }

    /** The room's mark in the tab: Open (it fits, also when far), else Full, Not open, or why it does not fit */
    public static String mark(Room r, RoomCompat k) {
        if (k == RoomCompat.OTHER_PROTOCOL) return OnlineText.MARK_OTHER_PEANUTS;
        if (k == RoomCompat.NOT_BUILT) return OnlineText.MARK_BUILD_FIRST;
        if (k != RoomCompat.OK) return LocalText.mark(k);
        if (r.full()) return LocalText.MARK_FULL;
        if (r.closed) return LocalText.MARK_NOT_OPEN;
        return LocalText.MARK_OPEN;
    }

    /** Whether a player can go in now: it fits and has room */
    public static boolean fits(Room r, RoomCompat k) { return k == RoomCompat.OK && !r.full() && !r.closed; }

    /** Over 150 ms, or not measured: not fed into the game's list (R3 shows it with Show in the game anyway) */
    public static boolean far(Room r, int ownMs) { int ms = r.ms(ownMs); return ms < 0 || ms >= FAR_MS; }

    /** The tab's order: rooms a player can go in first, then by ms (not known last), then by name */
    public static List<Room> ordered(List<Room> rooms, RoomCompat.Local here, int ownMs) {
        List<Room> out = new ArrayList<>(rooms);
        out.sort(Comparator.<Room>comparingInt(r -> fits(r, compat(r, here)) ? 0 : 1)
                .thenComparingInt(r -> r.ms(ownMs) < 0 ? Integer.MAX_VALUE : r.ms(ownMs))
                .thenComparing(r -> r.name.toLowerCase(Locale.ROOT)));
        return out;
    }

    /** The rows the tab shows: ROWS, or all once Show more was pressed */
    public static List<Room> shown(List<Room> ordered, boolean more) { return more || ordered.size() <= ROWS ? ordered : ordered.subList(0, ROWS); }

    /**
     * The node's online rooms (Bridge.onlineRooms, A5): first the codes typed in the Players tab (with the lobby's NetworkInfo when the room is public, else
     * none: a friends room is in no list and the node asks the relay), then the public rooms that fit and are near (under 150 ms), by ms, at most FED, and
     * the one far room the player asked for (Show in the game anyway, by its code), if it still fits. Lines "&lt;code&gt;\t&lt;relay a.b.c.d:port&gt;\t&lt;info&gt;",
     * then "\t&lt;host key&gt;" when the lobby listed one (the node then takes only that host); "" without a relay
     */
    public static String feed(List<Room> rooms, RoomCompat.Local here, int ownMs, String anyway, List<String> typed, String relay) {
        if (relay == null) return "";
        StringBuilder s = new StringBuilder();
        for (String c : typed) {
            Room r = byCode(rooms, c);
            s.append(c).append('\t').append(relay).append('\t').append(r != null ? r.info : "").append(r != null ? key(r) : "").append('\n');
        }
        List<Room> near = new ArrayList<>();
        Room far = null;
        for (Room r : rooms) {
            if (typed.contains(r.code) || !fits(r, compat(r, here))) continue;
            if (!far(r, ownMs)) near.add(r);
            else if (r.code.equals(anyway)) far = r;
        }
        near.sort(Comparator.comparingInt(r -> r.ms(ownMs)));
        if (near.size() > FED) near = near.subList(0, FED);
        List<Room> fed = new ArrayList<>(near);
        if (far != null) { if (fed.size() == FED) fed.remove(FED - 1); fed.add(far); }   // asked for: it takes the last place
        for (Room r : fed) s.append(r.code).append('\t').append(relay).append('\t').append(r.info).append(key(r)).append('\n');
        return s.toString();
    }

    private static String key(Room r) { return r.hostKey.isEmpty() ? "" : "\t" + r.hostKey; }

    /** The room by its code, or null */
    public static Room byCode(List<Room> rooms, String code) {
        for (Room r : rooms) if (r.code.equals(code)) return r;
        return null;
    }
}

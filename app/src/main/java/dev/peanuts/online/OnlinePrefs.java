package dev.peanuts.online;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Peanuts Online's device preferences (SPEC 2, 3.4, 3.5, 4), in a file of their own ("peanuts_online", MODE_MULTI_PROCESS), written by the launcher (the game
 * page, Settings) and by the game's process (the quick menu's Turn on, Who can join, Remove and block). Not in Peanuts' "peanuts": the launcher writes that
 * file from what it holds in memory, so a write of the game's process there is lost at the launcher's next write (LocalStart.playerId says so). Every
 * call here opens the file again, which reads it anew when the other process changed it. Until consent every room is This Wi-Fi only, whatever else is
 * stored.
 */
public final class OnlinePrefs {
    private OnlinePrefs() {}

    public static final String CONSENT = "online_consent";        // asked once, through Turn on
    public static final String ALL = "online_rooms_all";          // Settings, Console, Online: Online rooms for every game (on by default)
    public static final String OFF_PREFIX = "online_off_";        // + title ID: this game's own choice on its page (true: off); none: Settings' ALL
    public static final String WHO_PREFIX = "online_who_";        // + title ID: Who can join new rooms (OnlineText.Who's name), Friends with the code by default
    public static final String HIDE = "online_hide";              // Hide my internet address, device-wide
    public static final String BLOCKED = "online_blocked";        // BlockList's lines, device-wide
    public static final String CHECK = "online_check";            // Check connection's last line
    public static final String CHECK_DAY = "online_check_day";    // its day (days since 1970, local time)

    /** Access values the node takes (Bridge.onlineSet), the order of OnlineText.Who */
    public static final int ACCESS_WIFI = 0, ACCESS_FRIENDS = 1, ACCESS_EVERYONE = 2;
    /** Bridge.onlineSet's flag: no direct path, always the relay */
    public static final int FLAG_HIDE = 1;

    @SuppressWarnings("deprecation")   // MODE_MULTI_PROCESS: two processes write this file, each call opens it anew so it is read again after the other's write
    public static SharedPreferences prefs(Context c) { return c.getSharedPreferences(FILE, Context.MODE_MULTI_PROCESS); }

    /** The preferences file, apart from Peanuts' own "peanuts" */
    public static final String FILE = "peanuts_online";

    public static boolean consent(Context c) { return prefs(c).getBoolean(CONSENT, false); }

    // commit, not apply: the game's process reads these at its start (LocalStart, OnlineGame), right after the player changed them
    public static void setConsent(Context c, boolean on) { prefs(c).edit().putBoolean(CONSENT, on).commit(); }

    public static boolean all(Context c) { return prefs(c).getBoolean(ALL, true); }

    /** Settings' Online rooms sets every game ("for every game"): each game's own choice goes, so every game follows it */
    public static void setAll(Context c, boolean on) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit().putBoolean(ALL, on);
        for (String k : p.getAll().keySet()) if (k.startsWith(OFF_PREFIX)) e.remove(k);
        e.commit();
    }

    /** This game's Online rooms switch as shown (consent aside): its own choice on its page, else Settings' for every game */
    public static boolean gameOn(Context c, String titleId) {
        SharedPreferences p = prefs(c);
        return p.contains(OFF_PREFIX + titleId) ? !p.getBoolean(OFF_PREFIX + titleId, false) : p.getBoolean(ALL, true);
    }

    public static void setGameOn(Context c, String titleId, boolean on) { prefs(c).edit().putBoolean(OFF_PREFIX + titleId, !on).commit(); }

    /** Whether rooms of this game may go online at all: online rooms available in this build (the room server has a name), consent, Settings and the game's switch */
    public static boolean allowed(Context c, String titleId) { return available() && consent(c) && gameOn(c, titleId); }

    public static OnlineText.Who who(Context c, String titleId) {
        String v = prefs(c).getString(WHO_PREFIX + titleId, null);
        for (OnlineText.Who w : OnlineText.Who.values()) if (w.name().equals(v)) return w;
        return OnlineText.Who.FRIENDS;
    }

    public static void setWho(Context c, String titleId, OnlineText.Who w) { prefs(c).edit().putString(WHO_PREFIX + titleId, w.name()).commit(); }

    /** What the node gets for this game: This Wi-Fi only until online is allowed */
    public static int access(Context c, String titleId) { return allowed(c, titleId) ? who(c, titleId).ordinal() : ACCESS_WIFI; }

    public static boolean hide(Context c) { return prefs(c).getBoolean(HIDE, false); }

    public static void setHide(Context c, boolean on) { prefs(c).edit().putBoolean(HIDE, on).commit(); }

    public static String blocked(Context c) { return prefs(c).getString(BLOCKED, ""); }

    public static void block(Context c, String playerId, String name) { prefs(c).edit().putString(BLOCKED, BlockList.add(blocked(c), playerId, name)).commit(); }

    public static void unblock(Context c, String playerId) { prefs(c).edit().putString(BLOCKED, BlockList.remove(blocked(c), playerId)).commit(); }

    // ---- Check connection's last result (the area keeps it in its line for the day) ----

    /** Check connection's line if it was checked today, else null */
    public static String checked(Context c) {
        SharedPreferences p = prefs(c);
        return p.getLong(CHECK_DAY, -1) == java.time.LocalDate.now().toEpochDay() ? p.getString(CHECK, null) : null;
    }

    public static void setChecked(Context c, String line) {
        prefs(c).edit().putString(CHECK, line).putLong(CHECK_DAY, java.time.LocalDate.now().toEpochDay()).apply();
    }

    // ---- The room server (relay and lobby, CONTRACTS A1) ----

    /**
     * Online rooms are compiled into this build (-PnxRooms=true, BuildConfig.ROOMS). Off by default until they launch: off, no page, row or start
     * offers them, and nothing reaches the internet for them
     */
    public static boolean built() { return dev.peanuts.app.BuildConfig.ROOMS; }
    /**
     * The room server this build was made with, two values because the two sit apart (the lobby behind a proxy, the relay on a name that points
     * straight at the server): the relay's "host:port" (-PnxRoomsRelay or NX_ROOMS_RELAY) and the lobby's base URL without a slash at the end
     * (-PnxRoomsLobby or NX_ROOMS_LOBBY). Empty: none in this build
     */
    public static final String RELAY = dev.peanuts.app.BuildConfig.ROOMS_RELAY, LOBBY = dev.peanuts.app.BuildConfig.ROOMS_LOBBY;
    /** Where a build without a room server points: a name that never resolves (".invalid"), so nothing is looked up */
    public static final String PLACEHOLDER = "rooms.peanuts.invalid";
    public static final int RELAY_PORT = 47610, LOBBY_PORT = 47620;
    /** A test build only: this file in the app's external files folder (adb push) names another room server's host, the PC's: its lobby is then plain http */
    public static final String SERVER_FILE = "online-server.txt";

    /**
     * Whether online rooms are in this build: compiled in, and the build names both the relay and the lobby, or it is a test build (which may name its
     * own, SERVER_FILE). No file read
     */
    public static boolean available() { return built() && (testBuild() || named(RELAY, LOBBY)); }

    /** Both values given (plain Java, for the JVM test) */
    static boolean named(String relay, String lobby) { return !relay.isEmpty() && !lobby.isEmpty(); }

    /** A name that never resolves (Ping.placeholder): no lookup is made for it, not even in a test build */
    public static boolean placeholder(String host) { return Ping.placeholder(host); }

    /** Whether this build takes SERVER_FILE: not a release */
    public static boolean testBuild() {
        return !dev.peanuts.app.BuildConfig.NX_RELEASE;   // the play and live builds are gone; every other build is a test build
    }

    /** The test build's own room server (SERVER_FILE's first line), else null. Reads a file: off the main thread */
    private static String debugServer(Context c) {
        if (!testBuild()) return null;
        java.io.File dir = c.getExternalFilesDir(null), f = dir == null ? null : new java.io.File(dir, SERVER_FILE);
        if (f == null || !f.isFile() || f.length() > 300) return null;
        try (java.io.BufferedReader r = new java.io.BufferedReader(new java.io.FileReader(f))) { return Ping.host(r.readLine()); } catch (java.io.IOException e) { return null; }
    }

    /**
     * The lobby's address (no slash at the end): the build's (https, TLS from the proxy in front of it), a test build's own server plain on LOBBY_PORT,
     * else the placeholder. Off the main thread
     */
    public static String lobby(Context c) {
        String d = debugServer(c);
        return d != null ? "http://" + d + ":" + LOBBY_PORT : !LOBBY.isEmpty() ? LOBBY : "https://" + PLACEHOLDER;
    }

    /** The relay's host and port (DM_COOP_RELAY once resolved): the build's, a test build's own server, else the placeholder. Off the main thread */
    public static String relay(Context c) {
        String d = debugServer(c);
        return d != null ? d + ":" + RELAY_PORT : !RELAY.isEmpty() ? RELAY : PLACEHOLDER + ":" + RELAY_PORT;
    }
}

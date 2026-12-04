package dev.peanuts.online;

import android.content.Context;
import android.content.SharedPreferences;

/**
 * Peanuts Online's device preferences (SPEC 2, 3.4, 3.5, 4), in Peanuts' preferences ("peanuts"), which the launcher writes and the game's process reads at
 * the start (MODE_MULTI_PROCESS, as LocalStart reads the player ID). Until consent every room is This Wi-Fi only, whatever else is stored.
 */
public final class OnlinePrefs {
    private OnlinePrefs() {}

    public static final String CONSENT = "online_consent";        // asked once, through Turn on
    public static final String ALL = "online_rooms_all";          // Settings, Console, Online: Online rooms for every game (on by default)
    public static final String OFF_PREFIX = "online_off_";        // + title ID: this game's Online rooms switched off
    public static final String WHO_PREFIX = "online_who_";        // + title ID: Who can join new rooms (OnlineText.Who's name), Friends with the code by default
    public static final String HIDE = "online_hide";              // Hide my internet address, device-wide
    public static final String BLOCKED = "online_blocked";        // BlockList's lines, device-wide
    public static final String CHECK = "online_check";            // Check connection's last line
    public static final String CHECK_DAY = "online_check_day";    // its day (days since 1970, local time)

    /** Access values the node takes (Bridge.onlineSet), the order of OnlineText.Who */
    public static final int ACCESS_WIFI = 0, ACCESS_FRIENDS = 1, ACCESS_EVERYONE = 2;
    /** Bridge.onlineSet's flag: no direct path, always the relay */
    public static final int FLAG_HIDE = 1;

    public static SharedPreferences prefs(Context c) { return c.getSharedPreferences("peanuts", Context.MODE_MULTI_PROCESS); }

    public static boolean consent(Context c) { return prefs(c).getBoolean(CONSENT, false); }

    public static void setConsent(Context c, boolean on) { prefs(c).edit().putBoolean(CONSENT, on).apply(); }

    public static boolean all(Context c) { return prefs(c).getBoolean(ALL, true); }

    public static void setAll(Context c, boolean on) { prefs(c).edit().putBoolean(ALL, on).apply(); }

    /** This game's Online rooms switch as shown (consent aside) */
    public static boolean gameOn(Context c, String titleId) { return all(c) && !prefs(c).getBoolean(OFF_PREFIX + titleId, false); }

    public static void setGameOn(Context c, String titleId, boolean on) { prefs(c).edit().putBoolean(OFF_PREFIX + titleId, !on).apply(); }

    /** Whether rooms of this game may go online at all: consent, Settings and the game's switch */
    public static boolean allowed(Context c, String titleId) { return consent(c) && gameOn(c, titleId); }

    public static OnlineText.Who who(Context c, String titleId) {
        String v = prefs(c).getString(WHO_PREFIX + titleId, null);
        for (OnlineText.Who w : OnlineText.Who.values()) if (w.name().equals(v)) return w;
        return OnlineText.Who.FRIENDS;
    }

    public static void setWho(Context c, String titleId, OnlineText.Who w) { prefs(c).edit().putString(WHO_PREFIX + titleId, w.name()).apply(); }

    /** What the node gets for this game: This Wi-Fi only until online is allowed */
    public static int access(Context c, String titleId) { return allowed(c, titleId) ? who(c, titleId).ordinal() : ACCESS_WIFI; }

    public static boolean hide(Context c) { return prefs(c).getBoolean(HIDE, false); }

    public static void setHide(Context c, boolean on) { prefs(c).edit().putBoolean(HIDE, on).apply(); }

    public static String blocked(Context c) { return prefs(c).getString(BLOCKED, ""); }

    public static void block(Context c, String playerId, String name) { prefs(c).edit().putString(BLOCKED, BlockList.add(blocked(c), playerId, name)).apply(); }

    public static void unblock(Context c, String playerId) { prefs(c).edit().putString(BLOCKED, BlockList.remove(blocked(c), playerId)).apply(); }
}

package dev.peanuts.online;

import java.util.Locale;

/**
 * Peanuts Online's texts for online rooms (pillar A): the Players tab's online parts, the details, Who can join, the code dialog, the pop-ups, the game page's
 * tile and area, the consent page, Settings and the hosting notification, in one place as LocalText is for Peanuts Local. Words that Local already says (a room's
 * name, "3 of 8 players", the room marks) stay in LocalText and are used from there. Plain Java: OnlineTextJvmTest.
 */
public final class OnlineText {
    private OnlineText() {}

    public static final String FEATURE = "Peanuts Online", ONLINE_ROOMS = "Online rooms";

    // ---- the Players tab's card ----

    public static final String READY_TITLE = "Ready to play together";
    public static final String READY_LINE = "Create or join a room in the game's local play. Friends on this Wi-Fi and online can join.";
    public static final String MOBILE_LINE = "On mobile data. Online rooms work, races may stutter.";
    public static final String JOINED_ONLINE = "You joined online", JOINED_WIFI = "You joined on this Wi-Fi";
    public static final String ENDED_TITLE = "The last room ended";
    public static final String ENDED_HINT = "A steady Wi-Fi helps more than mobile data.";

    /** The guest card's right side: "42 ms to the host" */
    public static String toHost(int ms) { return ms + " ms to the host"; }

    // ---- the Players tab's sections ----

    public static final String PLAY_ONLINE_TOO = "Play online too";
    public static final String WHO_CAN_JOIN_ROOM = "Who can join your room", WHO_CAN_JOIN = "Who can join";
    public static final String WHO_NEXT_ROOM = "For the next room the game creates";
    public static final String SHARE_CODE = "Share code";
    public static final String CODE_CARD_LINE = "Your room code. Friends type it under Join with code, on this Wi-Fi or anywhere online.";
    public static final String IN_YOUR_ROOM = "In your room", IN_THE_ROOM = "In the room";
    public static final String NO_INTERNET_SECTION = "No internet. Rooms on this Wi-Fi still work.";
    public static final String DOWN_SECTION = "Online rooms are down right now. Rooms on this Wi-Fi still work.";
    public static final String JOIN_WITH_CODE = "Join with code";
    public static final String JOIN_WITH_CODE_LINE = "A friend's room, on this Wi-Fi or online";
    public static final String SHOW_MORE = "Show more";
    public static final String HOST_NOTE = "Removing someone takes them out of the game's session. They can come back with the code. Keep the screens on: the room "
            + "ends for everyone when this game stops.";

    /** "Join Lena's room again", above everything once the last room ended */
    public static String joinAgain(String host) { return "Join " + room(host) + " again"; }

    /** The phone's code line under the code: "Friends with the code can join" (the Who can join value, then "can join") */
    public static String canJoin(String who) { return who + " can join"; }

    /** "Lena's room" (LocalText.room's words) */
    public static String room(String host) { return host + "'s room"; }

    /** "4 of 8", the count beside In your room */
    public static String count(int count, int max) { return count + " of " + max; }

    /** Play online too's line and its mark (R4 a) */
    public static final String PLAY_ONLINE_TOO_LINE = "Friends join from anywhere.", TURN_ON_MARK = "Turn on";
    /** Consent given while the game runs: the node takes internet play at its start */
    public static final String NEXT_START = "Online rooms work from this game's next start.";
    public static final String NO_ROOMS_ONLINE = "No rooms online yet";
    /** Under the list for a guest (P3) */
    public static final String GUEST_NOTE = "Everyone's line shows their connection to the host. To leave, use the game's own menu. If the host's game stops, the room "
            + "closes for everyone.";

    // ---- rows: marks, lines, bars ----

    public static final String MARK_OTHER_PEANUTS = "Other Peanuts", MARK_BUILD_FIRST = "Build first";
    public static final String THIS_DEVICE = "This device", SAME_WIFI = "Same Wi-Fi", ONLINE = "Online", ONLINE_WEAK = "Online, weak connection";
    public static final String HOST = "Host", REMOVE = "Remove";
    public static final String GOOD = "Good", OK = "OK", WEAK = "Weak";

    /** 3 bars Good (under 80 ms and under 2 % lost), 2 OK (to 150 ms or 5 %), 1 Weak (SPEC 4) */
    public static int bars(int ms, double lostPercent) {
        if (ms < 80 && lostPercent < 2) return 3;
        if (ms <= 150 && lostPercent <= 5) return 2;
        return 1;
    }

    public static String quality(int bars) { return bars >= 3 ? GOOD : bars == 2 ? OK : WEAK; }

    /** "48 ms" */
    public static String ms(int ms) { return ms + " ms"; }

    // ---- player details (R2), host only ----

    public static final String CONNECTION = "Connection", DATA_LOST = "Data lost on the way", ROUTE = "Route";
    public static final String DIRECT = "Direct", THROUGH_RELAY = "Through Peanuts' relay";
    public static final String REMOVE_AND_BLOCK = "Remove and block";
    public static final String REMOVE_NOTE = "Removed players can come back with the code. Blocked ones can't join your rooms again, in any game. Undo it on a game's "
            + "page under Peanuts Online.";

    /** "Joined 4 min ago"; under a minute "Joined just now" */
    public static String joinedAgo(long seconds) { return seconds < 60 ? "Joined just now" : "Joined " + seconds / 60 + " min ago"; }

    /** "Good, 48 ms" */
    public static String connection(int ms, double lostPercent) { return quality(bars(ms, lostPercent)) + ", " + ms(ms); }

    /** "0.4 %" (one decimal, a dot in every locale) */
    public static String lost(double percent) { return String.format(Locale.ROOT, "%.1f %%", percent); }

    /** Not measured yet: the node has no link values for this player (yet) */
    public static final String NOT_MEASURED = "Not measured yet";

    /** Under the list after Remove and block */
    public static String removedBlocked(String name) { return name + " was removed and blocked. Undo it on the game's page under Peanuts Online."; }

    // ---- room details (R3), a public room ----

    public static final String PLAYERS = "Players", GAME_VERSION = "Game version", MODS = "Mods", SAME_AS_YOURS = "Same as yours";
    public static final String NOT_IN_LIST = "Not in the game's room list";
    public static final String SHOW_ANYWAY = "Show in the game anyway";

    /** "4.0.1, same as yours" */
    public static String sameVersion(String version) { return version + ", same as yours"; }

    /** "Tom's room is far away. Races may stutter for everyone in it." */
    public static String far(String host) { return room(host) + " is far away. Races may stutter for everyone in it."; }

    /** Under Show in the game anyway */
    public static String showAnywayLine(String host) {
        return "Then open the game's local play and pick " + room(host) + ". Rooms close by show up there by themselves.";
    }

    // ---- Who can join (P5) ----

    public enum Who {
        WIFI("This Wi-Fi only", "Players on the same Wi-Fi or hotspot. Nothing goes over the internet.", "Only this Wi-Fi can join now"),
        FRIENDS("Friends with the code", "Anyone you give the code to, here or online. Your room is not listed anywhere.",
                "Only friends with the code can join now"),
        EVERYONE("Everyone", "Your room shows in Peanuts' online room list and in the game's own room list. You can remove anyone.",
                "Everyone can join your room now");

        public final String title, line, changed;

        Who(String title, String line, String changed) { this.title = title; this.line = line; this.changed = changed; }
    }

    public static final String WHO_NOTE = "Applies at once, also to a room that is open now. Rooms everyone can join always go through Peanuts' relay, so other "
            + "players never see your internet address.";

    // ---- the code dialog (R1) ----

    public static final String ROOM_CODE = "Room code";
    public static final String NO_ROOM = "No room with this code. Check it with the host.";
    public static final String CODE_HINT = "A friend's online code has 16 letters and digits. A code from this Wi-Fi is shorter. Both work here.";

    /** "Lena's room isn't open yet. It shows up in the game once Lena's game opens it." */
    public static String notOpenYet(String host) { return room(host) + " isn't open yet. It shows up in the game once " + host + "'s game opens it."; }

    /** An online code typed before online rooms are on */
    public static final String NEEDS_ONLINE = "That's an online room code. Turn on Play online too first.";

    // ---- pop-ups (SPEC 3.2): a title and a quieter line, null for one line ----

    /** "Kai joined", "Kai and Mara joined" (two within 2 s) */
    public static String joined(String a, String b) { return (b == null ? a : a + " and " + b) + " joined"; }

    public static String left(String name) { return name + " left"; }

    public static String dropped(String name) { return name + "'s connection dropped"; }

    /** The line under a join, leave or drop: "4 of 8 players in your room" */
    public static String inYourRoom(int count, int max) { return count + " of " + max + " players in your room"; }

    public static String weakTo(String host) { return "Weak connection to " + room(host); }

    /** "190 ms. Races may stutter." */
    public static String weakLine(int ms) { return ms + " ms. Races may stutter."; }

    public static final String HOST_WEAK = "Your connection is weak", HOST_WEAK_LINE = "Everyone in your room may stutter.";
    public static final String LOST = "Connection lost";

    public static String gettingBack(String host) { return "Getting back into " + room(host); }

    public static String back(String host) { return "Back in " + room(host); }

    public static String gaveUp(String host) { return "Lost the connection to " + room(host); }

    public static final String GAVE_UP_LINE = "The game ends the session on its own";
    public static final String REMOVED = "Removed by the host";   // no second line: a removed guest may join again, a blocked one may not, and the guest cannot tell which

    /** A station's room ended because its host stopped the game: said plainly, "The host ended the room" when the host's name is not known */
    public static String stopped(String host) { return ("the host".equals(host) ? "The host" : host) + " ended the room"; }

    public static final String STOPPED_LINE = "The room closed for everyone";
    public static final String NO_INTERNET = "No internet", NO_INTERNET_LINE = "Players on this Wi-Fi stay. Online players lost the room.";
    public static final String DOWN = "Online rooms are down right now", DOWN_LINE = "Players on this Wi-Fi can still join";
    public static final String CODE_COPIED = "Room code copied";

    /** Pop-up keys: the same key replaces. Connection lost, Back in and Lost the connection share one */
    public static final String KEY_LINK = "online.link", KEY_WEAK = "online.weak", KEY_ROOM = "online.room", KEY_WHO = "online.who", KEY_CODE = "online.code",
            KEY_NET = "online.net";

    // ---- the game page: tile and area (A1 to A3) ----

    public static final String TILE_ON = "Play together over the internet", TILE_UNTESTED = "Not tested yet, may work", TILE_OFF = "Off for this game",
            TILE_NO_CONSENT = "Turn on to play online", TILE_NO_LOCAL = "This game has no local play", TILE_BROKEN = "Not available for this game";
    public static final String CHIP_TESTED = "Tested", CHIP_UNTESTED = "Not tested yet";
    public static final String AREA_INTRO = "The game's local play over the internet: friends join your room from anywhere, the same way devices on one Wi-Fi do.";
    public static final String AREA_UNTESTED = "Nobody has checked this game online yet, it may work.";
    public static final String SECTION_ROOMS = "ONLINE ROOMS", SECTION_CONNECTION = "CONNECTION", SECTION_IN_ROOMS = "IN ROOMS";
    public static final String ROOMS_SWITCH_LINE = "Rooms you create in the game are open online too. Off: this Wi-Fi only.";
    public static final String ROOMS_SWITCH_LINE_SHORT = "Rooms you create are open online too. Off: this Wi-Fi only.";
    public static final String WHO_NEW_ROOMS = "Who can join new rooms";
    public static final String WHO_NEW_ROOMS_LINE = "Also changeable in the game's quick menu, under Players";
    public static final String CHECK = "Check connection";
    public static final String HIDE = "Hide my internet address", HIDE_LINE = "Always go through Peanuts' relay. A bit more delay.";
    public static final String NAME_LINE = "Others see this name. Change it in Settings, Users.";
    public static final String BLOCKED = "Blocked players", UNBLOCK = "Unblock";

    /** Check connection's last result: "Today: internet ok, room server 31 ms, friends can reach you directly"; ms below 0: the room server did not answer */
    public static String checked(boolean internet, int serverMs, boolean direct) {
        if (!internet) return "Today: no internet";
        if (serverMs < 0) return "Today: internet ok, room server not reachable";
        return "Today: internet ok, room server " + serverMs + " ms, friends can reach you " + (direct ? "directly" : "only through Peanuts' relay");
    }

    /** The area of a game whose local play is known not to work (local_play 0), in place of its switches */
    public static final String AREA_BROKEN = "This game's local play does not work in Peanuts yet, so it cannot go online either.";
    public static final String BLOCKED_NONE = "No one is blocked. Blocking someone is in the game's quick menu, under Players.";
    public static final String BLOCKED_NOTE = "Blocked players can't join your rooms on this device, in any game. Unblock lets them join with the code again.";
    /** A blocked player whose name was not known */
    public static final String UNNAMED = "Player";

    /** Blocked players' value: "No one", "1 player", "3 players" */
    public static String blockedCount(int n) { return n <= 0 ? "No one" : n == 1 ? "1 player" : n + " players"; }

    /** The second screen's words for Check connection and Hide my internet address */
    public static final String CHECK_HELP = "Checks whether this device reaches the internet and Peanuts' room server, and how quickly. It runs only when you "
            + "press it.";
    public static final String HIDE_HELP = "For every game on this device.";

    /** A blocked player's row as one sentence: "Kai, blocked. Unblock" */
    public static String blockedSentence(String name) { return name + ", blocked. " + UNBLOCK; }

    // ---- consent (A4, A5) ----

    public static final String CONSENT_TITLE = "Play online", CONSENT_SUB = "Asked once on this device";
    public static final String CONSENT_INTRO = "Online rooms take a game's local play over the internet. Friends join your room from anywhere, with its code or from the "
            + "room list.";
    public static final String WHO_SEES = "WHO SEES WHAT";
    /** {what, who sees it} in order */
    public static final String[][] SEES = {
        {"Peanuts' room server", "The game and its version, your name, your room's players and your internet address. Nothing is kept after the room ends."},
        {"Players in your room", "Your name. On a direct connection also your internet address. Rooms everyone can join always hide it."},
        {"Everything else", "The game's data is encrypted between the players. No saves, files or accounts leave this device."},
    };
    public static final String TURN_ON = "Turn on online rooms", NOT_NOW = "Not now";
    public static final String CONSENT_FOOT = "Turn it off again on a game's page, or for every game in Settings.";

    // ---- Settings, Console ----

    public static final String SETTINGS_GROUP = "Online";
    public static final String SETTINGS_ROOMS_LINE = "For every game: rooms you create are open online too. Off: this Wi-Fi only.";

    // ---- outside the game (3.7) ----

    public static final String COPY_CODE = "Copy code";

    /** The hosting notification's title: "Hosting Mario Kart 8 Deluxe online" */
    public static String hostingTitle(String game) { return "Hosting " + game + " online"; }

    /** "3 of 8 players. Code 7KQ2-M9XD-4TBA-WP3R" */
    public static String hostingText(int count, int max, String code) { return count + " of " + max + " players. Code " + code; }

    /** The share text: no link */
    public static String share(String game, String code) {
        return "Join my " + game + " room in Peanuts. In the game's quick menu, open Players, then Join with code: " + code;
    }

    // ---- accessibility (SPEC 6): every row as one sentence ----

    /** "Mara, online, good connection, 48 milliseconds. Remove from the room" (removable: the host's view of another player) */
    public static String playerSentence(String name, String where, int bars, int ms, boolean host, boolean removable) {
        StringBuilder s = new StringBuilder(name).append(", ").append(where.toLowerCase(Locale.ROOT));
        if (host) s.append(", host");
        if (ms >= 0) s.append(", ").append(quality(bars).toLowerCase(Locale.ROOT)).append(" connection, ").append(ms).append(" milliseconds");
        s.append('.');
        if (removable) s.append(" Remove from the room");
        return s.toString();
    }

    /** A row's sentence with the ms written in place since (the row's number changes every second; TalkBack reads the sentence, not the number) */
    public static String withMs(String sentence, int ms) {
        return sentence.replaceFirst("connection, \\d+ milliseconds", "connection, " + ms + " milliseconds");
    }

    /** "Mara's room, 3 of 8 players, good connection, 38 milliseconds, open" */
    public static String roomSentence(String host, int count, int max, int bars, int ms, String mark) {
        return room(host) + ", " + count + " of " + max + " players, " + quality(bars).toLowerCase(Locale.ROOT) + " connection, " + ms + " milliseconds, "
                + mark.toLowerCase(Locale.ROOT);
    }
}

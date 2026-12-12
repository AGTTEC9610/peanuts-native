package dev.peanuts.online;

/**
 * the environment keys that turn online play on or carry the Nextendo account (engine/peanuts/net/README.md), and the ones that take a Local room onto
 * the internet (online rooms: DM_COOP_INTERNET, its room code, its relay, who can join; engine/peanuts/coop/README.md). Only the launcher writes them, from its own
 * sign-in and the player's choice for this start (Play together, peanuts-docs/multiplayer/PLAY-TOGETHER.md, contracts 1 and 3). A line that names one in env.txt,
 * env-&lt;id&gt;.txt, Settings › Advanced, a game's own lines or a pack's is refused (GameActivity.guard), so no file a game or a pack brings can start networking or
 * stand in for the account. Plain Java, for the JVM test.
 */
public final class OnlineEnv {
    private OnlineEnv() {}

    /** The keys a start's online lines carry (Nextendo.envLines, through PlayMode): the switch, the account and its country */
    public static final String ONLINE = "PN_ONLINE", PID = "PN_NEXTENDO_PID", TOKEN = "PN_NEXTENDO_TOKEN", COUNTRY = "PN_NEXTENDO_COUNTRY";

    /** Online rooms' keys: written by Peanuts Local's start (LocalStart), into the launcher's own lines, only after the player's consent */
    public static final String[] ROOMS = {"DM_COOP_INTERNET", "DM_COOP_ROOM", "DM_COOP_RELAY", "DM_COOP_ACCESS"};

    /** PN_ONLINE, PN_ONLINE_UNVERIFIED, every PN_NEXTENDO_* key (the account, the redirect's addresses, the extra pins, the country) and online rooms' keys */
    public static boolean launcherOnly(String key) {
        if (key.startsWith("PN_ONLINE") || key.startsWith("PN_NEXTENDO_")) return true;
        for (String k : ROOMS) if (k.equals(key)) return true;
        return false;
    }
}

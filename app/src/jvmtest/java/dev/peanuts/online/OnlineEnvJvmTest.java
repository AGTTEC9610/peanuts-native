package dev.peanuts.online;

/** OnlineEnv.launcherOnly, on the JVM (tests/test_online_env.py) */
public final class OnlineEnvJvmTest {
    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }

    public static void main(String[] args) {
        for (String k : new String[] {"PN_ONLINE", "PN_ONLINE_UNVERIFIED", "PN_NEXTENDO_PID", "PN_NEXTENDO_TOKEN", "PN_NEXTENDO_SERVER", "PN_NEXTENDO_NAT", "PN_NEXTENDO_PIN", "PN_NEXTENDO_COUNTRY",
                "DM_COOP_INTERNET", "DM_COOP_ROOM", "DM_COOP_RELAY", "DM_COOP_ACCESS"})
            check(OnlineEnv.launcherOnly(k), k + " is launcher-only");
        for (String k : new String[] {"PN_NET_TRACE", "DM_SAVE", "DM_COOP", "DM_COOP_MODS", "DM_COOP_DISCOVERY", "DM_COOP_ROOMS", "DM_COOP_INTERNET_X", "PN_GPU_FLOOR_BEAT", "XPN_ONLINE", "pn_online"})
            check(!OnlineEnv.launcherOnly(k), k + " is not");
        System.out.println("ok");
    }
}

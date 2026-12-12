package dev.peanuts.online;

/**
 * The game page's Peanuts Online tile (SPEC 3.4, boards A1 to A3): its state from the game's local play, consent and the switches, the line it shows, and
 * what A does on it. Plain Java: OnlinePagesJvmTest.
 */
public final class OnlineTile {
    private OnlineTile() {}

    public enum State {
        ON(OnlineText.TILE_ON), UNTESTED(OnlineText.TILE_UNTESTED), OFF(OnlineText.TILE_OFF), NO_CONSENT(OnlineText.TILE_NO_CONSENT),
        NO_LOCAL(OnlineText.TILE_NO_LOCAL), BROKEN(OnlineText.TILE_BROKEN);

        public final String line;

        State(String line) { this.line = line; }

        /** Greyed and not opened: the game has no local play (the tile stays so the reason shows) */
        public boolean greyed() { return this == NO_LOCAL; }

        /** A opens the consent page first (online not allowed on this device yet), else the area */
        public boolean asksFirst() { return this == NO_CONSENT; }
    }

    /**
     * offered: the game gets Play together (PlayTogether.offered: its main imports nn::ldn and local_play is not "0"); localPlay: its profile's local_play
     * ("" without the row or without a profile); gameOn: OnlinePrefs.gameOn
     */
    public static State state(boolean offered, String localPlay, boolean consent, boolean gameOn) {
        String v = localPlay == null ? "" : localPlay.trim();
        if (!offered) return v.equals("0") ? State.BROKEN : State.NO_LOCAL;
        if (!consent) return State.NO_CONSENT;
        if (!gameOn) return State.OFF;
        return tested(v) ? State.ON : State.UNTESTED;
    }

    /** local_play's "tested" (LdnGames.tested's rule): the game was played together between two devices and works */
    public static boolean tested(String localPlay) {
        String v = localPlay == null ? "" : localPlay.trim();
        return v.equals("tested") || v.startsWith("tested ");
    }

    /** The area's sentence under its title: the intro, and for a game nobody checked online yet that it may work; a broken game's reason alone */
    public static String sentence(State s, boolean tested) {
        if (s == State.BROKEN || s == State.NO_LOCAL) return s == State.BROKEN ? OnlineText.AREA_BROKEN : OnlineText.TILE_NO_LOCAL + ".";
        return tested ? OnlineText.AREA_INTRO : OnlineText.AREA_INTRO + " " + OnlineText.AREA_UNTESTED;
    }
}

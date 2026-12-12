package dev.peanuts.online;

import android.app.Activity;
import android.widget.LinearLayout;

import java.util.function.Consumer;

/**
 * One provider of Peanuts Online: a way a game plays over the internet. Peanuts Online is the umbrella; its surfaces (the game page's tile and area, the
 * quick menu's Players tab) show only while a provider is available, and ask each one in {@link OnlineArea#PROVIDERS}' order. A game has two menus that can go
 * online, and a provider serves one of them, so two providers can serve one start: the game's local wireless menu over the internet (Peanuts' own online
 * rooms, on the Co-op module and the room server) and the game's own online menu (Nextendo, on the host's online layer, parked for now). Each provider keeps
 * its own parts; this is only what the shared surfaces ask.
 * <ul>
 * <li>Availability: {@link #available}, in this build and right now, with no network and no file read (a parked provider, one whose server has no home).</li>
 * <li>What it offers for a game: {@link #offered}; the tile's line ({@link #tileLine}, its status for this game in a few words) and its section of the area
 *     ({@link #area}).</li>
 * <li>Sign-in, if it has one: its own. Nextendo's is each user's Online account row in Settings › Users (OnlineAccount); rooms have none.</li>
 * <li>A run: PlayMode stays the only writer of a start's online keys, and GameActivity.guard refuses them from every file and setting (OnlineEnv). Nextendo's
 *     lines come from PlayMode.complete; the rooms' from Peanuts Local's start (LocalStart), whose room they open online too.</li>
 * </ul>
 * A new provider (a game's own server, another network): implement this, add it to {@link OnlineArea#PROVIDERS}, put its start keys in OnlineEnv.launcherOnly
 * and its lines in PlayMode; peanuts-docs/multiplayer/online/README.md, Providers, says the same for the docs.
 */
public interface OnlineProvider {
    /** The game page's facts a provider reads: the title, its name, its pack folder (null before a build), whether it plays, the page's again and its other areas */
    final class Game {
        public final String titleId, name, packDir;
        public final boolean plays;
        public final Runnable again;
        public final Consumer<String> openArea;
        public Game(String titleId, String name, String packDir, boolean plays, Runnable again, Consumer<String> openArea) {
            this.titleId = titleId;
            this.name = name;
            this.packDir = packDir;
            this.plays = plays;
            this.again = again;
            this.openArea = openArea;
        }
    }

    /** Its name, for the log */
    String name();

    /** Whether this build has it and it is up: no network, no file */
    boolean available();

    /** Whether it has something for this game: the page's area shows its section */
    boolean offered(Game g);

    /** Its status for the game in a few words: the tile's line when it is the first provider that offers the game */
    CharSequence tileLine(Activity a, Game g);

    /** Its section of the game's Peanuts Online area; wide: the Thor's or a tablet's page */
    void area(Activity a, LinearLayout body, Game g, boolean wide);
}

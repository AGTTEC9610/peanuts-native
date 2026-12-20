// a test of the fork's own classes (Peanuts Online: the public room list, its order and marks, and what the game's own list gets)
package dev.peanuts.online;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import dev.peanuts.local.RoomCompat;

/** OnlineRooms on the JVM (no argument; prints "ok" or throws) */
public final class OnlineRoomsJvmTest {
    private static final String MK8D = "0100152000022000", BUILD = "158c0c7399aabd7b", OLD = "0011223344556677", MODS = "0000000000000000",
            CTGP = "00000000deadbeef", RELAY = "203.0.113.5:47610";

    private static void eq(Object got, Object want, String what) {
        if (got == null ? want != null : !got.equals(want)) throw new AssertionError(what + ": got " + got + ", want " + want);
    }

    /** A room; code from its name so each is its own */
    private static OnlineRooms.Room room(String name, String build, String mods, int peanuts, int count, boolean closed, int hostMs) {
        String code = (name.toUpperCase() + "0000000000000000").replaceAll("[^0-9A-HJKMNP-TV-Z]", "0").substring(0, 16);
        return new OnlineRooms.Room(MK8D, build, mods, peanuts, name, count, 8, closed, code, "INFO" + name, hostMs);
    }

    private static List<String> names(List<OnlineRooms.Room> l) { List<String> o = new ArrayList<>(); for (OnlineRooms.Room r : l) o.add(r.name); return o; }

    public static void main(String[] args) {
        RoomCompat.Local here = new RoomCompat.Local(MK8D, BUILD, "4.0.1", MODS, 0, true);
        int own = 20;   // this device's RTT to the relay
        OnlineRooms.Room mara = room("Mara", BUILD, MODS, 4, 3, false, 18),   // 38 ms
                tom = room("Tom", BUILD, MODS, 4, 3, false, 210),              // 230 ms: far
                full = room("Kim", BUILD, MODS, 4, 8, false, 20),              // 40 ms, full
                jun = room("Jun", BUILD, CTGP, 4, 2, false, 21),               // other mods
                old = room("Ada", OLD, MODS, 4, 2, false, 5),                  // other version
                race = room("Bo", BUILD, MODS, 4, 4, true, 10),                // not open (a race)
                newer = room("Cy", BUILD, MODS, 5, 1, false, 10),              // another Peanuts
                near = room("Eli", BUILD, MODS, 4, 1, false, 5),               // 25 ms
                unknown = room("Fay", BUILD, MODS, 4, 1, false, -1);           // not measured
        List<OnlineRooms.Room> all = Arrays.asList(mara, tom, full, jun, old, race, newer, near, unknown);

        // marks (P1, F1)
        eq(OnlineRooms.mark(mara, OnlineRooms.compat(mara, here)), "Open", "open");
        eq(OnlineRooms.mark(tom, OnlineRooms.compat(tom, here)), "Open", "far stays Open");
        eq(OnlineRooms.mark(full, OnlineRooms.compat(full, here)), "Full", "full");
        eq(OnlineRooms.mark(jun, OnlineRooms.compat(jun, here)), "Other mods", "other mods");
        eq(OnlineRooms.mark(old, OnlineRooms.compat(old, here)), "Other version", "other version");
        eq(OnlineRooms.mark(race, OnlineRooms.compat(race, here)), "Not open", "closed: not open");
        eq(OnlineRooms.mark(newer, OnlineRooms.compat(newer, here)), "Other Peanuts", "another protocol");
        RoomCompat.Local unbuilt = new RoomCompat.Local(MK8D, null, null, MODS, 0, false);
        eq(OnlineRooms.mark(mara, OnlineRooms.compat(mara, unbuilt)), "Build first", "not built here");

        // the tab: rooms a player can go in first, then by ms (not measured last), then by name
        eq(names(OnlineRooms.ordered(all, here, own)), Arrays.asList("Eli", "Mara", "Tom", "Fay", "Ada", "Bo", "Cy", "Kim", "Jun"), "order");
        eq(names(OnlineRooms.ordered(all, here, -1)), Arrays.asList("Eli", "Fay", "Mara", "Tom", "Ada", "Bo", "Cy", "Jun", "Kim"), "own ms not known: by name");
        eq(OnlineRooms.far(tom, own), true, "230 ms is far");
        eq(OnlineRooms.far(mara, own), false, "38 ms is near");
        eq(OnlineRooms.far(unknown, own), true, "not measured counts as far");
        eq(OnlineRooms.far(room("Gus", BUILD, MODS, 4, 1, false, 130), own), true, "150 ms is far (under 150 is near)");
        eq(OnlineRooms.far(room("Hal", BUILD, MODS, 4, 1, false, 129), own), false, "149 ms is near");

        // 20 rows, then Show more
        List<OnlineRooms.Room> many = new ArrayList<>();
        for (int i = 0; i < 25; i++) many.add(room("R" + i, BUILD, MODS, 4, 1, false, i));
        eq(OnlineRooms.shown(many, false).size(), 20, "20 rows");
        eq(OnlineRooms.shown(many, true).size(), 25, "all after Show more");
        eq(OnlineRooms.shown(all, false).size(), 9, "fewer than 20: all");

        // the game's own list (A5): fitting and near, by ms; far only when asked; never other mods, versions, full or closed rooms
        eq(OnlineRooms.feed(all, here, own, null, Collections.emptyList(), RELAY),
                near.code + "\t" + RELAY + "\tINFOEli\n" + mara.code + "\t" + RELAY + "\tINFOMara\n", "near and fitting, by ms");
        eq(OnlineRooms.feed(all, here, own, tom.code, Collections.emptyList(), RELAY),
                near.code + "\t" + RELAY + "\tINFOEli\n" + mara.code + "\t" + RELAY + "\tINFOMara\n" + tom.code + "\t" + RELAY + "\tINFOTom\n", "Show in the game anyway");
        eq(OnlineRooms.feed(all, here, own, jun.code, Collections.emptyList(), RELAY).contains(jun.code), false, "anyway never takes a room that does not fit");
        eq(OnlineRooms.feed(all, here, own, null, Collections.emptyList(), null), "", "no relay: nothing");

        // typed codes first, with the lobby's info when the room is public, none for a friends room; not twice
        String friends = "7KQ2M9XD4TBAWP3R";
        eq(OnlineRooms.feed(all, here, own, null, Arrays.asList(friends, mara.code), RELAY),
                friends + "\t" + RELAY + "\t\n" + mara.code + "\t" + RELAY + "\tINFOMara\n" + near.code + "\t" + RELAY + "\tINFOEli\n", "typed first, once");

        // at most FED near rooms, the nearest; a far one asked for takes the last place
        String fed = OnlineRooms.feed(many, here, own, null, Collections.emptyList(), RELAY);
        eq(fed.split("\n").length, OnlineRooms.FED, "at most FED");
        eq(fed.startsWith(many.get(0).code), true, "nearest first");
        List<OnlineRooms.Room> withFar = new ArrayList<>(many);
        withFar.add(tom);
        String[] lines = OnlineRooms.feed(withFar, here, own, tom.code, Collections.emptyList(), RELAY).split("\n");
        eq(lines.length, OnlineRooms.FED, "still FED");
        eq(lines[OnlineRooms.FED - 1].startsWith(tom.code), true, "the far one last");

        // what the lobby sends is checked: a room whose fields do not fit is left out
        String info = repeat("A", 1534) + "==", code = "7KQ2M9XD4TBAWP3R";
        OnlineRooms.Room ok = OnlineRooms.room(MK8D, BUILD.toUpperCase(), MODS, "4", " Mara\n", 3, 8, false, code, info, 18, MK8D);
        eq(ok != null, true, "a room that fits");
        eq(ok.build, BUILD, "build in lower case");
        eq(ok.name, "Mara", "control characters out, trimmed");
        eq(OnlineRooms.room(MK8D, BUILD, MODS, "4", "Mara", 3, 8, false, code, "", -5, MK8D).hostMs, -1, "no info is fine; a negative host_ms is not known");
        eq(OnlineRooms.room("0100F2C0115B6000", BUILD, MODS, "4", "Mara", 3, 8, false, code, info, 18, MK8D), null, "another game");
        eq(OnlineRooms.room(MK8D, "158c0c73", MODS, "4", "Mara", 3, 8, false, code, info, 18, MK8D), null, "a short build");
        eq(OnlineRooms.room(MK8D, BUILD, MODS, "4", "Mara", 9, 8, false, code, info, 18, MK8D), null, "count over max");
        eq(OnlineRooms.room(MK8D, BUILD, MODS, "4", "Mara", 1, 9, false, code, info, 18, MK8D), null, "max over 8");
        eq(OnlineRooms.room(MK8D, BUILD, MODS, "4", "Mara", 1, 8, false, "7KQ2-M9XD-4TBA-WP3R", info, 18, MK8D), null, "a code not normalised");
        eq(OnlineRooms.room(MK8D, BUILD, MODS, "4", "Mara", 1, 8, false, code, "AAAA", 18, MK8D), null, "a short NetworkInfo");
        eq(OnlineRooms.room(MK8D, BUILD, MODS, "4", repeat("x", 33), 1, 8, false, code, info, 18, MK8D), null, "a name over 32 bytes");
        eq(OnlineRooms.room(MK8D, BUILD, MODS, "4", "\u0001", 1, 8, false, code, info, 18, MK8D), null, "a name of control characters only");
        eq(OnlineRooms.room(MK8D, BUILD, MODS, "4.0", "Mara", 1, 8, false, code, info, 18, MK8D).peanuts, -1, "a peanuts value that is no protocol number");
        eq(OnlineRooms.room(MK8D, BUILD, MODS, "5", "Mara", 1, 8, false, code, info, 18, MK8D).peanuts, 5, "a newer protocol");
        // a host's name from the lobby: no direction marks or invisible characters, an emoji's joiner stays
        OnlineRooms.Room bidi = OnlineRooms.room(MK8D, BUILD, MODS, "4", "Ma\u202Era\u200B", 1, 8, false, "7KQ2M9XD4TBAWP3R", "", 20, MK8D);
        eq(bidi.name, "Ma ra", "a direction override and a zero-width space go");
        OnlineRooms.Room emoji = OnlineRooms.room(MK8D, BUILD, MODS, "4", "Kai \uD83D\uDC69\u200D\uD83D\uDCBB", 1, 8, false, "7KQ2M9XD4TBAWP3R", "", 20, MK8D);
        eq(emoji.name, "Kai \uD83D\uDC69\u200D\uD83D\uDCBB", "the joiner of an emoji sequence stays");
        // the host's X25519 key as the lobby lists it: the node then takes only that host
        String key = repeat("Ab", 32);
        OnlineRooms.Room keyed = OnlineRooms.room(MK8D, BUILD, MODS, "4", "Mara", 1, 8, false, code, info, 18, key, MK8D);
        eq(keyed.hostKey, key.toLowerCase(), "a listed key, in lower case");
        eq(OnlineRooms.room(MK8D, BUILD, MODS, "4", "Mara", 1, 8, false, code, info, 18, null, MK8D).hostKey, "", "no key listed: none");
        eq(OnlineRooms.room(MK8D, BUILD, MODS, "4", "Mara", 1, 8, false, code, info, 18, key.substring(2), MK8D), null, "a key that is not 64 hex digits: the room left out");
        eq(OnlineRooms.room(MK8D, BUILD, MODS, "4", "Mara", 1, 8, false, code, info, 18, repeat("g", 64), MK8D), null, "a key that is not hex: the room left out");
        String fedKeyed = OnlineRooms.feed(Collections.singletonList(keyed), here, own, null, new ArrayList<>(), RELAY);
        eq(fedKeyed, code + "\t" + RELAY + "\t" + info + "\t" + key.toLowerCase() + "\n", "the node gets the key as a 4th field");
        eq(OnlineRooms.feed(Collections.singletonList(keyed), here, own, null, new ArrayList<>(Collections.singletonList(code)), RELAY),
                code + "\t" + RELAY + "\t" + info + "\t" + key.toLowerCase() + "\n", "a typed code of a listed room: its key too");
        System.out.println("ok");
    }

    private static String repeat(String s, int n) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append(s);
        return b.toString();
    }
}

// a test of the fork's own classes (Peanuts Online: the words of online rooms and the block list)
package dev.peanuts.online;

import java.util.Map;

/** OnlineText and BlockList on the JVM (no argument; prints "ok" or throws): the spec's words, the bars, and the block list's lines */
public final class OnlineTextJvmTest {
    private static void eq(Object got, Object want, String what) {
        if (got == null ? want != null : !got.equals(want)) throw new AssertionError(what + ": got " + got + ", want " + want);
    }

    public static void main(String[] args) {
        // bars (SPEC 4): Good under 80 ms and 2 %, OK to 150 ms or 5 %, Weak above
        eq(OnlineText.bars(79, 1.9), 3, "good");
        eq(OnlineText.bars(80, 0), 2, "80 ms is OK");
        eq(OnlineText.bars(10, 2), 2, "2 % is OK");
        eq(OnlineText.bars(150, 5), 2, "150 ms and 5 % are OK");
        eq(OnlineText.bars(151, 0), 1, "weak by ms");
        eq(OnlineText.bars(20, 5.1), 1, "weak by loss");
        eq(OnlineText.connection(48, 0.4), "Good, 48 ms", "R2's connection");
        eq(OnlineText.lost(0.4), "0.4 %", "R2's loss");
        eq(OnlineText.joinedAgo(240), "Joined 4 min ago", "R2's card");
        eq(OnlineText.joinedAgo(30), "Joined just now", "under a minute");

        // the tab
        eq(OnlineText.toHost(42), "42 ms to the host", "guest card");
        eq(OnlineText.joinAgain("Lena"), "Join Lena's room again", "after the last room");
        eq(OnlineText.canJoin(OnlineText.Who.FRIENDS.title), "Friends with the code can join", "P4's code line");
        eq(OnlineText.notOpenYet("Lena"), "Lena's room isn't open yet. It shows up in the game once Lena's game opens it.", "code dialog");
        eq(OnlineText.sameVersion("4.0.1"), "4.0.1, same as yours", "R3");
        eq(OnlineText.far("Tom"), "Tom's room is far away. Races may stutter for everyone in it.", "R3 far");

        // pop-ups
        eq(OnlineText.joined("Kai", null), "Kai joined", "a join");
        eq(OnlineText.joined("Kai", "Mara"), "Kai and Mara joined", "two joins");
        eq(OnlineText.inYourRoom(4, 8), "4 of 8 players in your room", "the line under a join");
        eq(OnlineText.weakLine(190), "190 ms. Races may stutter.", "weak");
        eq(OnlineText.gettingBack("Lena"), "Getting back into Lena's room", "lost");
        eq(OnlineText.back("Lena"), "Back in Lena's room", "back");
        eq(OnlineText.gaveUp("Lena"), "Lost the connection to Lena's room", "given up");
        eq(OnlineText.stopped("Lena"), "Lena ended the room", "host stopped");
        eq(OnlineText.stopped("the host"), "The host ended the room", "host stopped, name not known");
        eq(OnlineText.Who.EVERYONE.changed, "Everyone can join your room now", "who changed");

        // the game page and outside the game
        eq(OnlineText.checked(true, 31, true), "Today: internet ok, room server 31 ms, friends can reach you directly", "check, direct");
        eq(OnlineText.checked(true, 31, false), "Today: internet ok, room server 31 ms, friends can reach you only through Peanuts' relay", "check, relay");
        eq(OnlineText.hostingTitle("Mario Kart 8 Deluxe"), "Hosting Mario Kart 8 Deluxe online", "notification title");
        eq(OnlineText.hostingText(3, 8, "7KQ2-M9XD-4TBA-WP3R"), "3 of 8 players. Code 7KQ2-M9XD-4TBA-WP3R", "notification text");
        eq(OnlineText.share("Mario Kart 8 Deluxe", "7KQ2-M9XD-4TBA-WP3R"), "Join my Mario Kart 8 Deluxe room in Peanuts. In the game's quick menu, open Players, then "
                + "Join with code: 7KQ2-M9XD-4TBA-WP3R", "share text");
        eq(OnlineText.SEES.length, 3, "three who-sees-what rows");

        // accessibility: one sentence per row
        eq(OnlineText.playerSentence("Mara", OnlineText.ONLINE, 3, 48, false, true), "Mara, online, good connection, 48 milliseconds. Remove from the room", "SPEC 6");
        eq(OnlineText.roomSentence("Mara", 3, 8, 3, 38, "Open"), "Mara's room, 3 of 8 players, good connection, 38 milliseconds, open", "a room row");
        eq(OnlineText.withMs(OnlineText.roomSentence("Room 5", 3, 8, 3, 38, "Open"), 7), "Room 5's room, 3 of 8 players, good connection, 7 milliseconds, open", "the ms written in place");
        eq(OnlineText.withMs("Lena's room. You joined online. Good connection, 42 milliseconds to the host", 130), "Lena's room. You joined online. Good connection, 130 milliseconds to the host", "the guest's card");
        eq(OnlineText.withMs("Mara, this device", 9), "Mara, this device", "a row without ms stays");

        // the block list
        String a = "0123456789abcdef0123456789abcdef", b = "fedcba9876543210fedcba9876543210";
        String s = BlockList.add("", a, "Kai");
        s = BlockList.add(s, b, "Ma\tra\n");
        Map<String, String> m = BlockList.parse(s);
        eq(m.size(), 2, "two blocked");
        eq(m.get(b), "Ma ra", "a name without tabs or newlines");
        eq(BlockList.ids(s), a + "\n" + b + "\n", "the node's lines");
        eq(BlockList.parse(BlockList.add(s, "nothex", "x")).size(), 2, "a bad ID is left out");
        eq(BlockList.parse(BlockList.remove(s, a)).containsKey(a), false, "unblocked");
        eq(BlockList.parse(BlockList.add(s, a, "Kai")).keySet().iterator().next(), b, "blocked again: moved to the end");
        String many = "";
        for (int i = 0; i <= BlockList.MAX; i++) many = BlockList.add(many, String.format("%032x", i + 1), "p");
        eq(BlockList.parse(many).size(), BlockList.MAX, "at most MAX");
        eq(BlockList.parse(many).containsKey(String.format("%032x", 1)), false, "the oldest dropped");

        // the UI rules on every string
        for (java.lang.reflect.Field f : OnlineText.class.getFields()) {
            try {
                Object v = f.get(null);
                if (v instanceof String) rules((String) v, f.getName());
                if (v instanceof String[][]) for (String[] r : (String[][]) v) for (String x : r) rules(x, f.getName());
            } catch (IllegalAccessException e) { throw new AssertionError(e); }
        }
        for (OnlineText.Who w : OnlineText.Who.values()) { rules(w.title, w.name()); rules(w.line, w.name()); rules(w.changed, w.name()); }
        System.out.println("ok");
    }

    private static void rules(String s, String what) {
        if (s.matches("(?s).*[·•–—].*") || s.contains(" - ") || s.contains("!"))
            throw new AssertionError(what + " breaks the UI rules: " + s);
        for (int i = 0; i < s.length(); i++) if (Character.isSurrogate(s.charAt(i))) throw new AssertionError(what + " has an emoji: " + s);
    }
}

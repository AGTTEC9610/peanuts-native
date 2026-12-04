// a test of the fork's own classes (Peanuts Local: the Players tab's rows and texts)
package dev.peanuts.ingame;

import java.util.List;

import dev.peanuts.local.RoomState;

/** PlayersList on the JVM (no argument; prints "ok" or throws) */
public final class PlayersListJvmTest {
    private static void eq(Object got, Object want, String what) {
        if (got == null ? want != null : !got.equals(want)) throw new AssertionError(what + ": got " + got + ", want " + want);
    }

    public static void main(String[] args) {
        // The host's open room: the host first whatever the line order, the own row marked, Remove on every other row
        RoomState h = RoomState.parse("v=1\nrole=host\nphase=open\nport=47600\nmax=8\ncount=3\nself=0\n"
                + "node=2\t169.254.61.3\tKai\nnode=0\t169.254.61.1\tLena\nnode=1\t169.254.61.2\tLena\n");
        List<PlayersList.Row> rows = PlayersList.rows(h);
        eq(rows.size(), 3, "host rows");
        eq(rows.get(0).node.index, 0, "the host first");
        eq(rows.get(0).node.isHost(), true, "node 0 is the host");
        eq(rows.get(0).self, true, "the host's own row");
        eq(rows.get(0).removable, false, "the host cannot remove itself");
        eq(rows.get(1).node.index, 1, "then by node index");
        eq(rows.get(1).removable, true, "Remove on another row");
        eq(rows.get(2).node.index, 2, "node 2 last");
        eq(rows.get(2).removable, true, "Remove on every other row");
        eq(rows.get(2).name(), "Kai", "the name as the game set it");
        eq(PlayersList.state(h), null, "a room to list");
        eq(PlayersList.heading(h), "In your room", "host heading");
        eq(PlayersList.count(h), "3 of 8", "count");

        // A station that joined: the host first, its own row marked, nothing to remove
        RoomState s = RoomState.parse("v=1\nrole=station\nphase=joined\nport=47600\nmax=4\ncount=3\nself=2\n"
                + "node=1\t169.254.7.2\t\nnode=2\t169.254.7.3\tSam\nnode=0\t169.254.7.1\tLena\n");
        rows = PlayersList.rows(s);
        eq(rows.get(0).node.index, 0, "station: the host first");
        eq(rows.get(0).self, false, "station: the host is not this device");
        eq(rows.get(2).self, true, "station: its own row");
        eq(rows.get(1).name(), "No name", "an empty name");
        for (PlayersList.Row w : rows) eq(w.removable, false, "a station removes no one");
        eq(PlayersList.heading(s), "Lena's room", "station heading");
        eq(PlayersList.count(s), "3 of 4", "station count");
        eq(PlayersList.ask(rows.get(1)), "Remove this player from the room?", "ask without a name");
        eq(PlayersList.removed(rows.get(2)), "Sam was removed from the room.", "removed");
        eq(PlayersList.notRemoved(rows.get(2)), "Couldn't remove Sam. They are still in the room. Try again.", "not removed");

        // A list without the host's line: the others only, each with Remove for the host; a station's heading without the host's name
        RoomState odd = RoomState.parse("v=1\nrole=host\nphase=open\nport=47600\nmax=8\ncount=1\nself=0\nnode=3\t169.254.1.4\tMia\n");
        rows = PlayersList.rows(odd);
        eq(rows.size(), 1, "no host line: the others only");
        eq(rows.get(0).removable, true, "Remove on node 3");
        eq(PlayersList.heading(RoomState.parse("v=1\nrole=station\nphase=joined\nself=1\nnode=1\t169.254.1.2\tSam\n")), "In the room", "station without the host's line");

        // Waiting for the game's local play, and the room's size still unknown
        RoomState none = RoomState.parse("v=1\nrole=host\nphase=none\nport=47600\nmax=0\ncount=0\nself=-1\n");
        eq(PlayersList.state(none), "Open the game's local play to see players here.", "phase none");
        eq(PlayersList.rows(none).size(), 0, "no rows while waiting");
        eq(PlayersList.count(none), null, "no count while max=0");
        eq(PlayersList.state(RoomState.NONE), "Open the game's local play to see players here.", "no co-op node");

        // Left, each reason in a short text; the host closing its own room is said as its own
        String[] station = {"Local play ended.", "You left the room.", "The connection to the room ended.", "The host closed the room.", "The room closed.",
                "Removed by the host.", "Lost the connection to the room. Is the host's screen on and on the same Wi-Fi?", "Local play ended."};
        for (int i = 0; i < station.length; i++) {
            RoomState l = RoomState.parse("v=1\nrole=station\nphase=left\nreason=" + i + "\nport=47600\nmax=0\ncount=0\nself=-1\n");
            eq(PlayersList.state(l), station[i], "station reason " + i);
            eq(PlayersList.rows(l).size(), 0, "no rows after leaving");
        }
        eq(PlayersList.reason(PlayersList.DESTROYED_BY_USER, true), "You closed the room.", "the host closed it");
        eq(PlayersList.reason(PlayersList.REJECTED, false), "Removed by the host.", "CONTRACT C8's text");

        // A host whose room went away lists no one, whatever node lines remain
        RoomState hostLeft = RoomState.parse("v=1\nrole=host\nphase=left\nreason=3\nport=47600\nmax=0\ncount=0\nself=-1\nnode=1\t169.254.1.2\tSam\n");
        eq(PlayersList.rows(hostLeft).size(), 0, "no rows once left, whatever lines remain");
        eq(PlayersList.state(hostLeft), "You closed the room.", "host left");

        // The same player, and a change the tab must show
        RoomState.Node kai = h.node(2);
        eq(PlayersList.same(kai, RoomState.parse("v=1\nrole=host\nphase=open\nnode=2\t169.254.61.3\tKai\n").node(2)), true, "same player");
        eq(PlayersList.same(kai, RoomState.parse("v=1\nrole=host\nphase=open\nnode=2\t169.254.61.3\tMia\n").node(2)), false, "another player on node 2");
        eq(PlayersList.same(kai, null), false, "gone");
        eq(PlayersList.key(h).equals(PlayersList.key(RoomState.parse("v=1\nrole=host\nphase=open\nport=47600\nmax=8\ncount=3\nself=0\n"
                + "node=0\t169.254.61.1\tLena\nnode=1\t169.254.61.2\tLena\nnode=2\t169.254.61.3\tKai\n"))), true, "the same room, the same key");
        eq(PlayersList.key(h).equals(PlayersList.key(odd)), false, "another room, another key");

        // When each player joined (T1): first seen, by index, address and name; only the host sees it, and not on its own row
        long t0 = 1_000_000;
        RoomState two = RoomState.parse("v=1\nrole=host\nphase=open\nport=47600\nmax=8\ncount=2\nself=0\nnode=0\t169.254.61.1\tLena\nnode=1\t169.254.61.2\tLena\n");
        PlayersList.seen(two, t0);
        rows = PlayersList.rows(two);
        eq(PlayersList.joined(two, rows.get(0), t0), null, "the host's own row says This device");
        eq(PlayersList.joined(two, rows.get(1), t0 + 59_999), "Joined just now", "under a minute");
        PlayersList.seen(h, t0 + 30_000);   // Kai joins half a minute later; Lena on node 1 stays as she was
        rows = PlayersList.rows(h);
        eq(PlayersList.joined(h, rows.get(1), t0 + 4 * 60_000), "Joined 4 min ago", "first seen at t0");
        eq(PlayersList.joined(h, rows.get(2), t0 + 4 * 60_000), "Joined 3 min ago", "first seen half a minute later");
        eq(PlayersList.joined(h, rows.get(1), t0 + 60 * 60_000), "Joined 1 hour ago", "an hour");
        eq(PlayersList.joined(h, rows.get(1), t0 + 150 * 60_000), "Joined 2 hours ago", "hours");
        eq(PlayersList.joined(h, rows.get(1), t0 - 5), "Joined just now", "a clock before the note");
        RoomState other = RoomState.parse("v=1\nrole=host\nphase=open\nport=47600\nmax=8\ncount=3\nself=0\n"
                + "node=0\t169.254.61.1\tLena\nnode=1\t169.254.61.2\tLena\nnode=2\t169.254.61.3\tMia\n");
        PlayersList.seen(other, t0 + 5 * 60_000);   // Kai left and Mia took node 2
        eq(PlayersList.joined(other, PlayersList.rows(other).get(2), t0 + 5 * 60_000), "Joined just now", "another player on the same node index");
        eq(PlayersList.joined(other, PlayersList.rows(other).get(1), t0 + 5 * 60_000), "Joined 5 min ago", "the player who stayed");
        PlayersList.seen(h, t0 + 6 * 60_000);   // Kai is back on node 2
        eq(PlayersList.joined(h, PlayersList.rows(h).get(2), t0 + 6 * 60_000), "Joined just now", "a return is a new join");
        eq(PlayersList.joined(s, PlayersList.rows(s).get(1), t0 + 6 * 60_000), null, "a station sees no join times (P5)");
        PlayersList.seen(hostLeft, t0 + 7 * 60_000);   // the room went away: everyone is forgotten
        PlayersList.seen(h, t0 + 8 * 60_000);
        eq(PlayersList.joined(h, PlayersList.rows(h).get(1), t0 + 8 * 60_000), "Joined just now", "a new room starts anew");

        // The game's notification while this device hosts an open room (P8); the normal text otherwise
        eq(PlayersList.hosting(h, "C1CH2"), "3 of 8 players. Room code C1CH2", "hosting");
        eq(PlayersList.hosting(h, null), "3 of 8 players.", "no LAN address: no code");
        eq(PlayersList.hosting(none, "C1CH2"), null, "the room is not open yet");
        eq(PlayersList.hosting(hostLeft, "C1CH2"), null, "the room is gone");
        eq(PlayersList.hosting(s, "C1CH2"), null, "a station's notification stays as it is");
        eq(PlayersList.hosting(RoomState.NONE, null), null, "no co-op node");

        // Peanuts Online: a row's line and bars (Good under 80 ms and 2 %, OK to 150 ms or 5 %, Weak above; 0 not measured)
        RoomState o = RoomState.parse("v=2\nrole=host\nphase=open\nmax=8\nself=0\naccess=code\ncode=7KQ2M9XD4TBAWP3R\n"
                + "node=0\t169.254.1.1\tLena\t11111111111111111111111111111111\t0\t0\tlan\t300\n"
                + "node=1\t169.254.1.2\tKai\t22222222222222222222222222222222\t4\t0\tlan\t200\n"
                + "node=2\t169.254.1.3\tMara\t33333333333333333333333333333333\t48\t4\trelay\t100\n"
                + "node=3\t169.254.1.4\tJun\t44444444444444444444444444444444\t182\t0\tdirect\t50\n"
                + "node=4\t169.254.1.5\tBo\t55555555555555555555555555555555\t-1\t-1\trelay\t5\n");
        List<PlayersList.Row> or = PlayersList.rows(o);
        eq(PlayersList.where(or.get(0)), "This device", "the own row");
        eq(PlayersList.where(or.get(1)), "Same Wi-Fi", "a Wi-Fi guest");
        eq(PlayersList.where(or.get(2)), "Online", "an online guest");
        eq(PlayersList.where(or.get(3)), "Online, weak connection", "a weak online guest");
        eq(PlayersList.where(or.get(4)), "Online", "not measured yet: online, no word on its link");
        eq(PlayersList.where(PlayersList.rows(h).get(1)), null, "v=1: not known");
        eq(PlayersList.bars(48, 4), 3, "48 ms, 0.4 %: Good");
        eq(PlayersList.bars(79, 19), 3, "79 ms, 1.9 %: Good");
        eq(PlayersList.bars(80, 0), 2, "80 ms: OK");
        eq(PlayersList.bars(40, 20), 2, "2 %: OK");
        eq(PlayersList.bars(150, 50), 2, "150 ms, 5 %: OK");
        eq(PlayersList.bars(151, 0), 1, "151 ms: Weak");
        eq(PlayersList.bars(40, 51), 1, "5.1 %: Weak");
        eq(PlayersList.bars(-1, -1), 0, "not measured");
        eq(PlayersList.key(o).equals(PlayersList.key(RoomState.parse("v=2\nrole=host\nphase=open\nmax=8\nself=0\naccess=code\ncode=7KQ2M9XD4TBAWP3R\n"
                + "node=0\t169.254.1.1\tLena\t11111111111111111111111111111111\t0\t0\tlan\t300\n"
                + "node=1\t169.254.1.2\tKai\t22222222222222222222222222222222\t6\t0\tlan\t201\n"
                + "node=2\t169.254.1.3\tMara\t33333333333333333333333333333333\t51\t4\trelay\t101\n"
                + "node=3\t169.254.1.4\tJun\t44444444444444444444444444444444\t190\t0\tdirect\t51\n"
                + "node=4\t169.254.1.5\tBo\t55555555555555555555555555555555\t-1\t-1\trelay\t6\n"))), true, "ms within the same bars: no rebuild");
        eq(PlayersList.key(o).equals(PlayersList.key(RoomState.parse("v=2\nrole=host\nphase=open\nmax=8\nself=0\naccess=public\ncode=7KQ2M9XD4TBAWP3R\n"))), false,
                "access changed: rebuilt");

        // the card after the last room ended
        RoomState lost = RoomState.parse("v=2\nrole=station\nphase=left\nreason=6\n");
        eq(PlayersList.ended(lost, "Lena", true), "Lost the connection to Lena's room. A steady Wi-Fi helps more than mobile data.", "online, lost");
        eq(PlayersList.ended(lost, "Lena", false), "Lost the connection to the room. Is the host's screen on and on the same Wi-Fi?", "Local's words on the Wi-Fi");
        eq(PlayersList.ended(RoomState.parse("v=2\nrole=station\nphase=left\nreason=5\n"), "Lena", true), "Removed by the host.", "removed");
        System.out.println("ok");
    }
}

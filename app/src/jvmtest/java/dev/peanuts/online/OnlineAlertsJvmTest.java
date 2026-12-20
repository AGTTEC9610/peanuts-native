// a test of the fork's own classes (Peanuts Online: which pop-up comes when, SPEC 3.2)
package dev.peanuts.online;

import java.util.List;

import dev.peanuts.local.RoomState;

/** OnlineAlerts on the JVM, time passed in (no argument; prints "ok" or throws) */
public final class OnlineAlertsJvmTest {
    private static final String K = "0123456789abcdef0123456789abcdef", M = "fedcba9876543210fedcba9876543210", J = "00112233445566778899aabbccddeeff";

    private static void eq(Object got, Object want, String what) {
        if (got == null ? want != null : !got.equals(want)) throw new AssertionError(what + ": got " + got + ", want " + want);
    }

    private static String node(int i, String name, String uid, int ms, String route, int lost) {
        return "node=" + i + "\t169.254.1." + (i + 1) + "\t" + name + "\t" + uid + "\t" + ms + "\t0\t" + route + "\t10\t" + lost + "\n";
    }

    /** The host's room open online with these guests (node lines) */
    private static RoomState host(boolean closed, String relay, String... guests) {
        StringBuilder s = new StringBuilder("v=2\nrole=host\nphase=open\nmax=8\nself=0\naccess=code\ncode=7KQ2M9XD4TBAWP3R\nrelay=" + relay + "\n");
        if (closed) s.append("closed=1\n");
        s.append(node(0, "Lena", "11111111111111111111111111111111", 0, "lan", 0));
        for (String g : guests) s.append(g);
        return RoomState.parse(s.toString());
    }

    /** A station in Lena's room with its link */
    private static RoomState guest(boolean closed, int ms, int lossPm, int lostMs) {
        return RoomState.parse("v=2\nrole=station\nphase=joined\nmax=8\nself=1\n" + (closed ? "closed=1\n" : "") + node(0, "Lena", K, ms, "relay", 0)
                + node(1, "Kai", M, ms, "relay", 0) + "link=" + ms + "\t" + lossPm + "\trelay\t" + lostMs + "\n");
    }

    private static String one(List<OnlineAlerts.Alert> l) {
        if (l.size() != 1) throw new AssertionError("one pop-up wanted: " + l);
        return l.get(0).toString();
    }

    public static void main(String[] args) {
        String kai = node(1, "Kai", K, 4, "lan", 0), mara = node(2, "Mara", M, 48, "relay", 0), jun = node(3, "Jun", J, 60, "relay", 0);

        // the host: a join, two within 2 s as one, a leave, a drop; nothing in a race or with the menu open; none for the room the host opens
        OnlineAlerts h = new OnlineAlerts();
        eq(h.step(host(false, "up"), 0, false, true).size(), 0, "the room opens: nothing");
        eq(one(h.step(host(false, "up", kai), 1000, false, true)), "INFO Kai joined / 2 of 8 players in your room [online.room]", "a join");
        eq(one(h.step(host(false, "up", kai, mara), 2500, false, true)), "INFO Kai and Mara joined / 3 of 8 players in your room [online.room]", "two within 2 s");
        eq(one(h.step(host(false, "up", kai, mara, jun), 5000, false, true)), "INFO Jun joined / 4 of 8 players in your room [online.room]", "later: alone");
        eq(one(h.step(host(false, "up", kai, mara), 9000, false, true)), "INFO Jun left / 3 of 8 players in your room [online.room]", "a leave");
        String maraLost = node(2, "Mara", M, 48, "relay", 3000);
        eq(h.step(host(false, "up", kai, maraLost), 10000, false, true).size(), 0, "silent: nothing yet");
        eq(one(h.step(host(false, "up", kai), 20000, false, true)), "INFO Mara's connection dropped / 2 of 8 players in your room [online.room]", "a drop");
        eq(h.step(host(true, "up", kai, mara), 21000, false, true).size(), 0, "in a race: no join");
        eq(h.step(host(true, "up", mara), 22000, false, true).size(), 0, "in a race: no leave");
        eq(h.step(host(false, "up", mara, jun), 30000, true, true).size(), 0, "the quick menu open: no join");
        eq(h.step(host(false, "up", mara, jun), 31000, false, true).size(), 0, "and nothing replayed after it");
        OnlineAlerts both = new OnlineAlerts();
        both.step(host(false, "up"), 0, false, true);
        eq(one(both.step(host(false, "up", kai, mara), 1000, false, true)), "INFO Kai and Mara joined / 3 of 8 players in your room [online.room]", "two in one reading");

        // the host's own connection: every online guest Weak for 5 s (two or more), once a room; the mark while weak
        String maraWeak = node(2, "Mara", M, 190, "relay", 0), junWeak = node(3, "Jun", J, 210, "direct", 0);
        OnlineAlerts hw = new OnlineAlerts();
        hw.step(host(false, "up", kai, maraWeak, junWeak), 0, false, true);
        eq(hw.step(host(false, "up", kai, maraWeak, junWeak), 4000, false, true).size(), 0, "under 5 s");
        eq(one(hw.step(host(false, "up", kai, maraWeak, junWeak), 5000, false, true)), "WARNING Your connection is weak / Everyone in your room may stutter. [online.weak]", "host weak");
        eq(hw.mark(), true, "the mark");
        eq(hw.step(host(false, "up", kai, maraWeak, junWeak), 200000, false, true).size(), 0, "once a room");
        hw.step(host(false, "up", kai, mara, junWeak), 201000, false, true);
        eq(hw.mark(), false, "one online guest good: not the host's link");
        OnlineAlerts alone = new OnlineAlerts();
        alone.step(host(false, "up", maraWeak), 0, false, true);
        eq(alone.step(host(false, "up", maraWeak), 9000, false, true).size(), 0, "one weak guest alone: not the host's");

        // the host: the internet gone while open online; the room server down when the room opened, once until it is up again
        OnlineAlerts n = new OnlineAlerts();
        n.step(host(false, "up", mara), 0, false, true);
        eq(one(n.step(host(false, "up", mara), 1000, false, false)), "WARNING No internet / Players on this Wi-Fi stay. Online players lost the room. [online.net]", "no internet");
        eq(n.step(host(false, "down", mara), 2000, false, false).size(), 0, "still no internet: nothing more");
        OnlineAlerts d = new OnlineAlerts();
        eq(d.step(host(false, "down"), 0, false, true).size(), 0, "a room that just opened: relay=down until the relay's OK, nothing said");
        eq(d.step(host(false, "down"), 1500, false, true).size(), 0, "still opening (a 300 ms link takes a while)");
        eq(d.step(host(false, "up"), 2000, false, true).size(), 0, "the relay opened it: never down");
        eq(d.step(host(false, "down"), 3000, false, true).size(), 0, "down again: not yet");
        eq(one(d.step(host(false, "down"), 3000 + OnlineAlerts.DOWN_MS, false, true)), "WARNING Online rooms are down right now / Players on this Wi-Fi can still join [online.net]", "down for 8 s");
        eq(d.step(host(false, "down"), 4000 + OnlineAlerts.DOWN_MS, false, true).size(), 0, "once");
        d.step(host(false, "up"), 5000 + OnlineAlerts.DOWN_MS, false, true);
        eq(d.step(host(false, "down"), 6000 + OnlineAlerts.DOWN_MS, false, true).size(), 0, "down again after up: not at once");
        eq(d.step(host(false, "down"), 6000 + 2 * OnlineAlerts.DOWN_MS, false, true).size(), 1, "down again after up, for 8 s");

        // a station: weak after 5 s, in menus a pop-up, in a race the mark only; again after 2 min and only after OK or Good in between
        OnlineAlerts g = new OnlineAlerts();
        eq(g.step(guest(false, 190, 0, 0), 0, false, true).size(), 0, "weak starts");
        eq(g.step(guest(false, 190, 0, 0), 4999, false, true).size(), 0, "under 5 s");
        eq(g.mark(), false, "no mark yet");
        eq(one(g.step(guest(false, 190, 0, 0), 5000, false, true)), "WARNING Weak connection to Lena's room / 190 ms. Races may stutter. [online.weak]", "5 s");
        eq(g.mark(), true, "the mark");
        eq(g.step(guest(false, 190, 0, 0), 200000, false, true).size(), 0, "not again without OK in between");
        g.step(guest(false, 60, 0, 0), 201000, false, true);
        eq(g.mark(), false, "OK: the mark goes");
        g.step(guest(false, 200, 0, 0), 202000, false, true);
        eq(one(g.step(guest(false, 200, 0, 0), 207000, false, true)), "WARNING Weak connection to Lena's room / 200 ms. Races may stutter. [online.weak]", "again after OK and 2 min");
        OnlineAlerts g2 = new OnlineAlerts();
        g2.step(guest(false, 190, 0, 0), 0, false, true);
        eq(one(g2.step(guest(false, 190, 0, 0), 5000, false, true)), "WARNING Weak connection to Lena's room / 190 ms. Races may stutter. [online.weak]", "first");
        g2.step(guest(false, 40, 0, 0), 6000, false, true);
        g2.step(guest(false, 190, 0, 0), 7000, false, true);
        eq(g2.step(guest(false, 190, 0, 0), 60000, false, true).size(), 0, "OK in between but under 2 min");
        OnlineAlerts race = new OnlineAlerts();
        race.step(guest(true, 190, 0, 0), 0, false, true);
        eq(race.step(guest(true, 190, 0, 0), 6000, false, true).size(), 0, "in a race: no pop-up");
        eq(race.mark(), true, "in a race: the mark");
        OnlineAlerts lossy = new OnlineAlerts();
        lossy.step(guest(false, 40, 60, 0), 0, false, true);
        eq(lossy.step(guest(false, 40, 60, 0), 5000, false, true).size(), 1, "6 % lost is Weak at 40 ms");

        // a station: lost after 2 s (held), back within 10 s; given up at 10 s; in a race too; one key
        OnlineAlerts l = new OnlineAlerts();
        l.step(guest(true, 40, 0, 0), 0, false, true);
        eq(l.step(guest(true, 40, 0, 1500), 1000, false, true).size(), 0, "silent 1.5 s: nothing");
        eq(one(l.step(guest(true, 40, 0, 2000), 2000, false, true)), "HOLD Connection lost / Getting back into Lena's room [online.link]", "lost after 2 s, in a race");
        eq(l.step(guest(true, 40, 0, 5000), 5000, false, true).size(), 0, "held");
        eq(one(l.step(guest(true, 45, 0, 0), 6000, false, true)), "SUCCESS Back in Lena's room [online.link]", "back");
        l.step(guest(false, 40, 0, 2500), 7000, false, true);
        eq(one(l.step(guest(false, 40, 0, 10000), 15000, false, true)), "WARNING Lost the connection to Lena's room / The game ends the session on its own [online.link]", "given up");
        eq(l.step(RoomState.parse("v=2\nrole=station\nphase=left\nreason=6\n"), 16000, false, true).size(), 0, "the module's own drop after it: said already");
        OnlineAlerts lm = new OnlineAlerts();
        lm.step(guest(false, 40, 0, 0), 0, false, true);
        eq(lm.step(guest(false, 40, 0, 2000), 2000, true, true).size(), 0, "lost with the menu open: nothing");
        eq(lm.step(guest(false, 40, 0, 0), 3000, false, true).size(), 0, "back after: nothing replayed");

        // a station's room ends: removed, the host's game stopped, lost without the 10 s pop-up; a held pop-up is ended
        OnlineAlerts r = new OnlineAlerts();
        r.step(guest(false, 40, 0, 0), 0, false, true);
        eq(one(r.step(RoomState.parse("v=2\nrole=station\nphase=left\nreason=5\n"), 1000, false, true)), "WARNING Removed by the host [online.room]", "removed");
        OnlineAlerts s = new OnlineAlerts();
        s.step(guest(false, 40, 0, 0), 0, false, true);
        s.step(guest(false, 40, 0, 3000), 3000, false, true);
        List<OnlineAlerts.Alert> st = s.step(RoomState.parse("v=2\nrole=station\nphase=left\nreason=3\n"), 4000, true, true);
        eq(st.size(), 1, "the menu open: only the end of the held pop-up");
        eq(st.get(0).toString(), "END null [online.link]", "the ring ends");
        OnlineAlerts s2 = new OnlineAlerts();
        s2.step(guest(false, 40, 0, 0), 0, false, true);
        eq(one(s2.step(RoomState.parse("v=2\nrole=station\nphase=left\nreason=4\n"), 1000, false, true)), "WARNING Lena's game stopped / The room closed for everyone [online.room]", "stopped");
        OnlineAlerts s3 = new OnlineAlerts();
        s3.step(guest(false, 40, 0, 0), 0, false, true);
        eq(one(s3.step(RoomState.parse("v=2\nrole=station\nphase=left\nreason=6\n"), 1000, false, true)), "WARNING Lost the connection to Lena's room / The game ends the session on its own [online.link]", "lost at once");
        eq(new OnlineAlerts().step(RoomState.parse("v=2\nrole=station\nphase=left\nreason=5\n"), 0, false, true).size(), 0, "left without having been in: nothing");
        s2.step(RoomState.parse("v=2\nrole=station\nphase=joined\nself=1\nnode=0\t169.254.1.1\t\t" + K + "\t40\t0\trelay\t1\nlink=40\t0\trelay\t0\n"), 2000, false, true);
        eq(one(s2.step(RoomState.parse("v=2\nrole=station\nphase=joined\nself=1\nlink=40\t0\trelay\t2000\n"), 4000, false, true)),
                "HOLD Connection lost / Getting back into the host's room [online.link]", "a new room's unnamed host: not the last room's name");

        // a v=1 room (Local only): never a pop-up
        OnlineAlerts v1 = new OnlineAlerts();
        v1.step(RoomState.parse("v=1\nrole=host\nphase=open\nmax=8\nself=0\nnode=0\t169.254.1.1\tLena\n"), 0, false, true);
        eq(v1.step(RoomState.parse("v=1\nrole=host\nphase=open\nmax=8\nself=0\nnode=0\t169.254.1.1\tLena\nnode=1\t169.254.1.2\tKai\n"), 1000, false, true).size(), 1,
                "v=1: a join still says it (Local's room is the same room)");
        System.out.println("ok");
    }
}

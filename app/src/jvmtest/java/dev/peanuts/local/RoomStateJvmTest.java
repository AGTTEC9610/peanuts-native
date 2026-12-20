// a test of the fork's own classes (Peanuts Local: the room lines the host reports)
package dev.peanuts.local;

/** RoomState on the JVM (no argument; prints "ok" or throws) */
public final class RoomStateJvmTest {
    private static void eq(Object got, Object want, String what) {
        if (got == null ? want != null : !got.equals(want)) throw new AssertionError(what + ": got " + got + ", want " + want);
    }

    public static void main(String[] args) {
        // The host's open room with two players
        RoomState h = RoomState.parse("v=1\nrole=host\nphase=open\nport=47600\nmax=8\ncount=2\nself=0\n"
                + "node=0\t169.254.61.1\tLena\nnode=1\t169.254.61.2\tSam ü\n");
        eq(h.present, true, "host present");
        eq(h.host, true, "host role");
        eq(h.phase, RoomState.OPEN, "host phase");
        eq(h.inRoom(), true, "host in room");
        eq(h.port, 47600, "port");
        eq(h.max, 8, "max");
        eq(h.count, 2, "count");
        eq(h.self, 0, "self");
        eq(h.nodes.size(), 2, "nodes");
        eq(h.nodes.get(0).isHost(), true, "node 0 is the host");
        eq(h.node(1).name, "Sam ü", "UTF-8 name");
        eq(h.node(1).address, "169.254.61.2", "address");
        eq(h.reason, 0, "no reason while open");

        // A station that joined; nodes come back ordered by index whatever the line order
        RoomState s = RoomState.parse("v=1\nrole=station\nphase=joined\nport=47600\nmax=8\ncount=3\nself=2\n"
                + "node=2\t169.254.7.3\tKim\nnode=0\t169.254.7.1\tLena\nnode=1\t169.254.7.2\t\n");
        eq(s.host, false, "station role");
        eq(s.inRoom(), true, "station in room");
        eq(s.nodes.get(0).index, 0, "ordered 0");
        eq(s.nodes.get(2).index, 2, "ordered 2");
        eq(s.node(1).name, "", "empty name kept");

        // Left, with the module's reason
        RoomState l = RoomState.parse("v=1\nrole=station\nphase=left\nreason=5\nport=47600\nmax=0\ncount=0\nself=-1\n");
        eq(l.phase, RoomState.LEFT, "left");
        eq(l.reason, 5, "reason");
        eq(l.inRoom(), false, "not in a room after leaving");

        // looking (the game's station before a room: LocalGame hands the node the rooms found) and hosting (the beacon)
        RoomState sta = RoomState.parse("v=1\nrole=station\nphase=none\nlooking=1\nport=0\nmax=0\ncount=0\nself=-1\n");
        RoomState between = RoomState.parse("v=1\nrole=host\nphase=none\nlooking=1\nport=0\nmax=0\ncount=0\nself=-1\n");
        RoomState idle = RoomState.parse("v=1\nrole=host\nphase=none\nport=0\nmax=0\ncount=0\nself=-1\n");
        RoomState again = RoomState.parse("v=1\nrole=station\nphase=left\nreason=5\nlooking=1\nport=0\nmax=0\ncount=0\nself=-1\n");
        eq(sta.looking(), true, "a station before a room looks");
        eq(between.looking(), true, "between two scans (the station closed, role host) it still looks");
        eq(again.looking(), true, "a station that left and looks again");
        eq(l.looking(), false, "left, not looking (no looking line)");
        eq(s.looking(), false, "a station in a room does not look");
        eq(RoomState.parse("v=1\nrole=station\nphase=joined\nlooking=1\nself=1\n").looking(), false, "joined: not looking, whatever the line says");
        eq(idle.looking(), false, "before OpenStation nothing looks");
        eq(RoomState.parse("v=1\nrole=station\nphase=none\nlooking=yes\n").looking(), false, "only looking=1");
        eq(h.looking(), false, "the host does not look");
        eq(RoomState.NONE.looking(), false, "no node, nothing looks");
        eq(h.hosting(), true, "the host's open room");
        eq(idle.hosting(), false, "a host before the game opens a room");
        eq(s.hosting(), false, "a station does not host");
        eq(RoomState.NONE.hosting(), false, "no node, no room");

        // No co-op node, or nothing readable
        eq(RoomState.parse("") == RoomState.NONE, true, "empty is NONE");
        eq(RoomState.parse(null) == RoomState.NONE, true, "null is NONE");
        eq(RoomState.parse("garbage\n=\nx") == RoomState.NONE, true, "garbage is NONE");

        // Lines that do not fit are skipped, unknown keys too; a number out of range is not bent into range
        RoomState w = RoomState.parse("v=1\nrole=host\nphase=sideways\nreason=9\nport=99999\nmax=12\ncount=-3\nself=40\nfuture=1\n"
                + "node=9\t1.2.3.4\tToo far\nnode=x\t1.2.3.4\tNo index\nnode=3\nnode=4\t169.254.1.5\tTab\tin name\n");
        eq(w.phase, RoomState.NONE_PHASE, "unknown phase");
        eq(w.reason, 0, "reason only with left");
        eq(w.port, 0, "port out of range skipped");
        eq(w.max, 0, "max out of range skipped");
        eq(w.count, 0, "count out of range skipped");
        eq(w.self, -1, "self out of range skipped");
        eq(w.nodes.size(), 1, "only the node line that fits");
        eq(w.node(4).name, "Tab\tin name", "the name is the rest of the line");
        eq(w.node(4).ms, -1, "v=1: no link values");
        eq(w.code, null, "v=1: no code");
        eq(w.online(), false, "v=1: not online");

        // v=2 (Peanuts Online): the host's room open online, with a Wi-Fi guest and an online guest
        String uidK = "0123456789abcdef0123456789abcdef", uidM = "fedcba9876543210fedcba9876543210";
        RoomState o = RoomState.parse("v=2\nrole=host\nphase=open\nport=47600\nmax=8\ncount=3\nself=0\ncode=7KQ2M9XD4TBAWP3R\naccess=public\nrelay=up\n"
                + "relay_ms=31\nhost_key=" + uidK + uidM + "\nnode=0\t169.254.1.1\tLena\t" + uidK.replace('0', '1') + "\t0\t0\tlan\t300\n"
                + "node=1\t169.254.1.2\tKai\t" + uidK + "\t4\t0\tlan\t240\n"
                + "node=2\t169.254.1.3\tMara\t" + uidM + "\t48\t4\trelay\t61\n");
        eq(o.version, 2, "v=2");
        eq(o.code, "7KQ2M9XD4TBAWP3R", "code");
        eq(o.access, RoomState.ACCESS_PUBLIC, "access");
        eq(o.relay, RoomState.RELAY_UP, "relay");
        eq(o.relayMs, 31, "relay_ms");
        eq(o.hostKey, uidK + uidM, "host_key");
        eq(o.closed, false, "not closed");
        eq(o.online(), true, "open online");
        eq(o.node(1).uid, uidK, "uid");
        eq(o.node(1).online(), false, "Kai on this Wi-Fi");
        eq(o.node(2).online(), true, "Mara online");
        eq(o.node(2).ms, 48, "ms");
        eq(o.node(2).loss, 4, "loss per mille");
        eq(o.node(2).route, RoomState.ROUTE_RELAY, "route");
        eq(o.node(2).joined, 61, "joined s");
        eq(o.node(2).name, "Mara", "name");
        eq(RoomState.parse("v=2\nrole=host\nphase=open\naccess=lan\n").online(), false, "This Wi-Fi only is not online");
        eq(RoomState.parse("v=2\nrole=station\nphase=joined\naccess=code\n").online(), false, "a station's room is not its own");

        // a station: its link, lost for 2.5 s; the room closed (a race)
        RoomState g = RoomState.parse("v=2\nrole=station\nphase=joined\nclosed=1\nself=2\nlink=190\t12\tdirect\t2500\n");
        eq(g.closed, true, "closed");
        eq(g.link.ms, 190, "link ms");
        eq(g.link.loss, 12, "link loss");
        eq(g.link.route, RoomState.ROUTE_DIRECT, "link route");
        eq(g.link.lost(), true, "lost");
        eq(RoomState.parse("v=2\nrole=station\nlink=40\t0\trelay\t0\n").link.lost(), false, "up");

        // v=2 lines that do not fit: skipped, never thrown on
        RoomState b = RoomState.parse("v=2\nrole=host\ncode=7KQ2-M9XD\naccess=everyone\nrelay=maybe\nrelay_ms=-4\nhost_key=ABCD\nclosed=yes\nlink=1\t2\nlink=x\ty\trelay\tz\n"
                + "node=1\t169.254.1.2\tKai\tNOTHEX\t-5\t2000\tcarrier\tsoon\nnode=3\t169.254.1.4\tJun\t" + uidM + "\t7\t0\trelay\t1\t2500\tlater\n");
        eq(b.code, null, "a code that is not 16 symbols");
        eq(b.access, null, "unknown access");
        eq(b.relay, null, "unknown relay");
        eq(b.relayMs, -1, "negative ms");
        eq(b.hostKey, null, "a key that is not 64 lowercase hex digits");
        eq(b.closed, false, "closed only 1");
        eq(b.link, null, "link lines that do not fit");
        eq(b.node(1).uid, null, "a uid that is not hex");
        eq(b.node(1).ms, -1, "ms out of range");
        eq(b.node(1).loss, -1, "loss out of range");
        eq(b.node(1).route, null, "unknown route");
        eq(b.node(1).joined, -1, "joined not a number");
        eq(b.node(1).name, "Kai", "name still read");
        eq(b.node(3).name, "Jun", "name");
        eq(b.node(3).ms, 7, "fields by place");
        eq(b.node(3).joined, 1, "joined");
        eq(b.node(3).lost, 2500, "a 9th field: the station silent for 2.5 s (the host's drop)");
        eq(b.node(1).lost, -1, "eight fields: not known");
        System.out.println("ok");
    }
}

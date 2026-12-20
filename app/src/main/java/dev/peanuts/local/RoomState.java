package dev.peanuts.local;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.TreeMap;

/**
 * Peanuts Local: the room as the host reports it (dev.peanuts.Bridge.localRoom, engine/peanuts/peanuts_local.c), parsed. One "key=value" per
 * line; keys this version does not know are skipped, so the host can add some. Plain Java (no Android classes): it runs on the JVM
 * (RoomStateJvmTest).
 *
 * <pre>
 * v=1
 * role=host|station
 * phase=none|open|joined|left
 * reason=&lt;n&gt;                  only with phase=left: the module's disconnect reason
 * looking=1                    while the game looks for rooms (an auto node, from its OpenStation, between its scans too)
 * port=&lt;control port&gt;
 * max=&lt;NodeCountMax 1..8&gt;      0 while phase=none
 * count=&lt;connected nodes&gt;
 * self=&lt;own node index&gt;        -1 while phase=none
 * node=&lt;i&gt;\t&lt;a.b.c.d&gt;\t&lt;name&gt;  one per connected node, 0 = the host
 * </pre>
 *
 * v=2 (Peanuts Online, CONTRACTS "Bridge to the app") adds:
 * <pre>
 * code=&lt;16 symbols&gt;             the host's room code (as coop_room_normalize writes it)
 * access=lan|code|public       who can join, as set
 * relay=off|down|up            the room at the relay
 * relay_ms=&lt;ms&gt;                the host's RTT to the relay (the lobby's host_ms)
 * host_key=&lt;64 hex&gt;           the host's X25519 public key for this start (the lobby's host_key: guests check it)
 * closed=1                     the room takes no joins (the game's accept policy: a race runs)
 * link=&lt;ms&gt;\t&lt;loss per mille&gt;\t&lt;route&gt;\t&lt;lost ms&gt;   a station's link to the host; lost ms 0 while up
 * node=&lt;i&gt;\t&lt;ip&gt;\t&lt;name&gt;\t&lt;uid hex&gt;\t&lt;ms&gt;\t&lt;loss per mille&gt;\t&lt;route&gt;\t&lt;joined s&gt;   the host fills every station, a station itself and the host
 * </pre>
 * route is lan, relay or direct. A v=1 node line (three fields) still reads, its link values unknown.
 */
public final class RoomState {
    public static final String NONE_PHASE = "none", OPEN = "open", JOINED = "joined", LEFT = "left";
    public static final int MAX_NODES = 8;
    public static final String ACCESS_LAN = "lan", ACCESS_CODE = "code", ACCESS_PUBLIC = "public";
    public static final String RELAY_OFF = "off", RELAY_DOWN = "down", RELAY_UP = "up";
    public static final String ROUTE_LAN = "lan", ROUTE_RELAY = "relay", ROUTE_DIRECT = "direct";

    /** One player in the room: its node index (0 = the host), its address in the room's virtual network, its name as the game set it; v=2 its link */
    public static final class Node {
        public final int index;
        public final String address, name;
        public final String uid;     // the player ID, 32 lowercase hex; null when not known (v=1)
        public final int ms, loss;   // the link to the host: RTT in ms, data lost per mille; -1 when not known (v=1, the host's own row)
        public final String route;   // lan, relay or direct; null when not known
        public final int joined;     // seconds since it joined, -1 when not known
        public final int lost;       // the host's view: how long the station has been silent in ms (0 while up); -1 when not known

        Node(int index, String address, String name) { this(index, address, name, null, -1, -1, null, -1, -1); }

        Node(int index, String address, String name, String uid, int ms, int loss, String route, int joined, int lost) {
            this.index = index; this.address = address; this.name = name; this.uid = uid; this.ms = ms; this.loss = loss; this.route = route; this.joined = joined; this.lost = lost;
        }

        public boolean isHost() { return index == 0; }

        /** Online: the node comes over the internet (the relay or a direct path), not from this Wi-Fi */
        public boolean online() { return ROUTE_RELAY.equals(route) || ROUTE_DIRECT.equals(route); }
    }

    /** A station's own link to the host (link=) */
    public static final class Link {
        public final int ms, loss, lostMs;   // RTT, per mille lost, how long it has been silent (0 while up)
        public final String route;
        Link(int ms, int loss, String route, int lostMs) { this.ms = ms; this.loss = loss; this.route = route; this.lostMs = lostMs; }
        public boolean lost() { return lostMs > 0; }
    }

    /** No co-op node in this run (or nothing the host said could be read) */
    public static final RoomState NONE = new RoomState(false, 0, false, NONE_PHASE, 0, false, 0, 0, 0, -1, Collections.emptyList(), null, null, null, false, -1, null, null);

    public final boolean present;   // false: the run has no co-op node
    public final boolean browsing;  // looking=1: the game looks for rooms
    public final int version;
    public final boolean host;      // role=host: this device hosts the room
    public final String phase;      // none, open, joined or left
    public final int reason;        // with phase=left: the module's disconnect reason, else 0
    public final int port, max, count, self;
    public final List<Node> nodes;  // by node index
    public final String code;       // v=2, the host: its room code (16 symbols); null none
    public final String access;     // v=2, the host: lan, code or public; null when not said (v=1: this Wi-Fi only)
    public final String relay;      // v=2, the host: off, down or up; null when not said
    public final boolean closed;    // v=2: the room takes no joins (a race runs)
    public final int relayMs;       // v=2, the host: its RTT to the relay, -1 when not known
    public final String hostKey;    // v=2, the host with internet play: its X25519 public key, 64 lowercase hex; null none
    public final Link link;         // v=2, a station: its link to the host; null when not said

    private RoomState(boolean present, int version, boolean host, String phase, int reason, boolean browsing, int port, int max, int count, int self,
                      List<Node> nodes, String code, String access, String relay, boolean closed, int relayMs, String hostKey, Link link) {
        this.present = present; this.version = version; this.host = host; this.phase = phase; this.reason = reason; this.browsing = browsing;
        this.port = port; this.max = max; this.count = count; this.self = self; this.nodes = nodes;
        this.code = code; this.access = access; this.relay = relay; this.closed = closed; this.relayMs = relayMs; this.hostKey = hostKey; this.link = link;
    }

    /** Whether this device's room is open online now (access code or public, the relay room up) */
    public boolean online() { return host && (ACCESS_CODE.equals(access) || ACCESS_PUBLIC.equals(access)); }

    /** Whether a room exists that this device is in: the host's open network, or a station that joined one */
    public boolean inRoom() { return present && (phase.equals(OPEN) || phase.equals(JOINED)); }

    /** Whether the game looks for a room (looking=1): from its OpenStation or Scan until it hosts, joins or ends its local play, between its scans too */
    public boolean looking() { return present && browsing && !phase.equals(JOINED); }

    /** Whether this device hosts an open room */
    public boolean hosting() { return present && host && phase.equals(OPEN); }

    /** The node with this index, or null */
    public Node node(int index) {
        for (Node n : nodes) if (n.index == index) return n;
        return null;
    }

    /** Parses localRoom()'s lines; "" or null is NONE. A line that does not fit is skipped, never thrown on. */
    public static RoomState parse(String text) {
        if (text == null || text.isEmpty()) return NONE;
        int version = 0, reason = 0, port = 0, max = 0, count = 0, self = -1, relayMs = -1;
        boolean host = false, any = false, browsing = false, closed = false;
        String phase = NONE_PHASE, code = null, access = null, relay = null, hostKey = null;
        Link link = null;
        TreeMap<Integer, Node> nodes = new TreeMap<>();
        for (String line : text.split("\n", -1)) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String k = line.substring(0, eq), v = line.substring(eq + 1);
            switch (k) {
                case "v": version = num(v, 0, 0, Integer.MAX_VALUE); any = true; break;
                case "role": host = v.equals("host"); any = true; break;
                case "phase": if (v.equals(NONE_PHASE) || v.equals(OPEN) || v.equals(JOINED) || v.equals(LEFT)) phase = v; break;
                case "reason": reason = num(v, 0, 0, Integer.MAX_VALUE); break;
                case "looking": browsing = v.equals("1"); break;
                case "port": port = num(v, 0, 0, 65535); break;
                case "max": max = num(v, 0, 0, MAX_NODES); break;
                case "count": count = num(v, 0, 0, MAX_NODES); break;
                case "self": self = num(v, -1, -1, MAX_NODES - 1); break;
                case "node": {
                    String[] f = v.split("\t", -1);
                    if (f.length < 2) break;
                    int i = num(f[0], -1, 0, MAX_NODES - 1);
                    if (i < 0) break;
                    if (f.length < 8) {   // v=1: the name is the rest of the line
                        String[] old = v.split("\t", 3);
                        nodes.put(i, new Node(i, f[1], old.length > 2 ? old[2] : ""));
                        break;
                    }
                    // v=2: by place (the host writes a name without a tab: peanuts_local.c clean_name); fields after the 8th a newer host added
                    nodes.put(i, new Node(i, f[1], f[2], f[3].matches("[0-9a-f]{32}") ? f[3] : null, num(f[4], -1, 0, 600000), num(f[5], -1, 0, 1000),
                            route(f[6]), num(f[7], -1, 0, Integer.MAX_VALUE), f.length > 8 ? num(f[8], -1, 0, Integer.MAX_VALUE) : -1));
                    break;
                }
                case "code": code = v.matches("[0-9A-HJKMNP-TV-Z]{16}") ? v : null; break;
                case "access": access = v.equals(ACCESS_LAN) || v.equals(ACCESS_CODE) || v.equals(ACCESS_PUBLIC) ? v : null; break;
                case "relay": relay = v.equals(RELAY_OFF) || v.equals(RELAY_DOWN) || v.equals(RELAY_UP) ? v : null; break;
                case "relay_ms": relayMs = num(v, -1, 0, 600000); break;
                case "host_key": hostKey = v.matches("[0-9a-f]{64}") ? v : null; break;
                case "closed": closed = v.equals("1"); break;
                case "link": {
                    String[] f = v.split("\t", -1);
                    if (f.length != 4) break;
                    int lost = num(f[3], -1, 0, Integer.MAX_VALUE);
                    if (lost >= 0) link = new Link(num(f[0], -1, 0, 600000), num(f[1], -1, 0, 1000), route(f[2]), lost);
                    break;
                }
                default: break;   // a key a newer host added
            }
        }
        if (!any) return NONE;
        if (!phase.equals(LEFT)) reason = 0;
        return new RoomState(true, version, host, phase, reason, browsing, port, max, count, self, Collections.unmodifiableList(new ArrayList<>(nodes.values())),
                code, access, relay, closed, relayMs, hostKey, link);
    }

    private static String route(String v) { return v.equals(ROUTE_LAN) || v.equals(ROUTE_RELAY) || v.equals(ROUTE_DIRECT) ? v : null; }

    /** The number, or fallback when it is not one or lies outside lo..hi (a value that does not fit is skipped, not bent into range) */
    private static int num(String s, int fallback, int lo, int hi) {
        try {
            int v = Integer.parseInt(s.trim());
            return v < lo || v > hi ? fallback : v;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}

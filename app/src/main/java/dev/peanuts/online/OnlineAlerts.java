package dev.peanuts.online;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import dev.peanuts.local.RoomState;

/**
 * Peanuts Online's pop-ups over the game (SPEC 3.2, boards H1 to H5): which pop-up comes when, from one room reading to the next. Plain Java, time passed
 * in: OnlineAlertsJvmTest. OnlineGame reads the room once a second, calls {@link #step} and hands the result to the pop-up system.
 * <ul>
 * <li>Nothing while the quick menu is open, and nothing is replayed after it (the tab shows the same live). Ending a held pop-up still happens.</li>
 * <li>Joins, leaves and drops go to the host only, and only in menus (the room open to joins); two joins within 2 s are one pop-up.</li>
 * <li>Own connection Weak for 5 s: the weak mark, in races and menus; in menus also the pop-up, again after 2 min at the earliest and only after the link
 *     was Good or OK in between. The host's own connection (every online player of two or more Weak): its pop-up once a room.</li>
 * <li>Own link silent 2 s: "Connection lost" stays (a ring turns) until it is back ("Back in"), or given up at 10 s; the three share one key.</li>
 * <li>A station's room ends: removed by the host, or the host's game stopped. The host's internet gone, or the room server down when the room opened.</li>
 * </ul>
 */
public final class OnlineAlerts {
    public enum Kind { INFO, SUCCESS, WARNING, HOLD, END }

    /** One call to the pop-up system: Popups.info / success / warning / hold (title, line, key), or end (key) */
    public static final class Alert {
        public final Kind kind;
        public final String title, line, key;
        Alert(Kind kind, String title, String line, String key) { this.kind = kind; this.title = title; this.line = line; this.key = key; }
        @Override public String toString() { return kind + " " + title + (line != null ? " / " + line : "") + " [" + key + "]"; }
    }

    static final long JOIN_PAIR_MS = 2000, WEAK_MS = 5000, WEAK_AGAIN_MS = 120000, LOST_MS = 2000, GIVE_UP_MS = 10000;
    /**
     * The relay room down this long before the room server counts as down: a room that just opened reads relay=down until the relay's OK comes
     * back (a dial and a round trip, about a second on a 300 ms mobile link, more after a failed try), which said "down" for every new room
     */
    static final long DOWN_MS = 8000;
    static final int REJECTED = 5, DESTROYED_BY_USER = 3, DESTROYED_BY_SYSTEM = 4, SIGNAL_LOST = 6;   // the module's disconnect reasons (PlayersList)

    private RoomState last = RoomState.NONE;
    private String hostName = "";             // the room's host, for a station's sentences after the room is gone
    private long joinAt = -1;                 // the last join pop-up, for two within 2 s
    private String joinName;                  // its name
    private long weakSince = -1, weakShownAt = -1, downSince = -1;
    private boolean betterSince = true;       // the link was Good or OK since the last weak pop-up
    private boolean hostWeakShown, downShown, lostShown, lostSeen, gaveUp;   // lostSeen: "Connection lost" was on screen (not hidden by the menu)
    private boolean mark;
    private Boolean internet;                 // the last reading, null before the first

    /** Whether the weak mark (Popups.weak) shows now */
    public boolean mark() { return mark; }

    /** The pop-ups for this reading. now: a monotonic clock in ms; menuOpen: the quick menu is open; net: the device has internet (validated) */
    public List<Alert> step(RoomState r, long now, boolean menuOpen, boolean net) {
        List<Alert> out = new ArrayList<>();
        RoomState was = last;
        last = r;
        boolean wasNet = internet == null || internet;
        internet = net;
        if (!r.inRoom()) {
            if (was.inRoom() && !was.host && RoomState.LEFT.equals(r.phase)) ended(r.reason, out);
            reset();
            return quiet(menuOpen, out);
        }
        if (!was.inRoom()) reset();
        RoomState.Node h = r.node(0);
        if (h != null && !h.name.isEmpty()) hostName = h.name;
        if (r.host) host(was, r, now, wasNet, net, out);
        else station(r, now, menuOpen, out);
        return quiet(menuOpen, out);
    }

    /** With the quick menu open only the end of a held pop-up goes through: nothing else shows, now or later */
    private static List<Alert> quiet(boolean menuOpen, List<Alert> out) {
        if (!menuOpen) return out;
        List<Alert> ends = new ArrayList<>();
        for (Alert a : out) {
            if (a.kind == Kind.END) ends.add(a);
            else if (OnlineText.KEY_LINK.equals(a.key) && a.kind != Kind.HOLD) ends.add(new Alert(Kind.END, null, null, a.key));   // what would replace a held ring ends it
        }
        return ends;
    }

    private void reset() {
        joinAt = -1; joinName = null; weakSince = -1; weakShownAt = -1; betterSince = true; hostName = "";
        downSince = -1; hostWeakShown = false; downShown = false; lostShown = false; lostSeen = false; gaveUp = false; mark = false;
    }

    private String host() { return hostName.isEmpty() ? "the host" : hostName; }

    // ---- a station: its own link, and how the room ended ----

    private void station(RoomState r, long now, boolean menuOpen, List<Alert> out) {
        RoomState.Link l = r.link;
        if (l == null) { mark = false; return; }
        if (l.lostMs >= LOST_MS) {
            mark = false;
            weakSince = -1;
            if (!lostShown) { lostShown = true; lostSeen = !menuOpen; out.add(new Alert(Kind.HOLD, OnlineText.LOST, OnlineText.gettingBack(host()), OnlineText.KEY_LINK)); }
            if (l.lostMs >= GIVE_UP_MS && !gaveUp) { gaveUp = true; out.add(new Alert(Kind.WARNING, OnlineText.gaveUp(host()), OnlineText.GAVE_UP_LINE, OnlineText.KEY_LINK)); }
            return;
        }
        if (l.lost()) return;   // silent under 2 s: nothing yet, and nothing about weak from a stale RTT
        if (lostSeen && !gaveUp) out.add(new Alert(Kind.SUCCESS, OnlineText.back(host()), null, OnlineText.KEY_LINK));   // never seen: no Back either
        lostShown = false;
        lostSeen = false;
        gaveUp = false;
        if (l.ms < 0) return;
        boolean weak = OnlineText.bars(l.ms, l.loss < 0 ? 0 : l.loss / 10.0) == 1;
        if (!weak) { weakSince = -1; mark = false; betterSince = true; return; }
        if (weakSince < 0) weakSince = now;
        if (now - weakSince < WEAK_MS) return;
        mark = true;
        if (!r.closed && betterSince && (weakShownAt < 0 || now - weakShownAt >= WEAK_AGAIN_MS)) {
            weakShownAt = now;
            betterSince = false;
            out.add(new Alert(Kind.WARNING, OnlineText.weakTo(host()), OnlineText.weakLine(l.ms), OnlineText.KEY_WEAK));
        }
    }

    /** A station's room ended (phase left after joined): removed, the host's game stopped, or the link given up */
    private void ended(int reason, List<Alert> out) {
        if (reason == REJECTED) out.add(new Alert(Kind.WARNING, OnlineText.REMOVED, null, OnlineText.KEY_ROOM));
        else if (reason == DESTROYED_BY_USER || reason == DESTROYED_BY_SYSTEM) out.add(new Alert(Kind.WARNING, OnlineText.stopped(host()), OnlineText.STOPPED_LINE, OnlineText.KEY_ROOM));
        else if (reason == SIGNAL_LOST && !gaveUp) out.add(new Alert(Kind.WARNING, OnlineText.gaveUp(host()), OnlineText.GAVE_UP_LINE, OnlineText.KEY_LINK));
        if (lostSeen && reason != SIGNAL_LOST) out.add(new Alert(Kind.END, null, null, OnlineText.KEY_LINK));
    }

    // ---- the host: who comes and goes, its own connection, the internet and the room server ----

    private void host(RoomState was, RoomState r, long now, boolean wasNet, boolean net, List<Alert> out) {
        Map<String, RoomState.Node> before = others(was), after = others(r);
        String line = OnlineText.inYourRoom(r.nodes.size(), r.max);
        if (!r.closed && was.inRoom()) {   // in a race the game shows its own
            String title = null;   // two joins in one reading, or within 2 s: one pop-up naming both (the same key replaces the first)
            for (Map.Entry<String, RoomState.Node> e : after.entrySet()) {
                if (before.containsKey(e.getKey())) continue;
                String name = name(e.getValue());
                boolean pair = joinName != null && joinAt >= 0 && now - joinAt < JOIN_PAIR_MS;
                title = pair ? OnlineText.joined(joinName, name) : OnlineText.joined(name, null);   // a third within 2 s: the last two
                joinName = name;
                joinAt = now;
            }
            if (title != null) out.add(new Alert(Kind.INFO, title, line, OnlineText.KEY_ROOM));
            for (Map.Entry<String, RoomState.Node> e : before.entrySet()) {
                if (after.containsKey(e.getKey())) continue;
                RoomState.Node n = e.getValue();
                out.add(new Alert(Kind.INFO, n.lost > 0 ? OnlineText.dropped(name(n)) : OnlineText.left(name(n)), line, OnlineText.KEY_ROOM));
            }
        }
        int online = 0, weak = 0;
        for (RoomState.Node n : after.values()) {
            if (!n.online() || n.ms < 0) continue;
            online++;
            if (OnlineText.bars(n.ms, n.loss < 0 ? 0 : n.loss / 10.0) == 1) weak++;
        }
        if (online >= 2 && weak == online) {   // one guest alone cannot tell whose link is weak
            if (weakSince < 0) weakSince = now;
            if (now - weakSince >= WEAK_MS) {
                mark = true;
                if (!hostWeakShown && !r.closed) { hostWeakShown = true; out.add(new Alert(Kind.WARNING, OnlineText.HOST_WEAK, OnlineText.HOST_WEAK_LINE, OnlineText.KEY_WEAK)); }
            }
        } else {
            weakSince = -1;
            mark = false;
        }
        if (r.online() && wasNet && !net) out.add(new Alert(Kind.WARNING, OnlineText.NO_INTERNET, OnlineText.NO_INTERNET_LINE, OnlineText.KEY_NET));
        else if (r.online() && net && RoomState.RELAY_DOWN.equals(r.relay) && !downShown && !r.closed) {
            if (downSince < 0) downSince = now;
            if (now - downSince >= DOWN_MS) {
                downShown = true;
                out.add(new Alert(Kind.WARNING, OnlineText.DOWN, OnlineText.DOWN_LINE, OnlineText.KEY_NET));
            }
        }
        if (!RoomState.RELAY_DOWN.equals(r.relay)) downSince = -1;
        if (RoomState.RELAY_UP.equals(r.relay)) downShown = false;   // down again later: said again
    }

    /** The room's players other than the host's own row, by who they are (a node index can go to someone else once its player left) */
    private static Map<String, RoomState.Node> others(RoomState r) {
        Map<String, RoomState.Node> m = new LinkedHashMap<>();
        if (!r.inRoom()) return m;
        for (RoomState.Node n : r.nodes) if (n.index != r.self && n.index != 0) m.put(n.index + "\t" + (n.uid != null ? n.uid : n.address + "\t" + n.name), n);
        return m;
    }

    private static String name(RoomState.Node n) { return n.name.isEmpty() ? "A player" : n.name; }
}

package dev.peanuts.online;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;

import dev.peanuts.Bridge;
import dev.peanuts.local.LocalGame;
import dev.peanuts.local.LocalStart;
import dev.peanuts.local.RoomCompat;
import dev.peanuts.local.RoomState;
import dev.peanuts.ui.Popups;

/**
 * Peanuts Online in the game's process (CONTRACTS A3 to A5), beside LocalGame and on its tick (once a second, the main thread), in a ready start:
 * <ul>
 * <li>who can join and the block list go to the node (Bridge.onlineSet, onlineBlock) once it is made and again on every change ({@link #apply});</li>
 * <li>the public rooms of this game come from the lobby only while the Players tab shows or the game looks for rooms, never from Home or in the
 *     background, at most every 30 s; while the game looks they go to the node for the game's own list (A5, OnlineRooms.feed) with the codes typed in
 *     the tab;</li>
 * <li>a room of this device's that everyone can join is published to the lobby and kept fresh every 10 s, and deleted when it closes or stops being
 *     public;</li>
 * <li>the pop-ups over the game (A4, OnlineAlerts) and the weak mark, through the pop-up system, while the game's screen is there;</li>
 * <li>the host's screen stays on while guests are in its room, also with the game behind another app (the game's own window keeps it on in front).</li>
 * </ul>
 * Rooms go online only in a run that started with internet play (LocalStart.onlineCode: consent, this game's switch); every network call runs on one thread
 * of its own. Log tag peanuts-online; no code, name or address is logged.
 */
public final class OnlineGame {
    private OnlineGame() {}

    static final String TAG = Lobby.TAG;
    static final long LOBBY_MS = 30000, PUT_MS = 10000;
    public static final int UNKNOWN = 0, OK = 1, DOWN = 2, NO_INTERNET = 3;

    private static Handler main;
    private static ExecutorService net;                     // made at the start: the class loads without Android
    private static Context app;
    private static String titleId, game;
    private static Activity screen;                         // the game's screen (InGamePanel.attach), null before it and once it is gone
    private static BooleanSupplier menuOpen = () -> false;
    private static String pushed;                           // what the node has of who can join and the block list
    private static long pushAt;                             // a refused push is tried again from then (an older host without the calls: not every second)
    private static boolean present;
    private static volatile List<OnlineRooms.Room> rooms = Collections.emptyList();
    private static volatile int ownMs = -1, lobby = UNKNOWN;
    private static long fetchAt;
    private static boolean fetching, publishing;
    private static String fed = "";                         // the node's online rooms as last handed over
    private static final LinkedHashSet<String> typed = new LinkedHashSet<>();   // codes typed in the tab, the newest last
    private static String anyway;                           // Show in the game anyway: that room's code
    private static String pubId, pubSecret;
    private static long putAt;
    private static OnlineAlerts alerts = new OnlineAlerts();
    private static boolean weak;
    private static PowerManager.WakeLock awake;
    private static String lastHost, lastCode, joinedCode;   // the last room this device was a guest in, for Join Lena's room again
    private static boolean wasGuest;

    /**
     * InGamePanel.attach: the game's screen (made again when the game moves between displays) and whether its quick menu is open. From here OnlineGame
     * follows LocalGame's tick (a ready start only: LocalGame runs only then); it starts at the first one
     */
    public static void screen(Activity a, BooleanSupplier menu) {
        screen = a;
        menuOpen = menu;
        weak = false;   // a new screen has no mark yet
        LocalGame.listen(OnlineGame::tick);
    }

    /** The first tick of a ready start's run */
    private static boolean start() {
        Activity a = screen;
        if (a == null || LocalGame.titleId() == null) return false;
        app = a.getApplicationContext();
        titleId = LocalGame.titleId();
        game = a.getIntent().getStringExtra("name");
        main = new Handler(Looper.getMainLooper());
        net = Executors.newSingleThreadExecutor(r -> new Thread(r, "pn-online-net"));
        LocalGame.stopping = OnlineGame::unpublish;   // a stop deletes this run's published room (Local's classes do not know Online's)
        if (LocalStart.onlineCode() != null) Log.i(TAG, "online: rooms of this run may go online");
        return true;
    }

    /** Whether this run's rooms can go online (it started with internet play) */
    public static boolean on() { return app != null && LocalStart.onlineCode() != null; }

    /** The game's name as the launcher shows it (the share text, the notification), "" when not known */
    public static String game() { return game == null ? "" : game; }

    // ---- what the Players tab reads ----

    public static List<OnlineRooms.Room> rooms() { return rooms; }
    public static int ownMs() { return ownMs; }
    /** UNKNOWN before the first answer, OK, DOWN (the lobby did not answer, the internet is there), NO_INTERNET */
    public static int lobby() { return lobby; }
    public static String anyway() { return anyway; }
    /** The last room this device was a guest in: {host's name, its code}, or null */
    public static String[] lastRoom() { return lastHost == null || lastCode == null ? null : new String[] {lastHost, lastCode}; }

    /** An online code typed in the tab, or an online room picked: the game finds it when it looks for rooms */
    public static void join(String code) {
        typed.remove(code);
        typed.add(code);
        while (typed.size() > 4) typed.remove(typed.iterator().next());   // the node keeps a few; the oldest goes
        joinedCode = code;
        Log.i(TAG, "online: a room added; the game finds it when it looks for rooms");
    }

    /** Show in the game anyway: this far room goes into the game's list too */
    public static void anyway(String code) { anyway = code; joinedCode = code; }

    /** Who can join or the block list changed (the tab, the details): to the node at once */
    public static void apply() { pushed = null; pushAt = 0; if (main != null) push(); }

    // ---- once a second (LocalGame.tick) ----

    /** LocalGame's tick, with the room it read */
    public static void tick(RoomState r) {
        if (app == null && !start()) return;
        if (r.present && !present) { pushed = null; pushAt = 0; }   // the node was made just now: it has nothing yet
        present = r.present;
        push();
        awake(r.host && r.inRoom() && r.nodes.size() >= 2);
        if (!on()) return;
        long now = SystemClock.uptimeMillis();
        if (!r.inRoom() && (LocalGame.tabShows() || r.looking()) && !fetching && now >= fetchAt) fetch(now);
        feed(r);
        publish(r, now);
        remember(r);
        alert(r, now);
    }

    /** Who can join and the block list, when the node does not have them yet; tried again on the next tick while the node is not made */
    private static void push() {
        if (!present) return;
        int access = on() ? OnlinePrefs.access(app, titleId) : OnlinePrefs.ACCESS_WIFI, flags = OnlinePrefs.hide(app) ? OnlinePrefs.FLAG_HIDE : 0;
        String ids = BlockList.ids(OnlinePrefs.blocked(app)), key = access + " " + flags + "\n" + ids;
        long now = SystemClock.uptimeMillis();
        if (key.equals(pushed) || now < pushAt) return;
        int a = Bridge.onlineSetSafe(access, flags), b = Bridge.onlineBlockSafe(ids);
        if (a >= 0 && b >= 0) pushed = key;
        else pushAt = now + 10000;
    }

    private static void fetch(long now) {
        fetching = true;
        fetchAt = now + LOBBY_MS;
        String title = titleId;
        net.execute(() -> {
            int state, ms = -1;
            List<OnlineRooms.Room> f = null;
            try {
                f = Lobby.rooms(OnlinePrefs.lobby(app), title);   // lobby() reads a test build's file: on this thread
                state = OK;
                ms = Ping.relayMs(LocalStart.onlineRelay());   // this device's RTT to the relay: a room's ms is it plus the host's
            } catch (IOException | RuntimeException e) {
                Lobby.log("rooms", e);
                state = internet(app) ? DOWN : NO_INTERNET;
            }
            List<OnlineRooms.Room> got = f;
            int s = state, own = ms;
            main.post(() -> {
                fetching = false;
                lobby = s;
                if (got != null) { rooms = got; ownMs = own; }
            });
        });
    }

    /** The node's online rooms while the game looks (the game's own list), forgotten when it stops */
    private static void feed(RoomState r) {
        RoomCompat.Local here = LocalGame.here();
        String spec = r.looking() && here != null ? OnlineRooms.feed(rooms, here, ownMs, anyway, new ArrayList<>(typed), LocalStart.onlineRelay()) : "";
        if (spec.equals(fed)) return;
        if (Bridge.onlineRoomsSafe(spec) >= 0) fed = spec;
    }

    /**
     * The game stops (LocalGame.ended, right before the kill): a room this device published leaves the lobby now, on a thread of its own the caller may wait
     * for a moment; the tick that would delete it never comes. Without it the room stayed listed until the lobby's 30 s ran out. Null when none is published
     */
    public static Thread unpublish() {
        String id = pubId, secret = pubSecret;
        if (id == null || app == null) return null;
        pubId = pubSecret = null;
        Thread t = new Thread(() -> { try { Lobby.delete(OnlinePrefs.lobby(app), id, secret); } catch (IOException | RuntimeException e) { Lobby.log("delete", e); } }, "pn-online-end");
        t.start();
        return t;
    }

    /** A room everyone can join, published while it is open at the relay; deleted when it closes or stops being public */
    private static void publish(RoomState r, long now) {
        RoomCompat.Local here = LocalGame.here();
        boolean want = r.hosting() && RoomState.ACCESS_PUBLIC.equals(r.access) && RoomState.RELAY_UP.equals(r.relay) && r.code != null && r.hostKey != null
                && here != null && here.build != null;   // listed only with its key: everyone who joins from the list checks it is this host
        if (!want && pubId != null && !publishing) {
            String id = pubId, secret = pubSecret;
            pubId = pubSecret = null;
            net.execute(() -> { try { Lobby.delete(OnlinePrefs.lobby(app), id, secret); } catch (IOException | RuntimeException e) { Lobby.log("delete", e); } });
            return;
        }
        if (!want || publishing || pubId != null && now < putAt) return;
        String info = Bridge.onlineNetinfoSafe();
        if (info.isEmpty()) return;
        RoomState.Node h = r.node(0);
        String name = h != null && !h.name.isEmpty() ? h.name : LocalGame.nickname();
        org.json.JSONObject body = Lobby.body(titleId, here.build, here.mods, name, r.nodes.size(), r.max, r.closed, r.code, info, r.relayMs, r.hostKey);
        String id = pubId, secret = pubSecret;
        publishing = true;
        putAt = now + PUT_MS;
        net.execute(() -> {
            String[] made = null;
            boolean gone = false;
            try {
                String base = OnlinePrefs.lobby(app);
                if (id == null) made = Lobby.publish(base, body);
                else Lobby.update(base, id, secret, body);
            } catch (IOException | RuntimeException e) {
                Lobby.log(id == null ? "publish" : "update", e);
                gone = id != null && "lobby: 404".equals(e.getMessage());   // forgotten by the lobby: published anew; not reached: the same room tried again
            }
            String[] m = made;
            boolean g = gone;
            main.post(() -> {
                publishing = false;
                if (m != null) { pubId = m[0]; pubSecret = m[1]; }
                if (g && id.equals(pubId)) pubId = pubSecret = null;
            });
        });
    }

    /** The room this device is a guest in, by its host and the code it came with, for Join Lena's room again once it ends */
    private static void remember(RoomState r) {
        boolean guest = r.inRoom() && !r.host;
        if (guest) {
            RoomState.Node h = r.node(0);
            OnlineRooms.Room listed = null;
            int named = 0;
            if (h != null) for (OnlineRooms.Room x : rooms) if (x.name.equals(h.name)) { listed = x; named++; }
            if (named > 1) listed = null;   // two listed rooms of that name: not guessed which (another room can take a host's name)
            String code = joinedCode != null ? joinedCode : listed != null ? listed.code : null;
            if (h != null && !h.name.isEmpty() && code != null && r.link != null && (RoomState.ROUTE_RELAY.equals(r.link.route) || RoomState.ROUTE_DIRECT.equals(r.link.route))) {
                lastHost = h.name;
                lastCode = code;
            }
        } else if (wasGuest) {
            joinedCode = null;
        }
        wasGuest = guest;
    }

    /** The pop-ups and the weak mark (OnlineAlerts), while the game's screen is there */
    private static void alert(RoomState r, long now) {
        Activity a = screen;
        if (a == null || a.isFinishing() || a.isDestroyed()) return;
        for (OnlineAlerts.Alert x : alerts.step(r, now, menuOpen.getAsBoolean(), internet(app))) {
            switch (x.kind) {
                case INFO: Popups.info(a, x.title, x.line, x.key); break;
                case SUCCESS: Popups.success(a, x.title, x.line, x.key); break;
                case WARNING: Popups.warning(a, x.title, x.line, x.key); break;
                case HOLD: Popups.hold(a, x.title, x.line, x.key); break;
                case END: Popups.end(a, x.key); break;
            }
        }
        if (alerts.mark() != weak) { weak = alerts.mark(); Popups.weak(a, weak); }
    }

    /**
     * The host's screen on while guests are in its room (SPEC 3.7). The game's window keeps it on while the game is in front (GameActivity); this lock keeps
     * it on with the game behind another app too, where it would go off and end the room for everyone
     */
    @SuppressWarnings("deprecation")   // SCREEN_DIM_WAKE_LOCK: the only way to keep the screen on without a window of ours in front
    private static void awake(boolean on) {
        if (on && (awake == null || !awake.isHeld())) {   // also after its safety timeout ran out
            PowerManager pm = app.getSystemService(PowerManager.class);
            if (pm == null) return;
            try {
                awake = pm.newWakeLock(PowerManager.SCREEN_DIM_WAKE_LOCK, "peanuts:room");
                awake.setReferenceCounted(false);
                awake.acquire(4 * 60 * 60 * 1000L);   // a safety: it ends with the process anyway
            } catch (RuntimeException e) {
                Log.w(TAG, "screen on: " + e);
                awake = null;
            }
        } else if (!on && awake != null) {
            try { awake.release(); } catch (RuntimeException e) { Log.w(TAG, "screen on: " + e); }
            awake = null;
        }
    }

    // ---- the code: copied (the notification's Copy code, the tab where nothing can share) ----

    /** Copies this room's code (as players see it); a pop-up says so while the quick menu is closed. Returns whether it was copied */
    public static boolean copy(Context c, String code) {
        ClipboardManager cm = c.getSystemService(ClipboardManager.class);
        if (cm == null || code == null) return false;
        try {
            ClipData clip = ClipData.newPlainText(OnlineText.ROOM_CODE, OnlineCode.shown(code));
            if (android.os.Build.VERSION.SDK_INT >= 33) {   // Android 13 and later: not in the clipboard's preview or a keyboard's history
                android.os.PersistableBundle extras = new android.os.PersistableBundle();
                extras.putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true);
                clip.getDescription().setExtras(extras);
            }
            cm.setPrimaryClip(clip);
        } catch (RuntimeException e) {
            Log.w(TAG, "copy: " + e);
            return false;
        }
        Activity a = screen;
        if (a != null && !a.isFinishing() && !menuOpen.getAsBoolean()) Popups.success(a, OnlineText.CODE_COPIED, null, OnlineText.KEY_CODE);
        return true;
    }

    /** Who can join changed (the tab): to the node at once, and "Everyone can join your room now" as a pop-up while the quick menu is closed (the tab says it) */
    public static void whoChanged(OnlineText.Who w) {
        apply();
        Activity a = screen;
        if (a != null && !menuOpen.getAsBoolean()) Popups.success(a, w.changed, null, OnlineText.KEY_WHO);
    }

    // ---- the device's network ----

    /** Whether the active network reaches the internet (validated); false when not known */
    public static boolean internet(Context c) {
        NetworkCapabilities nc = caps(c);
        return nc != null && nc.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    /** Whether the device is on mobile data only (no Wi-Fi or Ethernet): races may stutter */
    public static boolean mobileOnly(Context c) {
        NetworkCapabilities nc = caps(c);
        return nc != null && nc.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !nc.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                && !nc.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
    }

    private static NetworkCapabilities caps(Context c) {
        ConnectivityManager cm = c.getSystemService(ConnectivityManager.class);
        Network n = cm == null ? null : cm.getActiveNetwork();
        return n == null ? null : cm.getNetworkCapabilities(n);
    }
}

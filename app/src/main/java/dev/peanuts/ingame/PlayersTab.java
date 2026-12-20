package dev.peanuts.ingame;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.IntFunction;

import dev.peanuts.Bridge;
import dev.peanuts.local.LanAddress;
import dev.peanuts.local.LocalGame;
import dev.peanuts.local.LocalStart;
import dev.peanuts.local.LocalText;
import dev.peanuts.local.RoomBrowser;
import dev.peanuts.local.RoomCode;
import dev.peanuts.local.RoomCompat;
import dev.peanuts.local.RoomState;
import dev.peanuts.mods.ModsTab;
import dev.peanuts.online.ConsentPage;
import dev.peanuts.online.OnlineCode;
import dev.peanuts.online.OnlineGame;
import dev.peanuts.online.OnlinePrefs;
import dev.peanuts.online.OnlineRooms;
import dev.peanuts.online.OnlineText;
import dev.peanuts.online.WhoCards;

/**
 * Peanuts Local and Peanuts Online: the quick menu's Players tab (DESIGN 6.4, CONTRACT C7; Online's SPEC 3.1, boards P1 to P5 and R1 to R4). Who is in the
 * room: the host first and marked Host, this device's own row marked, the names as the game set them, and with the room lines v=2 each player's way in
 * (Same Wi-Fi, Online) and connection (bars with the ms; Weak in words too). The host also sees the room code (online: the 16-symbol code and X Share code),
 * Who can join, and Remove on every other row; A on a row opens the player's details (R2: Connection, Data lost, Route, A Remove, Y Remove and block). A
 * guest sees the host's room on a card with its own connection to the host.
 * dev.peanuts.app.ModsPanel adds the tab while the run has Peanuts Local (LocalStart.on, or a co-op node: Bridge.localRoomSafe().present) and hands it the panel's box. The room is
 * read at most twice a second and only while the tab is in sight; in a run started without choosing (LocalGame), before a room, the tab shows a card (ready,
 * no Wi-Fi, mobile data, or why the last room ended, with Join Lena's room again above it), Play online too before consent, Who can join your room, the
 * online rooms (from the lobby, OnlineGame: fitting first, then by ms, 20 rows, Show more), the rooms nearby, and Join with code (R1: one field for Local's
 * and online codes, errors under it). The list is built again only when what it shows changed, the controller's focus staying on its row; the ms change in
 * place. No view of its own on the bottom screen (decided 2026-11-29): the tab is in the quick menu wherever the player put that menu.
 */
public final class PlayersTab extends LinearLayout {
    static final long POLL_MS = 500;   // CONTRACT C2: readers poll at most twice a second

    private static WeakReference<PlayersTab> shown = new WeakReference<>(null);   // the tab in sight, for the panel's X (padKey)

    /** The card above Local's part: the quick menu's Online card (OnlineCard.CARD, which ModsPanel hands in, so this tab compiles without Nextendo's classes) */
    public interface Card {
        /** What the card shows now, for the rebuild key; null: no card */
        String key();
        View view(Context c);
        /** Whether the game is in its online play right now (its online menus or an online session): then the tab shows the Online part alone */
        default boolean playing() { return false; }
        /** The players the game met online now, their in-game names (in "In your room"'s place while it plays online) */
        default List<String> players() { return new ArrayList<>(); }
    }

    /** The online players' heading (the card's own words would need Nextendo's classes here) */
    static final String PLAYING_WITH = "Playing with you";

    private final Consumer<View> style;
    private final ModsTab.Host host;   // the panel: the header's action (X Share code)
    private final Card card;
    private final IntFunction<int[]> keys;   // a controller's keys in the panel by device id (its own A and B over the game's, InGamePanel.keys), for the dialogs
    private final Runnable tick = this::tick;
    private RoomState room = RoomState.NONE;
    private String shownKey;
    private boolean styled;          // false only while SidePanel.look still styles the first build itself
    private boolean visible;
    private long readAt;
    private RoomState.Node asking;   // the player Remove asks about, null when it does not ask
    private String result;           // what the last Remove did, under the list; null none
    private boolean resultBad;
    private String codeLine;         // before a room: what the last typed room code did (LocalGame.join, OnlineGame.join); null none
    private boolean codeBad;
    private boolean more;            // Show more pressed: every online room
    private String sharing;          // the code the header's Share code shares, null while there is none

    /**
     * The tab into the panel's box; style: the panel's look over views added after the build (ModsPanel.style); host: the panel; keys: a controller's confirm
     * and back keys by device id; card: the card above Local's part (null: none)
     */
    public static void fill(Context c, LinearLayout box, Consumer<View> style, ModsTab.Host host, IntFunction<int[]> keys, Card card) {
        box.addView(new PlayersTab(c, style, host, keys, card), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private PlayersTab(Context c, Consumer<View> style, ModsTab.Host host, IntFunction<int[]> keys, Card card) {
        super(c);
        this.style = style;
        this.host = host;
        this.card = card;
        this.keys = keys;
        setOrientation(VERTICAL);
        read();
        styled = true;
    }

    /**
     * The room code on the host's card and in the game's notification (CONTRACT C4: this device's LAN IPv4 and the room's control port); null: no card
     * (a station, no LAN address)
     */
    public static String roomCode(Context c, RoomState r) {
        if (!r.host || r.port < 1) return null;
        dev.peanuts.local.RoomCode.Endpoint at = dev.peanuts.local.LanAddress.of(c);
        return at == null ? null : dev.peanuts.local.RoomCode.encode(at.ip, r.port);
    }

    /** ModsPanel.padKey: X (the Switch's X by the game's A / B) shares the room's code while this tab shows it; true when taken */
    public static boolean padKey(int k, int confirm) {
        PlayersTab t = shown.get();
        if (t == null || !t.isShown() || t.sharing == null) return false;
        if (k != (confirm == KeyEvent.KEYCODE_BUTTON_B ? KeyEvent.KEYCODE_BUTTON_Y : KeyEvent.KEYCODE_BUTTON_X)) return false;
        t.share();
        return true;
    }

    // ---- Reading the room: twice a second at most, only while the tab is in sight ----

    @Override public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        visible = isVisible;
        if (isVisible) shown = new WeakReference<>(this);
        if (LocalStart.ready()) LocalGame.tab(isVisible);   // the rooms nearby are browsed, and the online ones asked for, while the tab shows
        removeCallbacks(tick);
        if (isVisible) post(tick);
    }

    @Override protected void onDetachedFromWindow() {
        if (LocalStart.ready()) LocalGame.tab(false);   // the panel closed or another tab shows: no browsing for a tab out of sight
        super.onDetachedFromWindow();
    }

    private void tick() {
        removeCallbacks(tick);
        if (!visible) return;
        long wait = readAt + POLL_MS - SystemClock.uptimeMillis();
        if (wait <= 0) { read(); wait = POLL_MS; }
        postDelayed(tick, wait);
    }

    private void read() {
        readAt = SystemClock.uptimeMillis();
        show(Bridge.localRoomSafe());
    }

    // ---- The tab's views, built again when what they show changed ----

    private void show(RoomState r) {
        room = r;
        long now = SystemClock.elapsedRealtime();
        PlayersList.seen(r, now);
        List<PlayersList.Row> rows = PlayersList.rows(r);
        List<String> joined = new ArrayList<>();   // "Joined 4 min ago" per row: it changes once a minute, and the tab is built again then
        for (PlayersList.Row w : rows) joined.add(PlayersList.joined(r, w, now));
        if (!r.inRoom()) result = null;
        if (asking != null) {   // the question goes once its player left, or once that node is someone else's
            boolean still = false;
            for (PlayersList.Row w : rows) still |= w.removable && PlayersList.same(w.node, asking);
            if (!still) asking = null;
        }
        Context c = getContext();
        boolean before = LocalStart.ready() && !r.inRoom();   // a run started without choosing, no room yet: the game's own local play makes or finds it
        boolean wifi = !before || LanAddress.of(c) != null;
        Online o = new Online(c, r, before, wifi);
        String top = card == null ? null : card.key();
        boolean playing = top != null && card.playing();   // the game is in its online play (menus or a session): the Online card alone
        boolean together = !playing && r.inRoom() && rows.size() > 1;   // a Local room with someone else in it: Local's part alone
        boolean online = top != null && !together, local = (LocalStart.on() || r.present) && !playing;   // a game Nextendo knows: its Online card; Local's part only with Local
        List<String> met = playing ? card.players() : new ArrayList<>();
        String key = (online ? top + "\n" + met + "\n" : "") + (before ? nearbyKey() + "\n" + wifi + "\n" : "") + o.key + "\n" + PlayersList.key(r) + "\n"
                + (asking != null ? asking.index : -1) + "\n" + result + "\n" + resultBad + "\n" + joined;
        share(r.host && r.inRoom() && r.online() ? r.code : null);
        if (key.equals(shownKey)) { live(r); return; }
        shownKey = key;

        View f = findFocus();
        Object at = f != null ? f.getTag() : null;   // the controller's place (a row's or a button's tag), to put it back after the rebuild
        removeAllViews();
        if (online) {
            View v = card.view(c);   // its fresh check changes the card's key: the next read builds the tab again
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Look.dp(c, 6);
            lp.bottomMargin = Look.dp(c, local ? 10 : 0);
            addView(v, lp);
            if (styled && style != null) style.accept(v);
            if (!met.isEmpty()) {   // whom the game met online: as "In your room" lists a Local room
                add(heading(c, PLAYING_WITH, String.valueOf(met.size()), "players"));
                for (int i = 0; i < met.size(); i++) {
                    LinearLayout row = entry(c, initial(met.get(i)), met.get(i), false, null);
                    row.setFocusable(true);   // the controller steps through the list
                    row.setTag("online:" + i);
                    row.setContentDescription(met.get(i));
                    add(row);
                }
            }
        }
        if (!local) {
            // a start of a game without Local: the Online card alone
        } else if (before) {
            beforeRoom(c, r, wifi, o);
        } else if (r.inRoom()) {
            inRoom(c, r, rows, joined, o);
        } else {
            String state = PlayersList.state(r);
            TextView t = text(c, state, 15, Look.TEXT, true);
            t.setPadding(0, Look.dp(c, 14), 0, Look.dp(c, 6));
            t.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            add(t);
        }
        live(r);
        if (f != null) {
            View back = at != null ? findViewWithTag(at) : null;
            if (back == null) back = first();
            if (back != null) back.requestFocus();
        }
    }

    /** Peanuts Online's part of the tab: what decides its sections, read once per build */
    private static final class Online {
        final boolean consent, allowed, on, mobile;
        final String titleId;
        final OnlineText.Who who;
        final List<OnlineRooms.Room> rooms;
        final RoomCompat.Local here;
        final int ownMs, lobby;
        final String[] last;
        final String key;

        Online(Context c, RoomState r, boolean before, boolean wifi) {
            titleId = LocalGame.titleId();
            consent = OnlinePrefs.consent(c);
            allowed = titleId != null && OnlinePrefs.allowed(c, titleId);
            on = OnlineGame.on();
            who = titleId != null ? OnlinePrefs.who(c, titleId) : OnlineText.Who.FRIENDS;
            mobile = on && before && !wifi && OnlineGame.mobileOnly(c);
            here = LocalGame.here();
            ownMs = OnlineGame.ownMs();
            lobby = OnlineGame.lobby();
            rooms = here == null ? new ArrayList<>() : OnlineRooms.ordered(OnlineGame.rooms(), here, ownMs);
            last = RoomState.LEFT.equals(r.phase) ? OnlineGame.lastRoom() : null;
            StringBuilder k = new StringBuilder().append(consent).append(allowed).append(on).append(who).append(mobile).append(lobby).append(here != null);
            if (last != null) k.append(last[0]).append(last[1]);
            for (OnlineRooms.Room x : rooms) {
                RoomCompat m = OnlineRooms.compat(x, here);
                k.append('\n').append(x.code).append(x.name).append(x.count).append('/').append(x.max).append(OnlineRooms.mark(x, m)).append(OnlineRooms.far(x, ownMs))
                        .append(PlayersList.bars(x.ms(ownMs), 0));
            }
            key = k.toString();
        }
    }

    /** The ms in the rows and on the guest's card, written in place: they change every second, the rest of the tab does not */
    private void live(RoomState r) {
        for (RoomState.Node n : r.nodes) {
            View v = findViewWithTag("ms:" + n.index);
            if (v instanceof TextView && n.ms >= 0) { ((TextView) v).setText(OnlineText.ms(n.ms)); spoken(v, n.ms); }
        }
        View g = findViewWithTag("tohost");
        if (g instanceof TextView && r.link != null && r.link.ms >= 0) { ((TextView) g).setText(OnlineText.toHost(r.link.ms)); spoken(g, r.link.ms); }
        for (OnlineRooms.Room x : OnlineGame.rooms()) {
            View v = findViewWithTag("rms:" + x.code);
            int ms = x.ms(OnlineGame.ownMs());
            if (v instanceof TextView && ms >= 0) { ((TextView) v).setText(OnlineText.ms(ms)); spoken(v, ms); }
        }
    }

    /** The sentence of the row or card around a number live() wrote: the nearest parent that has one */
    private static void spoken(View t, int ms) {
        for (android.view.ViewParent p = t.getParent(); p instanceof View; p = p.getParent()) {
            CharSequence d = ((View) p).getContentDescription();
            if (d != null) { ((View) p).setContentDescription(OnlineText.withMs(d.toString(), ms)); return; }
        }
    }

    /** A view of the tab; after the first build with the panel's look (SidePanel.look styles the first build itself: once, or text sizes grow twice) */
    private void add(View v) {
        addView(v);
        if (styled && style != null) style.accept(v);
    }

    private View first() {
        ArrayList<View> all = getFocusables(FOCUS_DOWN);
        return all.isEmpty() ? null : all.get(0);
    }

    // ---- In a room: the code, Who can join, the players ----

    private void inRoom(Context c, RoomState r, List<PlayersList.Row> rows, List<String> joined, Online o) {
        boolean v2 = r.version >= 2;
        if (r.host) {
            if (r.online() && r.code != null) add(onlineCodeCard(c, r.code));
            else { String code = roomCode(c, r); if (code != null) add(codeCard(c, code)); }
            if (o.on && o.allowed) add(whoRow(c, o, true));
            add(heading(c, PlayersList.heading(r), PlayersList.count(r), "players"));
        } else if (v2 && r.link != null) {
            add(guestCard(c, r));
            add(heading(c, OnlineText.IN_THE_ROOM, PlayersList.count(r), "players"));
        } else {
            add(heading(c, PlayersList.heading(r), PlayersList.count(r), "players"));
        }
        for (int i = 0; i < rows.size(); i++) {
            PlayersList.Row w = rows.get(i);
            add(row(c, r, w, joined.get(i)));
            if (asking != null && w.node.index == asking.index) add(ask(c, w));
        }
        if (result != null) {
            TextView t = text(c, result, 13, resultBad ? Look.BAD : Look.TAN, false);
            t.setPadding(0, Look.dp(c, 10), 0, 0);
            t.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            add(t);
        }
        String note = r.host ? (r.online() ? OnlineText.HOST_NOTE : PlayersList.note(r)) : v2 && r.link != null ? OnlineText.GUEST_NOTE : PlayersList.note(r);
        add(note(c, note));
    }

    /** A note as SidePanel.note makes it (PanelPolish gives it the panel's note look) */
    private TextView note(Context c, String s) {
        TextView n = new TextView(c);
        n.setText(s);
        n.setTextSize(12);
        n.setTextColor(android.graphics.Color.LTGRAY);
        n.setPadding(0, Look.dp(c, 12), 0, 0);
        return n;
    }

    /** P3: a guest's card, the host's room and this device's way in, with its connection to the host on the right */
    private View guestCard(Context c, RoomState r) {
        RoomState.Node h = r.node(0);
        String host = h != null && !h.name.isEmpty() ? h.name : "the host";
        boolean online = RoomState.ROUTE_RELAY.equals(r.link.route) || RoomState.ROUTE_DIRECT.equals(r.link.route);
        LinearLayout card = cardBox(c);
        card.setOrientation(HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(VERTICAL);
        String title = OnlineText.room(host), line = online ? OnlineText.JOINED_ONLINE : OnlineText.JOINED_WIFI;
        col.addView(text(c, title, 17, Look.TEXT, true));
        TextView l = text(c, line, 12, Look.TAN, false);
        l.setPadding(0, Look.dp(c, 3), 0, 0);
        col.addView(l);
        card.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        int bars = PlayersList.bars(r.link.ms, r.link.loss);
        StringBuilder desc = new StringBuilder(title).append(". ").append(line);
        if (bars > 0) {
            LinearLayout right = new LinearLayout(c);
            right.setOrientation(VERTICAL);
            right.setGravity(Gravity.END);
            LinearLayout q = new LinearLayout(c);
            q.setGravity(Gravity.CENTER_VERTICAL);
            q.addView(new Bars(c, bars), new LinearLayout.LayoutParams(Look.dp(c, 16), Look.dp(c, 14)));
            TextView word = text(c, OnlineText.quality(bars), 14, bars == 1 ? Look.BAD : Look.TEXT, true);
            word.setPadding(Look.dp(c, 6), 0, 0, 0);
            q.addView(word);
            right.addView(q);
            TextView ms = text(c, OnlineText.toHost(r.link.ms), 12, Look.TAN, false);
            ms.setTag("tohost");
            right.addView(ms);
            card.addView(right);
            desc.append(". ").append(OnlineText.quality(bars)).append(" connection, ").append(r.link.ms).append(" milliseconds to the host");
        }
        card.setContentDescription(desc);
        return card;
    }

    // ---- Before a room, in a run started without choosing (LocalGame) ----

    /** What the nearby list shows, for the rebuild check */
    private String nearbyKey() {
        StringBuilder k = new StringBuilder(codeLine + "\n" + codeBad + "\n" + more);
        for (RoomBrowser.Found f : LocalGame.rooms()) k.append('\n').append(f.service).append(f.txt.name).append(f.txt.count).append('/').append(f.txt.max).append(LocalGame.compat(f));
        return k.toString();
    }

    private void beforeRoom(Context c, RoomState r, boolean wifi, Online o) {
        if (o.last != null) add(againRow(c, o.last));   // Join Lena's room again, above everything (R4 d)
        boolean ended = RoomState.LEFT.equals(r.phase);
        boolean reach = wifi || o.on && OnlineGame.internet(c);   // mobile data only: online rooms still work
        if (!reach) add(card(c, LocalText.NO_WIFI_TITLE_SHORT, LocalStart.NO_WIFI, true));
        else if (ended) add(card(c, OnlineText.ENDED_TITLE, PlayersList.ended(r, o.last != null ? o.last[0] : null, o.last != null), false));
        else if (o.on) add(card(c, OnlineText.READY_TITLE, o.mobile ? OnlineText.MOBILE_LINE : OnlineText.READY_LINE, false));
        else add(card(c, LocalText.READY_TITLE, LocalText.READY_LINE, false));
        if (!o.consent && OnlinePrefs.available()) add(playOnlineRow(c));   // no consent asked in a build without online rooms
        else if (o.allowed && !o.on) add(note(c, OnlineText.NEXT_START));
        if (o.on) {
            add(whoRow(c, o, false));
            onlineRooms(c, o);
        }
        List<RoomBrowser.Found> rooms = LocalGame.rooms();
        add(heading(c, LocalText.ROOMS_NEARBY, rooms.isEmpty() ? null : String.valueOf(rooms.size()), rooms.size() == 1 ? "room" : "rooms"));
        if (rooms.isEmpty()) add(entry(c, null, LocalText.NO_ROOMS, true, null));   // the list's place; the controller's focus goes to what it can press
        for (RoomBrowser.Found f : rooms) add(nearbyRow(c, f));
        LinearLayout code = entry(c, "#", OnlineText.JOIN_WITH_CODE, false, o.on ? OnlineText.JOIN_WITH_CODE_LINE : LocalText.CODE_SUB);   // a room the list does not find
        press(code, "code", v -> askCode(c), OnlineText.JOIN_WITH_CODE + ". " + (o.on ? OnlineText.JOIN_WITH_CODE_LINE : LocalText.CODE_SUB));
        add(code);
        if (codeLine != null) {
            TextView l = text(c, codeLine, 13, codeBad ? Look.BAD : Look.TAN, false);
            l.setPadding(0, Look.dp(c, 10), 0, 0);
            l.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            add(l);
        }
        if (!o.on) {
            TextView n = text(c, LocalText.SAME_WIFI, 12, android.graphics.Color.LTGRAY, false);
            n.setPadding(0, Look.dp(c, 12), 0, 0);
            add(n);
        }
    }

    /** A row the controller presses: its tag (the focus comes back to it after a rebuild), what A or a tap does, what TalkBack reads */
    private static void press(View v, String tag, View.OnClickListener l, String desc) {
        v.setFocusable(true);
        v.setClickable(true);
        v.setTag(tag);
        v.setOnClickListener(l);
        v.setContentDescription(desc);
    }

    /** The card on top before a room, in the room code card's look: where things stand, and what to do */
    private View card(Context c, String title, String line, boolean bad) {
        LinearLayout card = cardBox(c);
        card.addView(text(c, title, 17, bad ? Look.BAD : Look.TEXT, true));
        TextView l = text(c, line, 12, Look.TAN, false);
        l.setPadding(0, Look.dp(c, 3), 0, 0);
        card.addView(l);
        card.setContentDescription(title + ". " + line);
        card.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        return card;
    }

    private LinearLayout cardBox(Context c) {
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(VERTICAL);
        card.setPadding(Look.dp(c, 14), Look.dp(c, 12), Look.dp(c, 14), Look.dp(c, 12));
        card.setBackground(Look.round(Look.PEANUT, Look.dp(c, 14)));
        card.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Look.dp(c, 6);
        card.setLayoutParams(lp);
        return card;
    }

    /** R4 d: the last room's code, one press away */
    private View againRow(Context c, String[] last) {
        String title = OnlineText.joinAgain(last[0]), code = OnlineCode.shown(last[1]);
        LinearLayout r = entry(c, "#", title, false, code);
        press(r, "again", v -> { OnlineGame.join(last[1]); codeLine = LocalText.codeAdded(code); codeBad = false; rebuild(); }, title + ". " + spelled(last[1]));
        return r;
    }

    /** R4 a: online rooms before consent; Turn on opens the consent page */
    private View playOnlineRow(Context c) {
        LinearLayout r = entry(c, null, OnlineText.PLAY_ONLINE_TOO, false, OnlineText.PLAY_ONLINE_TOO_LINE);
        r.addView(pill(c, OnlineText.TURN_ON_MARK, Look.YELLOW, Look.ON_YELLOW));
        press(r, "consent", v -> ConsentPage.open((Activity) getContext(), this::rebuild),
                OnlineText.PLAY_ONLINE_TOO + ". " + OnlineText.PLAY_ONLINE_TOO_LINE + " " + OnlineText.TURN_ON_MARK);
        return r;
    }

    /** Who can join (your room): the value on the right; A opens the three option cards (P5), which apply at once */
    private View whoRow(Context c, Online o, boolean inRoom) {
        String title = inRoom ? OnlineText.WHO_CAN_JOIN : OnlineText.WHO_CAN_JOIN_ROOM;
        LinearLayout r = entry(c, null, title, false, inRoom ? null : OnlineText.WHO_NEXT_ROOM);
        TextView v = text(c, o.who.title, 13, Look.TAN, true);
        v.setSingleLine(true);
        r.addView(v);
        press(r, "who", x -> askWho(c, o), title + ", " + o.who.title);
        return r;
    }

    /** P5 in a dialog over the menu: the option cards (WhoCards); a choice goes to the node at once and is said under the code */
    private void askWho(Context c, Online o) {
        String titleId = o.titleId;
        if (titleId == null) return;
        LinearLayout box = WhoCards.view(c, OnlinePrefs.who(c, titleId), w -> {
            OnlinePrefs.setWho(c, titleId, w);
            OnlineGame.whoChanged(w);
            codeLine = w.changed;
            codeBad = false;
            result = w.changed;
            resultBad = false;
        });
        box.setPadding(Look.dp(c, 20), Look.dp(c, 8), Look.dp(c, 20), 0);
        android.widget.ScrollView sv = new android.widget.ScrollView(c);
        sv.addView(box);
        AlertDialog d = new AlertDialog.Builder(c).setTitle(OnlineText.WHO_CAN_JOIN).setView(sv).setNegativeButton(LocalText.CLOSE, null).create();
        keys(d, null);
        d.setOnDismissListener(x -> rebuild());
        d.setOnShowListener(x -> { View chosen = box.findViewWithTag(WhoCards.CHOSEN); if (chosen != null && !chosen.isInTouchMode()) chosen.requestFocus(); });
        d.show();
    }

    /** Online rooms (P1): the public rooms of this game, or why there are none to show */
    private void onlineRooms(Context c, Online o) {
        List<OnlineRooms.Room> list = OnlineRooms.shown(o.rooms, more);
        add(heading(c, OnlineText.ONLINE_ROOMS, o.lobby == OnlineGame.OK && !o.rooms.isEmpty() ? String.valueOf(o.rooms.size()) : null, o.rooms.size() == 1 ? "room" : "rooms"));
        if (o.lobby == OnlineGame.NO_INTERNET || o.lobby == OnlineGame.DOWN) {
            TextView t = text(c, o.lobby == OnlineGame.NO_INTERNET ? OnlineText.NO_INTERNET_SECTION : OnlineText.DOWN_SECTION, 13, Look.QUIET, false);
            t.setPadding(Look.dp(c, 4), Look.dp(c, 6), 0, Look.dp(c, 2));
            t.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            add(t);
            return;
        }
        if (o.lobby != OnlineGame.OK || o.here == null) return;   // the first answer comes within seconds
        if (list.isEmpty()) { add(entry(c, null, OnlineText.NO_ROOMS_ONLINE, true, null)); return; }
        for (OnlineRooms.Room x : list) add(onlineRow(c, x, o));
        if (list.size() < o.rooms.size()) {
            LinearLayout m = entry(c, null, OnlineText.SHOW_MORE, false, null);
            press(m, "more", v -> { more = true; rebuild(); View n = findViewWithTag("online:" + o.rooms.get(OnlineRooms.ROWS).code); if (n != null && !isInTouchMode()) n.requestFocus(); },
                    OnlineText.SHOW_MORE);
            add(m);
        }
    }

    /** A public room: the host's initial, the room, its players, the connection and its mark; A adds it, says why it does not fit, or (far) its details */
    private View onlineRow(Context c, OnlineRooms.Room x, Online o) {
        RoomCompat k = OnlineRooms.compat(x, o.here);
        String room = OnlineText.room(x.name), players = LocalText.players(x.count, x.max), mark = OnlineRooms.mark(x, k);
        LinearLayout r = entry(c, initial(x.name), room, false, players);
        int ms = x.ms(o.ownMs), bars = PlayersList.bars(ms, 0);
        if (bars > 0) r.addView(link(c, bars, ms, "rms:" + x.code));
        boolean go = OnlineRooms.fits(x, k);
        r.addView(pill(c, mark, go ? Look.YELLOW : Look.CHIP, go ? Look.ON_YELLOW : k == RoomCompat.OK ? Look.QUIET : Look.BAD));
        String desc = bars > 0 ? OnlineText.roomSentence(x.name, x.count, x.max, bars, ms, mark) : room + ", " + players + ", " + mark.toLowerCase(Locale.ROOT);
        press(r, "online:" + x.code, v -> pickOnline(c, x, k, o), desc);
        return r;
    }

    private void pickOnline(Context c, OnlineRooms.Room x, RoomCompat k, Online o) {
        LocalText.Why why = LocalText.why(k, x.name, null, true, o.here.built, null, o.here.display, x.count, x.max, x.peanuts > OnlineRooms.PEANUTS);
        if (why != null) { explain(c, why); return; }
        if (OnlineRooms.far(x, o.ownMs)) { roomDetails(c, x, k, o); return; }
        OnlineGame.join(x.code);
        codeLine = x.closed ? OnlineText.notOpenYet(x.name) : LocalText.codeAdded(OnlineCode.shown(x.code));
        codeBad = false;
        rebuild();
    }

    /** A room nearby, as a player's row: the host's initial, the room, its players, and a mark whether it shows up in the game; A adds it or says why not */
    private View nearbyRow(Context c, RoomBrowser.Found f) {
        String name = f.txt.name, room = LocalText.room(name), players = LocalText.players(f.txt.count, f.txt.max);
        LinearLayout r = entry(c, initial(name), room, false, f.txt.max > 0 ? players : null);
        RoomCompat k = LocalGame.compat(f);
        boolean open = f.txt.max > 0, full = open && f.txt.count >= f.txt.max;
        String mark = k == null ? null : k != RoomCompat.OK ? LocalText.mark(k) : !open ? LocalText.MARK_NOT_OPEN : full ? LocalText.MARK_FULL : LocalText.MARK_OPEN;
        boolean go = k == RoomCompat.OK && open && !full;
        if (mark != null) r.addView(pill(c, mark, go ? Look.YELLOW : Look.CHIP, go ? Look.ON_YELLOW : k == RoomCompat.OK ? Look.QUIET : Look.BAD));
        press(r, "room:" + f.service, v -> pickNearby(c, f, k), room + ", " + players + (mark != null ? ", " + mark : ""));
        return r;
    }

    private void pickNearby(Context c, RoomBrowser.Found f, RoomCompat k) {
        if (k == null) return;   // not known yet: the mark comes within a second
        RoomCompat.Local here = LocalGame.here();
        LocalText.Why why = LocalText.why(k, f.txt.name, null, true, here != null && here.built, f.txt.display, LocalGame.display(), f.txt.count, f.txt.max,
                f.txt.version > dev.peanuts.local.RoomTxt.VERSION);
        if (why != null) { explain(c, why); return; }
        RoomCode.Endpoint at = RoomCode.address(f.host + ":" + f.txt.port);
        if (at == null) return;
        LocalGame.join(at);
        codeLine = f.txt.open() ? LocalText.codeAdded(RoomCode.encode(at.ip, at.port)) : OnlineText.notOpenYet(f.txt.name);
        codeBad = false;
        rebuild();
    }

    /** Local's explanation of a room that does not fit (LocalText.why), with B or A to close */
    private void explain(Context c, LocalText.Why why) {
        AlertDialog d = new AlertDialog.Builder(c).setTitle(why.title).setMessage(why.text).setNegativeButton(LocalText.CLOSE, null).create();
        keys(d, null);
        d.show();
    }

    // ---- Join with code (R1): one field for Local's and online codes; an error stays under the field, the field keeps what was typed ----

    private void askCode(Context c) {
        EditText in = new EditText(c);
        in.setHint(OnlineText.ROOM_CODE);
        in.setSingleLine(true);
        in.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);   // a room code: no names or passwords offered over it
        in.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        in.setImeOptions(EditorInfo.IME_ACTION_GO);   // in landscape the keyboard's own full-screen field: a dialog squeezed above the keyboard hides its field
        TextView error = text(c, "", 13, Look.BAD, false);
        error.setVisibility(GONE);
        error.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        TextView hint = text(c, OnlineGame.on() ? OnlineText.CODE_HINT : LocalText.CODE_HINT, 12, Look.QUIET, false);
        LinearLayout pad = new LinearLayout(c);
        pad.setOrientation(VERTICAL);
        pad.setPadding(Look.dp(c, 20), Look.dp(c, 4), Look.dp(c, 20), 0);
        pad.addView(in);
        pad.addView(error);
        pad.addView(hint);
        AlertDialog d = new AlertDialog.Builder(c)
                .setTitle(OnlineText.JOIN_WITH_CODE)
                .setView(pad)
                .setPositiveButton(LocalText.JOIN_BUTTON, null)   // set on show: an error keeps the dialog open
                .setNegativeButton("Cancel", null)
                .create();
        Runnable join = () -> {
            String e = typed(in.getText().toString());
            if (e == null) { d.dismiss(); return; }
            error.setText(e);
            error.setVisibility(VISIBLE);
        };
        in.setOnEditorActionListener((v, action, e) -> {
            if (action != EditorInfo.IME_ACTION_GO) return false;
            join.run();
            return true;
        });
        keys(d, null);
        Window w = d.getWindow();
        if (w != null) w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.setOnShowListener(x -> {   // one field: the keyboard comes with it, the dialog stays above it
            Button b = d.getButton(AlertDialog.BUTTON_POSITIVE);
            if (b != null) b.setOnClickListener(v -> join.run());
            in.requestFocus();
            InputMethodManager im = c.getSystemService(InputMethodManager.class);
            if (im != null) in.post(() -> im.showSoftInput(in, 0));
        });
        d.show();
    }

    /** The field's text: a room added (null) or the sentence under the field */
    private String typed(String text) {
        OnlineCode.Typed t = OnlineCode.read(text);
        if (t.error != null) return t.error;
        if (t.online != null) {
            if (!OnlinePrefs.consent(getContext())) return OnlineText.NEEDS_ONLINE;
            String title = LocalGame.titleId();
            if (title == null || !OnlinePrefs.allowed(getContext(), title)) return OnlineText.TILE_OFF;   // the game's own switch: a new start does not help
            if (!OnlineGame.on()) return OnlineText.NEXT_START;
            OnlineGame.join(t.online);
            OnlineRooms.Room listed = OnlineRooms.byCode(OnlineGame.rooms(), t.online);
            codeLine = listed != null && listed.closed ? OnlineText.notOpenYet(listed.name) : LocalText.codeAdded(OnlineCode.shown(t.online));
        } else {
            LocalGame.join(t.local);
            RoomBrowser.Found f = nearby(t.local);
            codeLine = f != null && !f.txt.open() ? OnlineText.notOpenYet(f.txt.name) : LocalText.codeAdded(RoomCode.encode(t.local.ip, t.local.port));
        }
        codeBad = false;
        rebuild();
        View again = findViewWithTag("code");
        if (again != null && !isInTouchMode()) again.requestFocus();
        return null;
    }

    /** The room nearby at this endpoint, or null */
    private static RoomBrowser.Found nearby(RoomCode.Endpoint at) {
        for (RoomBrowser.Found f : LocalGame.rooms()) if (f.host.equals(at.host()) && f.txt.port == at.port) return f;
        return null;
    }

    /** The tab built again now (a choice changed what it shows) */
    private void rebuild() { shownKey = null; show(room); }

    // ---- The dialogs: the panel's own keys work in them as in the panel ----

    /** A presses what has the focus, B cancels; y: what Y does (null: nothing) */
    private void keys(AlertDialog d, Runnable y) {
        d.setOnKeyListener((x, k, e) -> {
            int[] cb = keys.apply(e.getDeviceId());   // this controller's own A and B, and Y by them
            int confirm = cb[0], back = cb[1], keyY = confirm == KeyEvent.KEYCODE_BUTTON_B ? KeyEvent.KEYCODE_BUTTON_X : KeyEvent.KEYCODE_BUTTON_Y;   // A on the right: the Switch's labels (ModsPanel.padKey)
            if (k != confirm && k != back && (y == null || k != keyY)) return false;
            if (e.getAction() == KeyEvent.ACTION_DOWN && e.getRepeatCount() == 0) {
                if (k == back) x.cancel();
                else if (k == keyY) { x.dismiss(); y.run(); }
                else { d.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER)); d.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER)); }
            }
            return true;
        });
    }

    // ---- Details: a player (R2, the host's view) and a public room (R3) ----

    /** R2: how the player is connected, with A Remove and Y Remove and block (Y only when the player's ID is known) */
    private void details(Context c, PlayersList.Row w) {
        RoomState.Node n = w.node;
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(VERTICAL);
        box.setPadding(Look.dp(c, 20), Look.dp(c, 8), Look.dp(c, 20), 0);
        String where = n.online() ? OnlineText.ONLINE : OnlineText.SAME_WIFI;
        String when = n.joined >= 0 ? OnlineText.joinedAgo(n.joined) : PlayersList.joined(room, w, SystemClock.elapsedRealtime());
        box.addView(text(c, when != null ? where + ". " + when : where, 14, Look.QUIET, false));
        int bars = PlayersList.bars(n.ms, n.loss);
        detailRow(c, box, OnlineText.CONNECTION, bars > 0 ? OnlineText.connection(n.ms, n.loss / 10.0) : OnlineText.NOT_MEASURED, bars == 1);
        detailRow(c, box, OnlineText.DATA_LOST, n.loss >= 0 ? OnlineText.lost(n.loss / 10.0) : OnlineText.NOT_MEASURED, false);
        String route = RoomState.ROUTE_DIRECT.equals(n.route) ? OnlineText.DIRECT : RoomState.ROUTE_RELAY.equals(n.route) ? OnlineText.THROUGH_RELAY
                : RoomState.ROUTE_LAN.equals(n.route) ? OnlineText.SAME_WIFI : null;
        if (route != null) detailRow(c, box, OnlineText.ROUTE, route, false);
        TextView note = text(c, OnlineText.REMOVE_NOTE, 12, Look.QUIET, false);
        note.setPadding(0, Look.dp(c, 12), 0, 0);
        box.addView(note);
        android.widget.ScrollView sv = new android.widget.ScrollView(c);
        sv.setFocusable(false);
        sv.addView(box);
        boolean block = n.uid != null;
        AlertDialog.Builder b = new AlertDialog.Builder(c).setTitle(w.name()).setView(sv)
                .setPositiveButton(OnlineText.REMOVE, (x, i) -> remove(w, false)).setNegativeButton(LocalText.CLOSE, null);
        if (block) b.setNeutralButton(OnlineText.REMOVE_AND_BLOCK, (x, i) -> remove(w, true));
        AlertDialog d = b.create();
        keys(d, block ? () -> remove(w, true) : null);
        d.setOnShowListener(x -> {   // A on Remove, as the board shows it; Y is Remove and block
            Button r = d.getButton(AlertDialog.BUTTON_POSITIVE);
            if (r != null) r.post(() -> { if (!r.isInTouchMode()) r.requestFocus(); });
        });
        d.show();
    }

    /** R3: a public room's players, version, mods and connection; far away: not in the game's list, and Show in the game anyway */
    private void roomDetails(Context c, OnlineRooms.Room x, RoomCompat k, Online o) {
        LinearLayout box = new LinearLayout(c);
        box.setOrientation(VERTICAL);
        box.setPadding(Look.dp(c, 20), Look.dp(c, 8), Look.dp(c, 20), 0);
        int ms = x.ms(o.ownMs);
        boolean far = OnlineRooms.far(x, o.ownMs), anyway = far && OnlineRooms.fits(x, k);
        if (far) {
            box.addView(text(c, OnlineText.NOT_IN_LIST, 15, Look.TEXT, true));
            TextView f = text(c, OnlineText.far(x.name), 13, Look.TAN, false);
            f.setPadding(0, Look.dp(c, 2), 0, Look.dp(c, 6));
            box.addView(f);
        }
        detailRow(c, box, OnlineText.PLAYERS, OnlineText.count(x.count, x.max), false);
        detailRow(c, box, OnlineText.GAME_VERSION, k == RoomCompat.OTHER_VERSION ? LocalText.mark(k)
                : o.here.display != null ? OnlineText.sameVersion(o.here.display) : OnlineText.SAME_AS_YOURS, k == RoomCompat.OTHER_VERSION);
        detailRow(c, box, OnlineText.MODS, k == RoomCompat.OTHER_MODS ? LocalText.mark(k) : OnlineText.SAME_AS_YOURS, k == RoomCompat.OTHER_MODS);
        int bars = PlayersList.bars(ms, 0);
        detailRow(c, box, OnlineText.CONNECTION, bars > 0 ? OnlineText.connection(ms, 0) : OnlineText.NOT_MEASURED, bars == 1);
        if (anyway) {
            TextView line = text(c, OnlineText.showAnywayLine(x.name), 12, Look.QUIET, false);
            line.setPadding(0, Look.dp(c, 12), 0, 0);
            box.addView(line);
        }
        android.widget.ScrollView sv = new android.widget.ScrollView(c);
        sv.setFocusable(false);
        sv.addView(box);
        AlertDialog.Builder b = new AlertDialog.Builder(c).setTitle(OnlineText.room(x.name)).setView(sv).setNegativeButton(LocalText.CLOSE, null);
        if (anyway) b.setPositiveButton(OnlineText.SHOW_ANYWAY, (d, i) -> {
            OnlineGame.anyway(x.code);
            codeLine = OnlineText.showAnywayLine(x.name);
            codeBad = false;
            rebuild();
        });
        AlertDialog d = b.create();
        keys(d, null);
        d.show();
    }

    /** One row of a details dialog: what, and its value on the right (Weak in the warning colour, and in words) */
    private void detailRow(Context c, LinearLayout box, String what, String value, boolean bad) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(HORIZONTAL);
        r.setPadding(0, Look.dp(c, 8), 0, 0);
        r.addView(text(c, what, 14, Look.QUIET, false), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        r.addView(text(c, value, 14, bad ? Look.BAD : Look.TEXT, true));
        r.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        r.setContentDescription(what + ", " + value);
        box.addView(r);
    }

    // ---- Remove, asked once inline (a tap on Remove); from the details at once ----

    private void ask(PlayersList.Row w) {
        asking = w.node;
        result = null;
        show(room);
        View cancel = findViewWithTag("cancel");
        if (cancel != null && !isInTouchMode()) cancel.requestFocus();
    }

    private void cancel() {
        int i = asking != null ? asking.index : -1;
        asking = null;
        show(room);
        focusRow(i);
    }

    /** Removes the player; block: blocked first (the node refuses its ID from then on, in every game of this device), then removed */
    private void remove(PlayersList.Row w, boolean block) {
        asking = null;
        RoomState now = Bridge.localRoomSafe();   // the player may have left since the list was read; the node index could be someone else's now
        readAt = SystemClock.uptimeMillis();
        if (block && w.node.uid != null) {
            OnlinePrefs.block(getContext(), w.node.uid, w.node.name);
            OnlineGame.apply();
        }
        if (!PlayersList.same(now.node(w.node.index), w.node)) {
            result = block && w.node.uid != null ? OnlineText.removedBlocked(w.name()) : PlayersList.gone(w);
            resultBad = false;
        } else {
            int r;
            try { r = Bridge.localKick(w.node.index); } catch (UnsatisfiedLinkError e) { r = -1; }
            android.util.Log.i("peanuts", "local: remove node " + w.node.index + (block ? " (blocked)" : "") + ": " + (r == 0 ? "done" : "result " + r));
            result = r != 0 ? PlayersList.notRemoved(w) : block && w.node.uid != null ? OnlineText.removedBlocked(w.name()) : PlayersList.removed(w);
            resultBad = r != 0;
        }
        shownKey = null;
        show(now);
        focusRow(w.node.index);
    }

    private void focusRow(int index) {
        if (isInTouchMode()) return;
        View r = findViewWithTag("node:" + index);
        if (r == null) r = first();
        if (r != null) r.requestFocus();
    }

    // ---- Share code (R6): the share sheet with the spec's text, the code copied where nothing can take it ----

    /** The header's action while this device hosts a room open online: X Share code (a phone without a controller: the share icon) */
    private void share(String code) {
        if (code == null ? sharing == null : code.equals(sharing)) return;
        sharing = code;
        if (host != null) host.action(code == null ? null : pad() ? "X" : null, code == null ? null : OnlineText.SHARE_CODE, code == null ? null : (Runnable) this::share);
    }

    private void share() {
        String code = sharing;
        Activity a = (Activity) getContext();
        if (code == null) return;
        Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, OnlineText.share(OnlineGame.game(), OnlineCode.shown(code)));
        boolean any = !a.getPackageManager().queryIntentActivities(send, 0).isEmpty();
        if (any && !dev.peanuts.screens.Screens.onTv(a)) {
            try { a.startActivity(Intent.createChooser(send, OnlineText.SHARE_CODE)); return; } catch (ActivityNotFoundException e) { /* copied below */ }
        }
        if (OnlineGame.copy(a, code)) { result = OnlineText.CODE_COPIED; resultBad = false; rebuild(); }
    }

    /** Whether a controller is there (the X glyph means something), else the share icon */
    private static boolean pad() {
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d != null && (d.getSources() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) return true;
        }
        return false;
    }

    // ---- Views in the panel's look (Look; ModsTab's rows) ----

    private TextView text(Context c, String s, float sp, int color, boolean medium) {
        TextView t = new TextView(c);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        if (medium) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    /** A code read out one character at a time */
    private static String spelled(String code) {
        StringBuilder s = new StringBuilder();
        for (char ch : code.toCharArray()) s.append(' ').append(ch);
        return s.toString().trim();
    }

    /** The host's Local room code, large, with what it is for */
    private View codeCard(Context c, String code) {
        LinearLayout card = cardBox(c);
        card.setOrientation(HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text(c, code, 22, Look.TEXT, false);
        t.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        t.setLetterSpacing(0.05f);
        t.setSingleLine(true);
        card.addView(t);
        TextView hint = text(c, LocalText.CODE_FOR, 12, Look.TAN, false);
        hint.setGravity(Gravity.END);
        LinearLayout.LayoutParams hl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        hl.leftMargin = Look.dp(c, 12);
        card.addView(hint, hl);
        card.setContentDescription("Room code " + spelled(code) + ". " + LocalText.CODE_FOR);
        return card;
    }

    /** P2: the host's online code, 16 characters large in groups of four, and one line under it (the phone: who can join) */
    private View onlineCodeCard(Context c, String code) {
        LinearLayout card = cardBox(c);
        TextView t = text(c, OnlineCode.shown(code), 24, Look.TEXT, false);
        t.setTypeface(Typeface.create(Typeface.MONOSPACE, Typeface.BOLD));
        t.setLetterSpacing(0.04f);
        t.setMaxLines(1);   // the whole code on one line, smaller where the panel is narrow (the quick menu with its rail): a code cut off cannot be read out
        t.setAutoSizeTextTypeUniformWithConfiguration(12, 24, 1, TypedValue.COMPLEX_UNIT_SP);
        card.addView(t, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Look.dp(c, 34)));
        String line = pad() ? OnlineText.CODE_CARD_LINE : OnlineText.canJoin(LocalGame.titleId() != null ? OnlinePrefs.who(c, LocalGame.titleId()).title : OnlineText.Who.FRIENDS.title);
        TextView l = text(c, line, 12, Look.TAN, false);
        l.setPadding(0, Look.dp(c, 4), 0, 0);
        card.addView(l);
        card.setContentDescription(OnlineText.ROOM_CODE + " " + spelled(code) + ". " + line);
        return card;
    }

    /** A heading in the panel's section look (peanut tan, capitals) with the count at its right (unit: what it counts, for TalkBack) */
    private View heading(Context c, String title, String count, String unit) {
        LinearLayout h = new LinearLayout(c);
        h.setOrientation(HORIZONTAL);
        h.setGravity(Gravity.CENTER_VERTICAL);
        h.setPadding(0, Look.dp(c, 18), 0, Look.dp(c, 2));
        TextView t = text(c, title, 12, Look.TAN, false);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setAllCaps(true);
        t.setLetterSpacing(0.08f);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        h.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (count != null) h.addView(text(c, count, 12, Look.QUIET, true));
        h.setContentDescription(count != null ? title + ", " + count + " " + unit : title);
        h.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        h.setAccessibilityHeading(true);
        return h;
    }

    /**
     * One player: the initial, the name, its line (This device, Same Wi-Fi, Online; a v=1 room: when they joined), the Host mark, the bars with the ms, and
     * for the host a Remove that asks first (a tap); A on the row opens the details
     */
    private View row(Context c, RoomState r, PlayersList.Row w, String joined) {
        String name = w.node.name, where = PlayersList.where(w);
        LinearLayout row = entry(c, initial(name), w.name(), name.isEmpty(), where != null ? where : w.self ? OnlineText.THIS_DEVICE : joined);
        if (w.node.isHost()) row.addView(pill(c, OnlineText.HOST, Look.YELLOW, Look.ON_YELLOW));
        int bars = w.self && r.host ? 0 : PlayersList.bars(w.node.ms, w.node.loss);
        if (bars > 0) row.addView(link(c, bars, w.node.ms, "ms:" + w.node.index));
        String desc;
        if (where != null) {
            desc = OnlineText.playerSentence(w.name(), where, bars, bars > 0 ? w.node.ms : -1, w.node.isHost(), w.removable);
        } else {
            StringBuilder d = new StringBuilder(w.name());
            if (w.node.isHost()) d.append(", host");
            if (w.self) d.append(", this device");
            else if (joined != null) d.append(", ").append(joined.toLowerCase(Locale.ROOT));
            if (w.removable) d.append(". Remove from the room");
            desc = d.toString();
        }
        if (w.removable) {
            TextView rm = text(c, OnlineText.REMOVE, 13, Look.TEXT, true);   // a tap on it asks; the controller's A on the row opens the details (R1)
            rm.setGravity(Gravity.CENTER);
            rm.setPadding(Look.dp(c, 12), 0, Look.dp(c, 12), 0);
            rm.setMinHeight(Look.dp(c, 34));
            rm.setBackground(Look.round(Look.CHIP, Look.dp(c, 999)));
            rm.setClickable(true);
            rm.setOnClickListener(v -> ask(w));
            rm.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);   // the row says Remove; TalkBack's double tap opens the details with Remove in them
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.leftMargin = Look.dp(c, 8);
            row.addView(rm, lp);
            row.setClickable(true);
            if (r.version >= 2) row.setOnClickListener(v -> details(c, w));   // R1: the details
            else row.setOnClickListener(v -> ask(w));   // a room without the online lines (Local alone): Remove asks, as before
        }
        row.setFocusable(true);   // every row: the controller steps through the list
        row.setTag("node:" + w.node.index);
        row.setContentDescription(desc);
        return row;
    }

    /** The bars and the ms at a row's right; tag: where live() writes the ms */
    private View link(Context c, int bars, int ms, String tag) {
        LinearLayout l = new LinearLayout(c);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setPadding(Look.dp(c, 6), 0, Look.dp(c, 6), 0);
        l.addView(new Bars(c, bars), new LinearLayout.LayoutParams(Look.dp(c, 16), Look.dp(c, 14)));
        TextView t = text(c, OnlineText.ms(ms), 12, bars == 1 ? Look.BAD : Look.QUIET, false);
        t.setPadding(Look.dp(c, 5), 0, 0, 0);
        t.setTag(tag);
        l.addView(t);
        l.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);   // in the row's sentence
        return l;
    }

    /** A row of the list (a player, a room, the room code): the initial in its circle, a title and a line under it; marks and buttons go after */
    private LinearLayout entry(Context c, String initial, String title, boolean quiet, String sub) {
        LinearLayout r = new LinearLayout(c);
        r.setOrientation(HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Look.dp(c, 10), Look.dp(c, 6), Look.dp(c, 8), Look.dp(c, 6));
        r.setMinimumHeight(Look.dp(c, 50));
        r.setBackground(Look.round(Look.ROW, Look.dp(c, 12)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Look.dp(c, 5);
        r.setLayoutParams(lp);
        if (initial != null) {
            TextView i = text(c, initial, 14, Look.TEXT, false);
            i.setTypeface(Typeface.DEFAULT_BOLD);
            i.setGravity(Gravity.CENTER);
            i.setBackground(Look.round(Look.CHIP, Look.dp(c, 16)));
            i.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            r.addView(i, new LinearLayout.LayoutParams(Look.dp(c, 32), Look.dp(c, 32)));
        }
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(VERTICAL);
        col.setPadding(Look.dp(c, initial != null ? 12 : 4), 0, Look.dp(c, 8), 0);
        TextView n = text(c, title, 15, quiet ? Look.QUIET : Look.TEXT, true);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(n);
        if (sub != null) col.addView(text(c, sub, 12, Look.QUIET, false));
        r.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        return r;
    }

    /** A mark at a row's right end (Host, Open, Other mods) */
    private TextView pill(Context c, String s, int fill, int color) {
        TextView t = text(c, s, 12, color, false);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(Look.dp(c, 8), Look.dp(c, 2), Look.dp(c, 8), Look.dp(c, 2));
        t.setBackground(Look.round(fill, Look.dp(c, 999)));
        t.setSingleLine(true);
        return t;
    }

    /** A name's first character, upper case ("" for none) */
    private static String initial(String name) {
        return name == null || name.isEmpty() ? "" : name.substring(0, Character.charCount(name.codePointAt(0))).toUpperCase(Locale.ROOT);
    }

    /** Remove's question under the player's row */
    private View ask(Context c, PlayersList.Row w) {
        LinearLayout q = new LinearLayout(c);
        q.setOrientation(VERTICAL);
        q.setPadding(Look.dp(c, 10), Look.dp(c, 10), Look.dp(c, 10), Look.dp(c, 10));
        q.setBackground(Look.round(Look.ROW, Look.dp(c, 12)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Look.dp(c, 5);
        q.setLayoutParams(lp);
        TextView t = text(c, PlayersList.ask(w), 14, Look.TEXT, true);
        t.setPadding(0, 0, 0, Look.dp(c, 10));
        q.addView(t);
        LinearLayout b = new LinearLayout(c) {
            // Left from Remove goes to Cancel beside it: Rail sends Left from the rows back to the tab on the rail
            @Override public View focusSearch(View focused, int direction) {
                return direction == FOCUS_LEFT && focused == getChildAt(1) ? getChildAt(0) : super.focusSearch(focused, direction);
            }
        };
        b.setOrientation(HORIZONTAL);
        TextView cancel = button(c, "Cancel", Look.TEXT, v -> cancel());
        TextView remove = button(c, OnlineText.REMOVE, Look.BAD, v -> remove(w, false));
        cancel.setTag("cancel");
        remove.setTag("remove");
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(0, Look.dp(c, 40), 1);
        rl.leftMargin = Look.dp(c, 8);
        b.addView(cancel, new LinearLayout.LayoutParams(0, Look.dp(c, 40), 1));
        b.addView(remove, rl);
        q.addView(b);
        return q;
    }

    private TextView button(Context c, String s, int color, View.OnClickListener l) {
        TextView t = text(c, s, 14, color, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(Look.round(Look.CHIP, Look.dp(c, 10)));
        t.setFocusable(true);
        t.setClickable(true);
        t.setOnClickListener(l);
        return t;
    }

    /** The signal bars (SPEC 3.1): three, as many lit as the link is good; Weak's one in the warning colour. Always beside a word or the ms */
    static final class Bars extends View {
        private final int lit;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        Bars(Context c, int lit) {
            super(c);
            this.lit = lit;
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight(), bar = w / 4.2f, gap = (w - 3 * bar) / 2;
            for (int i = 0; i < 3; i++) {
                p.setColor(i < lit ? (lit == 1 ? Look.BAD : Look.TEXT) : Look.CHIP);
                float top = h * (2 - i) / 3f * 0.7f, x = i * (bar + gap);
                canvas.drawRoundRect(x, top, x + bar, h, bar / 3, bar / 3, p);
            }
        }
    }
}

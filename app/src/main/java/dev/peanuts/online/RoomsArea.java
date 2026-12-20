package dev.peanuts.online;

import android.app.Activity;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import dev.peanuts.app.R;
import dev.peanuts.local.LocalPage;
import dev.peanuts.ui.BottomScreen;
import dev.peanuts.ui.Feel;
import dev.peanuts.ui.Icons;
import dev.peanuts.ui.PUi;
import dev.peanuts.users.UsersPort;

/**
 * The game page's Peanuts Online (SPEC 3.4, boards A1 to A3): the tile's state and what A does on it, and the area (dev.peanuts.ui.GamePage lays it in its
 * place: at the right of the game on a wide screen, a page of its own on a phone, with the Play dock in portrait). The area: the chip and one sentence, ONLINE
 * ROOMS (this game's switch, Who can join new rooms), CONNECTION (Check connection, Hide my internet address), IN ROOMS (the name others see, Blocked
 * players). Until consent nothing reaches the internet: the switch and Check connection ask for it first (ConsentPage). Each row explains itself on the
 * second screen while it has the focus. Nothing here reads a file or the network on the main thread: the preferences, the profile in memory, and Check
 * connection on its own thread.
 */
public final class RoomsArea {
    private RoomsArea() {}

    /** Its rows' icon */
    static final String ICON = "globe";

    /**
     * Online rooms as a provider of Peanuts Online (OnlineArea.PROVIDERS): a game's local wireless menu over the internet, for a game with local play
     * (PlayTogether.offered, read once per main image; the page lays again through Peanuts Local's tile once it is known). Available once the room server has
     * a relay and a lobby (OnlinePrefs.RELAY, OnlinePrefs.LOBBY), and in a test build, which may name its own (OnlinePrefs.SERVER_FILE); never without -PnxRooms=true
     */
    private static final java.util.Set<String> withLocalPlay = new java.util.HashSet<>();   // titles read as having local play in this process; main thread
    static final OnlineProvider PROVIDER = new OnlineProvider() {
        @Override public String name() { return "Online rooms"; }
        @Override public boolean available() { return OnlinePrefs.available(); }
        @Override public boolean offered(Game g) {
            if (!g.plays || g.packDir == null) return false;
            Boolean on = dev.peanuts.local.PlayTogether.offered(g.titleId, g.packDir, () -> { });
            if (Boolean.TRUE.equals(on)) withLocalPlay.add(g.titleId);
            return Boolean.TRUE.equals(on) || on == null && withLocalPlay.contains(g.titleId);   // while a new build's pack is read, the area stays
        }
        @Override public CharSequence tileLine(Activity a, Game g) { return state(a, g.titleId, true).line; }
        @Override public void area(Activity a, LinearLayout body, Game g, boolean wide) { RoomsArea.area(a, body, g.titleId, g.name, wide, g.again); }
    };

    /** The tile's state; offered is PlayTogether.offered's answer (the page waits while it is read) */
    public static OnlineTile.State state(Context c, String titleId, boolean offered) {
        return OnlineTile.state(offered, localPlay(titleId), OnlinePrefs.consent(c), OnlinePrefs.gameOn(c, titleId));
    }

    /** The chip at the section's top: Tested or Not tested yet; null for a game without online rooms */
    static TextView chip(Context c, OnlineTile.State s, String titleId) {
        if (s == OnlineTile.State.BROKEN || s == OnlineTile.State.NO_LOCAL) return null;
        TextView t = PUi.chip(c, OnlineTile.tested(localPlay(titleId)) ? OnlineText.CHIP_TESTED : OnlineText.CHIP_UNTESTED);
        t.setTextColor(PUi.col(c, R.color.pn_accent));
        t.setSingleLine(true);
        return t;
    }

    /** The game's local_play (Profile.localPlay, read as LdnGames reads it): "" without the row or without a profile */
    static String localPlay(String titleId) {
        try {
            java.lang.reflect.Method of = Class.forName("dev.peanuts.app.Profile").getDeclaredMethod("of", String.class);
            of.setAccessible(true);   // package-private in dev.peanuts.app: without this every game read as "" (seen on the emulator: Mario Kart said Not tested yet)
            Object p = of.invoke(null, titleId.toUpperCase(java.util.Locale.ROOT));
            if (p == null) return "";
            java.lang.reflect.Field f = p.getClass().getDeclaredField("localPlay");
            f.setAccessible(true);
            Object v = f.get(p);
            return v == null ? "" : v.toString();
        } catch (ReflectiveOperationException | RuntimeException e) { return ""; }
    }

    // ---- The area ----

    /**
     * The section into body, for a game with local play: the chip and one sentence (as Nextendo's section starts), then its rows. wide: the game at the left
     * (the Thor's top screen, a tablet); again: lays the game page again (consent or the switch changed what the tile says)
     */
    static void area(Activity a, LinearLayout body, String titleId, String gameName, boolean wide, Runnable again) {
        OnlineTile.State s = state(a, titleId, true);
        Place at = new Place(a, gameName);
        LinearLayout top = PUi.row(a);
        top.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView chip = chip(a, s, titleId);
        if (chip != null) top.addView(chip, PUi.wrap());
        TextView sentence = PUi.text(a, OnlineTile.sentence(s, OnlineTile.tested(localPlay(titleId))), 14, R.color.pn_text_2, 400);
        sentence.setPadding(PUi.dp(a, chip == null ? 4 : 10), 0, PUi.dp(a, 4), 0);
        top.addView(sentence, PUi.weight());
        PUi.add(body, top, 2);
        if (s != OnlineTile.State.BROKEN && s != OnlineTile.State.NO_LOCAL) rooms(a, body, titleId, gameName, wide, at, again);
        connection(a, body, at, again);
        inRooms(a, body, at);
    }

    /** ONLINE ROOMS: this game's switch (consent first) and Who can join new rooms, greyed while the game's rooms stay on this Wi-Fi */
    private static void rooms(Activity a, LinearLayout body, String titleId, String gameName, boolean wide, Place at, Runnable again) {
        PUi.add(body, PUi.section(a, OnlineText.SECTION_ROOMS), 18);
        LinearLayout card = PUi.add(body, PUi.listCard(a), 6);
        OnlineText.Who who = OnlinePrefs.who(a, titleId);
        PUi.Setting whoRow = row(a, "lock", OnlineText.WHO_NEW_ROOMS, null);
        TextView whoValue = PUi.text(a, who.title, 14, R.color.pn_text, 400);
        whoValue.setSingleLine(true);
        if (wide) {   // A2: the line, the value at the end; a phone (A3): the value is the line
            whoRow.value(OnlineText.WHO_NEW_ROOMS_LINE);
            whoRow.view.addView(whoValue, whoRow.view.getChildCount(), PUi.wrap());
        } else whoRow.value(who.title);
        whoRow.chevron(a);
        whoRow.view.setOnClickListener(Feel.row(v -> whoPage(a, titleId, gameName, w -> {
            if (wide) whoValue.setText(w.title); else whoRow.value(w.title);
            whoRow.view.setContentDescription(OnlineText.WHO_NEW_ROOMS + ". " + w.title);
        })));
        whoRow.view.setContentDescription(OnlineText.WHO_NEW_ROOMS + ". " + who.title);
        PUi.Setting sw = row(a, ICON, OnlineText.ONLINE_ROOMS, null).value(wide ? OnlineText.ROOMS_SWITCH_LINE : OnlineText.ROOMS_SWITCH_LINE_SHORT);
        Runnable[] said = new Runnable[1];   // the second screen, once the row explains itself
        sw.toggle(a, OnlinePrefs.allowed(a, titleId), (b, on) -> {
            if (!OnlinePrefs.consent(a)) {   // asked once, only through Turn on: the switch stays off until then
                if (on) { b.setChecked(false); ConsentPage.open(a, () -> { OnlinePrefs.setGameOn(a, titleId, true); again.run(); }); }
                return;
            }
            Feel.toggled(b, on);
            OnlinePrefs.setGameOn(a, titleId, on);
            usable(whoRow.view, on);
            if (said[0] != null) said[0].run();
        });
        sw.view.setOnClickListener(v -> sw.toggle.toggle());
        oneSwitch(sw);
        card.addView(sw.view);
        card.addView(whoRow.view);
        usable(whoRow.view, OnlinePrefs.allowed(a, titleId));
        said[0] = at.explain(sw.view, ICON, OnlineText.ONLINE_ROOMS, OnlineText.ROOMS_SWITCH_LINE, sw.toggle);
        at.explain(whoRow.view, "lock", OnlineText.WHO_NEW_ROOMS, OnlineText.WHO_NEW_ROOMS_LINE + ".", null);
    }

    /** CONNECTION: Check connection with its last line of the day (progress while it runs), and Hide my internet address (every game) */
    private static void connection(Activity a, LinearLayout body, Place at, Runnable again) {
        PUi.add(body, PUi.section(a, OnlineText.SECTION_CONNECTION), 18);
        LinearLayout card = PUi.add(body, PUi.listCard(a), 6);
        PUi.Setting check = row(a, "signal", OnlineText.CHECK, null);
        ProgressBar wait = PUi.progress(a);
        wait.setIndeterminate(true);
        check.view.addView(wait, check.view.getChildCount(), new LinearLayout.LayoutParams(PUi.dp(a, 22), PUi.dp(a, 22)));
        check.chevron(a);
        check.value.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);   // TalkBack reads the result when it comes
        java.util.function.Consumer<String> shows = line -> {   // null: a check runs
            boolean busy = line == null;
            wait.setVisibility(busy ? View.VISIBLE : View.GONE);   // the row stays enabled, so the focus stays on it: a press while it runs does nothing
            if (!busy) check.value(line);
            check.view.setContentDescription(OnlineText.CHECK + (busy || line.isEmpty() ? "" : ". " + line));
        };
        String last = OnlinePrefs.checked(a);
        shows.accept(ConnectionCheck.running() ? null : last == null ? "" : last);
        ConnectionCheck.show(shows);
        check.view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {   // the page laid again or left: the next row shows the line
            @Override public void onViewAttachedToWindow(View v) {}
            @Override public void onViewDetachedFromWindow(View v) { ConnectionCheck.forget(shows); }
        });
        check.view.setOnClickListener(Feel.row(v -> {
            if (OnlinePrefs.consent(a)) { ConnectionCheck.start(a); return; }
            ConsentPage.open(a, () -> { ConnectionCheck.start(a); again.run(); });   // no request before consent: Turn on first, then the check
        }));
        card.addView(check.view);
        PUi.Setting hide = row(a, "shield", OnlineText.HIDE, null).value(OnlineText.HIDE_LINE);
        Runnable[] said = new Runnable[1];
        hide.toggle(a, OnlinePrefs.hide(a), (b, on) -> { Feel.toggled(b, on); OnlinePrefs.setHide(a, on); if (said[0] != null) said[0].run(); });
        hide.view.setOnClickListener(v -> hide.toggle.toggle());
        oneSwitch(hide);
        card.addView(hide.view);
        at.explain(check.view, "signal", OnlineText.CHECK, OnlineText.CHECK_HELP, null);
        said[0] = at.explain(hide.view, "shield", OnlineText.HIDE, OnlineText.HIDE_LINE + " " + OnlineText.HIDE_HELP, hide.toggle);
    }

    /** IN ROOMS: the name others see (Settings › Users' chosen user) and Blocked players with the count */
    private static void inRooms(Activity a, LinearLayout body, Place at) {
        PUi.add(body, PUi.section(a, OnlineText.SECTION_IN_ROOMS), 18);
        LinearLayout card = PUi.add(body, PUi.listCard(a), 6);
        String name = name(a);
        PUi.Setting you = new PUi.Setting(a, "", name, null).value(OnlineText.NAME_LINE);
        TextView tile = (TextView) you.view.getChildAt(0);
        tile.setText(name.isEmpty() ? "?" : new String(Character.toChars(name.codePointAt(0))).toUpperCase(java.util.Locale.ROOT));
        tile.setTextSize(16);
        you.view.setClickable(false);
        you.view.setFocusable(false);
        you.view.setBackground(null);
        you.view.setContentDescription(name + ". " + OnlineText.NAME_LINE);
        card.addView(you.view);
        int n = BlockList.parse(OnlinePrefs.blocked(a)).size();
        PUi.Setting blocked = row(a, "block", OnlineText.BLOCKED, null).value(OnlineText.blockedCount(n)).chevron(a);
        blocked.view.setContentDescription(OnlineText.BLOCKED + ". " + OnlineText.blockedCount(n));
        blocked.view.setOnClickListener(Feel.row(v -> BlockedPage.open(a, () -> {
            String now = OnlineText.blockedCount(BlockList.parse(OnlinePrefs.blocked(a)).size());
            blocked.value(now);
            blocked.view.setContentDescription(OnlineText.BLOCKED + ". " + now);
        })));
        card.addView(blocked.view);
        at.explain(blocked.view, "block", OnlineText.BLOCKED, OnlineText.BLOCKED_NOTE, null);
    }

    /** The name games show for the user who plays (Home's choice, Settings › Users) */
    private static String name(Context c) {
        String uid = UsersPort.defaultUid(c);
        for (UsersPort.User u : UsersPort.list(c)) if (u.uid.equals(uid)) return u.name == null ? "" : u.name;
        return "";
    }

    /** Who can join new rooms: the three option cards on a page of their own (LocalPage); a pick is stored at once and the page stays */
    static void whoPage(Activity a, String titleId, String gameName, java.util.function.Consumer<OnlineText.Who> changed) {
        LocalPage p = new LocalPage(a, OnlineText.WHO_CAN_JOIN, gameName, false);
        LinearLayout cards = WhoCards.view(a, OnlinePrefs.who(a, titleId), w -> {
            OnlinePrefs.setWho(a, titleId, w);
            changed.accept(w);
        });
        PUi.add(p.main, cards, 4);
        p.backButton(p.keys);
        ConsentPage.show(p, cards.findViewWithTag(WhoCards.CHOSEN));
    }

    /** A row of the area: its Peanuts icon on the tile, its title; the click set by the caller */
    private static PUi.Setting row(Activity a, String icon, String title, View.OnClickListener l) {
        PUi.Setting r = new PUi.Setting(a, "", title, l);
        Icons.tile((TextView) r.view.getChildAt(0), icon);
        return r;
    }

    /** A switch row is one stop for TalkBack, read as a switch with its title, its line and whether it is on (the switch itself is not a stop of its own) */
    private static void oneSwitch(PUi.Setting r) {
        r.toggle.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        r.view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Switch.class.getName());
                info.setCheckable(true);
                info.setChecked(r.toggle.isChecked());
            }
        });
    }

    /** A row that does nothing now (Who can join while the game's rooms stay on this Wi-Fi): faded, skipped by the D-pad, still read by TalkBack */
    private static void usable(View row, boolean on) {
        row.setEnabled(on);
        row.setAlpha(on ? 1f : 0.45f);
    }

    /** Where the area's rows are, for the second screen's explanation: the area and the game */
    private static final class Place {
        final Activity a;
        final String where;
        Place(Activity a, String gameName) { this.a = a; where = OnlineText.FEATURE + ", " + gameName; }

        /** The row explains itself on the second screen while it has the focus (and on a tap): what it does, a switch's state and its flip; the returned
         *  Runnable explains it again (a switch flipped on the top screen) */
        Runnable explain(View row, String icon, String title, String text, Switch sw) {
            Runnable[] say = new Runnable[1];
            say[0] = () -> {
                BottomScreen.Explain e = new BottomScreen.Explain();
                e.key = row;
                e.icon = icon;
                e.title = title;
                e.place = where;
                e.text = text;
                if (sw != null) {
                    e.on = sw.isChecked();
                    e.flip = () -> { if (sw.isEnabled()) { sw.toggle(); say[0].run(); } };
                }
                List<String[]> keys = new ArrayList<>();
                if (row.isEnabled()) keys.add(new String[] {"A", sw != null ? (sw.isChecked() ? "Turn off" : "Turn on") : "Open"});
                keys.add(new String[] {"B", "Back"});
                e.keys = keys;
                BottomScreen.explain(a, e);
            };
            row.setOnFocusChangeListener((v, has) -> { if (has) say[0].run(); });
            row.setOnTouchListener((v, ev) -> { if (ev.getActionMasked() == MotionEvent.ACTION_UP) row.post(say[0]); return false; });
            return () -> { if (row.isFocused()) say[0].run(); };
        }
    }
}

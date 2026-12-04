package dev.peanuts.online;

import android.app.Activity;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import dev.peanuts.app.R;
import dev.peanuts.local.LocalPage;
import dev.peanuts.ui.Feel;
import dev.peanuts.ui.Icons;
import dev.peanuts.ui.PUi;

/**
 * Consent for online rooms (SPEC 3.5, boards A4 on a phone and A5 on the AYN Thor): a full-window page (LocalPage: two panes on a wide landscape screen)
 * with the intro, WHO SEES WHAT, A Turn on online rooms, B Not now and the footnote. Asked once per device and only through Turn on: Not now, B and Back
 * change nothing, and until Turn on every room is This Wi-Fi only (OnlinePrefs.access). It opens only from a press of the player's: the game page's tile and
 * area, Settings › Console › Online, and the quick menu's Play online too ({@link #open}). Never a pop-up at a game start.
 */
public final class ConsentPage {
    private ConsentPage() {}

    /** Each WHO SEES WHAT row's icon, in OnlineText.SEES' order: the room server, the players, the game's data */
    private static final String[] ICONS = {"server", "users", "lock"};

    /**
     * Opens the page over the activity (the launcher or the game's quick menu). after runs on the main thread once Turn on stored the consent, never after Not
     * now or Back; with consent already given it runs at once and no page opens
     */
    public static void open(Activity a, Runnable after) {
        if (OnlinePrefs.consent(a)) { if (after != null) after.run(); return; }
        LocalPage p = new LocalPage(a, OnlineText.CONSENT_TITLE, OnlineText.CONSENT_SUB, true);
        PUi.add(p.main, PUi.body(a, OnlineText.CONSENT_INTRO), 4);
        PUi.add(p.main, LocalPage.label(a, OnlineText.WHO_SEES), 22);
        for (int i = 0; i < OnlineText.SEES.length; i++) PUi.add(p.main, sees(a, ICONS[i], OnlineText.SEES[i][0], OnlineText.SEES[i][1]), i == 0 ? 10 : 8);
        TextView foot = PUi.small(a, OnlineText.CONSENT_FOOT);
        PUi.add(p.side, foot, p.wide ? 0 : 16);
        View on = p.button(p.keys, "A", OnlineText.TURN_ON, PUi.Kind.PRIMARY, Feel.heavy(v -> {
            OnlinePrefs.setConsent(a, true);
            p.close();
            if (after != null) after.run();
        }));
        p.button(p.keys, "B", OnlineText.NOT_NOW, PUi.Kind.TONAL, Feel.button(v -> p.close()));
        show(p, on);
    }

    /**
     * Shows a page with its first focus on first, also when its window opens in touch mode (seen on the AYN Thor: nothing had the focus, and the first D-pad
     * press went to the first view, Back): first is the window's default focus, which the first press out of touch mode takes
     */
    static void show(LocalPage p, View first) {
        if (first != null) first.setFocusedByDefault(true);
        p.show(first);
    }

    /** A WHO SEES WHAT row: its icon, who or what in bold, and what they see; one sentence for TalkBack */
    private static LinearLayout sees(Activity a, String icon, String who, String what) {
        LinearLayout r = PUi.row(a);
        r.setGravity(Gravity.TOP);
        r.setPadding(PUi.dp(a, 14), PUi.dp(a, 14), PUi.dp(a, 14), PUi.dp(a, 14));
        r.setBackground(PUi.round(PUi.col(a, R.color.pn_tint), PUi.dp(a, 18), 0, 0));
        TextView tile = PUi.text(a, "", 17, R.color.pn_text, 400);
        tile.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tile.setLayoutParams(new LinearLayout.LayoutParams(PUi.dp(a, 36), PUi.dp(a, 36)));
        tile.setBackground(PUi.round(PUi.col(a, R.color.pn_card), PUi.dp(a, 11), 0, 0));
        Icons.tile(tile, icon);
        r.addView(tile);
        LinearLayout words = LocalPage.column(a);
        words.setPadding(PUi.dp(a, 12), 0, 0, 0);
        words.addView(PUi.text(a, who, 15.5f, R.color.pn_text, 700));
        TextView t = PUi.text(a, what, 13.5f, R.color.pn_text_2, 400);
        t.setPadding(0, PUi.dp(a, 3), 0, 0);
        words.addView(t);
        r.addView(words, PUi.weight());
        r.setFocusable(true);   // a focus stop, so the D-pad scrolls the column to the rows under the fold (the Thor's top screen shows two of the three)
        r.setContentDescription(who + ". " + what);
        return r;
    }
}

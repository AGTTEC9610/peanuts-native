package dev.peanuts.online;

import android.app.Activity;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import dev.peanuts.app.R;
import dev.peanuts.local.LocalPage;
import dev.peanuts.ui.Feel;
import dev.peanuts.ui.PUi;

/**
 * Blocked players (SPEC 3.4, the area's IN ROOMS): the device's block list (OnlinePrefs.BLOCKED, up to BlockList.MAX) on a full-window page (LocalPage),
 * newest first, each player a row with the initial, the name and Unblock. A row is one focus stop and one sentence ("Kai, blocked. Unblock"); A or a tap
 * unblocks at once and the row goes. A room the game runs now reads the list again on its own (online-ingame pushes it to the node).
 */
public final class BlockedPage {
    private BlockedPage() {}

    /** Opens the list; changed runs on the main thread after each Unblock (the area's count) */
    public static void open(Activity a, Runnable changed) {
        LocalPage p = new LocalPage(a, OnlineText.BLOCKED, null, false);
        Map<String, String> m = BlockList.parse(OnlinePrefs.blocked(a));
        List<String> ids = new ArrayList<>(m.keySet());
        java.util.Collections.reverse(ids);   // the one blocked last first
        LinearLayout list = PUi.add(p.main, PUi.listCard(a), 4);
        TextView none = PUi.add(p.main, PUi.small(a, OnlineText.BLOCKED_NONE), 4);
        none.setPadding(PUi.dp(a, 4), 0, PUi.dp(a, 4), 0);
        TextView note = PUi.add(p.main, PUi.small(a, OnlineText.BLOCKED_NOTE), 12);
        note.setPadding(PUi.dp(a, 4), 0, PUi.dp(a, 4), 0);
        Runnable shown = () -> {
            boolean any = list.getChildCount() > 0;
            list.setVisibility(any ? View.VISIBLE : View.GONE);
            none.setVisibility(any ? View.GONE : View.VISIBLE);
            note.setVisibility(any ? View.VISIBLE : View.GONE);
        };
        View back = p.backButton(p.keys);
        for (String id : ids) {
            String name = m.get(id) == null || m.get(id).isEmpty() ? OnlineText.UNNAMED : m.get(id);
            LinearLayout[] row = new LinearLayout[1];
            row[0] = row(a, name, v -> {
                OnlinePrefs.unblock(a, id);
                int at = list.indexOfChild(row[0]);
                list.removeView(row[0]);
                shown.run();
                View next = list.getChildAt(Math.min(at, list.getChildCount() - 1));   // the focus stays in the list for the next one
                if (next != null) next.requestFocus(); else back.requestFocus();   // the last one: Back
                if (changed != null) changed.run();
            });
            list.addView(row[0]);
        }
        shown.run();
        ConsentPage.show(p, list.getChildCount() > 0 ? list.getChildAt(0) : back);
    }

    /** One blocked player: the initial on the tint, the name (cut short with an ellipsis), Unblock at the end; the whole row unblocks */
    private static LinearLayout row(Activity a, String name, View.OnClickListener unblock) {
        LinearLayout r = PUi.row(a);
        r.setMinimumHeight(PUi.dp(a, 60));
        r.setPadding(PUi.dp(a, 10), PUi.dp(a, 8), PUi.dp(a, 12), PUi.dp(a, 8));
        r.setBackground(PUi.ripple(a, PUi.round(android.graphics.Color.TRANSPARENT, PUi.dp(a, 14), 0, 0)));
        r.setFocusable(true);
        r.setClickable(true);
        r.setOnClickListener(Feel.row(unblock));
        r.setContentDescription(OnlineText.blockedSentence(name));
        r.addView(initial(a, name), new LinearLayout.LayoutParams(PUi.dp(a, 40), PUi.dp(a, 40)));
        TextView n = PUi.text(a, name, 16, R.color.pn_text, 600);
        n.setSingleLine(true);
        n.setEllipsize(TextUtils.TruncateAt.END);
        n.setPadding(PUi.dp(a, 14), 0, PUi.dp(a, 8), 0);
        r.addView(n, PUi.weight());
        TextView u = PUi.chip(a, OnlineText.UNBLOCK);
        u.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        r.addView(u, PUi.wrap());
        return r;
    }

    /** A player's initial in a round tile, as the Players tab's rows show it */
    static TextView initial(Activity a, String name) {
        String s = name == null || name.trim().isEmpty() ? "?" : new String(Character.toChars(name.trim().codePointAt(0))).toUpperCase(java.util.Locale.ROOT);
        TextView t = PUi.text(a, s, 16, R.color.pn_text, 700);
        t.setGravity(Gravity.CENTER);
        t.setIncludeFontPadding(false);
        t.setBackground(PUi.round(PUi.col(a, R.color.pn_tint), PUi.dp(a, 20), 0, 0));
        t.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return t;
    }
}

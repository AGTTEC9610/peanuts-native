package dev.peanuts.online;

import android.content.Context;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

import dev.peanuts.app.R;
import dev.peanuts.ui.Feel;
import dev.peanuts.ui.Icons;
import dev.peanuts.ui.PUi;

/**
 * Who can join's three option cards (SPEC 3.1, board P5): This Wi-Fi only, Friends with the code, Everyone, each with its icon, its line and a round check on
 * the chosen one, and the note under them. One view for the game page's Who can join page (RoomsArea) and the quick menu's Players tab (online-ingame:
 * {@link #view}). A card is one focus stop, read by TalkBack as one radio button (its title and its line, checked or not); A or a tap chooses it at once.
 */
public final class WhoCards {
    private WhoCards() {}

    /** Each option's icon, in Who's order */
    private static final String[] ICONS = {"wifi", "lock", "globe"};

    /**
     * The cards and the note in a column. pick runs on the main thread with the option chosen (only when it changed); the check moves at once. The chosen
     * card carries the tag {@link #CHOSEN}, for the first focus: {@code col.findViewWithTag(WhoCards.CHOSEN)}
     */
    public static LinearLayout view(Context c, OnlineText.Who chosen, Consumer<OnlineText.Who> pick) {
        LinearLayout col = new LinearLayout(c);
        col.setOrientation(LinearLayout.VERTICAL);
        LinearLayout[] cards = new LinearLayout[OnlineText.Who.values().length];
        OnlineText.Who[] now = {chosen == null ? OnlineText.Who.FRIENDS : chosen};
        for (OnlineText.Who w : OnlineText.Who.values()) {
            LinearLayout card = card(c, w);
            cards[w.ordinal()] = card;
            card.setOnClickListener(Feel.row(v -> {
                if (now[0] == w) return;
                now[0] = w;
                for (OnlineText.Who x : OnlineText.Who.values()) look(cards[x.ordinal()], x, x == w);
                if (pick != null) pick.accept(w);
            }));
            PUi.add(col, card, w.ordinal() == 0 ? 0 : 8);
        }
        for (OnlineText.Who x : OnlineText.Who.values()) look(cards[x.ordinal()], x, x == now[0]);
        TextView note = PUi.small(c, OnlineText.WHO_NOTE);
        note.setPadding(PUi.dp(c, 4), 0, PUi.dp(c, 4), 0);
        PUi.add(col, note, 12);
        return col;
    }

    /** The tag of the chosen card */
    public static final Object CHOSEN = new Object();

    private static LinearLayout card(Context c, OnlineText.Who w) {
        LinearLayout r = PUi.row(c);
        r.setGravity(Gravity.TOP);
        r.setPadding(PUi.dp(c, 14), PUi.dp(c, 12), PUi.dp(c, 14), PUi.dp(c, 12));
        r.setMinimumHeight(PUi.dp(c, 64));
        r.setFocusable(true);
        r.setClickable(true);
        r.setAccessibilityDelegate(RADIO);
        TextView tile = PUi.text(c, "", 17, R.color.pn_text, 400);
        tile.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        tile.setLayoutParams(new LinearLayout.LayoutParams(PUi.dp(c, 36), PUi.dp(c, 36)));
        tile.setBackground(PUi.round(PUi.col(c, R.color.pn_card), PUi.dp(c, 11), 0, 0));
        Icons.tile(tile, ICONS[w.ordinal()]);
        r.addView(tile);
        LinearLayout words = new LinearLayout(c);
        words.setOrientation(LinearLayout.VERTICAL);
        words.setPadding(PUi.dp(c, 12), 0, PUi.dp(c, 10), 0);
        words.addView(PUi.text(c, w.title, 15.5f, R.color.pn_text, 700));
        TextView line = PUi.text(c, w.line, 13, R.color.pn_text_2, 400);
        line.setPadding(0, PUi.dp(c, 2), 0, 0);
        words.addView(line);
        r.addView(words, PUi.weight());
        ImageView check = new ImageView(c);
        check.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(PUi.dp(c, 24), PUi.dp(c, 24));
        cp.topMargin = PUi.dp(c, 6);
        r.addView(check, cp);
        return r;
    }

    /** A card chosen or not: the banana edge and the filled check, or the tint and an empty ring; its sentence says which */
    private static void look(LinearLayout r, OnlineText.Who w, boolean on) {
        Context c = r.getContext();
        r.setTag(on ? CHOSEN : null);
        r.setBackground(PUi.ripple(c, on ? PUi.round(PUi.col(c, R.color.pn_tint), PUi.dp(c, 14), PUi.col(c, R.color.pn_primary), PUi.dp(c, 2))
                : PUi.round(PUi.col(c, R.color.pn_tint), PUi.dp(c, 14), 0, 0)));
        ImageView check = (ImageView) r.getChildAt(2);
        int p = PUi.dp(c, 4);
        check.setPadding(p, p, p, p);
        check.setImageDrawable(on ? Icons.get(c, "check", Icons.Ink.ON_BANANA) : null);
        check.setBackground(on ? PUi.round(PUi.col(c, R.color.pn_primary), PUi.dp(c, 12), 0, 0)
                : PUi.round(Color.TRANSPARENT, PUi.dp(c, 12), PUi.col(c, R.color.pn_text_2), PUi.dp(c, 2)));
        r.setContentDescription(w.title + ". " + w.line);
    }

    /** TalkBack reads a card as a radio button, checked or not (its card's tag says which) */
    private static final View.AccessibilityDelegate RADIO = new View.AccessibilityDelegate() {
        @Override public void onInitializeAccessibilityNodeInfo(View host, android.view.accessibility.AccessibilityNodeInfo info) {
            super.onInitializeAccessibilityNodeInfo(host, info);
            info.setClassName(android.widget.RadioButton.class.getName());
            info.setCheckable(true);
            info.setChecked(host.getTag() == CHOSEN);
        }
    };
}

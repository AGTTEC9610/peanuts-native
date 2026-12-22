package dev.peanuts.overlay;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.SeekBar;
import android.widget.TextView;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * the overlay's preset, style, position, size and bottom-stats choices under Overlay.rows, drawn as the picture's rows are (segmented choices, a size slider). A preset ticks the item switches that Overlay.rows already put
 * in the same box (found by their text), so upstream's own listeners write the preferences and the sheet shows it.
 */
public final class HudSettings {
    private HudSettings() {}

    /** Mirrors Overlay.ITEMS (key, label); a test compares them */
    static final String[][] LABELS = {
            {"fps", "Frame rate and frame time"},
            {"throttle", "Throttle dot (green / yellow / red)"},
            {"gpu", "GPU load, clock and time a frame"},
            {"cpu", "CPU clock caps"},
            {"battery", "Battery temperature and level"},
            {"soc", "SoC temperature (hottest CPU / GPU zone)"},
            {"graph", "Frame time graph and 1% low"},
            {"driver", "GPU driver"},
            {"tag", "Build tag"},
            {"memory", "Memory: the game's and the phone's"},
            {"power", "Power draw (W)"},
    };
    private static final String MASTER = "Show the overlay over the game";

    /** The preset the row names before the player picked one: every item is on until then (Prefs.overlayItem and Hud.item default to true), which is Full */
    static final String DEFAULT_PRESET = "full";
    static final String[] MINIMAL = {"fps", "graph"};
    static final String[] NORMAL = {"fps", "graph", "throttle", "soc", "battery", "driver", "tag", "power"};

    /**
     * The table's rows for each preset, for testing and reviews: Minimal the frame rate and its graph (a clean recording), Normal adds how smooth it is (1% low,
     * the frame time) and how long the phone lasts (temperature, power, battery), Full adds why (GPU, the CPU clock cap) and the memory and driver. "low" and
     * "frame" have no switch of their own. The table has no throttle dot, as the pill: the CPU clock row and the temperature tell it
     */
    static final String[] TABLE_MINIMAL = {"fps", "graph"};
    static final String[] TABLE_NORMAL = {"fps", "graph", "low", "frame", "soc", "power", "battery"};
    static final String[] TABLE_FULL = {"fps", "graph", "low", "frame", "gpu", "cpu", "soc", "power", "battery", "memory", "driver"};

    /** The table's rows for a preset (null: "custom", the item switches) */
    static Set<String> tableItems(String preset) {
        switch (preset) {
            case "minimal": return new HashSet<>(Arrays.asList(TABLE_MINIMAL));
            case "normal": return new HashSet<>(Arrays.asList(TABLE_NORMAL));
            case "full": return new HashSet<>(Arrays.asList(TABLE_FULL));
            default: return null;
        }
    }

    /**
     * The pill's items for each preset: one line, so GPU, CPU, the driver and the game's memory stay in the table (Hud.pill). Normal is what players ask about
     * (the frame rate and the temperature); the graph, "low" (1%L, no switch of its own), the battery, the power draw and RAM are Full's. The pill has no throttle dot (a capped
     * clock is not heat): its temperature turns orange at 70 °C and red when hot, and the table and the bottom stats page keep the clock caps
     */
    static final String[] PILL_MINIMAL = {"fps"};
    static final String[] PILL_NORMAL = {"fps", "soc"};
    static final String[] PILL_FULL = {"fps", "graph", "low", "soc", "battery", "power", "memory"};

    /** The pill's items for a preset (null: "custom", the item switches) */
    static Set<String> pillItems(String preset) {
        switch (preset) {
            case "minimal": return new HashSet<>(Arrays.asList(PILL_MINIMAL));
            case "normal": return new HashSet<>(Arrays.asList(PILL_NORMAL));
            case "full": return new HashSet<>(Arrays.asList(PILL_FULL));
            default: return null;
        }
    }

    /** The items a preset turns on (null: "custom", change nothing; every item for "full") */
    static Set<String> items(String preset) {
        switch (preset) {
            case "minimal": return new HashSet<>(Arrays.asList(MINIMAL));
            case "normal": return new HashSet<>(Arrays.asList(NORMAL));
            case "full": { Set<String> all = new HashSet<>(); for (String[] l : LABELS) all.add(l[0]); return all; }
            default: return null;
        }
    }

    // ---- The in-game menu's rows (dev.peanuts.app.SidePanel): the overlay as one slider, and its look

    /** The slider's places: the overlay off, a preset, or the player's own lines */
    public static final String[] LEVELS = {"Off", "Minimal", "Normal", "Full", "Custom"};
    private static final String[] PRESETS = {"minimal", "normal", "full", "custom"};
    public static final int CUSTOM = 4;

    public static int level(Context c) {
        SharedPreferences p = prefs(c);
        return p.getBoolean("overlay", true) ? 1 + Math.max(0, Arrays.asList(PRESETS).indexOf(Hud.preset(p))) : 0;
    }

    /** Off keeps the preset; a preset turns its lines on and the others off, Custom keeps them as they are */
    public static void level(Context c, int i) {
        SharedPreferences p = prefs(c);
        SharedPreferences.Editor e = p.edit().putBoolean("overlay", i > 0);
        if (i > 0) {
            String preset = PRESETS[i - 1];
            e.putString(Hud.PRESET, preset);
            Set<String> on = items(preset);
            boolean pill = "pill".equals(Hud.style(p));
            if (on != null) for (String[] l : LABELS) {
                if (pill && "tag".equals(l[0]) && !"full".equals(preset)) e.remove("overlay_tag");   // as tagBox: unset is off under the pill and stays on for the table
                else e.putBoolean("overlay_" + l[0], on.contains(l[0]));
            }
            if (on != null) for (String k : PARENT.keySet()) e.remove("overlay_" + k);   // Custom starts from the preset
        }
        e.commit();
    }

    /** The lines with a switch of their own only in Custom, and the older switch each follows until the player sets it (Hud.item) */
    static final java.util.Map<String, String> PARENT = java.util.Map.of("low", "graph", "frame", "fps", "fg", "fps", "gamemem", "memory", "ram", "memory");

    /** Whether a preset's lines hold k: the generator comes with its frame rate, both memory lines with "memory"; 1% low and the frame time it names itself */
    static boolean in(Set<String> on, String k) { return on.contains(k) || on.contains("fg".equals(k) ? "fps" : "gamemem".equals(k) || "ram".equals(k) ? "memory" : k); }

    /** Every line each style can show, in its order: key, name, icon (pi_<name>) */
    private static final String[][] PILL_LINES = {{"fps", "Frame rate", "gauge"}, {"graph", "Frame time graph", "pie"}, {"low", "1% low", "aim"}, {"soc", "Temperature", "temp"}, {"battery", "Battery", "battery"},
            {"power", "Power", "usb"}, {"ram", "Memory in use", "memory"}, {"tag", "Build tag", "info"}};
    private static final String[][] TABLE_LINES = {{"fps", "Frame rate", "gauge"}, {"graph", "Frame time graph", "pie"}, {"fg", "Frame generation", "frame-gen"}, {"low", "1% low", "aim"}, {"frame", "Frame time", "timing"},
            {"gpu", "GPU load and clock", "gpu"}, {"cpu", "CPU clock", "cpu"}, {"soc", "Temperature", "temp"}, {"power", "Power", "usb"}, {"battery", "Battery", "battery"}, {"gamemem", "Memory of the game", "game"},
            {"ram", "Memory in use", "memory"}, {"driver", "GPU driver", "driver"}, {"tag", "Build tag", "info"}};
    private static final String[][] CLASSIC_LINES = {{"throttle", "Heat dot", "temp"}, {"fps", "Frame rate and frame time", "gauge"}, {"gpu", "GPU load and clock", "gpu"}, {"cpu", "CPU clocks", "cpu"},
            {"soc", "Temperature", "temp"}, {"battery", "Battery", "battery"}, {"power", "Power, beside the battery", "usb"}, {"memory", "Memory", "memory"}, {"tag", "Build tag", "info"}};

    /** The lines Custom chooses from in the style that is on */
    public static String[][] lines(Context c) { int s = style(c); return s == 0 ? PILL_LINES : s == 1 ? TABLE_LINES : CLASSIC_LINES; }
    /** How many are on, "9 of 14" */
    public static String count(Context c) { int on = 0; for (String[] l : lines(c)) if (line(c, l[0])) on++; return on + " of " + lines(c).length; }
    public static boolean line(Context c, String key) { return "tag".equals(key) ? Hud.tagOn(c) : Hud.item(c, key); }
    public static void line(Context c, String key, boolean on) { prefs(c).edit().putBoolean("overlay_" + key, on).commit(); }

    public static final String[] STYLES = {"pill", "table", "classic"}, STYLE_NAMES = {"Pill", "Table", "Classic"};
    public static int style(Context c) { return Math.max(0, Arrays.asList(STYLES).indexOf(Hud.style(prefs(c)))); }
    public static void style(Context c, int i) { prefs(c).edit().putString(Hud.STYLE, STYLES[i]).commit(); }
    /** The place: 0..5, the top row's left, centre and right, then the bottom row's */
    private static final String[] SPOTS = {"tl", "tc", "tr", "bl", "bc", "br"};
    public static final String[] SPOT_NAMES = {"Top left", "Top centre", "Top right", "Bottom left", "Bottom centre", "Bottom right"};
    public static int spot(Context c) { return Math.max(0, Arrays.asList(SPOTS).indexOf(Hud.corner(prefs(c)))); }
    public static void spot(Context c, int i) { prefs(c).edit().putString(Hud.CORNER, SPOTS[i]).commit(); }
    public static int sizeStep(Context c) { int v = prefs(c).getInt(Hud.SCALE, 100), at = 1; for (int i = 0; i < SIZES.length; i++) if (SIZES[i] == v) at = i; return at; }
    public static void sizeStep(Context c, int i) { prefs(c).edit().putInt(Hud.SCALE, SIZES[i]).commit(); }
    public static String[] sizeNames() { String[] n = new String[SIZES.length]; for (int i = 0; i < n.length; i++) n[i] = SIZES[i] + " %"; return n; }
    /** Hidden while the bottom screen shows the stats page */
    public static boolean hidesForStats(Context c) { return prefs(c).getBoolean(Hud.HIDE_FOR_STATS, true); }
    public static void hidesForStats(Context c, boolean on) { prefs(c).edit().putBoolean(Hud.HIDE_FOR_STATS, on).commit(); }

    @SuppressWarnings("deprecation")
    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences(Hud.PREFS, Context.MODE_MULTI_PROCESS); }

    public static void rows(Context c, LinearLayout box) {
        SharedPreferences p = prefs(c);
        final Runnable[] sync = new Runnable[1];
        // the item switches Overlay.rows put after the master switch move under Preset, where Custom shows them
        java.util.List<View> itemBoxes = new java.util.ArrayList<>();
        for (int i = 0; i < box.getChildCount(); i++) {
            View v = box.getChildAt(i);
            if (v instanceof CheckBox && !String.valueOf(((CheckBox) v).getText()).startsWith(MASTER)) itemBoxes.add(v);
        }
        for (View v : itemBoxes) box.removeView(v);
        // Style before Preset: a preset's items depend on the style (pillItems)
        choice(c, box, "Style", new String[] {"Pill", "Table", "Classic"}, new String[] {"pill", "table", "classic"}, () -> Hud.style(p),
                v -> { p.edit().putString(Hud.STYLE, v).apply(); syncTag(c, p, box); sync[0].run(); }, ID + 10);   // syncTag may flip Build tag: recount
        choice(c, box, "Preset", new String[] {"Minimal", "Normal", "Full", "Custom"}, new String[] {"minimal", "normal", "full", "custom"}, () -> Hud.preset(p),
                v -> { p.edit().putString(Hud.PRESET, v).apply(); apply(p, box, v, "pill".equals(Hud.style(p))); sync[0].run(); }, ID);
        // Custom: one "Items  9 of 10" row; a tap opens the item switches under it (closed on each panel build)
        TextView[] count = new TextView[1];
        boolean[] open = {false};
        View itemsRow = itemsRow(c, box, count, () -> { open[0] = !open[0]; sync[0].run(); });
        for (View v : itemBoxes) { box.addView(v); v.setOnClickListener(x -> sync[0].run()); }
        // Position: the corner code is its row (t / b) and its column (l / c / r), two short tracks like the picture's Top / Centre / Bottom
        choice(c, box, "Position", new String[] {"Top", "Bottom"}, new String[] {"t", "b"}, () -> Hud.corner(p).substring(0, 1),
                v -> p.edit().putString(Hud.CORNER, v + Hud.corner(p).charAt(1)).apply(), ID + 20);
        choice(c, box, null, new String[] {"Left", "Centre", "Right"}, new String[] {"l", "c", "r"}, () -> Hud.corner(p).substring(1),
                v -> p.edit().putString(Hud.CORNER, Hud.corner(p).charAt(0) + v).apply(), ID + 30);
        size(c, box, p);
        choice(c, box, "With bottom stats", new String[] {"Hide", "Show"}, new String[] {"hide", "show"}, () -> p.getBoolean(Hud.HIDE_FOR_STATS, true) ? "hide" : "show",
                v -> p.edit().putBoolean(Hud.HIDE_FOR_STATS, v.equals("hide")).apply(), ID + 40);
        // the item switches stay in the box (their listeners write the preferences) but are shown only for Custom
        // and the throttle dot only under classic, as the pill and the table have no dot (Hud.pill, Hud.table)
        sync[0] = () -> {
            boolean custom = "custom".equals(Hud.preset(p)), noDot = !"classic".equals(Hud.style(p));
            int on = 0, shown = 0;
            for (View v : itemBoxes) {
                String text = String.valueOf(((CheckBox) v).getText());
                boolean dot = noDot && LABELS[1][1].equals(text);
                v.setVisibility(custom && open[0] && !dot ? View.VISIBLE : View.GONE);
                if (!dot) { shown++; if (((CheckBox) v).isChecked()) on++; }
            }
            itemsRow.setVisibility(custom ? View.VISIBLE : View.GONE);
            count[0].setText(on + " of " + shown + (open[0] ? " \u25BE" : " \u25B8"));
        };
        sync[0].run();
        syncTag(c, p, box);
    }

    /** The overlay's sizes, a slider like the picture's Size: its label "Size 125 %" reads as name and value in the side panel (PanelPolish.valued) */
    static final int[] SIZES = {75, 100, 125, 150, 200};

    private static void size(Context c, LinearLayout box, SharedPreferences p) {
        TextView label = new TextView(c);
        SeekBar bar = new SeekBar(c);
        bar.setMax(SIZES.length - 1);
        int cur = p.getInt(Hud.SCALE, 100), at = 1;
        for (int i = 0; i < SIZES.length; i++) if (SIZES[i] == cur) at = i;
        bar.setProgress(at);
        label.setText("Size " + SIZES[at] + " %");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int v, boolean user) { label.setText("Size " + SIZES[v] + " %"); p.edit().putInt(Hud.SCALE, SIZES[v]).apply(); }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        box.addView(label);
        box.addView(bar);
    }

    /** The Build tag box shows what the game does (Hud.tagOn): unset, it is off under the pill though Overlay.rows ticked it from Prefs.overlayItem's default */
    private static void syncTag(Context c, SharedPreferences p, LinearLayout box) {
        for (int i = 0; i < box.getChildCount(); i++) {
            View v = box.getChildAt(i);
            if (v instanceof CheckBox && "Build tag".equals(String.valueOf(((CheckBox) v).getText()))) tagBox(p, (CheckBox) v, Hud.tagOn(c), "pill".equals(Hud.style(p)));
        }
    }

    /** #538 landing: sets the Build tag box without making the pill's hidden tag the table's too. The box's listener writes overlay_tag; a false written
     *  only because the pill hides the tag is taken back (unset reads off under the pill and on under the table and classic), so a player who tries the pill and
     *  goes back keeps the tag. A player's own tap still writes what they chose. */
    private static void tagBox(SharedPreferences p, CheckBox b, boolean on, boolean pill) {
        if (b.isChecked() != on) b.setChecked(on);
        if (pill && !on) p.edit().remove("overlay_tag").commit();
    }

    private interface Pick { void on(String value); }
    private interface Cur { String get(); }

    /** The Custom items row: "Items" at the left in the master switch's colour and size, the count in the panel's accent at the right; count[0] gets the value view */
    private static View itemsRow(Context c, LinearLayout box, TextView[] count, Runnable tap) {
        float dp = c.getResources().getDisplayMetrics().density;
        int textColor = 0xFFFFFFFF;
        float textPx = 14 * dp;
        for (int i = 0; i < box.getChildCount(); i++) {
            View v = box.getChildAt(i);
            if (v instanceof CheckBox && String.valueOf(((CheckBox) v).getText()).startsWith(MASTER)) { textColor = ((CheckBox) v).getCurrentTextColor(); textPx = ((CheckBox) v).getTextSize(); break; }
        }
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setClickable(true);
        row.setFocusable(true);
        int pv = Math.round(10 * dp), ph = Math.round(24 * dp);
        row.setPadding(ph, pv, 0, pv);   // indented as the item switches under it
        TextView name = new TextView(c), val = new TextView(c);
        for (TextView t : new TextView[] {name, val}) { t.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, textPx); t.setSingleLine(true); }
        name.setTextColor(textColor);
        name.setText("Items");
        val.setTextColor(0xFFFFD54F);   // the panel's accent (SidePanel.FOCUS)
        row.addView(name, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(val, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        row.setOnClickListener(v -> tap.run());
        count[0] = val;
        box.addView(row, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    /** The radio buttons' ids: fixed (the sheet is built again on each open; generateViewId would climb into other rows' ids) */
    private static final int ID = 7600;

    /**
     * A label (none when null) and a horizontal radio group, one button a choice, like the picture's Fit / Stretch: the side panel draws it as a segmented
     * track (PanelPolish.segmented, up to 4 choices)
     */
    private static void choice(Context c, LinearLayout box, String title, String[] names, String[] values, Cur cur, Pick pick, int id) {
        if (title != null) {
            TextView t = new TextView(c);
            t.setText(title);
            box.addView(t);
        }
        RadioGroup g = new RadioGroup(c);
        g.setOrientation(RadioGroup.HORIZONTAL);
        int at = Math.max(0, Arrays.asList(values).indexOf(cur.get()));
        for (int i = 0; i < names.length; i++) {
            RadioButton b = new RadioButton(c);
            b.setId(id + i);
            b.setText(names[i]);
            g.addView(b);
        }
        g.check(id + at);
        g.setOnCheckedChangeListener((gr, checked) -> { int i = checked - id; if (i >= 0 && i < values.length) pick.on(values[i]); });
        box.addView(g);
    }

    /** Sets the master switch on and each item's switch in the box to the preset (the boxes' own listeners write the preferences) */
    private static void apply(SharedPreferences p, LinearLayout box, String preset, boolean pill) {
        Set<String> on = items(preset);
        if (on == null) return;
        for (int i = 0; i < box.getChildCount(); i++) {
            View v = box.getChildAt(i);
            if (!(v instanceof CheckBox)) continue;
            CheckBox b = (CheckBox) v;
            String text = String.valueOf(b.getText());
            if (text.startsWith(MASTER)) { b.setChecked(true); continue; }
            // under the pill, only Full turns the build tag on (Hud.tagOn: off by default there)
            for (String[] l : LABELS) if (l[1].equals(text)) {
                boolean want = on.contains(l[0]) && !(pill && "tag".equals(l[0]) && !"full".equals(preset));
                if ("tag".equals(l[0])) tagBox(p, b, want, pill); else b.setChecked(want);
            }
        }
    }
}

package dev.peanuts.app;

import android.app.Activity;
import android.content.Context;
import android.text.InputType;
import android.util.Log;
import android.widget.ArrayAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.Spinner;
import android.widget.Toast;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;

/**
 * Send report (BuildConfig.NX_SITE_LINK): the sheet that writes one report about a game into the outbox (SiteOutbox) for SiteUpload to send. Opened from
 * the in-game session card (the game's process), Settings › Help › Send log, the "Game stopped" notice and a failed build's notification. It asks the
 * rating, what went wrong, when, how often and since when, and notes; the log is attached (always for Playable and Won't start, which the site requires),
 * after LogDigest.redact and an e-mail, IP and serial pass, its last 64 MB at most, gzipped. "What is sent" shows that text. Nothing leaves the phone
 * here: the sender does that, and only for a linked user.
 */
public final class SiteSend {
    private SiteSend() {}

    /** What a report starts from; the entry point fills what it knows */
    public static final class Draft {
        public String uid, titleId, game, gameVersion, kind, when, head, logName;
        public File log;
        public Double fps;
        public int rating = 2;   // 1 Won't start, 2 Playable, 3 Perfect: where the choice starts
    }

    // The site's lists (peanuts-web src/lib/options.ts): the site refuses any other text. shortcut: copied by hand, until the site serves them
    static final String[] RATINGS = {"Won't start", "Playable", "Perfect"};
    static final String[] KINDS = {"The game closes or crashes", "The game freezes (the picture stops; say whether sound goes on)", "Black or blank screen",
            "Objects, characters, water or sky are black, missing or invisible", "Flicker, glow, particles or effects look wrong", "Text, menus or videos look wrong",
            "It runs slowly, stutters or the frame rate drops", "The game runs too fast or too slow (its speed, not the frame rate)",
            "The device gets hot, or the app says it is too hot", "Sound (crackling, missing, out of sync)", "Controls, gyro or touch",
            "Saves (not saved, lost, or will not load)", "The companion on the second screen", "The game will not build", "Something else (say what in the notes)"};
    static final String[] WHENS = {"When the game starts, before its title screen", "In the game's menus", "While playing", "After playing for a while (minutes or hours)",
            "After coming back to the game (from Home, or closing and opening the lid)", "While building", "Other (say when in the notes)"};
    static final String[] OFTENS = {"Every time", "Sometimes", "Once so far"};
    static final String[] REGRESSIONS = {"It never worked, or this is the first try", "It worked in an older app version (say which in the notes)",
            "It worked before a game update", "It worked before I changed a setting, the driver or a mod", "I don't know"};
    static final long LOG_MAX = 64L << 20, PREVIEW = 64L << 10;

    /** Whether Send report shows for this user: the build has it and the user is linked */
    public static boolean can(Context c, String uid) { return SiteLink.linked(c, uid); }

    /** The user a launcher entry point sends for (SiteLink.uidFor) */
    public static String uidFor(Context c, String titleId) { return SiteLink.uidFor(c, titleId); }

    /** The newest run log of a game (LogProvider), for the entry points outside this package */
    public static File newestLog(Context c, String titleId) { return LogProvider.newest(c, titleId); }

    public static void sheet(Activity a, Draft d) {
        if (!can(a, d.uid) || d.titleId == null) return;
        dev.peanuts.ui.Sheet.Body box = new dev.peanuts.ui.Sheet.Body(a);
        box.note("To peanuts-native.dev, as " + SiteLink.rowText(a, d.uid).replaceFirst("^Linked as ", "") + ". About " + (d.game == null ? d.titleId : d.game) + ".");
        int[] rating = {Math.max(1, Math.min(3, d.rating))};
        CheckBox attach = new CheckBox(a);
        attach.setText("Attach the log");
        Runnable lock = () -> {
            boolean need = rating[0] == 1 || rating[0] == 2;   // the site needs the log for these
            if (need) attach.setChecked(true);
            attach.setEnabled(!need && (d.log != null || d.head != null));
        };
        box.group(dev.peanuts.ui.Sheet.heading(a, "How does it run?"));
        box.under(dev.peanuts.ui.Sheet.tabs(a, RATINGS, rating[0] - 1, i -> { rating[0] = i + 1; lock.run(); }));
        Spinner kind = choice(a, box, "What is wrong", KINDS, d.kind), when = choice(a, box, "When", WHENS, d.when),
                often = choice(a, box, "How often", OFTENS, null), regression = choice(a, box, "Did it work before?", REGRESSIONS, null);
        EditText notes = new EditText(a);
        notes.setHint("Notes: what you did, what you saw");
        notes.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        notes.setMinLines(2);
        box.group(notes);
        attach.setChecked(d.log != null || d.head != null);
        box.group(attach);
        lock.run();
        box.under(Ui.button(a, "What is sent", Ui.Kind.QUIET, v -> preview(a, d)));
        android.app.AlertDialog dlg = Ui.sheet(a, "Send report", box).setPositiveButton("Send", null).setNegativeButton("Cancel", null).show();
        dlg.getButton(android.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (rating[0] < 3 && d.log == null && d.head == null) { dev.peanuts.ui.Toasts.makeText(a, "Playable and Won't start reports need a log, and this game has none yet.", Toast.LENGTH_LONG).show(); return; }
            String note = notes.getText().toString();
            boolean withLog = attach.isChecked() && (d.log != null || d.head != null);
            String[] picked = {pick(kind, KINDS), pick(when, WHENS), pick(often, OFTENS), pick(regression, REGRESSIONS)};
            dlg.dismiss();
            Context app = a.getApplicationContext();
            new Thread(() -> {
                String said;
                try {
                    List<String> dropped = queue(app, d, rating[0], picked, note, withLog);
                    said = dropped.isEmpty() ? "The report goes to peanuts-native.dev as soon as the phone is online."
                            : "The report goes as soon as the phone is online. An older report that was still waiting was dropped (three wait at most).";
                } catch (IOException | JSONException e) {
                    Log.w(SiteLink.TAG, "send report: " + e.getClass().getSimpleName());
                    said = "The report could not be saved on the phone. Check the free space and try again.";
                }
                String s = said;
                a.runOnUiThread(() -> dev.peanuts.ui.Toasts.makeText(app, s, Toast.LENGTH_LONG).show());
            }, "site-send").start();
        });
    }

    private static Spinner choice(Activity a, dev.peanuts.ui.Sheet.Body box, String label, String[] items, String preset) {
        String[] all = new String[items.length + 1];
        all[0] = "Not set";
        System.arraycopy(items, 0, all, 1, items.length);
        Spinner s = new Spinner(a);
        ArrayAdapter<String> ad = new ArrayAdapter<>(a, android.R.layout.simple_spinner_item, all);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        s.setAdapter(ad);
        if (preset != null) s.setSelection(Math.max(0, java.util.Arrays.asList(all).indexOf(preset)));
        box.group(dev.peanuts.ui.Sheet.heading(a, label));
        box.under(s);
        return s;
    }

    private static String pick(Spinner s, String[] items) { int i = s.getSelectedItemPosition(); return i <= 0 ? null : items[i - 1]; }

    /** Writes the job (and the log's copy) into the outbox and wakes the sender; the older jobs dropped to make room */
    static List<String> queue(Context c, Draft d, int rating, String[] picked, String notes, boolean withLog) throws IOException, JSONException {
        String app = BuildConfig.VERSION_NAME;
        JSONObject report = new JSONObject(SiteRules.json(SiteRules.report(d.titleId.toUpperCase(java.util.Locale.ROOT), app, rating, null, d.gameVersion, d.fps,
                picked[0], picked[1], picked[2], picked[3], notes, null, UUID.randomUUID().toString())));
        JSONObject job = new JSONObject().put("uid", d.uid).put("game", d.game == null ? d.titleId : d.game).put("log_name", d.logName == null ? "run.log" : d.logName)
                .put("tries", 0).put("after", 0).put("report", report);
        SiteOutbox box = new SiteOutbox(SiteUpload.outbox(c));
        List<String> dropped = box.put(SiteOutbox.newId(System.currentTimeMillis()), job.toString(), withLog ? o -> {
            GZIPOutputStream gz = new GZIPOutputStream(o);
            Writer w = new OutputStreamWriter(gz, StandardCharsets.UTF_8);
            redacted(d, LOG_MAX, w);
            w.flush();
            gz.finish();
        } : null);
        SiteUpload.kick(c);
        return dropped;
    }

    /** The log as it is sent: the head text, then the log's last max bytes (from a whole line), each line redacted */
    static void redacted(Draft d, long max, Writer w) throws IOException {
        if (d.head != null) for (String l : d.head.split("\n", -1)) w.write(SiteRules.scrub(LogDigest.redact(l, Integer.MAX_VALUE)) + "\n");
        if (d.log == null || !d.log.isFile()) return;
        try (FileInputStream in = new FileInputStream(d.log)) {
            long skip = Math.max(0, d.log.length() - max);
            if (in.skip(skip) != skip) throw new IOException("short log");
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), 1 << 16);
            if (skip > 0) r.readLine();   // a cut line
            for (String l; (l = r.readLine()) != null; ) w.write(SiteRules.scrub(LogDigest.redact(l, Integer.MAX_VALUE)) + "\n");
        }
    }

    /** What is sent: the report's log text after the privacy passes (its last part when it is long) */
    private static void preview(Activity a, Draft d) {
        new Thread(() -> {
            java.io.StringWriter w = new java.io.StringWriter();
            String text;
            try { redacted(d, PREVIEW, w); text = w.toString(); } catch (IOException e) { text = "The log could not be read."; }
            long size = d.log == null ? 0 : d.log.length();
            String head = "Sent: the game, its version, this app's version, your answers and notes, this phone's model, chip, GPU, driver, Android version and RAM, "
                    + (size > PREVIEW ? "and the log (" + dev.peanuts.build.BuildLogBundle.size(Math.min(size, LOG_MAX)) + "; its end is shown here), each line as below:\n\n" : "and the log, as below:\n\n");
            String t = head + (text.isEmpty() ? "(no log)" : text);
            a.runOnUiThread(() -> { if (!a.isFinishing()) new dev.peanuts.ui.Sheet(a).setTitle("What is sent").setMessage(t).setPositiveButton("OK", null).show(); });
        }, "site-preview").start();
    }
}

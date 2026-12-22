package dev.peanuts.ingame;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;

/** How the game runs now, over Performance's rows: the frame rate, the last frames' times as a line, the power and the heat. Reads only while it is in sight */
public final class LiveCard extends LinearLayout {
    private static final long EVERY_MS = 250;
    private final TextView fps, right;
    private final Line line;
    private final Runnable tick = this::tick;
    private int shown = -1;
    private boolean visible;

    public LiveCard(Context c) {
        super(c);
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(Look.dp(c, 14), Look.dp(c, 10), Look.dp(c, 14), Look.dp(c, 10));
        LinearLayout left = new LinearLayout(c);
        left.setOrientation(VERTICAL);
        fps = Pop.text(c, "-", 32, Look.YELLOW);
        fps.setTypeface(Typeface.DEFAULT_BOLD);
        fps.setIncludeFontPadding(false);
        fps.setFontFeatureSettings("tnum");
        fps.setMinWidth(Look.dp(c, 62));
        left.addView(fps);
        left.addView(Pop.text(c, "fps now", 12, Look.QUIET));
        addView(left);
        line = new Line(c);
        LayoutParams ll = new LayoutParams(0, Look.dp(c, 40), 1);
        ll.leftMargin = ll.rightMargin = Look.dp(c, 12);
        addView(line, ll);
        right = Pop.text(c, "", 14, Look.TEXT);
        right.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        right.setGravity(Gravity.END);
        right.setLineSpacing(Look.dp(c, 4), 1);
        right.setFontFeatureSettings("tnum");
        addView(right, new LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    @Override public void onVisibilityAggregated(boolean isVisible) {
        super.onVisibilityAggregated(isVisible);
        visible = isVisible;
        removeCallbacks(tick);
        if (isVisible) post(tick);
    }

    private void tick() {
        removeCallbacks(tick);
        if (!visible) return;
        float f = Session.fps(), w = Session.watts();
        int goal = Float.isNaN(f) ? -1 : Math.round(f);
        if (goal < 0) fps.setText("-");
        else {   // a large change counts there, a small one is just the new number
            int d = goal - shown;
            shown = shown < 0 || Math.abs(d) < 3 || !Bars.moves(getContext()) ? goal : shown + Math.round(d * 0.6f);
            fps.setText(String.valueOf(shown));
        }
        int soc = Session.soc();
        String power = Session.charging() ? "Charging" : Float.isNaN(w) ? "" : String.format(Locale.ROOT, "%.1f W", w), heat = soc == dev.peanuts.overlay.SocTemp.NONE ? "" : soc + " °C";
        right.setText(power.isEmpty() ? heat : heat.isEmpty() ? power : power + "\n" + heat);
        right.setTextColor(soc != dev.peanuts.overlay.SocTemp.NONE && soc >= dev.peanuts.overlay.SocTemp.HOT ? Look.BAD : Look.TEXT);
        line.read();
        postDelayed(tick, EVERY_MS);
    }

    /** The newest frames' times, the newest at the right; it fades out to the left */
    private static final class Line extends View {
        private final float[] ms = new float[240];
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG), fade = new Paint();
        private final Path path = new Path();
        private int n;

        Line(Context c) {
            super(c);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(Look.dp(c, 1.6f));
            p.setStrokeJoin(Paint.Join.ROUND);
            p.setColor(Look.YELLOW);
            fade.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void read() {
            try { n = dev.peanuts.Bridge.frameTimes(ms); } catch (UnsatisfiedLinkError e) { n = 0; }
            invalidate();
        }

        @Override protected void onSizeChanged(int w, int h, int ow, int oh) { fade.setShader(new LinearGradient(0, 0, w * 0.3f, 0, 0x00000000, 0xFF000000, Shader.TileMode.CLAMP)); }

        @Override protected void onDraw(Canvas c) {
            int w = getWidth(), h = getHeight(), k = Math.min(n, 120);
            if (k < 2) return;
            float hi = 0, sum = 0;
            for (int i = n - k; i < n; i++) { hi = Math.max(hi, ms[i]); sum += ms[i]; }
            hi = Math.max(hi, 2 * sum / k);   // even frames lie in the middle, a long one goes up
            path.reset();
            float pad = p.getStrokeWidth();
            for (int i = 0; i < k; i++) {
                float x = (float) w * i / (k - 1), y = h - pad - (h - 2 * pad) * ms[n - k + i] / hi;
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            int s = c.saveLayer(0, 0, w, h, null);
            c.drawPath(path, p);
            c.drawRect(0, 0, w, h, fade);
            c.restoreToCount(s);
        }
    }
}

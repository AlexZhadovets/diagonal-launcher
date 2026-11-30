package com.diagonal.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

/**
 * Start-up animation instead of a "loading" text: the four coloured strokes of the logo draw
 * themselves one after another, the wordmark slides in, then everything fades into the desktop
 * once the apps are loaded.
 */
final class SplashView extends View {

    // The logo's strokes in its 108×108 viewport (same as res/drawable/ic_launcher.xml).
    private static final float[][] STROKES = {
            {22, 58, 50, 26}, {30, 74, 70, 30}, {44, 82, 82, 40}, {62, 84, 86, 58}};
    private static final int[] COLORS = {0xFFFF5A5F, 0xFFFFC83D, 0xFF3DDC84, 0xFF4FA3FF};
    private static final long MAX_MS = 3500;
    private final long minMs;   // full intro on first run; later cold starts leave as soon as apps are in

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint word = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final DecelerateInterpolator ease = new DecelerateInterpolator(1.6f);
    private final long start = SystemClock.uptimeMillis();
    private boolean ready, leaving;
    private Runnable onDone;

    SplashView(Context c, boolean firstRun) {
        super(c);
        minMs = firstRun ? 1050 : 300;
        float dp = getResources().getDisplayMetrics().density;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        word.setColor(0xFFFFFFFF);
        word.setTextAlign(Paint.Align.CENTER);
        word.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        word.setTextSize(30 * dp);
        word.setLetterSpacing(0.06f);
        setBackgroundColor(0xFF101014);
        postDelayed(this::maybeLeave, MAX_MS);   // never stay forever
    }

    void setOnDone(Runnable r) { onDone = r; }

    /** The apps are loaded: leave as soon as the intro has played. */
    void ready() {
        ready = true;
        long left = minMs - (SystemClock.uptimeMillis() - start);
        if (left > 0) postDelayed(this::maybeLeave, left); else maybeLeave();
    }

    private void maybeLeave() {
        if (leaving) return;
        leaving = true;
        animate().alpha(0f).scaleX(1.08f).scaleY(1.08f).setDuration(380)
                .withEndAction(() -> {
                    if (getParent() instanceof ViewGroup) ((ViewGroup) getParent()).removeView(this);
                    if (onDone != null) onDone.run();
                }).start();
    }

    @Override public boolean onTouchEvent(MotionEvent e) { return true; }   // nothing underneath yet

    @Override
    protected void onDraw(Canvas canvas) {
        long t = SystemClock.uptimeMillis() - start;
        float w = getWidth(), h = getHeight();
        float size = Math.min(w, h) * 0.46f, k = size / 108f;
        float ox = (w - size) / 2f, oy = h * 0.42f - size / 2f;
        stroke.setStrokeWidth(9 * k);
        boolean animating = false;
        for (int i = 0; i < STROKES.length; i++) {
            float f = (t - i * 110L) / 380f;
            if (f <= 0f) { animating = true; continue; }
            if (f < 1f) animating = true;
            f = ease.getInterpolation(Math.min(1f, f));
            float[] s = STROKES[i];
            float x0 = ox + s[0] * k, y0 = oy + s[1] * k;
            float x1 = x0 + (s[2] - s[0]) * k * f, y1 = y0 + (s[3] - s[1]) * k * f;
            stroke.setColor(COLORS[i]);
            canvas.drawLine(x0, y0, x1, y1, stroke);
        }
        float wf = (t - 520) / 330f;
        if (wf < 1f) animating = true;
        if (wf > 0f) {
            wf = ease.getInterpolation(Math.min(1f, wf));
            word.setAlpha(Math.round(255 * wf));
            canvas.drawText("diagonal", w / 2f, oy + size + 46 * getResources().getDisplayMetrics().density
                    + (1f - wf) * 18 * getResources().getDisplayMetrics().density, word);
        }
        if (animating) postInvalidateOnAnimation();
    }
}

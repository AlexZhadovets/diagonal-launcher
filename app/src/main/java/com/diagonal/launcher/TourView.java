package com.diagonal.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.MotionEvent;
import android.view.View;

/**
 * First-run tour: one gesture per page, shown by a "finger" that performs it in a loop over
 * the dimmed desktop. Tap to go on; the last page closes the tour.
 */
final class TourView extends View {

    private static final int SCROLL = 0, LEFT = 1, RIGHT = 2, FROM_ICON = 3, HOLD = 4;
    private static final int[] KIND = {SCROLL, LEFT, RIGHT, FROM_ICON, HOLD};
    private static final int[] TITLES = {R.string.tour_scroll_t, R.string.tour_left_t, R.string.tour_right_t,
            R.string.tour_icon_t, R.string.tour_hold_t};
    private static final int[] TEXTS = {R.string.tour_scroll, R.string.tour_left, R.string.tour_right,
            R.string.tour_icon, R.string.tour_hold};
    private static final long LOOP = 1900;

    private final float dp;
    private final Paint dim = new Paint();
    private final Paint finger = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint trail = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint chip = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint title = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint body = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint button = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF();
    private int page;
    private long pageStart = SystemClock.uptimeMillis();
    private Runnable onDone;
    private boolean finishing;

    TourView(Context c) {
        super(c);
        dp = getResources().getDisplayMetrics().density;
        dim.setColor(0xD9000000);
        finger.setColor(0xFFFFFFFF);
        trail.setStyle(Paint.Style.STROKE);
        trail.setStrokeCap(Paint.Cap.ROUND);
        trail.setStrokeWidth(10 * dp);
        trail.setColor(0x66FFFFFF);
        title.setColor(0xFFFFFFFF);
        title.setTextSize(28 * dp);
        title.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        body.setColor(0xCCFFFFFF);
        body.setTextSize(16 * dp);
        button.setColor(0xFF101014);
        button.setTextSize(16 * dp);
        button.setFakeBoldText(true);
        button.setTextAlign(Paint.Align.CENTER);
        chip.setColor(0xFFFFFFFF);
        setAlpha(0f);
        animate().alpha(1f).setDuration(250).start();
    }

    void setOnDone(Runnable r) { onDone = r; }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_UP) {
            if (page < KIND.length - 1) { page++; pageStart = SystemClock.uptimeMillis(); invalidate(); }
            else if (!finishing) {   // extra taps during the fade must not finish twice
                finishing = true;
                animate().alpha(0f).setDuration(220).withEndAction(() -> {
                    Runnable r = onDone;
                    onDone = null;
                    if (r != null) r.run();
                }).start();
            }
        }
        return true;   // the desktop underneath stays untouched during the tour
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float w = getWidth(), h = getHeight();
        canvas.drawRect(0, 0, w, h, dim);
        float pad = 28 * dp;

        // text
        float y = h * 0.14f;
        boolean land = w > h;   // tablets / landscape: up/down opens the panels, left/right scrolls
        int titleRes = TITLES[page], textRes = TEXTS[page];
        if (land && KIND[page] == LEFT) { titleRes = R.string.tour_down_t; }
        if (land && KIND[page] == RIGHT) { titleRes = R.string.tour_up_t; }
        if (land && KIND[page] == SCROLL) { textRes = R.string.tour_scroll_land; }
        String tt = getContext().getString(titleRes);
        StaticLayout tl = StaticLayout.Builder.obtain(tt, 0, tt.length(), title, (int) (w - 2 * pad)).build();
        canvas.save(); canvas.translate(pad, y); tl.draw(canvas); canvas.restore();
        y += tl.getHeight() + 10 * dp;
        String bt = getContext().getString(textRes);
        StaticLayout bl = StaticLayout.Builder.obtain(bt, 0, bt.length(), body, (int) (w - 2 * pad))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).build();
        canvas.save(); canvas.translate(pad, y); bl.draw(canvas); canvas.restore();

        // the gesture
        long t = (SystemClock.uptimeMillis() - pageStart) % LOOP;
        float f = Math.min(1f, t / 1100f);
        f = 1f - (1f - f) * (1f - f);                 // ease out
        float alpha = t < 1100 ? 1f : Math.max(0f, 1f - (t - 1100) / 400f);
        float cx = w / 2f, cy = h * 0.56f, ax, ay, bx, by;
        switch (KIND[page]) {
            case SCROLL: if (land) { ax = cx + 160 * dp; ay = cy; bx = cx - 160 * dp; by = cy; }
                         else { ax = cx; ay = cy + 120 * dp; bx = cx; by = cy - 120 * dp; } break;
            case LEFT: if (land) { ax = cx; ay = cy - h * 0.18f; bx = cx; by = cy + h * 0.18f; }
                       else { ax = cx + w * 0.3f; ay = cy; bx = cx - w * 0.3f; by = cy; } break;
            case RIGHT: if (land) { ax = cx; ay = cy + h * 0.18f; bx = cx; by = cy - h * 0.18f; }
                        else { ax = cx - w * 0.3f; ay = cy; bx = cx + w * 0.3f; by = cy; } break;
            case FROM_ICON: ax = cx - 90 * dp; ay = cy + 90 * dp; bx = cx + 90 * dp; by = cy - 90 * dp; break;
            default: ax = bx = cx; ay = by = cy; break;
        }
        if (KIND[page] == FROM_ICON) {   // double tap: two quick pulses on an app icon
            float s = 22 * dp;
            chip.setAlpha(140);
            tmp.set(cx - s, cy - s, cx + s, cy + s);
            canvas.save(); canvas.rotate(-45f, cx, cy); canvas.drawRoundRect(tmp, 10 * dp, 10 * dp, chip); canvas.restore();
            boolean down = (t < 160) || (t > 330 && t < 490);
            finger.setAlpha(235);
            canvas.drawCircle(cx + 14 * dp, cy + 14 * dp, down ? 15 * dp : 18 * dp, finger);
            if (t > 490 && t < 1100) {
                float g = (t - 490) / 610f;
                trail.setAlpha(Math.round(140 * (1f - g)));
                canvas.drawCircle(cx, cy, 30 * dp + 40 * dp * g, trail);
            }
        } else if (false) {
            float s = 22 * dp;
            chip.setAlpha(140);
            tmp.set(ax - s, ay - s, ax + s, ay + s);
            canvas.save();
            canvas.rotate(-45f, ax, ay);
            canvas.drawRoundRect(tmp, 10 * dp, 10 * dp, chip);
            canvas.restore();
        }
        float px = ax + (bx - ax) * f, py = ay + (by - ay) * f;
        if (KIND[page] == FROM_ICON) {
            // drawn above
        } else if (KIND[page] == HOLD) {
            float ring = 26 * dp + 26 * dp * f;
            trail.setAlpha(Math.round(120 * (1f - f)));
            canvas.drawCircle(cx, cy, ring, trail);
        } else {
            trail.setAlpha(Math.round(110 * alpha));
            canvas.drawLine(ax, ay, px, py, trail);
        }
        if (KIND[page] != FROM_ICON) {
            finger.setAlpha(Math.round(235 * alpha));
            canvas.drawCircle(px, py, 18 * dp, finger);
        }

        // page dots + button
        float by2 = h - 120 * dp;
        for (int i = 0; i < KIND.length; i++) {
            dot.setColor(i == page ? 0xFFFFFFFF : 0x55FFFFFF);
            canvas.drawCircle(w / 2f + (i - (KIND.length - 1) / 2f) * 16 * dp, by2, 4 * dp, dot);
        }
        String label = getContext().getString(page < KIND.length - 1 ? R.string.tour_next : R.string.tour_go);
        float bw = button.measureText(label) + 48 * dp, bh = 48 * dp, top = by2 + 22 * dp;
        chip.setAlpha(255);
        tmp.set(w / 2f - bw / 2f, top, w / 2f + bw / 2f, top + bh);
        canvas.drawRoundRect(tmp, bh / 2f, bh / 2f, chip);
        canvas.drawText(label, w / 2f, top + bh / 2f - (button.ascent() + button.descent()) / 2f, button);

        postInvalidateOnAnimation();   // only while the tour is on screen
    }
}

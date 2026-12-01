package com.diagonal.launcher;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.DecelerateInterpolator;

import java.util.ArrayList;
import java.util.List;

/**
 * Quick settings in a black triangle growing out of the top-right corner
 * (every point with (width − x) + y ≤ legs).
 *
 * Small (level 1): the first 4 tiles plus 2 apps in the free corners of the triangle.
 * Big (level 2): all tiles in a compact 4×4 block, then notifications: the newest 3
 * with text, the rest as round icons flowing down into the corner.
 * Long-press a tile, then tap another one to swap them (the first 4 are the small set).
 */
public class QuickPanel extends View {

    public interface Listener {
        void onTile(Tile tile);
        void onTilesReordered(List<Tile> tiles);
        void onApp(AppEntry app);
        void onAppLongPress(int slot);
        void onNotification(Row row);
        void onClearNotifications();
    }

    /** One notification in the big triangle. */
    public static final class Row {
        String title, text, key;
        int color, ink;
        android.graphics.Bitmap icon;
        android.graphics.ColorFilter filter;
        android.app.PendingIntent intent;
        boolean autoCancel;
        final RectF box = new RectF();
        boolean shown;
    }

    public static final class Tile {
        final int id;
        final int icon;
        String label;
        boolean active;
        /** Big rounded tile in the header row (Internet, Bluetooth), with a second line. */
        boolean wide;
        String sub;

        Tile(int id, int icon, String label) {
            this.id = id;
            this.icon = icon;
            this.label = label;
        }
    }

    public static final int LEVEL1_TILES = 6;   // the small triangle: 6 regular tiles
    public static final int LEVEL1_APPS = 2;    // kept for API compatibility; apps are no longer shown
    private static final int TEXT_ROWS = 3;

    private final List<Tile> tiles = new ArrayList<>();      // regular round tiles (the grid)
    private final List<Tile> wide = new ArrayList<>();       // big tiles in the header row
    private final RectF[] wideBox = {new RectF(), new RectF()};
    private float headerH;
    private final List<AppEntry> apps = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private final RectF clearBox = new RectF();
    private boolean clearShown;
    private String clearLabel = "Clear all";
    private final List<float[]> cells = new ArrayList<>(); // cx, cy, d, |row-col|
    private final float dp;
    private final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edge = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint circle = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ring = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint rowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint label = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint rowTitle = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint rowText = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmp = new RectF();
    private final Path tri = new Path();
    private final GestureDetector gestures;
    private Listener listener;

    private float legs;          // current size of the triangle
    private int level;           // 0 closed, 1 small, 2 big
    private float radius, cell, topInset;
    private float insetLeft, insetRight;   // system bars / cutouts at the sides (landscape)
    private final float rowH, rowGap, rowRadius, bubble, bubbleGap;
    private int swapFrom = -1;   // tile waiting for its swap partner
    private ValueAnimator anim;

    public QuickPanel(Context context) {
        super(context);
        dp = getResources().getDisplayMetrics().density;
        rowH = 62 * dp;
        rowGap = 10 * dp;
        rowRadius = 18 * dp;
        bubble = 42 * dp;
        bubbleGap = 10 * dp;
        bg.setColor(0xF7000000);
        edge.setColor(0x33FFFFFF);
        edge.setStrokeWidth(1.5f * dp);
        ring.setStyle(Paint.Style.STROKE);
        ring.setStrokeWidth(3 * dp);
        ring.setColor(0xFFFFFFFF);
        label.setColor(0xDDFFFFFF);
        label.setTextSize(10 * dp);
        label.setTextAlign(Paint.Align.CENTER);
        rowTitle.setTextSize(15 * dp);
        rowTitle.setTypeface(android.graphics.Typeface.create("sans-serif-black", android.graphics.Typeface.BOLD));
        rowText.setTextSize(13 * dp);
        gestures = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onSingleTapUp(MotionEvent e) { tap(e.getX(), e.getY()); return true; }
            @Override public void onLongPress(MotionEvent e) { longPress(e.getX(), e.getY()); }
        });
        gestures.setOnDoubleTapListener(null);   // quick taps on tiles must each count
        setVisibility(INVISIBLE);   // laid out from the start, so the first swipe already has a size
    }

    public void setListener(Listener l) { listener = l; }

    public void setTiles(List<Tile> list) {
        tiles.clear(); wide.clear();
        for (Tile t : list) (t.wide && wide.size() < 2 ? wide : tiles).add(t);
        layoutCells();
        invalidate();
    }

    private List<Tile> allTiles() { List<Tile> l = new ArrayList<>(wide); l.addAll(tiles); return l; }

    public void setApps(List<AppEntry> list) { apps.clear(); apps.addAll(list); invalidate(); }

    public void setNotifications(List<Row> list, String clearText) {
        rows.clear();
        rows.addAll(list);
        clearLabel = clearText;
        if (level == 2) {
            float target = bigLegs();
            if (anim != null && anim.isRunning()) anim.setFloatValues(legs, target);
            else if (Math.abs(target - legs) > 1f) animateTo(target);
        }
        invalidate();
    }

    public void setTopInset(float px) { topInset = px; layoutCells(); invalidate(); }

    /** Side system insets: the triangle's corner is drawn up to the screen edge, content stays clear of the right bar. */
    public void setSideInsets(float left, float right) {
        if (left == insetLeft && right == insetRight) return;
        insetLeft = left; insetRight = right;
        layoutCells();
        invalidate();
    }

    /** Right edge of the usable area (the triangle's apex for content and hit tests). */
    float edgeR() { return getWidth() - insetRight; }

    public int level() { return level; }

    public float legs() { return legs; }

    /** Where the tile block ends (the notification list starts below it). */
    public float tilesEnd() { return tilesBottom(); }

    private boolean hasNotifications;
    private int fullHeight;   // height without the keyboard, so typing a reply doesn't shrink the triangle
    private Runnable onShapeChange;

    public void setOnShapeChange(Runnable r) { onShapeChange = r; }

    public void setHasNotifications(boolean has) {
        if (has == hasNotifications) return;
        hasNotifications = has;
        if (level == 2) animateTo(bigLegs());
    }

    public boolean contains(float x, float y) { return level > 0 && (edgeR() - x) + y <= legs; }

    public void setLevel(int newLevel) {
        level = Math.max(0, Math.min(2, newLevel));
        swapFrom = -1;
        if (level == 0) removeCallbacks(headTick);
        if (getWidth() == 0) { final int l = level; post(() -> setLevel(l)); return; }
        float target = level == 0 ? 0f : level == 1 ? smallLegs() : bigLegs();
        if (level > 0) setVisibility(VISIBLE);
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(legs, target);
        anim.setDuration(level == 2 ? 320 : 260);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> { legs = (float) a.getAnimatedValue(); invalidate(); if (onShapeChange != null) onShapeChange.run(); });
        anim.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (level == 0) setVisibility(INVISIBLE);
            }
        });
        anim.start();
    }

    /** Resize without resetting a tile swap in progress. */
    private void animateTo(float target) {
        if (anim != null) anim.cancel();
        anim = ValueAnimator.ofFloat(legs, target);
        anim.setDuration(220);
        anim.setInterpolator(new DecelerateInterpolator());
        anim.addUpdateListener(a -> { legs = (float) a.getAnimatedValue(); invalidate(); if (onShapeChange != null) onShapeChange.run(); });
        anim.start();
    }

    @Override
    protected void onSizeChanged(int w, int h, int ow, int oh) {
        super.onSizeChanged(w, h, ow, oh);
        if (w != ow) fullHeight = h; else fullHeight = Math.max(fullHeight, h);
        layoutCells();
    }

    /** A 4×4 block of cells in the corner, nearest-to-the-corner first. */
    private void layoutCells() {
        int w = getWidth();
        if (w == 0) return;
        cells.clear();
        float r0 = w - insetRight;
        cell = Math.min(w / 5.4f, 74 * dp);   // compact tiles, like a phone shade
        int h = fullHeight > 0 ? fullHeight : getHeight();   // not shrunk by the keyboard
        if (h > 0) {
            // landscape: the tile block must leave room below for the notification list
            float byH = (h - topInset - 6 * dp - 10 * dp - 160 * dp) / (4 + 0.92f);
            cell = Math.max(40 * dp, Math.min(cell, byH));
        }
        radius = cell * 0.30f;
        float pad = 6 * dp;
        headerH = wide.isEmpty() ? 0f : cell * 0.92f;
        // header: big tiles two cells wide; the one nearest the corner first
        for (int i = 0; i < wide.size(); i++) {
            float right = r0 - pad - 4 * dp - i * 2 * cell;
            wideBox[i].set(right - 2 * cell + 8 * dp, topInset + pad, right, topInset + pad + headerH);
        }
        float gridTop = topInset + pad + (headerH > 0 ? headerH + 10 * dp : 0f);
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) {
                float cx = r0 - pad - cell * (col + 0.5f);
                float cy = gridTop + cell * (row + 0.5f) - 6 * dp;
                cells.add(new float[]{cx, cy, (r0 - cx) + cy, Math.abs(row - col), row + col});
            }
        }
        cells.sort((a, b) -> a[4] != b[4] ? Float.compare(a[4], b[4]) : Float.compare(a[3], b[3]));
        if (level > 0) {
            if (anim != null) anim.cancel();
            legs = level == 1 ? smallLegs() : bigLegs();
        }
    }

    private float legsFor(int count) {
        if (cells.isEmpty() || count == 0) return 0f;
        float[] c = cells.get(Math.min(count, cells.size()) - 1);
        return c[2] + cell * 0.75f + 16 * dp;
    }

    /** Small triangle: 4 tiles + 2 apps (the apps sit in the two cells next to tile 4). */
    private float smallLegs() {
        float l = legsFor(level1Grid());
        for (int i = 0; i < wide.size(); i++) l = Math.max(l, edgeR() - wideBox[i].left + wideBox[i].bottom + 12 * dp);
        return l;
    }

    private int level1Grid() { return Math.max(0, Math.min(LEVEL1_TILES - wide.size(), tiles.size())); }

    private float tilesBottom() {
        float bottom = topInset + headerH;
        for (int i = 0; i < tiles.size() && i < cells.size(); i++) {
            bottom = Math.max(bottom, cells.get(i)[1] + radius + 18 * dp);
        }
        return bottom;
    }

    /** Big triangle: tile block, then 3 text rows; the edge must pass below the last full-width row. */
    private float bigLegs() {
        float tilesOnly = legsFor(tiles.size());
        if (!hasNotifications) return tilesOnly;
        // like the Android shade: room for the list, the diagonal edge only cuts the far corner
        // landscape: don't let a very wide screen push the edge across everything
        return Math.max(tilesOnly, Math.min(getWidth(), fullHeight * 1.1f) + fullHeight * 0.66f);
    }

    // ---- touch ------------------------------------------------------------

    private int tileAt(float x, float y) {
        int visible = level == 2 ? tiles.size() : level1Grid();
        for (int i = 0; i < visible && i < cells.size(); i++) {
            float[] c = cells.get(i);
            if (c[2] + radius * 1.5f > legs) continue;      // not drawn (yet): can't be tapped
            if (hit(c, x, y)) return i;
        }
        return -1;
    }

    private int wideAt(float x, float y) {
        for (int i = 0; i < wide.size(); i++) if (wideBox[i].contains(x, y) && contains(x, y)) return i;
        return -1;
    }

    private int appAt(float x, float y) {
        if (true) return -1;   // apps are no longer shown in the small triangle
        for (int k = 0; k < LEVEL1_APPS && k < apps.size(); k++) {
            int ci = LEVEL1_TILES + k;
            if (ci < cells.size() && hit(cells.get(ci), x, y)) return k;
        }
        return -1;
    }

    private boolean hit(float[] c, float x, float y) {
        float dx = x - c[0], dy = y - c[1] - radius * 0.3f;
        return dx * dx + dy * dy <= (cell * 0.5f) * (cell * 0.5f);
    }

    private void tap(float x, float y) {
        if (listener == null) return;
        if (level == 2) {
            for (Row r : rows) {
                if (r.shown && r.box.contains(x, y)) { listener.onNotification(r); return; }
            }
            if (clearShown && clearBox.contains(x, y)) { listener.onClearNotifications(); return; }
        }
        int a = appAt(x, y);
        if (a >= 0) { listener.onApp(apps.get(a)); return; }
        int wi = wideAt(x, y);
        if (wi >= 0) {
            swapFrom = -1;
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            listener.onTile(wide.get(wi));
            invalidate();
            return;
        }
        int i = tileAt(x, y);
        if (i < 0) { swapFrom = -1; invalidate(); return; }
        if (swapFrom >= 0) {
            if (i != swapFrom) {
                Tile t = tiles.get(swapFrom);
                tiles.set(swapFrom, tiles.get(i));
                tiles.set(i, t);
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                listener.onTilesReordered(allTiles());
            }
            swapFrom = -1;
            invalidate();
            return;
        }
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        listener.onTile(tiles.get(i));
    }

    private void longPress(float x, float y) {
        if (listener == null) return;
        int a = appAt(x, y);
        if (a >= 0) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            listener.onAppLongPress(a);
            return;
        }
        int i = tileAt(x, y);
        if (i >= 0) {
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            swapFrom = i;      // next tap on another tile swaps them
            invalidate();
        }
    }

    // ---- drawing ----------------------------------------------------------

    private final TextPaint clockPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint datePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    /** Clock, date and battery in the free corner left of the tiles, like the phone's own shade. */
    private void drawHeader(Canvas canvas, int w) {
        float pad = 16 * dp;
        float right = w - cell * 4 - 10 * dp;
        float room = right - pad;
        if (room < 70 * dp) return;
        float top = topInset + 18 * dp;
        long minute = System.currentTimeMillis() / 60_000L;
        if (minute != headMinute || headTime == null) {      // text and battery: once a minute, not every frame
            headMinute = minute;
            java.util.Date now = new java.util.Date();
            headTime = android.text.format.DateFormat.getTimeFormat(getContext()).format(now);
            headDate = android.text.format.DateFormat.format("EEE, d MMM", now).toString();
            android.os.BatteryManager bm = getContext().getSystemService(android.os.BatteryManager.class);
            headPct = bm != null ? bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY) : -1;
        }
        String time = headTime, date = headDate;
        int pct = headPct;
        clockPaint.setColor(0xFFFFFFFF);
        if (clockPaint.getTypeface() == null)
            clockPaint.setTypeface(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL));
        clockPaint.setTextSize(48 * dp);
        float tw = clockPaint.measureText(time);
        if (tw > room) clockPaint.setTextSize(48 * dp * room / tw);
        datePaint.setColor(0xCCFFFFFF);
        datePaint.setTextSize(15 * dp);
        float y = top - clockPaint.ascent();
        if ((w - pad) + y > legs) return;               // the triangle hasn't reached here yet
        canvas.drawText(time, pad, y, clockPaint);
        y += 26 * dp;
        canvas.drawText(TextUtils.ellipsize(date, datePaint, room, TextUtils.TruncateAt.END).toString(), pad, y, datePaint);
        if (pct >= 0) { y += 22 * dp; canvas.drawText(pct + "%", pad, y, datePaint); }
        removeCallbacks(headTick);
        postDelayed(headTick, 60_000 - System.currentTimeMillis() % 60_000 + 200);
    }

    private long headMinute = -1;
    private String headTime, headDate;
    private int headPct = -1;
    private final Runnable headTick = () -> { if (level == 2) invalidate(); };

    @Override
    protected void onDraw(Canvas canvas) {
        if (legs <= 0) return;
        int w = getWidth();
        tri.reset();
        float ax = edgeR();                     // apex: content and the edge line respect the side inset
        tri.moveTo(w, 0);
        tri.lineTo(ax - legs, 0);
        tri.lineTo(ax, legs);
        tri.lineTo(w, legs);                    // fill under the right system bar too
        tri.close();
        canvas.drawPath(tri, bg);
        canvas.drawLine(ax - legs, 0, ax, legs, edge);
        int wr = Math.round(edgeR());
        if (level == 2) drawHeader(canvas, wr);
        for (int i = 0; i < wide.size(); i++) drawWide(canvas, wide.get(i), wideBox[i], wr);

        int visible = level == 1 ? level1Grid() : tiles.size();
        for (int i = 0; i < visible && i < cells.size(); i++) {
            float[] c = cells.get(i);
            if (c[2] + radius * 1.5f > legs) continue;          // not inside the triangle (yet)
            Tile t = tiles.get(i);
            circle.setColor(t.active ? 0xFFFFFFFF : 0xFF2A2A31);
            canvas.drawCircle(c[0], c[1], radius, circle);
            if (i == swapFrom) canvas.drawCircle(c[0], c[1], radius + 5 * dp, ring);
            iconPaint.setColor(t.active ? 0xFF111111 : 0xFFFFFFFF);
            Icons.draw(canvas, t.icon, c[0], c[1], radius * 1.1f, iconPaint);
            CharSequence l = TextUtils.ellipsize(t.label, label, cell - 4 * dp, TextUtils.TruncateAt.END);
            canvas.drawText(l, 0, l.length(), c[0], c[1] + radius + 12 * dp, label);
        }
        if (onShapeChange != null) onShapeChange.run();
    }

    private final TextPaint wideTitle = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint wideSub = new TextPaint(Paint.ANTI_ALIAS_FLAG);

    /** A big rounded tile: icon, name and what it is connected to (network / Bluetooth device). */
    private void drawWide(Canvas canvas, Tile t, RectF b, int w) {
        if ((w - b.left) + b.bottom > legs + 2 * dp) return;          // not inside the triangle (yet)
        float r = 22 * dp;
        circle.setColor(t.active ? 0xFFFFFFFF : 0xFF2A2A31);
        canvas.drawRoundRect(b, r, r, circle);
        int ink = t.active ? 0xFF111111 : 0xFFFFFFFF;
        float ic = Math.min(b.height() * 0.5f, 30 * dp);
        float icx = b.left + 12 * dp + ic / 2, cy = b.centerY();
        iconPaint.setColor(ink);
        Icons.draw(canvas, t.icon, icx, cy, ic * 0.85f, iconPaint);
        float tx = icx + ic / 2 + 8 * dp, avail = b.right - 10 * dp - tx;
        if (avail < 20 * dp) return;
        wideTitle.setColor(ink);
        wideTitle.setTextSize(13.5f * dp);
        wideTitle.setFakeBoldText(true);
        wideSub.setColor(t.active ? 0xCC111111 : 0xB3FFFFFF);
        wideSub.setTextSize(11.5f * dp);
        String sub = t.sub == null ? "" : t.sub;
        float gap = sub.isEmpty() ? 0f : 3 * dp;
        float th = -wideTitle.ascent(), sh = sub.isEmpty() ? 0f : -wideSub.ascent();
        float y0 = cy - (th + gap + sh) / 2f + th;
        CharSequence a = TextUtils.ellipsize(t.label, wideTitle, avail, TextUtils.TruncateAt.END);
        canvas.drawText(a, 0, a.length(), tx, y0, wideTitle);
        if (!sub.isEmpty()) {
            CharSequence s2 = TextUtils.ellipsize(sub, wideSub, avail, TextUtils.TruncateAt.END);
            canvas.drawText(s2, 0, s2.length(), tx, y0 + gap + sh, wideSub);
        }
    }

    /** Two apps in the free corners of the small triangle. */
    private void drawApps(Canvas canvas) {
        for (int k = 0; k < LEVEL1_APPS && k < apps.size(); k++) {
            int ci = LEVEL1_TILES + k;
            if (ci >= cells.size()) break;
            float[] c = cells.get(ci);
            if (c[2] + radius * 1.5f > legs) continue;
            AppEntry a = apps.get(k);
            circle.setColor(a.color);
            canvas.drawCircle(c[0], c[1], radius, circle);
            drawIcon(canvas, a.icon, a.iconFilter(), c[0], c[1], radius * 1.25f);
            CharSequence l = TextUtils.ellipsize(a.label, label, cell - 4 * dp, TextUtils.TruncateAt.END);
            canvas.drawText(l, 0, l.length(), c[0], c[1] + radius + 12 * dp, label);
        }
    }

    private void drawIcon(Canvas canvas, android.graphics.Bitmap icon, android.graphics.ColorFilter f,
                          float cx, float cy, float size) {
        if (icon == null) return;
        tmp.set(cx - size / 2, cy - size / 2, cx + size / 2, cy + size / 2);
        bmpPaint.setColorFilter(f);
        canvas.drawBitmap(icon, null, tmp, bmpPaint);
        bmpPaint.setColorFilter(null);
    }

    /**
     * Notifications follow the triangle's edge: each text row is as wide as the edge allows, so
     * they get narrower one by one; once a row would be too narrow, the rest become round icons
     * (the last icon is "clear all").
     */
    private void drawNotifications(Canvas canvas, int w) {
        float pad = 12 * dp;
        float y = tilesBottom() + 8 * dp;
        clearShown = false;
        for (Row r : rows) r.shown = false;
        if (rows.isEmpty()) return;

        int i = 0;
        while (i < rows.size()) {
            Row r = rows.get(i);
            float bottom = y + rowH;
            float width = Math.min(w - 2 * pad, legs - bottom - pad);
            if (width < 190 * dp) break;                     // too narrow for text: icons from here
            r.box.set(w - pad - width, y, w - pad, bottom);
            r.shown = true;
            rowPaint.setColor(r.color);
            canvas.drawRoundRect(r.box, rowRadius, rowRadius, rowPaint);
            float is = 34 * dp;
            float x = r.box.left + 14 * dp;
            drawIcon(canvas, r.icon, r.filter, x + is / 2, r.box.centerY(), is);
            x += is + 12 * dp;
            float avail = r.box.right - 16 * dp - x;
            rowTitle.setColor(r.ink);
            rowText.setColor(r.ink);
            rowText.setAlpha(200);
            CharSequence t1 = TextUtils.ellipsize(r.title, rowTitle, avail, TextUtils.TruncateAt.END);
            CharSequence t2 = TextUtils.ellipsize(r.text, rowText, avail, TextUtils.TruncateAt.END);
            canvas.drawText(t1, 0, t1.length(), x, r.box.top + 26 * dp, rowTitle);
            canvas.drawText(t2, 0, t2.length(), x, r.box.top + 46 * dp, rowText);
            y = bottom + rowGap;
            i++;
        }

        // remaining notifications + one "clear all" bubble, right-aligned rows shrinking into the corner
        List<RectF> spots = new ArrayList<>();
        int need = rows.size() - i + 1;
        while (spots.size() < need) {
            float bottom = y + bubble;
            if (bottom > getHeight() - pad) break;
            float width = Math.min(w - 2 * pad, legs - bottom - pad);
            int fit = (int) ((width + bubbleGap) / (bubble + bubbleGap));
            if (fit <= 0) break;
            float x = w - pad - bubble;
            for (int k = 0; k < fit && spots.size() < need; k++) {
                spots.add(new RectF(x, y, x + bubble, bottom));
                x -= bubble + bubbleGap;
            }
            y = bottom + bubbleGap;
        }
        if (spots.isEmpty()) return;
        int last = spots.size() - 1;                          // last spot is always "clear all"
        for (int k = 0; k < last && i < rows.size(); k++, i++) {
            Row r = rows.get(i);
            r.box.set(spots.get(k));
            r.shown = true;
            rowPaint.setColor(r.color);
            canvas.drawCircle(r.box.centerX(), r.box.centerY(), bubble / 2, rowPaint);
            drawIcon(canvas, r.icon, r.filter, r.box.centerX(), r.box.centerY(), bubble * 0.6f);
        }
        clearBox.set(spots.get(last));
        clearShown = true;
        rowPaint.setColor(0xFF2A2A31);
        canvas.drawCircle(clearBox.centerX(), clearBox.centerY(), bubble / 2, rowPaint);
        iconPaint.setColor(0xFFFFFFFF);
        iconPaint.setStyle(Paint.Style.STROKE);
        iconPaint.setStrokeWidth(2.5f * dp);
        iconPaint.setStrokeCap(Paint.Cap.ROUND);
        float c = bubble * 0.17f;
        canvas.drawLine(clearBox.centerX() - c, clearBox.centerY() - c, clearBox.centerX() + c, clearBox.centerY() + c, iconPaint);
        canvas.drawLine(clearBox.centerX() + c, clearBox.centerY() - c, clearBox.centerX() - c, clearBox.centerY() + c, iconPaint);
        iconPaint.setStyle(Paint.Style.FILL);
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(headTick);
        if (anim != null) anim.cancel();
        super.onDetachedFromWindow();
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        if (e.getActionMasked() == MotionEvent.ACTION_DOWN && !contains(e.getX(), e.getY())) return false;
        return gestures.onTouchEvent(e) || super.onTouchEvent(e);
    }
}

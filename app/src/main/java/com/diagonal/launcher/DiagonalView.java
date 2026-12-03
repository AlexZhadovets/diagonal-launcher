package com.diagonal.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.GestureDetector;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.OverScroller;

import java.util.ArrayList;
import java.util.List;

/**
 * Draws every app as a big square-ended diagonal stripe (bottom-left → top-right).
 * About {@link #VISIBLE} stripes fit on the screen.
 *
 * Layout of the list (top-left → bottom-right):
 *   [ by usage time, least used … most used ] [ 5 home apps ] [ alphabetical A … Z ]
 * The screen opens centred on the 5 home apps; swiping up reveals A–Z, swiping down
 * reveals the most-used apps.
 *
 * Coordinates: s = (x + y) / √2 runs across the stripes, t = (y − x) / √2 along a stripe.
 * canvas.rotate(45) turns them into local x (= s) and y (= t).
 */
public class DiagonalView extends View {

    public interface Listener {
        void onLaunch(AppEntry app, View source, Rect bounds);
        void onLongPress(AppEntry app);
        void onInfoClick();
        void onInfoLongPress();
        /** 0 previous, 1 play/pause, 2 next, 3 back to the player (from the paused mini cover), 4 alert dot. */
        void onMusicControl(int which);
        /** Swipe along the tablet: +1 next page (players, then notifications), −1 back. */
        void onTabletSwipe(int direction);
        /** Swipe down across the tablet on a notification page: dismiss it. */
        void onTabletDismiss();
        /** Swipe along the stripes: +1 towards the top-right, −1 towards the bottom-left. */
        void onCornerSwipe(int direction);
        /** Swipe along the stripe that started on an app's icon/label: its quick action. True if handled. */
        boolean onAppSwipe(AppEntry app);
        /** Tap on the ▶ / bars drawn on a player app's stripe. */
        void onStripePlayPause(AppEntry app);
    }

    public static final int VISIBLE = 5;

    private static final float INV_SQRT2 = 0.70710677f;
    private static final float SQRT2 = 1.4142135f;
    private static final int BG = 0xFF101014;

    private final List<AppEntry> items = new ArrayList<>();
    private float centerPos;
    private int favStart, favEnd; // [favStart, favEnd)

    private final float dp;
    private float spacing, band, iconSize, iconGap, capMargin;

    private final Paint bandPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dividerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint seamPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint edgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint flashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private float edgeWidth, sectionBaseline;
    // One white blink on a stripe after jumping to it from search.
    private String flashKey;
    private int flashIndex = -1;
    private long flashStart;
    private static final long FLASH_MS = 650;
    private static final int JUMP_MS = 450;
    private final Paint iconPaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint hintPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint sectionPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final RectF tmpRect = new RectF();
    private final RectF iconRect = new RectF();
    private final float[] tRange = new float[2];
    private float baselineOffset;
    private float textSizeUsed = -1f;

    private final OverScroller scroller;
    private final GestureDetector gestures;

    private Listener listener;
    private String emptyText = "";
    private String labelUsage = "", labelAlpha = "";
    private float scroll;
    private boolean hapticScroll = true;
    private int lastTickIdx = Integer.MIN_VALUE;

    public void setHapticScroll(boolean on) { hapticScroll = on; }
    private boolean pendingCenter = true;
    private boolean wasFlinging;
    private boolean flinging;        // a real user fling is running (not a programmatic jump)
    private boolean multiTouch;      // a second finger came down during this gesture
    private android.animation.ValueAnimator dismissAnim;
    private InfoContent dismissTarget;   // the tablet content the dismiss swipe started on
    private StaticLayout emptyLayout;
    private String emptyLayoutText;
    private int emptyLayoutWidth = -1;
    private boolean downOnTablet, downOnTabletAny;
    private AppEntry downIconApp;   // (unused) swipe-from-icon was replaced by a double tap
    private static final long DOUBLE_TAP_MS = 230;
    private Runnable pendingTap;     // a single tap waits this long for a second one
    private AppEntry pendingApp;

    /** Really along the stripe (±22°), not a plain left/right swipe that opens a panel. */
    private boolean strictAlong(MotionEvent e) {
        float tx = e.getX() - downX, ty = e.getY() - downY;
        return Math.abs(tx - ty) > Math.abs(tx + ty) * 2.4f;
    }
    private boolean tabletDismissable;
    private float dismissDrag;          // ≥ 0: how far the notification is pushed down

    public void setTabletDismissable(boolean on) { tabletDismissable = on; }
    private int pageCount = 1, pageIndex;
    private boolean pagerKnown;
    private long pagerPulseAt = -1;     // a new page arrived: the dots pulse once (PAGER_PULSE_MS)
    private int pagerPulseFrom;         // dots from this index on are the new ones
    private static final long PAGER_PULSE_MS = 750;

    /** Little dots on the tablet: which page (main / players / notifications) is shown. */
    public void setPager(int count, int index) {
        boolean known = pagerKnown;
        pagerKnown = true;   // the very first call (start-up) is not "a new notification"
        if (count == pageCount && index == pageIndex) return;
        if (known && count > pageCount && index == pageIndex) {
            // a new page (notification) arrived while another page is shown: pulse the dots once
            pagerPulseFrom = pageCount;
            pagerPulseAt = android.os.SystemClock.uptimeMillis();
        }
        pageCount = count;
        pageIndex = index;
        invalidate();
    }

    // Swipes along the stripes open the corner panels instead of scrolling.
    private float downX, downY;
    private int touchMode;            // 0 undecided, 1 scrolling, 2 corner swipe
    private final float cornerMin;

    // Centre "info" stripe content.
    private String infoTitle = "", infoSubtitle = "";
    private android.graphics.Bitmap infoIcon;
    private int infoColor = 0xFF16161C, infoText = 0xFFFFFFFF;
    private final TextPaint infoTitlePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint infoSubPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private boolean snapshotMode;

    public DiagonalView(Context context) {
        super(context);
        dp = getResources().getDisplayMetrics().density;
        tabletBg = new TabletBg(dp);

        bandPaint.setStyle(Paint.Style.FILL);
        dividerPaint.setColor(0x55FFFFFF);
        dividerPaint.setStrokeWidth(2 * dp);

        textPaint.setTypeface(android.os.Build.VERSION.SDK_INT >= 28
                ? Typeface.create(Typeface.SANS_SERIF, 900, false)   // extra bold
                : Typeface.create("sans-serif-black", Typeface.BOLD));
        textPaint.setTextAlign(Paint.Align.LEFT);

        hintPaint.setTextSize(18 * dp);
        hintPaint.setColor(0x99FFFFFF);
        hintPaint.setTextAlign(Paint.Align.LEFT);   // StaticLayout does the centring

        sectionPaint.setTextSize(12 * dp);
        sectionPaint.setColor(0xCCFFFFFF);
        sectionPaint.setTextAlign(Paint.Align.CENTER);
        sectionPaint.setLetterSpacing(0.2f);
        sectionPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));
        Paint.FontMetrics sfm = sectionPaint.getFontMetrics();
        sectionBaseline = -(sfm.ascent + sfm.descent) / 2f;
        edgeWidth = 22 * dp;
        edgePaint.setColor(BG);
        flashPaint.setColor(0xFFFFFFFF);

        cornerMin = 40 * dp;
        Typeface heavy = android.os.Build.VERSION.SDK_INT >= 28
                ? Typeface.create(Typeface.SANS_SERIF, 900, false)
                : Typeface.create("sans-serif-black", Typeface.BOLD);
        infoTitlePaint.setTypeface(heavy);
        infoTitlePaint.setTextAlign(Paint.Align.LEFT);
        infoSubPaint.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
        infoSubPaint.setTextAlign(Paint.Align.LEFT);
        // per-background typefaces of the tablet's non-music pages (created once)
        tfTitleDefault = infoTitlePaint.getTypeface();
        tfSubDefault = infoSubPaint.getTypeface();
        tfLight = Typeface.create("sans-serif-light", Typeface.NORMAL);
        tfThin = Typeface.create("sans-serif-thin", Typeface.NORMAL);
        tfRegular = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL);
        tfMono = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD);
        tfMonoSub = Typeface.create(Typeface.MONOSPACE, Typeface.NORMAL);
        tfCondSub = Typeface.create("sans-serif-condensed", Typeface.NORMAL);
        tfCond = android.os.Build.VERSION.SDK_INT >= 28
                ? Typeface.create(tfCondSub, 500, false)   // condensed medium
                : Typeface.create("sans-serif-condensed", Typeface.BOLD);
        fxPaint.setStyle(Paint.Style.FILL);

        scroller = new OverScroller(context);
        gestures = new GestureDetector(context, new Gestures());
        gestures.setOnDoubleTapListener(null);   // double taps are counted by hand (quick action), every tap must reach onSingleTapUp
        setHapticFeedbackEnabled(true);
        android.util.DisplayMetrics m = getResources().getDisplayMetrics();
        computeSizes(m.widthPixels, m.heightPixels);
    }

    public void setListener(Listener l) { listener = l; }

    /** Draws the home screen as it looks on open, for the lock-screen picture. */
    public void drawSnapshot(Canvas c) {
        float saved = scroll;
        scroll = centerScroll();
        snapshotMode = true;
        draw(c);
        snapshotMode = false;
        scroll = saved;
    }

    /** Identifies what the home screen looks like (apps and colours), to skip identical snapshots. */
    public int homeSignature() {
        int h = 17;
        for (int i = Math.max(0, favStart - 3); i < Math.min(items.size(), favEnd + 3); i++) {
            h = h * 31 + items.get(i).key.hashCode();
            h = h * 31 + items.get(i).color;
        }
        return h;
    }

    public void setEmptyText(String text) { emptyText = text == null ? "" : text; invalidate(); }

    /** Drops a single tap that is still waiting for a possible second one. */
    public void cancelPendingTap() {
        if (pendingTap != null) removeCallbacks(pendingTap);
        pendingTap = null;
        pendingApp = null;
    }

    private void confirmHaptic() {
        performHapticFeedback(android.os.Build.VERSION.SDK_INT >= 30
                ? HapticFeedbackConstants.CONFIRM : HapticFeedbackConstants.VIRTUAL_KEY);
    }

    private void cancelDismissAnim() {
        if (dismissAnim != null) {
            dismissAnim.removeAllListeners();
            dismissAnim.removeAllUpdateListeners();
            dismissAnim.cancel();
            dismissAnim = null;
        }
    }

    /** Animates the pushed tablet content away (gone) or back; dismisses only if the content is unchanged. */
    private void animateDismiss(boolean gone) {
        cancelDismissAnim();
        final InfoContent target = dismissTarget;
        dismissAnim = android.animation.ValueAnimator.ofFloat(dismissDrag, gone ? band : 0f);
        dismissAnim.setDuration(180);
        dismissAnim.addUpdateListener(an -> { dismissDrag = (float) an.getAnimatedValue(); invalidate(); });
        if (gone) {
            dismissAnim.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator an) {
                    dismissAnim = null;
                    if (listener != null && target != null && infoNow == target) listener.onTabletDismiss();
                }
            });
        }
        dismissAnim.start();
    }

    /** Builds (only when text or width changed) the centred, wrapped empty-list message. */
    private void ensureEmptyLayout() {
        int w = Math.max(1, Math.round(getWidth() - 48 * dp));
        if (emptyLayout != null && w == emptyLayoutWidth && emptyText.equals(emptyLayoutText)) return;
        emptyLayoutWidth = w;
        emptyLayoutText = emptyText;
        emptyLayout = StaticLayout.Builder.obtain(emptyText, 0, emptyText.length(), hintPaint, w)
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .build();
    }

    public void setSectionLabels(String usage, String alpha) { labelUsage = usage; labelAlpha = alpha; }

    /**
     * @param list     all stripes in display order
     * @param favStart index of the first home app
     * @param favCount number of home apps
     * @param recenter jump to the home apps
     */
    public void setContent(List<AppEntry> list, int favStart, int favCount, boolean recenter) {
        items.clear();
        items.addAll(list);
        this.favStart = favStart;
        this.favEnd = favStart + favCount;
        centerPos = favCount > 0 ? favStart + favCount / 2f : list.size() / 2f;
        if (flashKey != null) {
            flashIndex = -1;
            for (int i = 0; i < items.size(); i++) if (items.get(i).key.equals(flashKey)) { flashIndex = i; break; }
            if (flashIndex < 0) flashKey = null;
        }
        if (recenter) jumpToCenter(); else clampScroll();
        invalidate();
    }

    /** Size of the icon bitmaps to prepare. */
    public int iconSizePx() { return Math.round(Math.min(iconSize, 72 * dp)); } // caps icon memory

    public void jumpToCenter() {
        scroller.forceFinished(true);
        flinging = false;
        if (getWidth() == 0) { pendingCenter = true; return; }
        scroll = centerScroll();
        clampScroll();
        invalidate();
    }

    /** Scrolls to the app (its A–Z place, or its home slot) and blinks it white once. */
    public void showApp(String key) {
        int idx = -1;
        for (int i = favEnd; i < items.size(); i++) if (items.get(i).key.equals(key)) { idx = i; break; }
        if (idx < 0) for (int i = 0; i < items.size(); i++) if (items.get(i).key.equals(key)) { idx = i; break; }
        if (idx < 0) return;
        float target = (idx + 0.5f) * spacing - screenS() / 2f;
        target = Math.max(minScroll(), Math.min(maxScroll(), target));
        scroller.forceFinished(true);
        flinging = false;
        int from = Math.round(scroll);
        scroller.startScroll(from, 0, Math.round(target) - from, 0, JUMP_MS);
        flashKey = key;
        flashIndex = idx;
        flashStart = android.os.SystemClock.uptimeMillis() + JUMP_MS;
        postInvalidateOnAnimation();
    }

    public void animateToCenter() {
        scroller.forceFinished(true);
        flinging = false;
        int from = Math.round(scroll);
        scroller.startScroll(from, 0, Math.round(centerScroll()) - from, 0, 350);
        postInvalidateOnAnimation();
    }

    // ---- geometry -------------------------------------------------------

    private void computeSizes(int w, int h) {
        float S = (w + h) * INV_SQRT2;
        spacing = S / VISIBLE;
        band = spacing + 1f;                 // no gaps (1px overlap hides seams)
        capMargin = 24 * dp;
        iconSize = Math.min(band * 0.5f, 96 * dp);
        iconGap = Math.max(12 * dp, band * 0.1f);
        float ts = Math.max(18 * dp, Math.min(band * 0.19f, 34 * dp));
        infoTitlePaint.setTextSize(Math.max(28 * dp, Math.min(band * 0.36f, 64 * dp)));
        infoSubPaint.setTextSize(Math.max(14 * dp, Math.min(band * 0.12f, 20 * dp)));
        if (ts != textSizeUsed) {
            textSizeUsed = ts;
            textPaint.setTextSize(ts);
            Paint.FontMetrics fm = textPaint.getFontMetrics();
            baselineOffset = -(fm.ascent + fm.descent) / 2f;
            for (AppEntry a : items) { a.labelWidth = -1f; a.ellBucket = -1; }
        }
    }

    private float screenS() { return (getWidth() + getHeight()) * INV_SQRT2; }

    private float slotS(int i) { return (i + 0.5f) * spacing - scroll; }

    private static float sOf(float x, float y) { return (x + y) * INV_SQRT2; }

    private float centerScroll() { return centerPos * spacing - screenS() / 2f; }

    private float minScroll() { return Math.min(0f, centerScroll()); }

    private float maxScroll() { return Math.max(items.size() * spacing - screenS(), centerScroll()); }

    private void clampScroll() {
        float min = minScroll(), max = maxScroll();
        if (scroll < min) scroll = min;
        if (scroll > max) scroll = max;
    }

    /** Visible part of the stripe at position s: tRange[0]=tMin, tRange[1]=tMax. */
    private void visibleT(float s) {
        float w = getWidth(), h = getHeight();
        float sc = Math.max(1f, Math.min(s, screenS() - 1f));
        tRange[0] = Math.max(sc - SQRT2 * w, -sc);
        tRange[1] = Math.min(sc, SQRT2 * h - sc);
    }

    private int indexAt(float x, float y) {
        if (items.isEmpty()) return -1;
        float s = sOf(x, y);
        int i = (int) Math.floor((s + scroll) / spacing);
        if (i < 0 || i >= items.size()) return -1;
        if (Math.abs(s - slotS(i)) > band / 2f + 2 * dp) return -1; // gap between stripes
        return i;
    }

    // ---- drawing --------------------------------------------------------

    // One pending redraw at a time: repeated delayed invalidates used to pile up into a 60 fps loop.
    private final Runnable tick = this::invalidate;
    private long tickAt = Long.MAX_VALUE;

    private void scheduleTick(long ms) {
        long at = android.os.SystemClock.uptimeMillis() + ms;
        if (at >= tickAt && tickAt > android.os.SystemClock.uptimeMillis()) return;   // an earlier one is queued
        removeCallbacks(tick);
        if (getWindowVisibility() != View.VISIBLE) { tickAt = Long.MAX_VALUE; return; }
        tickAt = at;
        postDelayed(tick, ms);
    }

    @Override
    protected void onWindowVisibilityChanged(int v) {
        super.onWindowVisibilityChanged(v);
        removeCallbacks(tick);
        tickAt = Long.MAX_VALUE;
        if (v == View.VISIBLE) invalidate();
        else cancelPendingTap();
    }

    @Override
    protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        cancelPendingTap();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        tickAt = Long.MAX_VALUE;   // this draw consumed any pending tick
        removeCallbacks(tick);
        if (hapticScroll && spacing > 0 && (touchMode == 1 || flinging)) {
            int idx = (int) Math.floor(scroll / spacing);
            if (idx != lastTickIdx) {   // a light click each time a stripe passes, like a dial
                if (lastTickIdx != Integer.MIN_VALUE) performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                lastTickIdx = idx;
            }
        } else lastTickIdx = Integer.MIN_VALUE;
        canvas.drawColor(BG);   // the only full fill: the window background is off
        int n = items.size();
        if (n == 0) {
            if (emptyText.isEmpty()) return;
            ensureEmptyLayout();   // allocates only when the text or the width changed
            canvas.save();
            canvas.translate((getWidth() - emptyLayoutWidth) / 2f, (getHeight() - emptyLayout.getHeight()) / 2f);
            emptyLayout.draw(canvas);
            canvas.restore();
            if (nightTint > 0f && !snapshotMode) canvas.drawPaint(nightPaint);
            return;
        }
        float S = screenS();
        int first = Math.max(0, (int) Math.floor((scroll - band) / spacing));
        int last = Math.min(n - 1, (int) Math.ceil((scroll + S + band) / spacing));

        canvas.save();
        canvas.rotate(45f);
        for (int i = first; i <= last; i++) {
            AppEntry a = items.get(i);
            if (a.info) drawInfoStripe(canvas, slotS(i));
            else drawStripe(canvas, a, slotS(i));
            if (flashKey != null && i == flashIndex) drawFlash(canvas, slotS(i));
        }
        if (flashKey != null) {
            // stop blinking even if the stripe scrolled out of view
            if (android.os.SystemClock.uptimeMillis() > flashStart + FLASH_MS) flashKey = null;
            else postInvalidateOnAnimation();
        }
        // Thin, slightly greyer seam where two neighbouring stripes have the same colour.
        float far = S * 2f, seam = 2.5f * dp;
        for (int i = first; i < last; i++) {
            int a = colorOf(items.get(i)), b = colorOf(items.get(i + 1));
            if (ColorExtractor.dist(a, b) > 60) continue;
            float s = (i + 1) * spacing - scroll;
            seamPaint.setColor(ColorExtractor.seamColor(a));
            tmpRect.set(s - seam / 2f, -far, s + seam / 2f, far);
            canvas.drawRect(tmpRect, seamPaint);
        }
        // Thick edges with captions where the sections meet.
        if (favEnd > favStart) {
            if (favStart > 0) drawEdge(canvas, favStart * spacing - scroll, labelUsage);
            if (favEnd < n) drawEdge(canvas, favEnd * spacing - scroll, labelAlpha);
        }
        canvas.restore();
        if (nightTint > 0f && !snapshotMode) canvas.drawPaint(nightPaint);   // calmer screen at night
    }

    private int colorOf(AppEntry a) { return a.info ? infoColor : stripeColor(a); }

    // ---- album theme: while music plays every stripe fades to the cover's colour ----

    private float ovF;                       // 0 = own colours, 1 = album colours
    private int ovBg, ovFg;                  // album colours shown right now
    private int ovStartBg, ovStartFg, ovTargetBg, ovTargetFg;
    private float ovStartF, ovTargetF;
    private android.graphics.ColorFilter ovGlyph, ovDuo;
    private android.animation.ValueAnimator ovAnim;

    /** bg = 0 turns the album theme off. Changes are animated. */
    public void setAlbumTheme(int bg, int fg) {
        float tf = bg == 0 ? 0f : 1f;
        if (bg == 0) { bg = ovBg; fg = ovFg; }
        if (bg == ovTargetBg && fg == ovTargetFg && tf == ovTargetF) return;
        ovStartBg = ovBg == 0 ? bg : ovBg; ovStartFg = ovFg == 0 ? fg : ovFg; ovStartF = ovF;
        ovTargetBg = bg; ovTargetFg = fg; ovTargetF = tf;
        if (bg != 0) { ovGlyph = AppEntry.glyphFilter(fg); ovDuo = AppEntry.duoFilter(bg, fg); }
        if (ovAnim != null) ovAnim.cancel();
        ovAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
        ovAnim.setDuration(900);
        ovAnim.setInterpolator(new android.view.animation.DecelerateInterpolator());
        ovAnim.addUpdateListener(an -> {
            float t = (float) an.getAnimatedValue();
            ovBg = (int) argb.evaluate(t, ovStartBg, ovTargetBg);
            ovFg = (int) argb.evaluate(t, ovStartFg, ovTargetFg);
            ovF = ovStartF + (ovTargetF - ovStartF) * t;
            invalidate();
        });
        ovAnim.start();
    }

    private int stripeColor(AppEntry a) {
        return ovF <= 0f ? a.color : (int) argb.evaluate(ovF, a.color, ovBg);
    }

    private int stripeInk(AppEntry a) {
        return ovF <= 0f ? a.textColor : (int) argb.evaluate(ovF, a.textColor, ovFg);
    }

    // ---- centre stripe: clock / notification / music player -------------

    /** What the centre stripe shows; swapped with a smooth cross-fade. */
    private static final class InfoContent {
        String title = "", sub = "";
        android.graphics.Bitmap icon;
        int text = 0xFFFFFFFF;
        boolean music, playing;
        boolean compact;                // notifications: smaller type
        android.graphics.Bitmap mini;   // paused music: small cover + ▶ in the corner of the clock
        // entrance animations (styled backgrounds): set on the first frame this content is really seen
        long enterAt;                   // 0 = not shown yet
        boolean notifFx;                // play the notification entrance (shine + icon pop)
        String prevTitle = "";          // title it replaced (TECH: unchanged columns don't re-decode)
        int seed;                       // random-but-stable order of letters (STARS)
        // fitted title, glyph by glyph; rebuilt only when text / size / style / width change
        char[] tChars = new char[0];
        float[] tX = new float[1];      // x of each glyph from the title start; tX[tN] = full width
        int tN;
        boolean tSimple;                // safe to draw char by char (no surrogates / shaping scripts)
        boolean tFull, sFull;           // not ellipsized: stays valid while it still fits
        float tKeySize = -1f, tKeyAvail = -1f;
        int tKeyMode = -1;
        CharSequence subFit = "";
        float sW;
        float sKeySize = -1f, sKeyAvail = -1f;
        int sKeyMode = -1;
    }

    private InfoContent infoNow = new InfoContent(), infoPrev;
    private float infoFade = 1f;               // 0 → 1 while switching
    private int infoColorFrom = 0xFF16161C, infoColorTo = 0xFF16161C;
    private android.animation.ValueAnimator infoAnim;
    private final android.animation.ArgbEvaluator argb = new android.animation.ArgbEvaluator();
    private final Paint ctlPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint barPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint timePaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Path ctlPath = new Path();
    // music position: base + time since update × speed
    private long mPos, mUpd, mDur;
    // corner of the tablet: air-raid alert (0 none, 1 yellow, 2 red) + battery
    private int alert, battery = -1;
    private boolean charging;
    private final Paint statusPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    // ---- tablet background scene (non-music pages) ----
    private TabletBg tabletBg;
    private final RectF bgArea = new RectF();
    private final RectF bgClip = new RectF();

    /** Background of the tablet's non-music pages: TabletBg.NONE / IMAGE / SKY / TECH / AURORA / WAVES / STARS. */
    public void setTabletBackground(int mode, android.graphics.Bitmap image) {
        tabletBg.setMode(mode);
        tabletBg.setImage(mode == TabletBg.IMAGE ? image : null);
        invalidate();
    }

    /** Live sky inputs: weather TabletBg.CLEAR…STORM, sunPos 0..1 through the day (or the night when !day). */
    public void setTabletSky(int weather, float sunPos, boolean day) {
        tabletBg.setSky(weather, sunPos, day);
        if (tabletBg.getMode() == TabletBg.SKY) invalidate();
    }

    // ---- night tint ----
    private float nightTint;
    private final Paint nightPaint = new Paint();

    /** 0..1: a warm dim over the whole screen (at most ~35 % darker). */
    /** Asked each frame: is the desktop covered (panels open, folder shown)? Then the scene slows down. */
    public java.util.function.BooleanSupplier sceneCovered;

    public void setNightTint(float amount) {
        amount = Math.max(0f, Math.min(1f, amount));
        if (amount == nightTint) return;
        nightTint = amount;
        nightPaint.setColor((Math.round(amount * 0x5A) << 24) | 0x1E1000);
        invalidate();
    }

    // ---- folder stripes: a few member icons after the label ----
    private java.util.Map<String, List<AppEntry>> folderIcons = java.util.Collections.emptyMap();

    public void setFolderIcons(java.util.Map<String, List<AppEntry>> byFolderId) {
        folderIcons = byFolderId == null ? java.util.Collections.<String, List<AppEntry>>emptyMap() : byFolderId;
        invalidate();
    }

    public void setStatus(int alertLevel, int batteryPct, boolean isCharging) {
        if (alertLevel == alert && batteryPct == battery && isCharging == charging) return;
        alert = alertLevel;
        battery = batteryPct;
        charging = isCharging;
        invalidate();
    }
    private float mSpeed;

    /** Content of the centre stripe. A change fades smoothly from the old look to the new one. */
    public void setInfo(String title, String subtitle, android.graphics.Bitmap icon, int color, int textColor) {
        setInfo(title, subtitle, icon, color, textColor, false, false);
    }

    public void setInfo(String title, String subtitle, android.graphics.Bitmap icon, int color, int textColor,
                        boolean music, boolean playing) {
        setInfo(title, subtitle, icon, color, textColor, music, playing, null);
    }

    public void setInfo(String title, String subtitle, android.graphics.Bitmap icon, int color, int textColor,
                        boolean music, boolean playing, android.graphics.Bitmap mini) {
        setInfo(title, subtitle, icon, color, textColor, music, playing, mini, false);
    }

    /** A notification page of the tablet: smaller type. */
    public void setInfoCompact(String title, String subtitle, android.graphics.Bitmap icon, int color, int textColor) {
        setInfo(title, subtitle, icon, color, textColor, false, false, null, true);
    }

    public void setInfo(String title, String subtitle, android.graphics.Bitmap icon, int color, int textColor,
                        boolean music, boolean playing, android.graphics.Bitmap mini, boolean compact) {
        InfoContent n = new InfoContent();
        n.mini = mini;
        n.compact = compact;
        n.title = title == null ? "" : title;
        n.sub = subtitle == null ? "" : subtitle;
        n.icon = icon;
        n.text = textColor;
        n.music = music;
        n.playing = playing;
        boolean sameLook = n.title.equals(infoNow.title) && n.sub.equals(infoNow.sub) && n.icon == infoNow.icon
                && n.music == infoNow.music && n.text == infoNow.text && color == infoColorTo && n.mini == infoNow.mini
                && n.compact == infoNow.compact;
        if (sameLook) {
            infoNow.playing = playing;
            invalidate();
            return;
        }
        cancelDismissAnim();   // only real new content stops a dismiss in progress
        dismissDrag = 0f;
        if (!infoNow.music) n.prevTitle = infoNow.title;
        n.seed = n.title.hashCode() * 31 + n.sub.hashCode();
        // a notification page coming into view (another page before, or a different notification)
        n.notifFx = compact && (!infoNow.compact || n.icon != infoNow.icon || !n.title.equals(infoNow.title));
        boolean onlyText = n.music == infoNow.music && n.icon == infoNow.icon && color == infoColorTo;
        infoColorFrom = currentInfoColor();
        infoColorTo = color;
        infoPrev = infoNow;
        infoNow = n;
        infoText = textColor;
        if (infoAnim != null) infoAnim.cancel();
        infoFade = 0f;
        infoAnim = android.animation.ValueAnimator.ofFloat(0f, 1f);
        infoAnim.setDuration(onlyText ? 260 : 420);
        infoAnim.setInterpolator(new android.view.animation.DecelerateInterpolator());
        infoAnim.addUpdateListener(a -> { infoFade = (float) a.getAnimatedValue(); invalidate(); });
        infoAnim.start();
    }

    /** Music position for the progress bar (all times in ms, update time from elapsedRealtime). */
    public void setMusicPosition(long position, long updateTime, float speed, long duration) {
        mPos = position;
        mUpd = updateTime;
        mSpeed = speed;
        mDur = duration;
        invalidate();
    }

    private final float[] rowRange = new float[2];

    /**
     * Visible stretch (in the rotated reading frame, x from left to right) of the row that sits
     * `offset` px across the tablet from its centre line. Rows near the tablet's top and bottom
     * edges see a different part of the screen than the centre line, so each row gets its own.
     */
    private float[] rowRange(float s, float mid, float offset) {
        visibleT(s + offset);
        float tA = tRange[0] + capMargin, tB = tRange[1] - capMargin;
        rowRange[0] = s + mid - tB;
        rowRange[1] = s + mid - tA;
        return rowRange;
    }

    private int currentInfoColor() {
        int c = infoFade >= 1f ? infoColorTo : (int) argb.evaluate(infoFade, infoColorFrom, infoColorTo);
        // album theme on: the player follows the same colour animation as every other stripe
        if (ovF > 0f && infoNow != null && infoNow.music) c = (int) argb.evaluate(ovF, c, ovBg);
        return c;
    }

    private void drawInfoStripe(Canvas canvas, float s) {
        float half = band / 2f, far = screenS() * 2f;
        tmpRect.set(s - half, -far, s + half, far);
        infoColor = currentInfoColor();
        bandPaint.setColor(infoColor);
        canvas.drawRect(tmpRect, bandPaint);
        if (snapshotMode) return;
        frameNow = android.os.SystemClock.uptimeMillis();
        fxRunning = false;
        iconR = 0f;
        float sceneA = drawTabletScene(canvas, s);

        visibleT(s);
        float tMin = tRange[0] + capMargin, tMax = tRange[1] - capMargin;
        if (tMax - tMin < 80 * dp) return;
        // the new content's own entrance starts when it first really shows (mid cross-fade)
        if (infoNow.enterAt == 0 && (infoFade >= 0.5f || infoPrev == null)) infoNow.enterAt = frameNow;
        canvas.save();
        canvas.rotate(-90f, s, (tMin + tMax) / 2f);   // text reads bottom-left → top-right
        canvas.save();
        float dragAlpha = 1f - Math.min(1f, Math.abs(dismissDrag) / band);   // fades as it is pushed up
        canvas.translate(0, dismissDrag);
        if (dismissDrag != 0f && infoFade >= 1f) {
            drawInfoContentFx(canvas, infoNow, s, tMin, tMax, Math.max(0f, dragAlpha));
        } else if (infoFade < 1f && infoPrev != null) {
            // cross-fade: old content out in the first half, new content in during the second
            if (infoFade < 0.5f) drawInfoContent(canvas, infoPrev, s, tMin, tMax, 1f - infoFade * 2f);
            else drawInfoContentFx(canvas, infoNow, s, tMin, tMax,
                    hasEntrance(infoNow) ? 1f : infoFade * 2f - 1f);   // styled: the entrance does the fade
        } else {
            drawInfoContentFx(canvas, infoNow, s, tMin, tMax, 1f);
        }
        if (infoNow.notifFx && infoNow.enterAt != 0 && (dismissDrag == 0f || infoFade < 1f)) {
            drawNotifFx(canvas, s, tMin, tMax, (frameNow - infoNow.enterAt) / (float) NOTIF_MS);
        }
        canvas.restore();
        drawStatus(canvas, s, tMin, tMax);
        drawPager(canvas, s, tMin, tMax);
        canvas.restore();
        if (fxRunning) postInvalidateOnAnimation();   // only while a short transition runs
        if (infoNow.music) scheduleTick(infoNow.playing ? 1000 : 15000);   // progress bar + clock
        if (sceneA > 0f && tabletBg.isAnimated()) {
            // ~30 fps only while really seen; under a panel / dialog just a slow 2 fps
            boolean covered = !hasWindowFocus() || (sceneCovered != null && sceneCovered.getAsBoolean());
            scheduleTick(covered ? 500 : 33);
        }
    }

    /**
     * Picture / live scene behind a non-music page of the tablet, drawn in the reading frame
     * (upright to the text) and anchored to the screen, so it doesn't stretch while scrolling.
     * Returns how much of it is showing (0 = nothing).
     */
    private float drawTabletScene(Canvas canvas, float s) {
        if (tabletBg.getMode() == TabletBg.NONE) return 0f;
        boolean nowBg = !infoNow.music;
        boolean prevBg = infoPrev != null && !infoPrev.music;
        float a;
        if (infoFade >= 1f || infoPrev == null) a = nowBg ? 1f : 0f;
        else if (nowBg) a = prevBg ? 1f : infoFade;
        else a = prevBg ? 1f - infoFade : 0f;
        if (a <= 0.004f) return 0f;

        float half = band / 2f;
        // visible part of the band at its current place (both long edges)
        visibleT(s - half);
        float cMin = tRange[0], cMax = tRange[1];
        visibleT(s + half);
        cMin = Math.min(cMin, tRange[0]);
        cMax = Math.max(cMax, tRange[1]);
        if (cMax - cMin < 1f) return 0f;
        // stable scene rect: the band's visible stretch when it sits in the middle of the screen
        float mid = screenS() / 2f;
        visibleT(mid - half);
        float rMin = tRange[0], rMax = tRange[1];
        visibleT(mid + half);
        rMin = Math.min(Math.min(rMin, tRange[0]), cMin);
        rMax = Math.max(Math.max(rMax, tRange[1]), cMax);

        canvas.save();
        bgClip.set(s - half, cMin, s + half, cMax);
        canvas.clipRect(bgClip);
        // reading frame anchored to the screen: x = −t, y across the band
        canvas.rotate(-90f, s, 0f);
        canvas.translate(s, 0f);
        bgArea.set(-rMax, -half, -rMin, half);
        boolean layer = a < 0.996f;
        if (layer) canvas.saveLayerAlpha(bgArea, Math.round(255 * a));
        tabletBg.draw(canvas, bgArea, android.os.SystemClock.uptimeMillis());
        if (layer) canvas.restore();
        canvas.restore();
        return a;
    }

    /** Draws one look of the centre stripe in the rotated (reading) frame, centred on x = s. */
    private void drawInfoContent(Canvas canvas, InfoContent c, float s, float tMin, float tMax, float alpha) {
        float mid = (tMin + tMax) / 2f;
        float len = tMax - tMin;
        float left = s - len / 2f, right = s + len / 2f;
        float btn = 44 * dp, gap = 10 * dp;

        float blockL = left + iconGap, blockR = right - iconGap;
        float miniS = 52 * dp;
        if (!c.music && c.mini != null) {
            // paused music: small cover with ▶ at the top end of the stripe
            float mx = right - gap - miniS;
            // styled pages: the mini cover fades in with the text's entrance instead of popping
            float miniA = alpha * Math.min(1f, enterProgress(c, styleOf(c)) * 2.5f);
            int ma = Math.round(255 * miniA);
            iconRect.set(mx, mid - miniS / 2f, mx + miniS, mid + miniS / 2f);
            iconPaint.setAlpha(ma);
            canvas.save();
            ctlPath.reset();
            ctlPath.addRoundRect(iconRect, 12 * dp, 12 * dp, Path.Direction.CW);
            canvas.clipPath(ctlPath);
            canvas.drawBitmap(c.mini, null, iconRect, iconPaint);
            canvas.restore();
            iconPaint.setAlpha(255);
            ctlPaint.setColor(0x99000000);
            ctlPaint.setAlpha(Math.round(150 * miniA));
            canvas.drawCircle(iconRect.centerX(), iconRect.centerY(), miniS * 0.3f, ctlPaint);
            ctlPaint.setColor(0xFFFFFFFF);
            ctlPaint.setAlpha(ma);
            drawPlayPause(canvas, iconRect.centerX() + 2 * dp, iconRect.centerY(), miniS * 0.22f, false);
            blockR = mx - gap;
        }
        if (c.music) {
            blockL = left + btn + 2 * gap;
            blockR = right - 2 * btn - 3 * gap;
        }
        float avail = blockR - blockL;
        float iconW = c.icon != null ? iconSize + iconGap : 0f;
        float textAvail = avail - iconW;
        if (textAvail < 40 * dp) return;

        float baseTitle = infoTitlePaint.getTextSize(), baseSub = infoSubPaint.getTextSize();
        float tMul = c.compact ? 0.55f : 1f, sMul = c.compact ? 0.95f : 1f;
        int mode = styleOf(c);
        switch (mode) {   // per-background typography (music pages: styleOf() is NONE)
            case TabletBg.SKY:      // light, airy, a bigger clock
                infoTitlePaint.setTypeface(tfLight);
                infoSubPaint.setTypeface(tfRegular);
                if (!c.compact) tMul *= 1.12f;
                break;
            case TabletBg.TECH:     // terminal
                infoTitlePaint.setTypeface(tfMono);
                infoSubPaint.setTypeface(tfMonoSub);
                tMul *= 0.86f;
                sMul *= 0.92f;
                break;
            case TabletBg.AURORA:   // thin with a glow (light on small notification type)
                infoTitlePaint.setTypeface(c.compact ? tfLight : tfThin);
                infoSubPaint.setTypeface(tfLight);
                if (!c.compact) tMul *= 1.04f;
                break;
            case TabletBg.WAVES:    // condensed medium
                infoTitlePaint.setTypeface(tfCond);
                infoSubPaint.setTypeface(tfCondSub);
                tMul *= 1.06f;
                break;
            case TabletBg.STARS:    // wide letter spacing, light
                infoTitlePaint.setTypeface(tfLight);
                infoTitlePaint.setLetterSpacing(0.12f);
                infoSubPaint.setTypeface(tfRegular);
                infoSubPaint.setLetterSpacing(0.08f);
                tMul *= 0.94f;
                break;
            default: break;         // NONE / IMAGE: the default heavy type (IMAGE adds a shadow)
        }
        infoTitlePaint.setTextSize(baseTitle * tMul);
        infoSubPaint.setTextSize(baseSub * sMul);
        try {
            drawInfoText(canvas, c, s, tMin, tMax, alpha, mode);
        } finally {
            // the music page (and everything else using these paints) gets the plain look back
            infoTitlePaint.setTextSize(baseTitle);
            infoSubPaint.setTextSize(baseSub);
            if (mode != TabletBg.NONE) {
                infoTitlePaint.setTypeface(tfTitleDefault);
                infoSubPaint.setTypeface(tfSubDefault);
                infoTitlePaint.setLetterSpacing(0f);
                infoSubPaint.setLetterSpacing(0f);
                infoTitlePaint.clearShadowLayer();
                infoSubPaint.clearShadowLayer();
            }
        }
    }

    private void drawInfoText(Canvas canvas, InfoContent c, float s, float tMin, float tMax, float alpha, int mode) {
        if (mode >= TabletBg.SKY) { drawStyledText(canvas, c, s, tMin, tMax, alpha, mode); return; }
        if (mode == TabletBg.IMAGE) {
            // over a photo: a soft dark drop shadow keeps the bold type legible
            infoTitlePaint.setShadowLayer(5 * dp, 0f, 1.5f * dp, ((int) (0x99 * alpha) << 24));
            infoSubPaint.setShadowLayer(4 * dp, 0f, 1f * dp, ((int) (0x99 * alpha) << 24));
        }
        int a = Math.round(255 * alpha);
        float mid = (tMin + tMax) / 2f;
        float len = tMax - tMin;
        float left = s - len / 2f, right = s + len / 2f;
        float btn = 44 * dp, gap = 10 * dp;
        float blockL = left + iconGap, blockR = right - iconGap;
        if (!c.music && c.mini != null) blockR = right - gap - 52 * dp - gap;
        if (c.music) {
            blockL = left + btn + 2 * gap;
            blockR = right - 2 * btn - 3 * gap;
        }
        float avail = blockR - blockL;
        float iconW = c.icon != null ? iconSize + iconGap : 0f;
        float textAvail = avail - iconW;
        if (textAvail < 40 * dp) return;
        infoTitlePaint.setColor(c.text);
        infoTitlePaint.setAlpha(a);
        infoSubPaint.setColor(c.text);
        infoSubPaint.setAlpha(Math.round(200 * alpha));
        CharSequence t = fit(c.title, infoTitlePaint, textAvail);
        CharSequence st = fit(c.sub, infoSubPaint, textAvail);
        float tw = infoTitlePaint.measureText(t, 0, t.length());
        float sw = infoSubPaint.measureText(st, 0, st.length());
        float blockW = iconW + Math.max(tw, sw);
        infoTitlePaint.getFontMetrics(fmA);   // reused objects, no allocation per frame
        infoSubPaint.getFontMetrics(fmB);
        Paint.FontMetrics fa = fmA, fb = fmB;
        float titleH = fa.descent - fa.ascent, subH = st.length() > 0 ? fb.descent - fb.ascent : 0f;
        float top = -(titleH + subH) / 2f;
        float x0 = (blockL + blockR) / 2f - blockW / 2f;
        if (c.icon != null) drawInfoIcon(canvas, c, x0, mid, alpha);
        float tx = x0 + iconW;
        canvas.drawText(t, 0, t.length(), tx, mid + top - fa.ascent, infoTitlePaint);
        if (st.length() > 0) canvas.drawText(st, 0, st.length(), tx, mid + top + titleH - fb.ascent, infoSubPaint);

        if (!c.music) return;
        // controls: ⏮ at the start, ⏯ and ⏭ at the end
        ctlPaint.setColor(c.text);
        ctlPaint.setAlpha(a);
        float prevX = left + gap + btn / 2f;
        float nextX = right - gap - btn / 2f;
        float playX = nextX - btn - gap;
        drawSkip(canvas, prevX, mid, btn * 0.42f, false);
        drawSkip(canvas, nextX, mid, btn * 0.42f, true);
        drawPlayPause(canvas, playX, mid, btn * 0.5f, c.playing);

        // the current time, always visible on the player (top end, above the controls' row)
        timePaint.setColor(c.text);
        timePaint.setAlpha(Math.round(230 * alpha));
        timePaint.setTextSize(15 * dp);
        timePaint.setTypeface(infoTitlePaint.getTypeface());
        String now = nowClock();
        float nowW = timePaint.measureText(now);
        float topRight = rowRange(s, mid, -band / 2f + 20 * dp)[1];
        canvas.drawText(now, Math.min(right, topRight) - gap - nowW, mid - band / 2f + 26 * dp, timePaint);

        // progress along the bottom edge, time above its start
        if (mDur > 0) {
            long pos = mPos;
            if (c.playing && mUpd > 0) pos += (long) ((android.os.SystemClock.elapsedRealtime() - mUpd) * mSpeed);
            pos = Math.max(0, Math.min(mDur, pos));
            float by = mid + band / 2f - 14 * dp;
            float[] rr = rowRange(s, mid, band / 2f - 14 * dp);
            float bl = Math.max(left, rr[0]) + gap, br = Math.min(right, rr[1]) - gap;
            if (br - bl < 60 * dp) return;
            barPaint.setStrokeWidth(3 * dp);
            barPaint.setStrokeCap(Paint.Cap.ROUND);
            barPaint.setColor(c.text);
            barPaint.setAlpha(Math.round(70 * alpha));
            canvas.drawLine(bl, by, br, by, barPaint);
            barPaint.setAlpha(a);
            canvas.drawLine(bl, by, bl + (br - bl) * pos / (float) mDur, by, barPaint);
            timePaint.setColor(c.text);
            timePaint.setAlpha(Math.round(190 * alpha));
            timePaint.setTextSize(12 * dp);
            timePaint.setTypeface(infoSubPaint.getTypeface());
            canvas.drawText(clock(pos) + " / " + clock(mDur), bl, by - 7 * dp, timePaint);
        }
    }

    // ---- per-background typography + text / notification animations (non-music pages) ----

    private Typeface tfTitleDefault, tfSubDefault, tfLight, tfThin, tfRegular, tfMono, tfMonoSub, tfCond, tfCondSub;
    private final Paint.FontMetrics fmA = new Paint.FontMetrics(), fmB = new Paint.FontMetrics();
    private final Paint fxPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final android.graphics.Matrix fxMatrix = new android.graphics.Matrix();
    private android.graphics.LinearGradient shineShader;   // rebuilt only when the shine colour changes
    private int shineShaderColor;
    private final char[] glyphBuf = new char[1];
    private static final char[] SCRAMBLE = "0123456789ABCDEF#$%&*+=<>/\\?@".toCharArray();
    private static final String CURSOR = "▌";   // ▌
    private static final long NOTIF_MS = 850;
    private long frameNow;            // uptime of the frame being drawn
    private boolean fxRunning;        // some short transition wants the next frame
    private int glowColor = 0xFFFFFFFF;
    private float iconCx, iconCy, iconR;   // icon of the current page this frame (ripple centre)
    // title / sub shadow (glow) at full alpha; scaled with the drawn alpha
    private float tShR, tShDy, sShR, sShDy;
    private int tShCol, sShCol;

    private int styleOf(InfoContent c) { return c.music ? TabletBg.NONE : tabletBg.getMode(); }

    private static long enterMs(int mode) {
        switch (mode) {
            case TabletBg.SKY: return 650;
            case TabletBg.TECH: return 700;
            case TabletBg.AURORA: return 900;
            case TabletBg.WAVES: return 850;
            case TabletBg.STARS: return 950;
            default: return 0;   // NONE / IMAGE: the plain cross-fade
        }
    }

    private boolean hasEntrance(InfoContent c) { return enterMs(styleOf(c)) > 0; }

    /** 0..1 of the current content's styled entrance (1 = settled); asks for frames while running. */
    private float enterProgress(InfoContent c, int mode) {
        long d = enterMs(mode);
        if (d == 0 || c != infoNow || c.enterAt == 0) return 1f;
        float p = (frameNow - c.enterAt) / (float) d;
        if (p >= 1f) return 1f;
        fxRunning = true;
        return Math.max(0f, p);
    }

    /** TECH notification entrance: a few horizontal slices jump sideways for ~150 ms. */
    private void drawInfoContentFx(Canvas canvas, InfoContent c, float s, float tMin, float tMax, float alpha) {
        long since = c.enterAt == 0 ? -1 : frameNow - c.enterAt;
        if (c.notifFx && styleOf(c) == TabletBg.TECH && since >= 0 && since < 160) {
            fxRunning = true;
            float mid = (tMin + tMax) / 2f, len = tMax - tMin, half = band / 2f;
            float l = s - len / 2f - 30 * dp, r = s + len / 2f + 30 * dp;
            int slices = 4;
            float h = band / slices;
            long frame = frameNow / 40;
            for (int k = 0; k < slices; k++) {
                float off = ((hash(k, frame) & 0xFF) / 255f - 0.5f) * 26 * dp;
                if ((hash(k + 7, frame) & 3) == 0) off = 0f;
                canvas.save();
                canvas.clipRect(l, mid - half + k * h, r, mid - half + (k + 1) * h);
                canvas.translate(off, 0f);
                drawInfoContent(canvas, c, s, tMin, tMax, alpha);
                canvas.restore();
            }
            return;
        }
        drawInfoContent(canvas, c, s, tMin, tMax, alpha);
    }

    /** Page icon; a notification's pops in (0.6 → 1.08 → 1), styled pages fade it with the text. */
    private void drawInfoIcon(Canvas canvas, InfoContent c, float x0, float mid, float alpha) {
        float size = iconSize, ia = alpha;
        if (c == infoNow && c.enterAt != 0) {
            long since = frameNow - c.enterAt;
            if (c.notifFx && since < 520) {
                fxRunning = true;
                float u = Math.max(0f, since / 520f);
                size *= popScale(u);
                ia *= Math.min(1f, u * 4f);
            } else {
                float p = enterProgress(c, styleOf(c));
                if (p < 1f) ia *= Math.min(1f, p * 2.5f);
            }
        }
        float cx = x0 + iconSize / 2f;
        iconRect.set(cx - size / 2f, mid - size / 2f, cx + size / 2f, mid + size / 2f);
        iconPaint.setAlpha(Math.round(255 * clamp01(ia)));
        canvas.drawBitmap(c.icon, null, iconRect, iconPaint);
        iconPaint.setAlpha(255);
        if (c == infoNow) { iconCx = cx; iconCy = mid; iconR = iconSize / 2f; }
    }

    private static float popScale(float u) {
        if (u < 0.6f) {
            float k = u / 0.6f;
            k = 1f - (1f - k) * (1f - k);
            return 0.6f + 0.48f * k;
        }
        float k = Math.min(1f, (u - 0.6f) / 0.4f);
        return 1.08f - 0.08f * k * k * (3f - 2f * k);
    }

    /** Text block of a non-music page on SKY / TECH / AURORA / WAVES / STARS. */
    private void drawStyledText(Canvas canvas, InfoContent c, float s, float tMin, float tMax, float alpha, int mode) {
        float mid = (tMin + tMax) / 2f, len = tMax - tMin;
        float left = s - len / 2f, right = s + len / 2f, gap = 10 * dp;
        float blockL = left + iconGap, blockR = right - iconGap;
        if (c.mini != null) blockR = right - gap - 52 * dp - gap;
        float iconW = c.icon != null ? iconSize + iconGap : 0f;
        float textAvail = blockR - blockL - iconW;
        if (textAvail < 40 * dp) return;
        float p = enterProgress(c, mode);
        styleColors(c, mode, alpha);
        float cursorW = mode == TabletBg.TECH ? infoTitlePaint.measureText(CURSOR) : 0f;
        ensureTitle(c, mode, textAvail - cursorW);
        CharSequence st = ensureSub(c, mode, textAvail);
        float tw = c.tX[c.tN] + cursorW;
        float blockW = iconW + Math.max(tw, c.sW);
        infoTitlePaint.getFontMetrics(fmA);
        infoSubPaint.getFontMetrics(fmB);
        float titleH = fmA.descent - fmA.ascent, subH = st.length() > 0 ? fmB.descent - fmB.ascent : 0f;
        float top = -(titleH + subH) / 2f;
        float x0 = (blockL + blockR) / 2f - blockW / 2f;
        if (c.icon != null) drawInfoIcon(canvas, c, x0, mid, alpha);
        float tx = x0 + iconW;
        float ty = mid + top - fmA.ascent, sy = mid + top + titleH - fmB.ascent;
        int ta = infoTitlePaint.getAlpha(), sa = infoSubPaint.getAlpha();
        // SKY: the new text slides up a little while fading in
        float lift = mode == TabletBg.SKY && p < 1f ? (1f - easeOut(p)) * 12 * dp : 0f;
        drawTitle(canvas, c, mode, tx, ty + lift, p, ta);
        if (mode == TabletBg.TECH && c.tN > 0) {
            // block cursor: rides the typing head, then blinks (the TECH scene already ticks)
            int n = c.tN;
            float cx;
            boolean on;
            if (p < 1f) {
                cx = tx + c.tX[Math.min(n, (int) Math.floor(p / 0.55f * (n - 1)) + 1)];
                on = true;
            } else {
                cx = tx + c.tX[n];
                on = (frameNow / 530) % 2 == 0;
            }
            if (on) canvas.drawText(CURSOR, cx, ty, infoTitlePaint);
        }
        if (st.length() > 0) {
            float sp = p >= 1f ? 1f : clamp01((p - 0.2f) / 0.8f);
            if (mode == TabletBg.TECH) {
                int n = st.length(), shown = sp >= 1f ? n : Math.round(n * sp);   // typewriter
                if (shown > 0) canvas.drawText(st, 0, shown, tx, sy, infoSubPaint);
            } else {
                float e = easeOut(sp);
                float dy = mode == TabletBg.SKY ? (1f - e) * 12 * dp : mode == TabletBg.WAVES ? (1f - e) * 8 * dp : 0f;
                setSubAlpha(Math.round(sa * e));
                canvas.drawText(st, 0, st.length(), tx, sy + dy, infoSubPaint);
                setSubAlpha(sa);
            }
        }
    }

    /** Title: whole when settled, glyph by glyph while the entrance runs (and always for WAVES). */
    private void drawTitle(Canvas canvas, InfoContent c, int mode, float x, float y, float p, int ta) {
        int n = c.tN;
        if (n == 0) return;
        boolean perGlyph = c.tSimple && ((p < 1f && mode != TabletBg.SKY) || mode == TabletBg.WAVES);
        if (!perGlyph) {
            float e = p >= 1f ? 1f : easeOut(p);
            setTitleAlpha(Math.round(ta * e));
            canvas.drawText(c.tChars, 0, n, x, y, infoTitlePaint);
            setTitleAlpha(ta);
            if (mode == TabletBg.STARS && p >= 1f) drawSparkle(canvas, c, x, y, ta);
            return;
        }
        int baseCol = infoTitlePaint.getColor() | 0xFF000000;
        long scrambleFrame = frameNow / 45;
        float bobAmp = (c.compact ? 1.2f : 2.2f) * dp;
        float rise = (fmA.descent - fmA.ascent) * 0.55f;
        boolean techSame = c.prevTitle.length() == c.title.length();
        for (int i = 0; i < n; i++) {
            char ch = c.tChars[i];
            if (ch == ' ') continue;
            float f = n > 1 ? i / (float) (n - 1) : 0f;
            float gy = y, ga = 1f;
            char draw = ch;
            int col = 0;
            switch (mode) {
                case TabletBg.TECH: {   // typewriter + scrambled glyphs resolving into the real ones
                    if (p >= 1f || (techSame && c.prevTitle.charAt(i) == ch)) break;
                    float r0 = f * 0.55f;
                    if (p < r0) { ga = 0f; break; }
                    if (p < r0 + 0.3f) {
                        draw = SCRAMBLE[(hash(i, scrambleFrame) & 0x7FFFFFFF) % SCRAMBLE.length];
                        ga = 0.8f;
                    }
                    break;
                }
                case TabletBg.AURORA: {  // a glow-coloured sweep passes left → right, fading the letters in
                    float k = clamp01((p * 1.6f - f * 0.6f) * 1.8f);
                    ga = k;
                    col = mix(glowColor, baseCol, k * k);
                    break;
                }
                case TabletBg.WAVES: {   // letters rise one after another, then bob gently
                    if (p < 1f) {
                        float q = clamp01((p - f * 0.45f) / 0.55f);
                        ga = Math.min(1f, q * 2f);
                        gy += (1f - easeOutBack(q)) * rise;
                    }
                    gy += (float) Math.sin(frameNow / 420.0 + i * 0.55) * bobAmp;
                    break;
                }
                case TabletBg.STARS: {   // letters light up in a random order
                    float d = ((hash(i, c.seed) & 0xFFFF) / 65535f) * 0.6f;
                    float q = clamp01((p - d) / 0.4f);
                    ga = q * q;
                    break;
                }
                default: break;
            }
            if (ga <= 0.004f) continue;
            if (col != 0) infoTitlePaint.setColor(col);
            setTitleAlpha(Math.round(ta * ga));
            glyphBuf[0] = draw;
            canvas.drawText(glyphBuf, 0, 1, x + c.tX[i], gy, infoTitlePaint);
        }
        infoTitlePaint.setColor(baseCol);
        setTitleAlpha(ta);
    }

    /** STARS: now and then a little four-point twinkle on one letter. */
    private void drawSparkle(Canvas canvas, InfoContent c, float x, float y, int ta) {
        long period = 2600;
        float ph = (frameNow % period) / 520f;
        if (ph >= 1f || c.tN == 0) return;
        int idx = (hash((int) (frameNow / period), c.seed) & 0x7FFFFFFF) % c.tN;
        if (c.tChars[idx] == ' ') return;
        float w = c.tX[idx + 1] - c.tX[idx];
        float cx = x + c.tX[idx] + w * 0.7f, cy = y + fmA.ascent * 0.7f;
        float k = (float) Math.sin(Math.PI * ph);
        float r = (3f + 5f * k) * dp * (c.compact ? 0.7f : 1f);
        fxPaint.setShader(null);
        fxPaint.setColor(0xFFFFFFFF);
        fxPaint.setAlpha(Math.round(ta * k));
        fxPaint.setStrokeWidth(1.4f * dp);
        fxPaint.setStrokeCap(Paint.Cap.ROUND);
        canvas.drawLine(cx - r, cy, cx + r, cy, fxPaint);
        canvas.drawLine(cx, cy - r, cx, cy + r, fxPaint);
        canvas.drawCircle(cx, cy, 1.6f * dp * k, fxPaint);
    }

    /** Colours and glow of the styled modes (shadow layers in the glow colour). */
    private void styleColors(InfoContent c, int mode, float alpha) {
        int title = c.text, sub = c.text, subA = 200;
        boolean light = luma(c.text) > 0.55f;
        tShR = 0f; tShDy = 0f; sShR = 0f; sShDy = 0f;
        switch (mode) {
            case TabletBg.SKY: {   // warm by day, cool by night
                int tint = tabletBg.isDay() ? 0xFFFFE4BE : 0xFFCCDBFF;
                if (light) { title = mix(c.text, tint, 0.35f); sub = mix(c.text, tint, 0.25f); }
                tShR = 3 * dp; tShDy = 1 * dp; tShCol = 0x48000000;
                sShR = 2 * dp; sShDy = 0.5f * dp; sShCol = 0x40000000;
                break;
            }
            case TabletBg.TECH:   // neon
                title = 0xFF5CFFD8;
                sub = 0xFF8DFFB4;
                subA = 215;
                glowColor = 0xFF39FFC0;
                tShR = 7 * dp; tShCol = 0xB039FFC0;
                sShR = 4 * dp; sShCol = 0x8039FFC0;
                break;
            case TabletBg.AURORA: {   // the glow drifts green ↔ violet; a notification pulses it
                float k = 0.5f + 0.5f * (float) Math.sin(frameNow * (2 * Math.PI / 9000.0));
                glowColor = mix(0xFF5CFFB0, 0xFFB98CFF, k);
                if (light) title = mix(c.text, glowColor, 0.18f);
                float pulse = 0f;
                if (c == infoNow && c.notifFx && c.enterAt != 0) {
                    float q = (frameNow - c.enterAt) / (float) NOTIF_MS;
                    if (q >= 0f && q < 1f) pulse = (float) Math.sin(Math.PI * q);
                }
                tShR = (8f + 10f * pulse) * dp;
                tShCol = (Math.round(0xB0 + 0x4F * pulse) << 24) | (glowColor & 0xFFFFFF);
                sShR = 4 * dp; sShCol = 0x70000000 | (glowColor & 0xFFFFFF);
                break;
            }
            case TabletBg.WAVES:
                if (light) title = mix(c.text, 0xFFD6F3FF, 0.3f);
                tShR = 3 * dp; tShDy = 1.5f * dp; tShCol = 0x5A001A33;
                sShR = 2 * dp; sShDy = 1f * dp; sShCol = 0x48001A33;
                break;
            case TabletBg.STARS:   // faint white glow
                glowColor = 0xFFFFFFFF;
                tShR = 6 * dp; tShCol = 0x66FFFFFF;
                sShR = 3 * dp; sShCol = 0x40FFFFFF;
                break;
            default: break;
        }
        infoTitlePaint.setColor(title);
        infoSubPaint.setColor(sub);
        setTitleAlpha(Math.round(255 * alpha));
        setSubAlpha(Math.round(subA * alpha));
    }

    private void setTitleAlpha(int a) {
        infoTitlePaint.setAlpha(a);
        if (tShR > 0f) infoTitlePaint.setShadowLayer(tShR, 0f, tShDy, scaleAlpha(tShCol, a / 255f));
    }

    private void setSubAlpha(int a) {
        infoSubPaint.setAlpha(a);
        if (sShR > 0f) infoSubPaint.setShadowLayer(sShR, 0f, sShDy, scaleAlpha(sShCol, a / 255f));
    }

    /** Fitted title + glyph positions; rebuilt only when text, size, style or (if cut) width change. */
    private void ensureTitle(InfoContent c, int mode, float avail) {
        float size = infoTitlePaint.getTextSize();
        float b = (float) Math.floor(avail / (4 * dp)) * 4 * dp;   // coarse steps: no rebuild every scroll pixel
        if (c.tKeyMode == mode && c.tKeySize == size && (c.tFull ? c.tX[c.tN] <= avail : c.tKeyAvail == b)) return;
        c.tKeyMode = mode;
        c.tKeySize = size;
        c.tKeyAvail = b;
        CharSequence t = fit(c.title, infoTitlePaint, b);
        c.tFull = t == c.title;
        int n = t.length();
        if (c.tChars.length < n) c.tChars = new char[n];
        if (c.tX.length < n + 1) c.tX = new float[n + 1];
        TextUtils.getChars(t, 0, n, c.tChars, 0);
        c.tN = n;
        boolean simple = true;
        for (int i = 0; i < n && simple; i++) simple = simpleChar(c.tChars[i]);
        c.tSimple = simple;
        c.tX[0] = 0f;
        for (int i = 1; i <= n; i++) c.tX[i] = infoTitlePaint.measureText(c.tChars, 0, i);
    }

    private CharSequence ensureSub(InfoContent c, int mode, float avail) {
        float size = infoSubPaint.getTextSize();
        float b = (float) Math.floor(avail / (4 * dp)) * 4 * dp;
        if (c.sKeyMode == mode && c.sKeySize == size && (c.sFull ? c.sW <= avail : c.sKeyAvail == b)) return c.subFit;
        c.sKeyMode = mode;
        c.sKeySize = size;
        c.sKeyAvail = b;
        c.subFit = fit(c.sub, infoSubPaint, b);
        c.sFull = c.subFit == c.sub;
        c.sW = infoSubPaint.measureText(c.subFit, 0, c.subFit.length());
        return c.subFit;
    }

    /** Can be drawn one char at a time without breaking shaping (no surrogates, marks, RTL / Indic…). */
    private static boolean simpleChar(char ch) {
        if (Character.isSurrogate(ch)) return false;
        if (ch >= 0x0300 && ch <= 0x036F) return false;
        if (ch >= 0x0483 && ch <= 0x0489) return false;
        if (ch >= 0x0590 && ch <= 0x109F) return false;
        if (ch >= 0x1100 && ch <= 0x11FF) return false;
        if (ch >= 0x200B && ch <= 0x200F) return false;
        if (ch >= 0x20D0 && ch <= 0x20FF) return false;
        if (ch >= 0xFB1D && ch <= 0xFEFF) return false;
        return true;
    }

    /** Notification entrance over the tablet, by background: shine / scanline / shooting star / glow / ripple. */
    private void drawNotifFx(Canvas canvas, float s, float tMin, float tMax, float q) {
        if (q < 0f || q >= 1f) return;
        fxRunning = true;
        int mode = tabletBg.getMode();
        float mid = (tMin + tMax) / 2f, len = tMax - tMin, half = band / 2f;
        float L = s - len / 2f, R = s + len / 2f, T = mid - half, B = mid + half;
        float fade = q < 0.8f ? 1f : (1f - q) / 0.2f;
        canvas.save();
        canvas.clipRect(L, T, R, B);
        fxPaint.setStyle(Paint.Style.FILL);
        switch (mode) {
            case TabletBg.TECH: {   // scanline sweep with a faint trail over fine static lines
                float y = T + (B - T) * easeInOut(clamp01(q / 0.75f));
                fxPaint.setShader(null);
                fxPaint.setColor(0xFF5CFFD8);
                fxPaint.setAlpha(Math.round(26 * fade));
                float step = 4 * dp;
                for (float yy = T; yy < B; yy += step) canvas.drawRect(L, yy, R, yy + dp, fxPaint);
                fxPaint.setAlpha(Math.round(60 * fade));
                canvas.drawRect(L, y - 18 * dp, R, y, fxPaint);
                fxPaint.setAlpha(Math.round(220 * fade));
                canvas.drawRect(L, y - 1.2f * dp, R, y + 1.2f * dp, fxPaint);
                break;
            }
            case TabletBg.STARS: {  // a shooting star streaks across
                drawShine(canvas, L, R, T, B, mid, q, 0x38FFFFFF, band * 0.8f);
                float u = clamp01((q - 0.05f) / 0.6f);
                if (u > 0f && u < 1f) {
                    float sx = L + len * 0.1f, sy = T - 8 * dp, ex = L + len * 0.85f, ey = B + 8 * dp;
                    float e = easeOut(u);
                    float hx = sx + (ex - sx) * e, hy = sy + (ey - sy) * e;
                    float dx = ex - sx, dy = ey - sy, dl = (float) Math.hypot(dx, dy);
                    dx /= dl;
                    dy /= dl;
                    float tail = 120 * dp * (1f - 0.5f * u), su = (1f - u) * fade;
                    fxPaint.setShader(null);
                    fxPaint.setColor(0xFFFFFFFF);
                    fxPaint.setStrokeCap(Paint.Cap.ROUND);
                    for (int k = 0; k < 6; k++) {
                        float a0 = k / 6f, a1 = (k + 1) / 6f;
                        fxPaint.setStrokeWidth((2.6f - 2f * a0) * dp);
                        fxPaint.setAlpha(Math.round(230 * (1f - a0) * Math.min(1f, su * 3f)));
                        canvas.drawLine(hx - dx * tail * a0, hy - dy * tail * a0, hx - dx * tail * a1, hy - dy * tail * a1, fxPaint);
                    }
                    fxPaint.setAlpha(Math.round(255 * Math.min(1f, su * 3f)));
                    canvas.drawCircle(hx, hy, 2.4f * dp, fxPaint);
                }
                break;
            }
            case TabletBg.AURORA: {   // a soft glow pulse in the aurora colour (text glow pulses too)
                float k = (float) Math.sin(Math.PI * q);
                fxPaint.setShader(null);
                fxPaint.setColor(glowColor);
                fxPaint.setAlpha(Math.round(56 * k));
                canvas.drawRect(L, T, R, B, fxPaint);
                drawShine(canvas, L, R, T, B, mid, q, 0x50FFFFFF, band * 0.9f);
                break;
            }
            case TabletBg.WAVES: {   // ripple rings from the icon
                drawShine(canvas, L, R, T, B, mid, q, 0x48E0F6FF, band * 0.9f);
                float cx = iconR > 0f ? iconCx : L + iconGap + 24 * dp, cy = iconR > 0f ? iconCy : mid;
                float r0 = iconR > 0f ? iconR : 16 * dp;
                fxPaint.setShader(null);
                fxPaint.setStyle(Paint.Style.STROKE);
                fxPaint.setColor(0xFFCFF2FF);
                for (int k = 0; k < 2; k++) {
                    float u = clamp01((q - k * 0.22f) / 0.7f);
                    if (u <= 0f || u >= 1f) continue;
                    fxPaint.setStrokeWidth((2.5f * (1f - u) + 0.8f) * dp);
                    fxPaint.setAlpha(Math.round(190 * (1f - u)));
                    canvas.drawCircle(cx, cy, r0 + band * 0.85f * easeOut(u), fxPaint);
                }
                fxPaint.setStyle(Paint.Style.FILL);
                break;
            }
            case TabletBg.SKY:   // sunbeam by day, moonlight by night
                drawShine(canvas, L, R, T, B, mid, q, tabletBg.isDay() ? 0x8CFFD28A : 0x78C4D6FF, band * 1.4f);
                break;
            default:             // NONE / IMAGE: a white shine
                drawShine(canvas, L, R, T, B, mid, q, 0x70FFFFFF, band * 0.9f);
                break;
        }
        canvas.restore();
    }

    /** A slanted light band sweeping left → right (gradient built once per colour, moved by a matrix). */
    private void drawShine(Canvas canvas, float L, float R, float T, float B, float mid, float q, int color, float w) {
        float u = clamp01(q / 0.75f);
        if (u >= 1f) return;
        if (shineShader == null || shineShaderColor != color) {
            shineShader = new android.graphics.LinearGradient(0f, 0f, 1f, 0f,
                    new int[]{color & 0xFFFFFF, color, color & 0xFFFFFF}, null,
                    android.graphics.Shader.TileMode.CLAMP);
            shineShaderColor = color;
        }
        float slant = (B - T) * 0.5f;
        float x = L - w - slant + (R - L + 2 * w + 2 * slant) * easeInOut(u);
        fxMatrix.setScale(w, 1f);
        fxMatrix.postTranslate(x, 0f);
        fxMatrix.postSkew(-0.5f, 0f, 0f, mid);
        shineShader.setLocalMatrix(fxMatrix);
        fxPaint.setStyle(Paint.Style.FILL);
        fxPaint.setColor(0xFFFFFFFF);
        fxPaint.setShader(shineShader);
        canvas.drawRect(L, T, R, B, fxPaint);
        fxPaint.setShader(null);
    }

    private static float clamp01(float v) { return v < 0f ? 0f : (v > 1f ? 1f : v); }

    private static float easeOut(float t) { float k = 1f - clamp01(t); return 1f - k * k * k; }

    private static float easeInOut(float t) { t = clamp01(t); return t * t * (3f - 2f * t); }

    private static float easeOutBack(float t) {
        float k = clamp01(t) - 1f;
        return 1f + 2.70158f * k * k * k + 1.70158f * k * k;
    }

    private static int hash(int a, long b) {
        long h = a * 0x9E3779B97F4A7C15L + b * 0xC2B2AE3D27D4EB4FL;
        h ^= h >>> 29;
        h *= 0xBF58476D1CE4E5B9L;
        h ^= h >>> 32;
        return (int) h;
    }

    private static float luma(int c) {
        return (0.299f * ((c >> 16) & 255) + 0.587f * ((c >> 8) & 255) + 0.114f * (c & 255)) / 255f;
    }

    private static int scaleAlpha(int c, float f) {
        return (Math.round((c >>> 24) * clamp01(f)) << 24) | (c & 0xFFFFFF);
    }

    /** Colour blend without the boxing of ArgbEvaluator. */
    private static int mix(int a, int b, float t) {
        t = clamp01(t);
        int aa = a >>> 24, ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int ba = b >>> 24, br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return (Math.round(aa + (ba - aa) * t) << 24) | (Math.round(ar + (br - ar) * t) << 16)
                | (Math.round(ag + (bg - ag) * t) << 8) | Math.round(ab + (bb - ab) * t);
    }

    private long clockMinute = -1;
    private String clockText = "";

    /** "HH:mm" of right now, rebuilt once a minute. */
    private String nowClock() {
        long min = System.currentTimeMillis() / 60000;
        if (min != clockMinute) {
            clockMinute = min;
            clockText = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(new java.util.Date());
        }
        return clockText;
    }

    private void drawPager(Canvas canvas, float s, float tMin, float tMax) {
        if (pageCount <= 1) return;
        float mid = (tMin + tMax) / 2f;
        float y = mid + band / 2f - (infoNow.music ? 30 : 16) * dp;
        float r = 3 * dp, step = 11 * dp;
        float x0 = s - (pageCount - 1) * step / 2f;
        // a new page arrived meanwhile: its dot(s) swell and ring once
        float pp = pagerPulseAt < 0 ? 1f : (frameNow - pagerPulseAt) / (float) PAGER_PULSE_MS;
        boolean pulsing = pp >= 0f && pp < 1f;
        if (pulsing) fxRunning = true;
        else if (pp >= 1f) pagerPulseAt = -1;
        float wave = pulsing ? (float) Math.sin(Math.PI * pp) : 0f;
        for (int i = 0; i < pageCount; i++) {
            float k = pulsing && i >= pagerPulseFrom ? wave : 0f;
            float rr = (i == pageIndex ? r * 1.3f : r) * (1f + 0.7f * k);
            statusPaint.setStyle(Paint.Style.FILL);
            statusPaint.setColor(infoNow.text);
            statusPaint.setAlpha(i == pageIndex ? 255 : Math.round(90 + 165 * k));
            canvas.drawCircle(x0 + i * step, y, rr, statusPaint);
            if (k > 0f) {
                statusPaint.setStyle(Paint.Style.STROKE);
                statusPaint.setStrokeWidth(1.2f * dp);
                statusPaint.setAlpha(Math.round(150 * (1f - pp)));
                canvas.drawCircle(x0 + i * step, y, r * (1.4f + 2.6f * pp), statusPaint);
                statusPaint.setStyle(Paint.Style.FILL);
            }
        }
        statusPaint.setAlpha(255);
    }

    /** Top-left corner of the tablet: alert dot (red / yellow) and battery %. */
    private void drawStatus(Canvas canvas, float s, float tMin, float tMax) {
        if (alert == 0 && battery < 0) return;
        float len = tMax - tMin, mid = (tMin + tMax) / 2f;
        float cy = mid - band / 2f + 22 * dp;
        float x = Math.max(s - len / 2f, rowRange(s, mid, cy - mid)[0]) + 10 * dp;
        int ink = infoNow.text;
        if (alert != 0) {
            float r = 10 * dp;
            statusPaint.setStyle(Paint.Style.FILL);
            statusPaint.setColor(alert == 2 ? 0xFFE53935 : 0xFFFFC107);
            canvas.drawCircle(x + r, cy, r, statusPaint);
            // siren: a little dome with a base
            statusPaint.setColor(alert == 2 ? 0xFFFFFFFF : 0xFF2B2100);
            tmpRect.set(x + r - r * 0.45f, cy - r * 0.5f, x + r + r * 0.45f, cy + r * 0.4f);
            canvas.drawArc(tmpRect, 180, 180, true, statusPaint);
            canvas.drawRect(x + r - r * 0.6f, cy + r * 0.0f, x + r + r * 0.6f, cy + r * 0.45f, statusPaint);
            x += 2 * r + 8 * dp;
        }
        if (battery >= 0) {
            float bw = 18 * dp, bh = 10 * dp;
            statusPaint.setStyle(Paint.Style.STROKE);
            statusPaint.setStrokeWidth(1.5f * dp);
            statusPaint.setColor(ink);
            tmpRect.set(x, cy - bh / 2, x + bw, cy + bh / 2);
            canvas.drawRoundRect(tmpRect, 2.5f * dp, 2.5f * dp, statusPaint);
            statusPaint.setStyle(Paint.Style.FILL);
            canvas.drawRect(x + bw, cy - bh * 0.22f, x + bw + 2 * dp, cy + bh * 0.22f, statusPaint);
            statusPaint.setColor(battery <= 15 && !charging ? 0xFFE53935 : ink);
            tmpRect.set(x + 2 * dp, cy - bh / 2 + 2 * dp, x + 2 * dp + (bw - 4 * dp) * battery / 100f, cy + bh / 2 - 2 * dp);
            canvas.drawRect(tmpRect, statusPaint);
            timePaint.setColor(ink);
            timePaint.setAlpha(230);
            timePaint.setTextSize(13 * dp);
            timePaint.setTypeface(infoTitlePaint.getTypeface());
            canvas.drawText(battery + "%" + (charging ? " ⚡" : ""), x + bw + 6 * dp, cy + 4.5f * dp, timePaint);
        }
    }

    private static String clock(long ms) {
        long sec = ms / 1000;
        return (sec / 60) + ":" + (sec % 60 < 10 ? "0" : "") + (sec % 60);
    }

    private void drawSkip(Canvas canvas, float cx, float cy, float r, boolean forward) {
        float d = forward ? 1 : -1;
        ctlPath.reset();
        ctlPath.moveTo(cx - d * r * 0.7f, cy - r * 0.7f);
        ctlPath.lineTo(cx + d * r * 0.4f, cy);
        ctlPath.lineTo(cx - d * r * 0.7f, cy + r * 0.7f);
        ctlPath.close();
        canvas.drawPath(ctlPath, ctlPaint);
        float bx = cx + d * r * 0.55f;
        canvas.drawRect(Math.min(bx, bx + d * r * 0.22f), cy - r * 0.7f, Math.max(bx, bx + d * r * 0.22f), cy + r * 0.7f, ctlPaint);
    }

    private void drawPlayPause(Canvas canvas, float cx, float cy, float r, boolean playing) {
        if (playing) {
            canvas.drawRect(cx - r * 0.55f, cy - r * 0.7f, cx - r * 0.15f, cy + r * 0.7f, ctlPaint);
            canvas.drawRect(cx + r * 0.15f, cy - r * 0.7f, cx + r * 0.55f, cy + r * 0.7f, ctlPaint);
        } else {
            ctlPath.reset();
            ctlPath.moveTo(cx - r * 0.5f, cy - r * 0.75f);
            ctlPath.lineTo(cx + r * 0.75f, cy);
            ctlPath.lineTo(cx - r * 0.5f, cy + r * 0.75f);
            ctlPath.close();
            canvas.drawPath(ctlPath, ctlPaint);
        }
    }

    /** Which music control is under a touch on the centre stripe: 0 prev, 1 play/pause, 2 next, −1 none. */
    private int musicControlAt(int index, float x, float y) {
        if (alert != 0) {   // the alert dot in the top-left corner
            float s0 = slotS(index);
            visibleT(s0);
            float tMax0 = tRange[1] - capMargin;
            float t0 = (y - x) * INV_SQRT2;
            float across = sOf(x, y) - s0;   // negative = top side of the tablet
            if (tMax0 - t0 >= 0 && tMax0 - t0 < 56 * dp && across < -band / 2f + 48 * dp) return 4;
        }
        if (!infoNow.music) {
            if (infoNow.mini == null) return -1;
            float s0 = slotS(index);
            visibleT(s0);
            float tMin0 = tRange[0] + capMargin;
            float t0 = (y - x) * INV_SQRT2;
            return t0 - tMin0 >= 0 && t0 - tMin0 < 52 * dp + 24 * dp ? 3 : -1;   // the mini cover
        }
        float s = slotS(index);
        visibleT(s);
        float tMin = tRange[0] + capMargin, tMax = tRange[1] - capMargin;
        float t = (y - x) * INV_SQRT2;
        float fromLeft = tMax - t;                 // distance from the start (bottom-left end) of the stripe
        float fromRight = t - tMin;
        float btn = 44 * dp, gap = 10 * dp;
        if (fromLeft >= 0 && fromLeft < btn + 2 * gap) return 0;
        if (fromRight >= 0 && fromRight < btn + 1.5f * gap) return 2;
        if (fromRight >= 0 && fromRight < 2 * btn + 3 * gap) return 1;
        return -1;
    }

    private static CharSequence fit(String text, TextPaint p, float avail) {
        if (p.measureText(text) <= avail) return text;
        return TextUtils.ellipsize(text, p, avail, TextUtils.TruncateAt.END);
    }

    private void drawFlash(Canvas canvas, float s) {
        long t = android.os.SystemClock.uptimeMillis() - flashStart;
        if (t < 0) return;
        if (t > FLASH_MS) { flashKey = null; return; }
        float a = (float) Math.sin(Math.PI * t / FLASH_MS);
        flashPaint.setAlpha(Math.round(220 * a));
        float half = band / 2f, far = screenS() * 2f;
        tmpRect.set(s - half, -far, s + half, far);
        canvas.drawRect(tmpRect, flashPaint);
    }

    private void drawEdge(Canvas canvas, float s, String caption) {
        if (s < -edgeWidth || s > screenS() + edgeWidth) return;
        float far = screenS() * 2f;
        tmpRect.set(s - edgeWidth / 2f, -far, s + edgeWidth / 2f, far);
        canvas.drawRect(tmpRect, edgePaint);
        if (caption.isEmpty()) return;
        visibleT(s);
        float mid = (tRange[0] + tRange[1]) / 2f;
        canvas.save();
        canvas.rotate(-90f, s, mid);
        canvas.drawText(caption, s, mid + sectionBaseline, sectionPaint);
        canvas.restore();
    }

    private void drawDivider(Canvas canvas, float s, String caption, boolean before) {
        if (s < 0 || s > screenS()) return;
        visibleT(s);
        canvas.drawLine(s, tRange[0], s, tRange[1], dividerPaint);
        if (caption.isEmpty()) return;
        float mid = (tRange[0] + tRange[1]) / 2f;
        canvas.save();
        canvas.rotate(-90f, s, mid);
        // caption sits on the side of the section it names
        float off = before ? -6 * dp : 6 * dp - sectionPaint.ascent();
        canvas.drawText(caption, s, mid + off, sectionPaint);
        canvas.restore();
    }

    // ---- "now playing" bars and notification counts on app stripes ----

    private String playingPkg;
    private java.util.Map<String, Integer> notifCounts = new java.util.HashMap<>();
    private final Paint eqPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgeText = new Paint(Paint.ANTI_ALIAS_FLAG);

    /** Package of the app whose music is playing (null = none): its stripe gets little dancing bars. */
    public void setPlayingPackage(String pkg) {
        if (java.util.Objects.equals(pkg, playingPkg)) return;
        playingPkg = pkg;
        invalidate();
    }

    /** Unread notifications per package: a small counter at the stripe's screen edge. */
    public void setNotificationCounts(java.util.Map<String, Integer> counts) {
        if (counts.equals(notifCounts)) return;
        notifCounts = counts;
        invalidate();
    }

    private String mediaPkg;
    private boolean mediaPlaying;
    private final android.graphics.Path playPath = new android.graphics.Path();

    /** The player app (its stripe shows dancing bars while playing, ▶ while paused; tap = play/pause). */
    public void setMediaPackage(String pkg, boolean playing) {
        if (java.util.Objects.equals(pkg, mediaPkg) && playing == mediaPlaying) return;
        mediaPkg = pkg;
        mediaPlaying = playing;
        playingPkg = playing ? pkg : null;
        invalidate();
    }

    private void drawPlayGlyph(Canvas canvas, float x, float mid, int color) {
        float h = 9 * dp;
        playPath.reset();
        playPath.moveTo(x + 4 * dp, mid - h);
        playPath.lineTo(x + 4 * dp + h * 1.6f, mid);
        playPath.lineTo(x + 4 * dp, mid + h);
        playPath.close();
        eqPaint.setColor(color);
        canvas.drawPath(playPath, eqPaint);
    }

    private void drawEqualizer(Canvas canvas, float x, float mid, int color) {
        long now = android.os.SystemClock.uptimeMillis();
        float bw = 3.5f * dp, gap = 3f * dp, base = mid + 9 * dp, maxH = 18 * dp;
        eqPaint.setColor(color);
        for (int i = 0; i < 4; i++) {
            double ph = now / (170.0 + i * 37) + i * 1.7;
            float h = (float) (0.25 + 0.75 * Math.abs(Math.sin(ph) * Math.cos(ph * 0.53))) * maxH;
            float bx = x + i * (bw + gap);
            tmpRect.set(bx, base - h, bx + bw, base);
            canvas.drawRoundRect(tmpRect, bw / 2, bw / 2, eqPaint);
        }
        scheduleTick(90);   // ~11 fps, only while something plays and the stripe is drawn
    }

    private String newLabel = "NEW";
    public void setNewLabel(String s) { newLabel = s; }

    /** Small rounded label ending at `right` (install % or "new"). */
    private void drawPill(Canvas canvas, float right, float cy, String t, int stripe, int ink) {
        badgeText.setTextSize(10.5f * dp);
        badgeText.setFakeBoldText(true);
        badgeText.setTextAlign(Paint.Align.CENTER);
        float tw = badgeText.measureText(t), h = 9 * dp, w = tw + 12 * dp;
        badgePaint.setColor(ink);
        tmpRect.set(right - w, cy - h, right, cy + h);
        canvas.drawRoundRect(tmpRect, h, h, badgePaint);
        badgeText.setColor(stripe | 0xFF000000);
        canvas.drawText(t, right - w / 2, cy - (badgeText.ascent() + badgeText.descent()) / 2, badgeText);
    }

    private void drawBadge(Canvas canvas, float cx, float cy, int n, int stripe, int ink) {
        String t = n > 99 ? "99+" : String.valueOf(n);
        badgeText.setTextSize(11 * dp);
        badgeText.setFakeBoldText(true);
        badgeText.setTextAlign(Paint.Align.CENTER);
        float r = 9 * dp, w = Math.max(0f, badgeText.measureText(t) - 8 * dp);
        badgePaint.setColor(ink);
        tmpRect.set(cx - r - w / 2, cy - r, cx + r + w / 2, cy + r);
        canvas.drawRoundRect(tmpRect, r, r, badgePaint);
        badgeText.setColor(stripe | 0xFF000000);
        canvas.drawText(t, cx, cy - (badgeText.ascent() + badgeText.descent()) / 2, badgeText);
    }

    private void drawStripe(Canvas canvas, AppEntry app, float s) {
        app.hitT0 = app.hitT1 = Float.NaN;   // no icon drawn (yet): no "swipe from the icon"
        float half = band / 2f;
        float far = screenS() * 2f;
        // The stripe runs past both screen edges, so there are no empty corners.
        tmpRect.set(s - half, -far, s + half, far);
        int stripeC = stripeColor(app), ink = stripeInk(app);
        bandPaint.setColor(stripeC);
        canvas.drawRect(tmpRect, bandPaint);

        // Icon + label go on the part of the centre line that is on screen.
        visibleT(s);
        float tMin = tRange[0] + capMargin;
        float tMax = tRange[1] - capMargin;

        float length = tMax - tMin;
        if (length < iconSize + 2 * iconGap) return;
        float avail = length - 3 * iconGap - iconSize;
        float mid = (tMin + tMax) / 2f;

        textPaint.setColor(ink);
        if (app.labelWidth < 0) app.labelWidth = textPaint.measureText(app.label);
        CharSequence label;
        float textW;
        if (avail <= 40 * dp) {
            label = "";
            textW = 0f;
        } else if (app.labelWidth <= avail) {
            label = app.label;                       // common case: no allocation
            textW = app.labelWidth;
        } else {
            int bucket = (int) (avail / (6 * dp));   // quantised so we re-ellipsize rarely
            if (bucket != app.ellBucket) {
                app.ellLabel = TextUtils.ellipsize(app.label, textPaint, bucket * 6 * dp, TextUtils.TruncateAt.END);
                app.ellWidth = textPaint.measureText(app.ellLabel, 0, app.ellLabel.length());
                app.ellBucket = bucket;
            }
            label = app.ellLabel;
            textW = app.ellWidth;
        }
        float groupW = iconSize + (textW > 0 ? iconGap + textW : 0f);
        // folder: up to 4 small member icons + "›" after the label, only as many as fit
        List<AppEntry> members = app.folderId != null ? folderIcons.get(app.folderId) : null;
        int memberN = 0;
        float mSize = iconSize * 0.55f, mGap = iconSize * 0.18f, chevW = 0f;
        if (members != null && !members.isEmpty()) {
            chevW = textPaint.measureText("›");
            float room = avail - textW - iconGap;
            int max = Math.min(4, members.size());
            while (max > 0 && iconGap + max * mSize + (max - 1) * mGap + mGap + chevW > room) max--;
            memberN = max;
            if (memberN > 0) groupW += iconGap + memberN * mSize + (memberN - 1) * mGap + mGap + chevW;
        }
        app.hitT0 = mid - groupW / 2f;
        app.hitT1 = mid + groupW / 2f;
        if (app.installing()) {
            // the part not installed yet is darker; the filled part grows from the stripe's start
            float len = tMax - tMin, edgeT = tMax - len * Math.min(1f, app.progress);
            bandPaint.setColor(0x73000000);
            tmpRect.set(s - half, -far, s + half, edgeT);
            canvas.drawRect(tmpRect, bandPaint);
        }

        canvas.save();
        canvas.rotate(-90f, s, mid);                 // text reads bottom-left → top-right
        float x0 = s - groupW / 2f;
        iconRect.set(x0, mid - iconSize / 2f, x0 + iconSize, mid + iconSize / 2f);
        if (app.icon != null) {
            if (ovF < 1f) {
                iconPaint.setAlpha(Math.round(255 * (1f - ovF)));
                iconPaint.setColorFilter(app.iconFilter());
                canvas.drawBitmap(app.icon, null, iconRect, iconPaint);
            }
            if (ovF > 0f) {   // cross-fade into the album-coloured icon
                iconPaint.setAlpha(Math.round(255 * ovF));
                iconPaint.setColorFilter(app.glyph ? ovGlyph : ovDuo);
                canvas.drawBitmap(app.icon, null, iconRect, iconPaint);
            }
            iconPaint.setAlpha(255);
            iconPaint.setColorFilter(null);
        }
        if (textW > 0) {
            canvas.drawText(label, 0, label.length(), x0 + iconSize + iconGap, mid + baselineOffset, textPaint);
        }
        if (memberN > 0) {
            float mx = x0 + iconSize + (textW > 0 ? iconGap + textW : 0f) + iconGap;
            int drawn = 0;
            for (int k = 0; k < members.size() && drawn < memberN; k++) {
                AppEntry mem = members.get(k);
                if (mem == null || mem.icon == null) continue;
                iconRect.set(mx, mid - mSize / 2f, mx + mSize, mid + mSize / 2f);
                iconPaint.setAlpha(255);
                iconPaint.setColorFilter(ovF > 0.5f ? (mem.glyph ? ovGlyph : ovDuo) : mem.iconFilter());
                canvas.drawBitmap(mem.icon, null, iconRect, iconPaint);
                mx += mSize + mGap;
                drawn++;
            }
            iconPaint.setColorFilter(null);
            if (drawn > 0) canvas.drawText("›", mx, mid + baselineOffset, textPaint);
        }
        String pkg = app.component.getPackageName();
        float rightEnd = s + mid - tMin;
        if (pkg.equals(mediaPkg)) {
            float ex = Math.min(x0 + groupW + 12 * dp, rightEnd - 60 * dp);
            // tap target along the stripe (reading x → stripe t = s + mid − x)
            app.eqT1 = s + mid - ex + 8 * dp;
            app.eqT0 = s + mid - (ex + 26 * dp) - 8 * dp;
            if (mediaPlaying) drawEqualizer(canvas, ex, mid, ink);
            else drawPlayGlyph(canvas, ex, mid, ink);
        } else app.eqT0 = app.eqT1 = Float.NaN;
        Integer cnt = notifCounts.get(pkg);
        if (app.installing()) drawPill(canvas, rightEnd - 8 * dp, mid, Math.round(app.progress * 100) + "%", stripeC, ink);
        else if (cnt != null && cnt > 0) drawBadge(canvas, rightEnd - 16 * dp, mid, cnt, stripeC, ink);
        else if (app.fresh) drawPill(canvas, rightEnd - 8 * dp, mid, newLabel, stripeC, ink);
        canvas.restore();
    }

    // ---- touch ----------------------------------------------------------

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        boolean handled = gestures.onTouchEvent(e);
        int action = e.getActionMasked();
        if (action == MotionEvent.ACTION_POINTER_DOWN) {
            // two fingers: plain scrolling only, never a panel swipe / tablet page / dismiss
            if (touchMode == 3) animateDismiss(false);
            multiTouch = true;
            touchMode = 1;
        }
        if (action == MotionEvent.ACTION_UP && touchMode == 2 && !multiTouch) {
            float along = ((e.getX() - downX) - (e.getY() - downY)) * INV_SQRT2; // + = towards top-right
            if (Math.abs(along) >= cornerMin && listener != null) {
                if (downOnTablet) listener.onTabletSwipe(along > 0 ? 1 : -1);   // page the tablet
                else if (downIconApp != null && strictAlong(e) && listener.onAppSwipe(downIconApp)) {
                    confirmHaptic();
                    int fi = items.indexOf(downIconApp);
                    if (fi >= 0) {
                        flashKey = downIconApp.key;
                        flashIndex = fi;
                        flashStart = android.os.SystemClock.uptimeMillis();
                        postInvalidateOnAnimation();
                    }
                }
                else listener.onCornerSwipe(along > 0 ? 1 : -1);
            }
        }
        if (touchMode == 3 && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
            animateDismiss(action == MotionEvent.ACTION_UP && !multiTouch && dismissDrag > 56 * dp);
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) touchMode = 0;
        return handled || super.onTouchEvent(e);
    }

    @Override
    public void computeScroll() {
        if (scroller.computeScrollOffset()) {
            scroll = scroller.getCurrX();
            clampScroll();
            postInvalidateOnAnimation();
        }
        if (scroller.isFinished()) flinging = false;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        scroller.forceFinished(true);
        flinging = false;
        float oldSpacing = spacing;
        float oldMiddle = scroll + (oldw + oldh) * INV_SQRT2 / 2f;
        computeSizes(w, h);
        if (pendingCenter || oldw == 0) {
            pendingCenter = false;
            scroll = centerScroll();
        } else {
            // keep the same stripe in the middle after rotation
            scroll = oldMiddle / oldSpacing * spacing - screenS() / 2f;
        }
        clampScroll();
    }

    private final class Gestures extends GestureDetector.SimpleOnGestureListener {
        @Override public boolean onDown(MotionEvent e) {
            wasFlinging = flinging && !scroller.isFinished();
            flinging = false;
            scroller.forceFinished(true);
            multiTouch = false;
            if (dismissAnim != null) { cancelDismissAnim(); dismissDrag = 0f; invalidate(); }
            downX = e.getX();
            downY = e.getY();
            touchMode = 0;
            int di = indexAt(downX, downY);
            downOnTabletAny = di >= 0 && items.get(di).info;
            downIconApp = null;
            if (false && di >= 0 && !items.get(di).info && !items.get(di).installing()) {
                AppEntry a = items.get(di);
                float t = (downY - downX) * INV_SQRT2, slack = 10 * dp;
                // the icon itself only (it sits at the hitT1 end), not the whole label
                if (t >= a.hitT1 - iconSize - slack && t <= a.hitT1 + slack) downIconApp = a;
            }
            downOnTablet = downOnTabletAny && pageCount > 1;
            return true;
        }

        @Override public boolean onScroll(MotionEvent e1, MotionEvent e2, float dx, float dy) {
            if (touchMode == 0) {
                float tx = e2.getX() - downX, ty = e2.getY() - downY;
                if (tx * tx + ty * ty < (16 * dp) * (16 * dp)) {
                    // not sure yet: scroll a little anyway unless it looks like a panel swipe
                    if (panelSwipe(tx, ty)) return true;
                } else if (dismissSwipe(tx, ty)) {
                    // down on a notification on the tablet: swipe it away instead of scrolling / panels
                    touchMode = 3;
                    dismissTarget = infoNow;
                } else {
                    touchMode = panelSwipe(tx, ty) ? 2 : 1;
                }
            }
            if (touchMode == 2) return true;   // swipe along the stripes: corner panel
            if (touchMode == 3) {
                dismissDrag = Math.max(0f, (e2.getX() - downX + e2.getY() - downY) * INV_SQRT2);
                invalidate();
                return true;
            }
            scroll += (dx + dy) * INV_SQRT2;
            clampScroll();
            invalidate();
            return true;
        }

        /**
         * Pushing a notification off the tablet. Portrait: down across the stripes, as long as it is
         * not a panel swipe (unchanged behaviour). Landscape: mostly straight down (where a vertical
         * swipe would otherwise open a panel).
         */
        private boolean dismissSwipe(float tx, float ty) {
            if (!downOnTabletAny || !tabletDismissable || tx + ty <= 0) return false;
            if (Math.abs(tx - ty) > Math.abs(tx + ty) * 2.4f) return false;   // strictly along: paging / corner
            // landscape: straight down pages the tablet, so dismiss is the down-right diagonal (across the stripes)
            if (getWidth() > getHeight()) return tx > 0 && ty > 0 && Math.abs(tx + ty) > Math.abs(tx - ty) * 2.4f;
            return !(Math.abs(tx) > Math.abs(ty) * 1.3f);
        }

        /** Along the stripes, or simply left/right: opens a corner panel (or pages the tablet). */
        private boolean panelSwipe(float tx, float ty) {
            float along = Math.abs(tx - ty), across = Math.abs(tx + ty);
            if (along > across * 2.4f) return true;
            // portrait: left/right opens the panels, up/down scrolls; landscape (tablets): the other way round
            return getWidth() > getHeight() ? Math.abs(ty) > Math.abs(tx) * 1.3f : Math.abs(tx) > Math.abs(ty) * 1.3f;
        }

        @Override public boolean onFling(MotionEvent e1, MotionEvent e2, float vx, float vy) {
            if (touchMode == 2 || touchMode == 3) return true;
            int v = Math.round(-(vx + vy) * INV_SQRT2);
            scroller.fling(Math.round(scroll), 0, v, 0,
                    Math.round(minScroll()), Math.round(maxScroll()), 0, 0);
            flinging = !scroller.isFinished();
            postInvalidateOnAnimation();
            return true;
        }

        @Override public boolean onSingleTapUp(MotionEvent e) {
            if (wasFlinging) return true;            // a tap during a fling only stops it
            int i = indexAt(e.getX(), e.getY());
            if (i < 0 || listener == null) return false;
            if (items.get(i).info) {
                int ctl = musicControlAt(i, e.getX(), e.getY());
                if (ctl >= 0) { performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); listener.onMusicControl(ctl); }
                else listener.onInfoClick();
                return true;
            }
            int r = Math.round(band / 2f);
            Rect bounds = new Rect(Math.round(e.getX()) - r, Math.round(e.getY()) - r,
                    Math.round(e.getX()) + r, Math.round(e.getY()) + r);
            AppEntry app = items.get(i);
            if (mediaPkg != null && mediaPkg.equals(app.component.getPackageName())) {
                float tt = (e.getY() - e.getX()) * INV_SQRT2;
                if (tt >= app.eqT0 && tt <= app.eqT1) {   // the bars / ▶ on the player's stripe
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    listener.onStripePlayPause(app);
                    return true;
                }
            }
            if (pendingTap != null && pendingApp != null && pendingApp.key.equals(app.key)) {
                // second tap on the same stripe: the app's quick action instead of opening it
                removeCallbacks(pendingTap);
                pendingTap = null;
                pendingApp = null;
                if (listener.onAppSwipe(app)) {
                    confirmHaptic();
                    flashKey = app.key; flashIndex = i;
                    flashStart = android.os.SystemClock.uptimeMillis();
                    postInvalidateOnAnimation();
                } else listener.onLaunch(app, DiagonalView.this, bounds);
                return true;
            }
            if (pendingTap != null) { removeCallbacks(pendingTap); pendingTap.run(); }   // other stripe: open the first now
            pendingApp = app;
            pendingTap = () -> {
                pendingTap = null;
                pendingApp = null;
                if (listener != null) listener.onLaunch(app, DiagonalView.this, bounds);
            };
            postDelayed(pendingTap, DOUBLE_TAP_MS);
            return true;
        }

        @Override public void onLongPress(MotionEvent e) {
            cancelPendingTap();
            if (wasFlinging) return;               // holding to stop a fling is not a long press
            int i = indexAt(e.getX(), e.getY());
            if (i < 0 || listener == null) return;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            if (items.get(i).info) { listener.onInfoLongPress(); return; }
            listener.onLongPress(items.get(i));
        }
    }
}

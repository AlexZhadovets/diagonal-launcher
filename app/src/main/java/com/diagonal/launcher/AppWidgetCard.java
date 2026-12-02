package com.diagonal.launcher;

import android.appwidget.AppWidgetHost;
import android.appwidget.AppWidgetHostView;
import android.appwidget.AppWidgetProviderInfo;
import android.content.Context;
import android.os.Build;
import android.os.Bundle;
import android.util.SizeF;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/** Real Android home-screen widgets (other apps' AppWidgets) shown inside Diagonal's slanted cards. */
final class AppWidgetCard {

    static final int HOST_ID = 0x0D1A;

    private AppWidgetCard() { }

    /** Our host: creates {@link HostView}s and reports provider changes (app updated / removed). */
    static final class Host extends AppWidgetHost {
        private Runnable onProvidersChanged;

        Host(Context c) { super(c.getApplicationContext(), HOST_ID); }

        void setOnProvidersChanged(Runnable r) { onProvidersChanged = r; }

        @Override
        protected AppWidgetHostView onCreateView(Context context, int appWidgetId, AppWidgetProviderInfo info) {
            return new HostView(context);
        }

        @Override
        protected void onProvidersChanged() {
            if (onProvidersChanged != null) onProvidersChanged.run();
        }
    }

    /**
     * The widget view. Sees every touch (dispatchTouchEvent, so a scrolling list inside can't hide
     * the moves from it) to detect a long press for the card menu; everything else goes to the widget.
     */
    static final class HostView extends AppWidgetHostView {
        private final float dp;
        private final int slop;
        private Runnable onLongPress;
        private boolean longPressed;
        private float downX, downY;
        private int sentW = -1, sentH = -1;

        HostView(Context c) {
            super(c);
            dp = c.getResources().getDisplayMetrics().density;
            slop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        void setOnLongPress(Runnable r) { onLongPress = r; }

        private final Runnable longPressCheck = () -> {
            if (onLongPress == null || !isAttachedToWindow()) return;
            longPressed = true;
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
            long now = android.os.SystemClock.uptimeMillis();
            MotionEvent cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0, 0, 0);
            super.dispatchTouchEvent(cancel);   // the widget must not see the release as a tap
            cancel.recycle();
            onLongPress.run();
        };

        @Override
        public boolean dispatchTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    longPressed = false;
                    downX = e.getX();
                    downY = e.getY();
                    removeCallbacks(longPressCheck);
                    postDelayed(longPressCheck, ViewConfiguration.getLongPressTimeout());
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (Math.abs(e.getX() - downX) > slop || Math.abs(e.getY() - downY) > slop) {
                        removeCallbacks(longPressCheck);
                    }
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    removeCallbacks(longPressCheck);
                    break;
                default: break;
            }
            if (longPressed) return true;   // swallow the rest of a long-pressed gesture
            try {
                super.dispatchTouchEvent(e);
            } catch (RuntimeException ignored) { }   // a broken widget must not crash the launcher
            return true;   // keep the gesture here so the long press can be detected
        }

        @Override
        protected void onDetachedFromWindow() {
            removeCallbacks(longPressCheck);
            super.onDetachedFromWindow();
        }

        @Override
        protected void onSizeChanged(int w, int h, int ow, int oh) {
            super.onSizeChanged(w, h, ow, oh);
            if (w > 0 && h > 0) post(() -> sendSize(w, h));
        }

        /** Tells the provider how big it is (in dp), so it can pick a matching layout. */
        void sendSize(int wPx, int hPx) {
            int w = Math.round(wPx / dp), h = Math.round(hPx / dp);
            if (w <= 0 || h <= 0 || (w == sentW && h == sentH)) return;
            sentW = w;
            sentH = h;
            try {
                if (Build.VERSION.SDK_INT >= 31) {
                    List<SizeF> sizes = new ArrayList<>();
                    sizes.add(new SizeF(w, h));
                    updateAppWidgetSize(new Bundle(), sizes);
                } else {
                    updateAppWidgetSize(null, w, h, w, h);
                }
            } catch (RuntimeException ignored) { }
        }

        @Override
        protected void dispatchDraw(android.graphics.Canvas canvas) {
            try { super.dispatchDraw(canvas); } catch (RuntimeException ignored) { }
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            try { super.onLayout(changed, l, t, r, b); } catch (RuntimeException ignored) { }
        }

        @Override
        protected View getErrorView() { return errorView(getContext()); }
    }

    /** Shown when a widget can't be inflated / created. */
    static View errorView(Context c) {
        TextView t = new TextView(c);
        t.setText(c.getString(R.string.w_error));
        t.setTextColor(0xAAFFFFFF);
        t.setTextSize(14);
        t.setGravity(Gravity.CENTER);
        return t;
    }
}

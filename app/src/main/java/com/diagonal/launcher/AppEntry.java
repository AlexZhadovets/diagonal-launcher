package com.diagonal.launcher;

import android.content.ComponentName;
import android.graphics.Bitmap;

/** One launchable app shown as a diagonal line. */
final class AppEntry {
    final ComponentName component;
    final String label;
    final Bitmap icon;
    int color;
    int textColor;
    /** Auto colour picked from the icon (color may be overridden by the user). */
    int autoColor;
    /** Icon is a one-colour glyph (two-tone icon): it is tinted with textColor and its colour can be changed. */
    boolean glyph;
    final String key;
    /** The smart centre stripe (clock / weather / notification / music), not an app. */
    final boolean info;

    private static final android.graphics.ColorFilter INK_WHITE =
            new android.graphics.PorterDuffColorFilter(0xFFFFFFFF, android.graphics.PorterDuff.Mode.SRC_IN);
    private static final android.graphics.ColorFilter INK_DARK =
            new android.graphics.PorterDuffColorFilter(0xFF111111, android.graphics.PorterDuff.Mode.SRC_IN);

    /** Two-colour theme (0 = off): every stripe gets themeBg, every icon and label themeFg. */
    static int themeBg, themeFg;
    private static android.graphics.ColorFilter themeGlyph, themeDuo;

    static void setTheme(int bg, int fg) {
        themeBg = bg; themeFg = fg;
        if (bg == 0) { themeGlyph = null; themeDuo = null; return; }
        themeGlyph = glyphFilter(fg);
        themeDuo = duoFilter(bg, fg);
    }

    static android.graphics.ColorFilter glyphFilter(int fg) {
        return new android.graphics.PorterDuffColorFilter(fg, android.graphics.PorterDuff.Mode.SRC_IN);
    }

    /** Detailed icons: brightness mapped from the background colour (dark) to the ink colour (light). */
    static android.graphics.ColorFilter duoFilter(int bg, int fg) {
        float[] m = new float[20];
        int[] b = {(bg >> 16) & 255, (bg >> 8) & 255, bg & 255};
        int[] f = {(fg >> 16) & 255, (fg >> 8) & 255, fg & 255};
        for (int c = 0; c < 3; c++) {
            float k = (f[c] - b[c]) / 255f;
            m[c * 5] = 0.299f * k; m[c * 5 + 1] = 0.587f * k; m[c * 5 + 2] = 0.114f * k; m[c * 5 + 4] = b[c];
        }
        m[18] = 1f;
        return new android.graphics.ColorMatrixColorFilter(m);
    }

    /** Colour filter for drawing the icon (glyphs follow the text colour). */
    android.graphics.ColorFilter iconFilter() {
        if (themeBg != 0) return glyph ? themeGlyph : themeDuo;
        if (!glyph) return null;
        return textColor == 0xFFFFFFFF ? INK_WHITE : INK_DARK;
    }

    /** Install progress 0..1 while the app is being installed (a placeholder stripe), else -1. */
    float progress = -1f;
    /** First install time (ms); recently installed apps get a "new" mark until first opened. */
    long installedAt;
    boolean fresh;
    /** Where icon + label sit along the stripe (t range), for "swipe from the icon". */
    float hitT0, hitT1;
    /** Where the play/pause mark sits on a player's stripe (NaN = none). */
    float eqT0 = Float.NaN, eqT1 = Float.NaN;

    boolean installing() { return progress >= 0f; }

    /** Non-null for a folder stripe: its id in the "folders" setting. */
    String folderId;
    String folderSig;   // name + members: rebuild the mosaic only when it changes

    // Text-measurement cache used by DiagonalView (UI thread only).
    float labelWidth = -1f;
    CharSequence ellLabel;
    float ellWidth;
    int ellBucket = -1;

    AppEntry(ComponentName component, String label, Bitmap icon, int color, int textColor) {
        this.component = component;
        this.label = label;
        this.icon = icon;
        this.color = color;
        this.textColor = textColor;
        this.autoColor = color;
        this.key = component.flattenToString();
        this.info = false;
    }

    AppEntry(ComponentName placeholder) {
        this.component = placeholder;
        this.label = "";
        this.icon = null;
        this.color = 0xFF16161C;
        this.textColor = 0xFFFFFFFF;
        this.key = "info";
        this.info = true;
    }
}

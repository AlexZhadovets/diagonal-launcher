package com.diagonal.launcher;

import android.graphics.Bitmap;
import android.graphics.Color;

/**
 * Works out an app's MAIN colour and a one-colour "glyph" of its icon.
 *
 * - Icon on a coloured or dark tile (Telegram, TikTok): stripe = tile colour.
 * - Icon on a white/light-grey tile (DeepSeek, YouTube): stripe = the icon's main
 *   brand colour (blue, red…), so there is not a sea of white stripes.
 * The glyph keeps everything that is not the tile background and paints it in the
 * text colour, e.g. DeepSeek → white whale on a blue stripe.
 */
final class ColorExtractor {

    static final class Result {
        final int color;
        final int textColor;
        final Bitmap glyph;
        boolean isGlyph;

        Result(int color, int textColor, Bitmap glyph) {
            this.color = color;
            this.textColor = textColor;
            this.glyph = glyph;
        }
    }

    private static final int PROBES_PER_SIDE = 16;
    private static final int BUCKETS = 36;
    private static final int NONE = 0;

    private ColorExtractor() {}

    static Result analyze(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);

        int bg = edgeColor(px, w, h);
        if (bg == NONE) return new Result(Color.DKGRAY, 0xFFFFFFFF, bmp);
        boolean bgLight = lum(bg) > 0.78 && sat(bg) < 0.2;

        // Pass 1: most common foreground colour (everything clearly not the tile).
        int step = Math.max(1, Math.min(w, h) / 48);
        int[] counts = new int[512];
        long[] rS = new long[512], gS = new long[512], bS = new long[512];
        int opaque = 0, nearBg = 0;
        for (int y = 0; y < h; y += step) {
            for (int x = 0; x < w; x += step) {
                int c = px[y * w + x];
                if (Color.alpha(c) < 200) continue;
                opaque++;
                if (dist(c, bg) < 90) { nearBg++; continue; }
                int q = ((Color.red(c) >> 5) << 6) | ((Color.green(c) >> 5) << 3) | (Color.blue(c) >> 5);
                counts[q]++; rS[q] += Color.red(c); gS[q] += Color.green(c); bS[q] += Color.blue(c);
            }
        }
        int best = -1;
        for (int q = 0; q < 512; q++) if (counts[q] > 0 && (best < 0 || counts[q] > counts[best])) best = q;
        if (best < 0 || opaque == 0) return new Result(bg, textColorFor(bg), bmp); // flat tile

        int fgColor = Color.rgb((int) (rS[best] / counts[best]), (int) (gS[best] / counts[best]),
                (int) (bS[best] / counts[best]));

        // Pass 2: is the icon just "tile + one colour"? Gradients, photos and
        // multi-colour logos (Chrome, Instagram, games) are not.
        int nearFg = 0;
        for (int y = 0; y < h; y += step) {
            for (int x = 0; x < w; x += step) {
                int c = px[y * w + x];
                if (Color.alpha(c) < 200 || dist(c, bg) < 90) continue;
                if (dist(c, fgColor) < 100) nearFg++;
            }
        }
        boolean twoTone = (nearBg + nearFg) >= opaque * 0.9f && nearFg > 0;

        if (twoTone && bgLight) {
            // DeepSeek / YouTube style: stripe takes the logo colour, logo becomes a white glyph.
            int text = textColorFor(fgColor);
            Bitmap glyph = makeGlyph(px, w, h, bg, 0xFFFFFFFF);   // white mask, tinted when drawn
            Result r = new Result(fgColor, text, glyph != null ? glyph : bmp);
            r.isGlyph = glyph != null;
            return r;
        }
        // Old scheme: stripe = the icon's tile colour, icon drawn as is.
        return new Result(bg, textColorFor(bg), bmp);
    }

    /** Pixels far from the tile background become the text colour; the rest transparent. */
    private static Bitmap makeGlyph(int[] px, int w, int h, int bg, int ink) {
        int[] out = new int[w * h];
        int inkRgb = ink & 0x00FFFFFF;
        int covered = 0;
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int a = Color.alpha(c);
            if (a == 0) continue;
            float keep = bg == NONE ? 1f : smooth(60f, 150f, dist(c, bg));
            int na = Math.round(a * keep);
            if (na > 0) {
                out[i] = (na << 24) | inkRgb;
                if (na > 128) covered++;
            }
        }
        if (covered < px.length / 40) return null;
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888);
    }

    /** Colour of the icon's outer opaque edge (its tile), or NONE. */
    private static int edgeColor(int[] px, int w, int h) {
        int inset = Math.max(2, Math.min(w, h) / 30);
        int[] samples = new int[PROBES_PER_SIDE * 4];
        int n = 0;
        for (int k = 0; k < PROBES_PER_SIDE; k++) {
            float f = 0.1f + 0.8f * k / (PROBES_PER_SIDE - 1);
            int x = Math.round(f * (w - 1)), y = Math.round(f * (h - 1));
            n = probe(px, w, h, x, 0, 0, 1, inset, samples, n);
            n = probe(px, w, h, x, h - 1, 0, -1, inset, samples, n);
            n = probe(px, w, h, 0, y, 1, 0, inset, samples, n);
            n = probe(px, w, h, w - 1, y, -1, 0, inset, samples, n);
        }
        if (n == 0) return NONE;
        int[] counts = new int[4096];
        int best = quant(samples[0]);
        for (int i = 0; i < n; i++) {
            int q = quant(samples[i]);
            if (++counts[q] > counts[best]) best = q;
        }
        long r = 0, g = 0, b = 0;
        int m = 0;
        for (int i = 0; i < n; i++) {
            if (quant(samples[i]) != best) continue;
            int c = samples[i];
            r += Color.red(c); g += Color.green(c); b += Color.blue(c); m++;
        }
        return Color.rgb((int) (r / m), (int) (g / m), (int) (b / m));
    }

    private static int probe(int[] px, int w, int h, int x, int y, int dx, int dy, int inset, int[] out, int n) {
        int limit = Math.max(w, h) / 2;
        for (int s = 0; s < limit; s++) {
            int cx = x + dx * s, cy = y + dy * s;
            if (cx < 0 || cy < 0 || cx >= w || cy >= h) return n;
            if (Color.alpha(px[cy * w + cx]) >= 200) {
                int ix = Math.max(0, Math.min(w - 1, cx + dx * inset));
                int iy = Math.max(0, Math.min(h - 1, cy + dy * inset));
                int c = px[iy * w + ix];
                if (Color.alpha(c) >= 200) out[n++] = c | 0xFF000000;
                return n;
            }
        }
        return n;
    }

    private static int quant(int c) {
        return ((Color.red(c) >> 4) << 8) | ((Color.green(c) >> 4) << 4) | (Color.blue(c) >> 4);
    }

    /**
     * The cover's most striking colour (album art): the hue family with the most saturated, not-too-dark
     * pixels, rather than the dominant colour, which on most covers is a black or dark background.
     * Returns 0 when the picture has no real colour (black-and-white covers).
     */
    static int vibrant(Bitmap bmp) {
        int w = bmp.getWidth(), h = bmp.getHeight();
        int[] px = new int[w * h];
        bmp.getPixels(px, 0, w, 0, 0, w, h);
        float[] hsv = new float[3];
        float[] score = new float[12];
        float[] sr = new float[12], sg = new float[12], sb = new float[12];
        int[] cnt = new int[12];
        for (int c : px) {
            if (Color.alpha(c) < 200) continue;
            Color.colorToHSV(c, hsv);
            if (hsv[1] < 0.28f || hsv[2] < 0.22f) continue;     // greys, blacks
            int b = Math.min(11, (int) (hsv[0] / 30f));
            float wgt = hsv[1] * (0.4f + hsv[2]);
            score[b] += wgt;
            sr[b] += Color.red(c) * wgt; sg[b] += Color.green(c) * wgt; sb[b] += Color.blue(c) * wgt;
            cnt[b]++;
        }
        int best = -1;
        for (int b = 0; b < 12; b++) if (best < 0 || score[b] > score[best]) best = b;
        if (best < 0 || cnt[best] < px.length * 0.03f) return 0;
        int c = Color.rgb(Math.round(sr[best] / score[best]), Math.round(sg[best] / score[best]),
                Math.round(sb[best] / score[best]));
        Color.colorToHSV(c, hsv);
        hsv[1] = Math.min(0.85f, Math.max(0.35f, hsv[1]));
        hsv[2] = Math.min(0.92f, Math.max(0.50f, hsv[2]));   // never near-black
        return Color.HSVToColor(hsv);
    }

    static int dist(int a, int b) {
        return Math.abs(Color.red(a) - Color.red(b)) + Math.abs(Color.green(a) - Color.green(b))
                + Math.abs(Color.blue(a) - Color.blue(b));
    }

    private static float smooth(float e0, float e1, float x) {
        float t = Math.max(0f, Math.min(1f, (x - e0) / (e1 - e0)));
        return t * t * (3 - 2 * t);
    }

    private static double lum(int c) {
        return (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255.0;
    }

    private static float sat(int c) {
        float[] hsv = new float[3];
        Color.colorToHSV(c, hsv);
        return hsv[1];
    }

    /** A slightly greyer version of the colour, for seams between equal stripes. */
    static int seamColor(int c) {
        float k = 0.82f;
        int grey = lum(c) > 0.5 ? 150 : 90;
        return Color.rgb(Math.round(Color.red(c) * k + grey * (1 - k)),
                Math.round(Color.green(c) * k + grey * (1 - k)),
                Math.round(Color.blue(c) * k + grey * (1 - k)));
    }

    /** Dark (#111111) or white text, whichever has the higher WCAG contrast ratio on bg. */
    static int textColorFor(int bg) {
        double l = relLum(bg);
        double dark = relLum(0xFF111111);
        double vsWhite = 1.05 / (l + 0.05);
        double vsDark = (l + 0.05) / (dark + 0.05);
        return vsDark > vsWhite ? 0xFF111111 : 0xFFFFFFFF;
    }

    /** WCAG 2 relative luminance (sRGB linearised). */
    private static double relLum(int c) {
        return 0.2126 * lin(Color.red(c)) + 0.7152 * lin(Color.green(c)) + 0.0722 * lin(Color.blue(c));
    }

    private static double lin(int v) {
        double s = v / 255.0;
        return s <= 0.04045 ? s / 12.92 : Math.pow((s + 0.055) / 1.055, 2.4);
    }
}

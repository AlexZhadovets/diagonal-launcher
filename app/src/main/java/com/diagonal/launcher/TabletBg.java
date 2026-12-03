package com.diagonal.launcher;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

import java.util.Random;

/**
 * Backgrounds of the tablet (centre stripe): a picture or a slow live scene.
 * Draws into a rectangle of the current canvas frame (y down = "down" for the scene).
 * Everything is allocated up front; particles are computed from the time, not stored.
 */
final class TabletBg {

    public static final int NONE = 0, IMAGE = 1, SKY = 2, TECH = 3, AURORA = 4, WAVES = 5, STARS = 6;
    public static final int CLEAR = 0, CLOUDS = 1, RAIN = 2, SNOW = 3, FOG = 4, STORM = 5;

    private static final long WRAP_MS = 6L * 3600_000L;   // keeps float time precise
    private static final float TAU = 6.2831855f;
    private static final int N = 160;
    private static final int SEG = 36;

    private final float dp;
    private int mode = NONE;
    private Bitmap image;
    private int weather = CLEAR;
    private float sunPos = 0.5f;
    private boolean day = true;

    // seeded once: per-particle random numbers 0..1
    private final float[] r0 = new float[N], r1 = new float[N], r2 = new float[N], r3 = new float[N];

    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bgPaint = new Paint();
    private final Paint shadePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint glyphPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private final Path cloud = new Path();
    private final Matrix m = new Matrix();
    private final RectF r = new RectF();
    private final Rect src = new Rect();
    private final float[] lines = new float[4 * N];

    // vertical background gradient in unit space (0..1), rebuilt only when its colours change
    private LinearGradient bgShader;
    private int bgTop, bgMid, bgBot;
    private final int[] cols3 = new int[3];
    private static final float[] POS3 = {0f, 0.6f, 1f};

    private final LinearGradient[] ribbon = new LinearGradient[3];
    private final RadialGradient nebulaA, nebulaB;

    // sky look, worked out in setSky()
    private int skyTop, skyHor, sunColor, cloudColor;
    private float cloudAlpha, sunVis, starVis, grey;
    private int imgW = -1, imgH = -1;
    private float srcFor;

    private static final char[] GLYPHS =
            "0123456789ABCDEFアイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロ".toCharArray();

    TabletBg(float density) {
        dp = density;
        Random rnd = new Random(0x5EED1234L);
        for (int i = 0; i < N; i++) {
            r0[i] = rnd.nextFloat(); r1[i] = rnd.nextFloat(); r2[i] = rnd.nextFloat(); r3[i] = rnd.nextFloat();
        }
        fill.setStyle(Paint.Style.FILL);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        shadePaint.setStyle(Paint.Style.FILL);
        glyphPaint.setTypeface(Typeface.MONOSPACE);
        glyphPaint.setTextAlign(Paint.Align.CENTER);
        glyphPaint.setTextSize(13 * dp);

        // a cloud of unit width: puffs on a flat base, one path so overlaps don't darken
        cloud.addCircle(0.26f, 0.30f, 0.17f, Path.Direction.CW);
        cloud.addCircle(0.46f, 0.20f, 0.22f, Path.Direction.CW);
        cloud.addCircle(0.68f, 0.28f, 0.18f, Path.Direction.CW);
        cloud.addCircle(0.84f, 0.36f, 0.12f, Path.Direction.CW);
        cloud.addRoundRect(new RectF(0.08f, 0.30f, 0.96f, 0.48f), 0.09f, 0.09f, Path.Direction.CW);

        int[] rc = {0xFF3CF0A0, 0xFF9A6CFF, 0xFF2FD6E0};
        for (int k = 0; k < 3; k++) {
            int c = rc[k] & 0x00FFFFFF;
            ribbon[k] = new LinearGradient(0, 0, 0, 1,
                    new int[]{c, 0x55000000 | c, 0xA0000000 | c, c},
                    new float[]{0f, 0.55f, 0.85f, 1f}, Shader.TileMode.CLAMP);
        }
        nebulaA = new RadialGradient(0, 0, 1, 0x50503A9A, 0x00503A9A, Shader.TileMode.CLAMP);
        nebulaB = new RadialGradient(0, 0, 1, 0x40207A8A, 0x00207A8A, Shader.TileMode.CLAMP);
        setSky(CLEAR, 0.5f, true);
    }

    // ---- API ------------------------------------------------------------

    public void setMode(int mode) { this.mode = mode; }

    public int getMode() { return mode; }

    /** Sky scene: daytime (warm accents) or night (cool accents). */
    public boolean isDay() { return day; }

    public void setImage(Bitmap b) { image = b; imgW = -1; }

    /** Static modes (NONE / IMAGE) need no frames. */
    public boolean isAnimated() { return mode >= SKY && mode <= STARS; }

    /** sunPos: 0 sunrise → 1 sunset while day; 0 sunset → 1 sunrise at night. */
    public void setSky(int weather, float sunPos, boolean day) {
        this.weather = weather;
        this.sunPos = Math.max(0f, Math.min(1f, sunPos));
        this.day = day;
        float p = this.sunPos;
        int top, hor;
        if (day) {
            if (p < 0.18f) {
                float k = p / 0.18f;
                top = mix(0xFF41507F, 0xFF3E86D0, k); hor = mix(0xFFF7A27B, 0xFFA9D3EE, k);
            } else if (p < 0.82f) {
                float k = (float) Math.sin(Math.PI * (p - 0.18f) / 0.64f);
                top = mix(0xFF3E86D0, 0xFF2A73C9, k); hor = mix(0xFFA9D3EE, 0xFF8EC5EE, k);
                if (p > 0.6f) { float e = (p - 0.6f) / 0.22f; hor = mix(hor, 0xFFE8C08A, e * 0.6f); }
            } else {
                float k = (p - 0.82f) / 0.18f;
                top = mix(0xFF3C70B8, 0xFF2E2C66, k); hor = mix(0xFFE8C08A, 0xFFF0703A, k);
            }
            float hgt = (float) Math.sin(Math.PI * p);
            sunColor = mix(0xFFFF9A4A, 0xFFFFF6DC, Math.min(1f, hgt * 1.6f));
            starVis = 0f;
        } else {
            float edge = Math.min(p, 1f - p);            // 0 at dusk / dawn
            float k = Math.min(1f, edge / 0.15f);
            int dTop = 0xFF141A40, dHor = p < 0.5f ? 0xFF4A2E5A : 0xFF5A3A5E;
            top = mix(dTop, 0xFF050816, k); hor = mix(dHor, 0xFF101A38, k);
            sunColor = 0xFFEDEBDF;
            starVis = 0.35f + 0.65f * k;
        }
        switch (weather) {
            case CLOUDS: grey = 0.35f; sunVis = 0.75f; break;
            case RAIN: grey = 0.6f; sunVis = 0.2f; break;
            case SNOW: grey = 0.45f; sunVis = 0.35f; break;
            case FOG: grey = 0.55f; sunVis = 0.4f; break;
            case STORM: grey = 0.8f; sunVis = 0.08f; break;
            default: grey = 0f; sunVis = 1f;
        }
        int gTop, gHor;
        if (!day) { gTop = 0xFF14171E; gHor = 0xFF22262E; }
        else if (weather == STORM) { gTop = 0xFF3A4048; gHor = 0xFF5A626C; }
        else { gTop = 0xFF7D8896; gHor = 0xFFA8B0BA; }
        skyTop = mix(top, gTop, grey);
        skyHor = mix(hor, gHor, grey);
        starVis *= 1f - grey;
        if (!day) cloudColor = 0xFF2A3042;
        else if (weather == STORM) cloudColor = 0xFF4A5058;
        else if (weather == RAIN) cloudColor = 0xFF8A929C;
        else cloudColor = 0xFFFFFFFF;
        cloudAlpha = weather == CLEAR ? (day ? 0.55f : 0.3f) : (day ? 0.9f : 0.7f);
    }

    // ---- drawing --------------------------------------------------------

    public void draw(Canvas c, RectF a, long timeMs) {
        if (a.width() <= 0 || a.height() <= 0) return;
        float t = (timeMs % WRAP_MS) / 1000f;
        switch (mode) {
            case IMAGE: drawImage(c, a); break;
            case SKY: drawSky(c, a, t, timeMs); break;
            case TECH: drawTech(c, a, t); break;
            case AURORA: drawAurora(c, a, t); break;
            case WAVES: drawWaves(c, a, t); break;
            case STARS: drawSpace(c, a, t, timeMs); break;
            default: break;
        }
    }

    private void gradient(Canvas c, RectF a, int top, int mid, int bot) {
        if (bgShader == null || top != bgTop || mid != bgMid || bot != bgBot) {
            bgTop = top; bgMid = mid; bgBot = bot;
            cols3[0] = top; cols3[1] = mid; cols3[2] = bot;
            bgShader = new LinearGradient(0, 0, 0, 1, cols3, POS3, Shader.TileMode.CLAMP);   // only on a colour change
        }
        m.setScale(1f, a.height());
        m.postTranslate(0f, a.top);
        bgShader.setLocalMatrix(m);
        bgPaint.setShader(bgShader);
        c.drawRect(a, bgPaint);
        bgPaint.setShader(null);
    }

    private void scrim(Canvas c, RectF a, int argb) {
        if ((argb >>> 24) == 0) return;
        shadePaint.setColor(argb);
        c.drawRect(a, shadePaint);
    }

    private void drawImage(Canvas c, RectF a) {
        Bitmap b = image;
        if (b == null || b.isRecycled()) { gradient(c, a, 0xFF1A1C24, 0xFF14161C, 0xFF0E1014); return; }
        float ratio = a.width() / a.height();
        if (b.getWidth() != imgW || b.getHeight() != imgH || ratio != srcFor) {
            imgW = b.getWidth(); imgH = b.getHeight(); srcFor = ratio;
            float br = imgW / (float) imgH;
            if (br > ratio) {   // wider picture: crop the sides
                int w = Math.round(imgH * ratio), x = (imgW - w) / 2;
                src.set(x, 0, x + w, imgH);
            } else {
                int h = Math.round(imgW / ratio), y = (imgH - h) / 2;
                src.set(0, y, imgW, y + h);
            }
        }
        c.drawBitmap(b, src, a, bmpPaint);
        scrim(c, a, 0x5A000000);
    }

    // ---- live sky ----

    private void drawSky(Canvas c, RectF a, float t, long ms) {
        float L = a.left, T = a.top, W = a.width(), H = a.height();
        gradient(c, a, skyTop, mix(skyTop, skyHor, 0.55f), skyHor);

        if (!day && starVis > 0.02f) drawStars(c, a, t, 70, starVis, 0.8f, 0f);

        // sun or moon along an arc
        float p = sunPos;
        float cx = L + W * (0.06f + 0.88f * p);
        float cy = T + H - H * (0.14f + 0.6f * (float) Math.sin(Math.PI * p));
        float rad = Math.min(H * 0.13f, 22 * dp);
        if (sunVis > 0.05f) {
            float v = sunVis;
            if (day) {
                fill.setColor(sunColor);
                fill.setAlpha(Math.round(18 * v)); c.drawCircle(cx, cy, rad * 3.6f, fill);
                fill.setAlpha(Math.round(34 * v)); c.drawCircle(cx, cy, rad * 2.4f, fill);
                fill.setAlpha(Math.round(70 * v)); c.drawCircle(cx, cy, rad * 1.6f, fill);
                fill.setAlpha(Math.round(255 * v)); c.drawCircle(cx, cy, rad, fill);
            } else {
                float mr = rad * 0.85f;
                fill.setColor(0xFFDDE4FF);
                fill.setAlpha(Math.round(16 * v)); c.drawCircle(cx, cy, mr * 3f, fill);
                fill.setAlpha(Math.round(30 * v)); c.drawCircle(cx, cy, mr * 1.8f, fill);
                fill.setColor(sunColor);
                fill.setAlpha(Math.round(240 * v)); c.drawCircle(cx, cy, mr, fill);
                fill.setColor(0xFF8A8C98);   // craters
                fill.setAlpha(Math.round(60 * v));
                c.drawCircle(cx - mr * 0.3f, cy - mr * 0.2f, mr * 0.22f, fill);
                c.drawCircle(cx + mr * 0.25f, cy + mr * 0.3f, mr * 0.15f, fill);
                c.drawCircle(cx + mr * 0.35f, cy - mr * 0.35f, mr * 0.1f, fill);
            }
        }

        if (weather == FOG) drawFog(c, a, t);
        int clouds;
        switch (weather) {
            case CLEAR: clouds = 2; break;
            case CLOUDS: clouds = 7; break;
            case RAIN: clouds = 8; break;
            case SNOW: clouds = 6; break;
            case FOG: clouds = 3; break;
            default: clouds = 9; break;
        }
        drawClouds(c, a, t, clouds);
        if (weather == RAIN) drawRain(c, a, t, 70, 1f);
        else if (weather == STORM) { drawRain(c, a, t, 120, 1.25f); drawLightning(c, a, ms); }
        else if (weather == SNOW) drawSnow(c, a, t, 60);
        scrim(c, a, day ? 0x30000000 : 0x10000000);
    }

    private void drawClouds(Canvas c, RectF a, float t, int count) {
        float L = a.left, T = a.top, W = a.width(), H = a.height();
        for (int i = 0; i < count; i++) {
            boolean far = i % 2 == 0;
            float cw = H * (far ? 0.55f : 0.85f) * (0.75f + 0.5f * r0[i + 40]);
            float speed = dp * (far ? 3f : 7f) * (0.6f + 0.8f * r1[i + 40]);
            float span = W + cw;
            float x = L - cw + wrap(r2[i + 40] * span + t * speed, span);
            float y = T + H * (0.02f + 0.5f * r3[i + 40]) - cw * 0.1f;
            int col = far ? mix(cloudColor, skyTop, 0.25f) : cloudColor;
            fill.setColor(col);
            fill.setAlpha(Math.round(255 * cloudAlpha * (far ? 0.7f : 1f)));
            c.save();
            c.translate(x, y);
            c.scale(cw, cw);
            c.drawPath(cloud, fill);
            c.restore();
        }
    }

    private void drawRain(Canvas c, RectF a, float t, int count, float speedK) {
        float L = a.left, T = a.top, W = a.width(), H = a.height();
        int n = Math.min(count, N);
        float slant = 0.26f, spanX = W + H * slant;
        for (int i = 0; i < n; i++) {
            float len = dp * (10f + 8f * r0[i]);
            float v = dp * (380f + 200f * r1[i]) * speedK;
            float travel = H + len;
            float prog = wrap(r2[i] + t * v / travel, 1f);
            float y = T - len + prog * travel;
            float x = L + r3[i] * spanX - prog * H * slant;
            int k = i * 4;
            lines[k] = x; lines[k + 1] = y;
            lines[k + 2] = x - len * slant; lines[k + 3] = y + len;
        }
        stroke.setStrokeWidth(1.2f * dp);
        stroke.setColor(day ? 0x99D2DEEA : 0x7090A4C0);
        c.drawLines(lines, 0, n * 4, stroke);
    }

    private void drawSnow(Canvas c, RectF a, float t, int count) {
        float L = a.left, T = a.top, W = a.width(), H = a.height();
        fill.setColor(0xFFFFFFFF);
        for (int i = 0; i < count; i++) {
            float rad = dp * (1.2f + 1.8f * r0[i]);
            float v = dp * (16f + 24f * r1[i]);
            float travel = H + 2 * rad;
            float y = T - rad + wrap(r2[i] * travel + t * v, travel);
            float x = L + r3[i] * W + (float) Math.sin(t * (0.6f + r0[i]) + i) * 6 * dp;
            fill.setAlpha(150 + Math.round(100 * r1[i]));
            c.drawCircle(x, y, rad, fill);
        }
    }

    private void drawFog(Canvas c, RectF a, float t) {
        float L = a.left, T = a.top, W = a.width(), H = a.height();
        fill.setColor(day ? 0xFFDDE2E8 : 0xFF505868);
        for (int i = 0; i < 5; i++) {
            float bh = H * (0.16f + 0.08f * r0[i + 80]);
            float bw = W * (0.5f + 0.3f * r1[i + 80]);
            float speed = dp * (4f + 5f * r2[i + 80]) * (i % 2 == 0 ? 1f : -1f);
            float span = W + bw;
            float x = L - bw + wrap(r3[i + 80] * span + t * speed, span);
            float y = T + H * (0.25f + 0.14f * i) - bh / 2f;
            fill.setAlpha(55);
            r.set(x, y, x + bw, y + bh);
            c.drawRoundRect(r, bh / 2f, bh / 2f, fill);
        }
        fill.setAlpha(40);
        c.drawRect(a, fill);
    }

    private void drawLightning(Canvas c, RectF a, long ms) {
        final long slotMs = 3500;
        long slot = ms / slotMs;
        float h = h01((int) slot);
        if (h > 0.55f) return;
        long start = slot * slotMs + (long) (h01((int) slot * 7 + 3) * 2000);
        long dt = ms - start;
        if (dt < 0 || dt >= 450) return;
        float k;
        if (dt < 80) k = 1f;
        else if (dt < 140) k = 0.3f;
        else if (dt < 220) k = 0.8f;
        else k = (1f - (dt - 220) / 230f) * 0.6f;
        fill.setColor(0xFFFFFFFF);
        fill.setAlpha(Math.round(90 * k));
        c.drawRect(a, fill);
        // the bolt
        float L = a.left, T = a.top, W = a.width(), H = a.height();
        float x = L + W * (0.15f + 0.7f * h01((int) slot * 13 + 1));
        path.rewind();
        path.moveTo(x, T);
        for (int i = 1; i <= 6; i++) {
            x += (h01((int) slot * 31 + i) - 0.5f) * H * 0.35f;
            path.lineTo(x, T + H * 0.85f * i / 6f);
        }
        stroke.setColor(0xFFFFFFFF);
        stroke.setAlpha(Math.round(255 * k));
        stroke.setStrokeWidth(2f * dp);
        c.drawPath(path, stroke);
    }

    private void drawStars(Canvas c, RectF a, float t, int count, float vis, float maxY, float drift) {
        float L = a.left, T = a.top, W = a.width(), H = a.height();
        int n = Math.min(count, N);
        for (int i = 0; i < n; i++) {
            float layer = 1f + (i % 3);
            float x = L + wrap(r0[i] * W + t * drift * layer, W);
            float y = T + r1[i] * H * maxY;
            float tw = 0.55f + 0.45f * (float) Math.sin(t * (0.8f + 2.2f * r2[i]) + r3[i] * TAU);
            float fade = 1f - 0.6f * (y - T) / H;
            float rad = dp * (0.5f + 0.5f * layer * r3[i]);
            int col = r2[i] < 0.15f ? 0xFFBFD4FF : r2[i] > 0.9f ? 0xFFFFE2C0 : 0xFFFFFFFF;
            fill.setColor(col);
            fill.setAlpha(Math.max(0, Math.min(255, Math.round(255 * vis * tw * fade * (0.5f + 0.5f * r3[i])))));
            c.drawCircle(x, y, rad, fill);
        }
    }

    // ---- technical: falling glyph columns ----

    private void drawTech(Canvas c, RectF a, float t) {
        gradient(c, a, 0xFF010604, 0xFF020A07, 0xFF03140C);
        float L = a.left, T = a.top, W = a.width(), H = a.height();
        float cell = 15 * dp;
        // faint circuit grid
        stroke.setStrokeWidth(Math.max(1f, 0.6f * dp));
        stroke.setColor(0x1430FF90);
        for (float gx = L + cell / 2f; gx < L + W; gx += cell * 4) c.drawLine(gx, T, gx, T + H, stroke);
        int cols = (int) Math.ceil(W / cell);
        int rows = (int) Math.ceil(H / cell) + 1;
        for (int col = 0; col < cols; col++) {
            float hc = h01(col * 977 + 11);
            float speed = 3f + 6f * h01(col * 3 + 1);
            int trail = 5 + (int) (6 * h01(col * 5 + 2));
            float period = rows + trail + rows * h01(col * 7 + 5);
            float head = wrap(hc * period + t * speed, period);
            int rTop = Math.max(0, (int) Math.ceil(head - trail));
            int rBot = Math.min(rows - 1, (int) Math.floor(head));
            float x = L + (col + 0.5f) * cell;
            int flick = (int) (t * 6f + hc * 10f);
            for (int row = rTop; row <= rBot; row++) {
                float d = head - row;
                int gi = (int) (h01(col * 131 + row * 17 + flick * 7919) * GLYPHS.length) % GLYPHS.length;
                if (d < 1f) glyphPaint.setColor(0xFFD8FFE8);
                else {
                    float f = 1f - d / trail;
                    glyphPaint.setColor(0xFF35F08A);
                    glyphPaint.setAlpha(Math.max(0, Math.round(220 * f * f)));
                }
                c.drawText(GLYPHS, gi, 1, x, T + (row + 0.8f) * cell, glyphPaint);
            }
        }
        // slow scan line
        float sy = T + wrap(t * 18 * dp, H + 40 * dp) - 20 * dp;
        fill.setColor(0x1A40FFA0);
        r.set(L, sy, L + W, sy + 6 * dp);
        c.drawRect(r, fill);
    }

    // ---- aurora ----

    private void drawAurora(Canvas c, RectF a, float t) {
        gradient(c, a, 0xFF020A14, 0xFF06202A, 0xFF0B2A2E);
        drawStars(c, a, t, 50, 0.8f, 0.9f, 0f);
        float L = a.left, T = a.top, W = a.width(), H = a.height();
        for (int k = 0; k < 3; k++) {
            float base = 0.18f + 0.14f * k, amp = 0.12f - 0.02f * k;
            float freq = 1.3f + 0.5f * k, sp = 0.10f + 0.04f * k;
            path.rewind();
            for (int i = 0; i <= SEG; i++) {
                float u = i / (float) SEG, x = L + W * u;
                float y = T + H * (base + amp * (float) Math.sin(u * freq * TAU + t * sp + k)
                        + amp * 0.5f * (float) Math.sin(u * freq * 5.3f - t * sp * 1.7f));
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            for (int i = SEG; i >= 0; i--) {
                float u = i / (float) SEG, x = L + W * u;
                float yTop = T + H * (base + amp * (float) Math.sin(u * freq * TAU + t * sp + k)
                        + amp * 0.5f * (float) Math.sin(u * freq * 5.3f - t * sp * 1.7f));
                float th = H * (0.3f + 0.12f * (float) Math.sin(u * 7f + t * 0.5f + k * 2f));
                path.lineTo(x, yTop + th);
            }
            path.close();
            float top = T + H * (base - amp * 1.5f), bot = T + H * (base + amp * 1.5f + 0.42f);
            m.setScale(1f, bot - top);
            m.postTranslate(0f, top);
            ribbon[k].setLocalMatrix(m);
            fill.setShader(ribbon[k]);
            fill.setAlpha(255);
            c.drawPath(path, fill);
            fill.setShader(null);
            // curtain rays
            int rc = k == 0 ? 0x3CF0A0 : k == 1 ? 0x9A6CFF : 0x2FD6E0;
            stroke.setStrokeWidth(2f * dp);
            for (int i = 0; i < 28; i++) {
                float u = (i + 0.5f) / 28f, x = L + W * u;
                float yTop = T + H * (base + amp * (float) Math.sin(u * freq * TAU + t * sp + k)
                        + amp * 0.5f * (float) Math.sin(u * freq * 5.3f - t * sp * 1.7f));
                float th = H * (0.3f + 0.12f * (float) Math.sin(u * 7f + t * 0.5f + k * 2f));
                float al = 0.5f + 0.5f * (float) Math.sin(u * 40f + t * 0.9f + k);
                stroke.setColor((Math.round(34 * al) << 24) | rc);
                c.drawLine(x, yTop + th * 0.15f, x, yTop + th * 0.9f, stroke);
            }
        }
    }

    // ---- waves ----

    private static final int[] WAVE_COLORS = {0x553A7BD5, 0x5547C6B8, 0x557A5CE0, 0x66214F8A};

    private void drawWaves(Canvas c, RectF a, float t) {
        gradient(c, a, 0xFF0B1026, 0xFF1B2A4A, 0xFF2A3C5E);
        float L = a.left, T = a.top, W = a.width(), H = a.height();
        float pad = 12 * dp;
        stroke.setStrokeWidth(1.2f * dp);
        for (int k = 0; k < 4; k++) {
            float base = 0.32f + 0.15f * k, amp = 0.09f - 0.012f * k;
            float freq = 1.1f + 0.45f * k, sp = (k % 2 == 0 ? 0.25f : -0.18f) * (1f + 0.2f * k);
            path.rewind();
            for (int i = 0; i <= SEG; i++) {
                float u = i / (float) SEG, x = L - pad + (W + 2 * pad) * u;
                float y = T + H * (base + amp * (float) Math.sin(u * freq * TAU + t * sp + k * 1.7f)
                        + amp * 0.4f * (float) Math.sin(u * freq * 2.7f * TAU - t * sp * 1.3f));
                if (i == 0) path.moveTo(x, y); else path.lineTo(x, y);
            }
            path.lineTo(L + W + pad, T + H + pad);
            path.lineTo(L - pad, T + H + pad);
            path.close();
            fill.setColor(WAVE_COLORS[k]);
            c.drawPath(path, fill);
            stroke.setColor(0x26FFFFFF);
            c.drawPath(path, stroke);
        }
        scrim(c, a, 0x14000000);
    }

    // ---- deep space ----

    private void drawSpace(Canvas c, RectF a, float t, long ms) {
        gradient(c, a, 0xFF010208, 0xFF060B1E, 0xFF0E1230);
        float L = a.left, T = a.top, W = a.width(), H = a.height();
        // drifting nebulae
        float nx = L + W * (0.3f + 0.1f * (float) Math.sin(t * 0.02f));
        m.setScale(H * 1.4f, H * 0.9f);
        m.postTranslate(nx, T + H * 0.45f);
        nebulaA.setLocalMatrix(m);
        fill.setShader(nebulaA);
        fill.setAlpha(255);
        c.drawRect(a, fill);
        m.setScale(H * 1.2f, H * 0.8f);
        m.postTranslate(L + W * (0.75f + 0.08f * (float) Math.sin(t * 0.017f + 2f)), T + H * 0.6f);
        nebulaB.setLocalMatrix(m);
        fill.setShader(nebulaB);
        c.drawRect(a, fill);
        fill.setShader(null);
        drawStars(c, a, t, 140, 1f, 1f, 1.2f * dp);

        // an occasional shooting star
        final long slotMs = 6000;
        long slot = ms / slotMs;
        float h = h01((int) slot + 77);
        if (h > 0.6f) return;
        long start = slot * slotMs + (long) (h01((int) slot * 5 + 9) * 3000);
        long dt = ms - start;
        if (dt < 0 || dt >= 800) return;
        float prog = dt / 800f;
        float fade = prog < 0.2f ? prog / 0.2f : 1f - (prog - 0.2f) / 0.8f;
        float x0 = L + W * (0.35f + 0.55f * h01((int) slot * 3 + 4)), y0 = T + H * 0.15f * h01((int) slot * 11 + 2);
        float dx = -0.91f, dy = 0.41f, travel = Math.min(W * 0.35f, 260 * dp);
        float hx = x0 + dx * travel * prog, hy = y0 + dy * travel * prog;
        float tail = 60 * dp;
        stroke.setColor(0xFFFFFFFF);
        for (int i = 0; i < 5; i++) {
            float s0 = tail * i / 5f, s1 = tail * (i + 1) / 5f;
            stroke.setStrokeWidth(dp * (1.8f - 0.3f * i));
            stroke.setAlpha(Math.max(0, Math.round(230 * fade * (1f - i / 5f))));
            c.drawLine(hx - dx * s0, hy - dy * s0, hx - dx * s1, hy - dy * s1, stroke);
        }
    }

    // ---- helpers ----

    private static float wrap(float x, float m) {
        if (m <= 0f) return 0f;
        float r = x % m;
        return r < 0 ? r + m : r;
    }

    /** Deterministic hash → 0..1. */
    private static float h01(int x) {
        x ^= x >>> 16; x *= 0x7feb352d; x ^= x >>> 15; x *= 0x846ca68b; x ^= x >>> 16;
        return (x >>> 8) / 16777216f;
    }

    private static int mix(int a, int b, float k) {
        k = Math.max(0f, Math.min(1f, k));
        int aa = a >>> 24, ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int ba = b >>> 24, br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        return (Math.round(aa + (ba - aa) * k) << 24) | (Math.round(ar + (br - ar) * k) << 16)
                | (Math.round(ag + (bg - ag) * k) << 8) | Math.round(ab + (bb - ab) * k);
    }
}

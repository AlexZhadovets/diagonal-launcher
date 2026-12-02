package com.diagonal.launcher;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.content.res.XmlResourceParser;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.drawable.Drawable;
import android.util.DisplayMetrics;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Support for third-party icon packs (ADW / Nova / Apex / Go appfilter format). */
public final class IconPacks {

    static final String[] THEME_ACTIONS = {
            "org.adw.launcher.THEMES",
            "com.novalauncher.THEME",
            "com.gau.go.launcherex.theme",
            "com.anddoes.launcher.THEME",
            "com.teslacoilsw.launcher.THEME",
    };

    private IconPacks() {}

    /** Installed icon packs as {packageName, label}, deduped and sorted by label. */
    static List<String[]> installed(Context c) {
        Map<String, String> found = new LinkedHashMap<>();
        try {
            PackageManager pm = c.getPackageManager();
            for (String action : THEME_ACTIONS) {
                List<ResolveInfo> ris;
                try {
                    ris = pm.queryIntentActivities(new Intent(action), 0);
                } catch (Exception e) {
                    continue;
                }
                if (ris == null) continue;
                for (ResolveInfo ri : ris) {
                    if (ri.activityInfo == null) continue;
                    String pkg = ri.activityInfo.packageName;
                    if (pkg == null || found.containsKey(pkg)) continue;
                    String label;
                    try {
                        CharSequence l = ri.activityInfo.applicationInfo != null
                                ? ri.activityInfo.applicationInfo.loadLabel(pm)
                                : ri.loadLabel(pm);
                        label = l != null ? l.toString() : pkg;
                    } catch (Exception e) {
                        label = pkg;
                    }
                    found.put(pkg, label);
                }
            }
        } catch (Exception ignored) {
        }
        List<String[]> out = new ArrayList<>(found.size());
        for (Map.Entry<String, String> e : found.entrySet()) {
            out.add(new String[]{e.getKey(), e.getValue()});
        }
        Collections.sort(out, (a, b) -> a[1].compareToIgnoreCase(b[1]));
        return out;
    }

    /** Loads and parses the pack's appfilter. Returns null if the pack can't be loaded. Call off the UI thread. */
    static IconPack load(Context c, String packPkg) {
        if (packPkg == null) return null;
        try {
            Resources res = c.getPackageManager().getResourcesForApplication(packPkg);
            IconPack pack = new IconPack(packPkg, res);
            boolean parsed = false;
            int xmlId = 0;
            try {
                xmlId = res.getIdentifier("appfilter", "xml", packPkg);
            } catch (Exception ignored) {
            }
            if (xmlId != 0) {
                XmlResourceParser xp = null;
                try {
                    xp = res.getXml(xmlId);
                    parse(xp, pack);
                    parsed = true;
                } catch (Exception ignored) {
                } finally {
                    if (xp != null) xp.close();
                }
            }
            if (!parsed) {
                InputStream in = null;
                try {
                    in = res.getAssets().open("appfilter.xml");
                    XmlPullParserFactory f = XmlPullParserFactory.newInstance();
                    XmlPullParser p = f.newPullParser();
                    p.setInput(in, null);
                    parse(p, pack);
                    parsed = true;
                } catch (Exception ignored) {
                } finally {
                    if (in != null) {
                        try { in.close(); } catch (IOException ignored) { }
                    }
                }
            }
            return parsed ? pack : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static void parse(XmlPullParser p, IconPack pack)
            throws XmlPullParserException, IOException {
        int type = p.getEventType();
        while (type != XmlPullParser.END_DOCUMENT) {
            if (type == XmlPullParser.START_TAG) {
                String tag = p.getName();
                if ("item".equals(tag)) {
                    String comp = p.getAttributeValue(null, "component");
                    String draw = p.getAttributeValue(null, "drawable");
                    if (comp != null && draw != null && !draw.isEmpty()) {
                        String key = componentKey(comp);
                        if (key != null && !pack.map.containsKey(key)) pack.map.put(key, draw);
                    }
                } else if ("iconback".equals(tag)) {
                    for (int i = 0; i < p.getAttributeCount(); i++) {
                        String n = p.getAttributeName(i);
                        if (n != null && n.startsWith("img")) {
                            String v = p.getAttributeValue(i);
                            if (v != null && !v.isEmpty()) pack.backNames.add(v);
                        }
                    }
                } else if ("iconmask".equals(tag)) {
                    String v = p.getAttributeValue(null, "img1");
                    if (v != null && !v.isEmpty()) pack.maskName = v;
                } else if ("iconupon".equals(tag)) {
                    String v = p.getAttributeValue(null, "img1");
                    if (v != null && !v.isEmpty()) pack.uponName = v;
                } else if ("scale".equals(tag)) {
                    String v = p.getAttributeValue(null, "factor");
                    if (v != null) {
                        try {
                            float f = Float.parseFloat(v.trim());
                            if (f > 0f && f <= 2f) pack.scale = f;
                        } catch (NumberFormatException ignored) {
                        }
                    }
                }
            }
            type = p.next();
        }
    }

    /** "ComponentInfo{pkg/cls}" -> "pkg/full.cls" (same as ComponentName.flattenToString()). */
    private static String componentKey(String raw) {
        String s = raw.trim();
        int a = s.indexOf('{');
        int b = s.lastIndexOf('}');
        if (a >= 0 && b > a) s = s.substring(a + 1, b);
        else if (a >= 0) s = s.substring(a + 1);
        s = s.trim();
        if (s.indexOf('/') <= 0) return null;
        ComponentName cn = ComponentName.unflattenFromString(s);
        return cn != null ? cn.flattenToString() : null;
    }

    /** A parsed icon pack. Methods are synchronized; intended for use from a worker thread. */
    static final class IconPack {
        final String pkg;
        private final Resources res;
        final HashMap<String, String> map = new HashMap<>();
        /** Drawable name -> resolved id (0 = missing). */
        private final HashMap<String, Integer> ids = new HashMap<>();
        final ArrayList<String> backNames = new ArrayList<>();
        String maskName;
        String uponName;
        float scale = 1f;

        IconPack(String pkg, Resources res) {
            this.pkg = pkg;
            this.res = res;
        }

        /** Number of components the pack themes. */
        synchronized int size() {
            return map.size();
        }

        boolean hasMask() {
            return !backNames.isEmpty() || maskName != null || uponName != null;
        }

        /** The pack's icon for this component, or null if the pack has none (or it fails to load). */
        synchronized Bitmap iconFor(ComponentName cn, int sizePx) {
            if (cn == null || sizePx <= 0) return null;
            try {
                String name = map.get(cn.flattenToString());
                if (name == null) return null;
                Drawable d = drawable(name);
                if (d == null) return null;
                Bitmap bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(bmp);
                d.setBounds(0, 0, sizePx, sizePx);
                d.draw(canvas);
                return bmp;
            } catch (Throwable t) {
                return null;
            }
        }

        /**
         * Optional: themes an app's own icon with iconback/iconmask/iconupon/scale.
         * Returns null if the pack defines none of these or on failure.
         */
        synchronized Bitmap applyMask(Bitmap appIcon, int sizePx, int seed) {
            if (appIcon == null || sizePx <= 0 || !hasMask()) return null;
            try {
                Bitmap out = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
                Canvas canvas = new Canvas(out);
                // App icon, scaled and centered, in its own layer so the mask cuts only the icon.
                Bitmap layer = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
                Canvas lc = new Canvas(layer);
                Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
                int s = Math.round(sizePx * scale);
                int off = (sizePx - s) / 2;
                lc.drawBitmap(appIcon, null,
                        new android.graphics.Rect(off, off, off + s, off + s), paint);
                if (maskName != null) {
                    Drawable mask = drawable(maskName);
                    if (mask != null) {
                        Bitmap mb = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888);
                        Canvas mc = new Canvas(mb);
                        mask.setBounds(0, 0, sizePx, sizePx);
                        mask.draw(mc);
                        Paint mp = new Paint();
                        mp.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_OUT));
                        lc.drawBitmap(mb, 0, 0, mp);
                        mb.recycle();
                    }
                }
                if (!backNames.isEmpty()) {
                    String bn = backNames.get(Math.floorMod(seed, backNames.size()));
                    Drawable back = drawable(bn);
                    if (back != null) {
                        back.setBounds(0, 0, sizePx, sizePx);
                        back.draw(canvas);
                    }
                }
                canvas.drawBitmap(layer, 0, 0, paint);
                layer.recycle();
                if (uponName != null) {
                    Drawable upon = drawable(uponName);
                    if (upon != null) {
                        upon.setBounds(0, 0, sizePx, sizePx);
                        upon.draw(canvas);
                    }
                }
                return out;
            } catch (Throwable t) {
                return null;
            }
        }

        private Drawable drawable(String name) {
            Integer cached = ids.get(name);
            int id;
            if (cached == null) {
                try {
                    id = res.getIdentifier(name, "drawable", pkg);
                } catch (Exception e) {
                    id = 0;
                }
                ids.put(name, id);
            } else {
                id = cached;
            }
            if (id == 0) return null;
            try {
                return res.getDrawableForDensity(id, DisplayMetrics.DENSITY_XXHIGH, null);
            } catch (Throwable t) {
                return null;
            }
        }
    }
}

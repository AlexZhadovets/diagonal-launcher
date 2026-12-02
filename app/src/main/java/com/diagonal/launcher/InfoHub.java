package com.diagonal.launcher;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.location.Location;
import android.location.LocationManager;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Everything the centre stripe and the widget window show: clock, weather,
 * the newest notification and the music that is playing.
 */
final class InfoHub {

    interface Listener { void onInfoChanged(); }

    static final class Media {
        String title, artist, pkg;
        Bitmap art;
        boolean playing;
        MediaController controller;
        long position, updateTime, duration;
        boolean stale;
        float speed = 1f;
    }

    static final class Notif {
        String pkg, title, text, key;
        PendingIntent intent;
        boolean autoCancel;
    }

    private static final long WEATHER_EVERY_MS = 30 * 60 * 1000L;
    private static final long SHOW_PAUSED_MS = 2 * 60 * 1000L;
    /** A new notification shows on the centre stripe only for this long after it arrives. */
    static final long NOTIF_SHOW_MS = 8000L;

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final ComponentName listenerCn;
    private Listener listener;

    Media media;
    Notif notif;
    String weather = "";       // e.g. "3° · Хмарно"
    private volatile long weatherAt;
    private long lastPlayingAt;
    private final Map<MediaController, MediaController.Callback> callbacks = new HashMap<>();
    private MediaSessionManager.OnActiveSessionsChangedListener sessionsListener;
    private boolean started;

    private final BroadcastReceiver tick = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) { refresh(); }
    };

    InfoHub(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        listenerCn = new ComponentName(ctx, NotifService.class);
    }

    void setListener(Listener l) { listener = l; }

    void start() {
        if (started) return;
        started = true;
        resetBackoff();
        IntentFilter f = new IntentFilter(Intent.ACTION_TIME_TICK);
        f.addAction(Intent.ACTION_TIME_CHANGED);
        f.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(tick, f, Context.RECEIVER_NOT_EXPORTED);
        else ctx.registerReceiver(tick, f);
        NotifService.onChange = this::refresh;
        watchSessions();
        refresh();
    }

    void stop() {
        if (!started) return;
        started = false;
        try { ctx.unregisterReceiver(tick); } catch (RuntimeException ignored) { }
        NotifService.onChange = null;
        main.removeCallbacks(expire);
        main.removeCallbacks(doRefresh);
        refreshPending = false;
        unwatchSessions();
    }

    boolean hasNotificationAccess() {
        if (Build.VERSION.SDK_INT >= 27) {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            return nm != null && nm.isNotificationListenerAccessGranted(listenerCn);
        }
        String s = Settings.Secure.getString(ctx.getContentResolver(), "enabled_notification_listeners");
        return s != null && s.contains(listenerCn.flattenToString());
    }

    // ---- air-raid alert for the user's region (Ukraine only) -----------------

    static final String[] UA_REGIONS = {"м. Київ", "Київська область", "Вінницька область", "Волинська область",
            "Дніпропетровська область", "Донецька область", "Житомирська область", "Закарпатська область",
            "Запорізька область", "Івано-Франківська область", "Кіровоградська область", "Луганська область",
            "Львівська область", "Миколаївська область", "Одеська область", "Полтавська область",
            "Рівненська область", "Сумська область", "Тернопільська область", "Харківська область",
            "Херсонська область", "Хмельницька область", "Черкаська область", "Чернівецька область",
            "Чернігівська область", "Автономна Республіка Крим"};

    /** null = no alert, otherwise "red" or "yellow". */
    volatile String alertLevel;
    private volatile long alertAt;
    private volatile String detectedRegion;
    /** Time of the last successfully parsed alert report. */
    private volatile long lastAlertOk;
    private static final long ALERT_STALE_MS = 15 * 60_000L;

    /** English Geocoder names (normalised, see {@link #normEn}) → UA_REGIONS entries. */
    private static final Map<String, String> EN_REGIONS = new HashMap<>();
    static {
        String[][] en = {
                {"kyiv", "м. Київ"}, {"kiev", "м. Київ"},
                {"kyiv oblast", "Київська область"}, {"kiev oblast", "Київська область"},
                {"vinnytsia", "Вінницька область"}, {"vinnytsya", "Вінницька область"},
                {"volyn", "Волинська область"}, {"volhynia", "Волинська область"},
                {"dnipropetrovsk", "Дніпропетровська область"}, {"dnipro", "Дніпропетровська область"},
                {"donetsk", "Донецька область"}, {"zhytomyr", "Житомирська область"},
                {"zakarpattia", "Закарпатська область"}, {"transcarpathia", "Закарпатська область"},
                {"transcarpathian", "Закарпатська область"},
                {"zaporizhzhia", "Запорізька область"}, {"zaporizhia", "Запорізька область"},
                {"zaporozhye", "Запорізька область"},
                {"ivano-frankivsk", "Івано-Франківська область"},
                {"kirovohrad", "Кіровоградська область"}, {"kropyvnytskyi", "Кіровоградська область"},
                {"luhansk", "Луганська область"}, {"lugansk", "Луганська область"},
                {"lviv", "Львівська область"}, {"mykolaiv", "Миколаївська область"},
                {"odesa", "Одеська область"}, {"odessa", "Одеська область"},
                {"poltava", "Полтавська область"}, {"rivne", "Рівненська область"},
                {"sumy", "Сумська область"}, {"ternopil", "Тернопільська область"},
                {"kharkiv", "Харківська область"}, {"kherson", "Херсонська область"},
                {"khmelnytskyi", "Хмельницька область"}, {"khmelnytskyy", "Хмельницька область"},
                {"khmelnytsky", "Хмельницька область"},
                {"cherkasy", "Черкаська область"}, {"chernivtsi", "Чернівецька область"},
                {"chernihiv", "Чернігівська область"},
                {"crimea", "Автономна Республіка Крим"},
        };
        for (String[] e : en) EN_REGIONS.put(e[0], e[1]);
    }

    private static String normEn(String s) {
        String n = s.toLowerCase(Locale.ROOT).replace("'", "").replace("\u2019", "").replace("\u02bc", "");
        boolean oblast = n.contains("oblast") || n.contains("region") || n.contains("province");
        n = n.replace("autonomous republic of", "").replace("republic of", "")
                .replace("oblast", "").replace("region", "").replace("province", "")
                .replace("city of", "").replace("city", "").replace("’", "").trim().replaceAll("\\s+", " ");
        return oblast && (n.equals("kyiv") || n.equals("kiev")) ? n + " oblast" : n;
    }

    /** Maps a Geocoder admin-area name (Ukrainian or English) to a UA_REGIONS entry, or null. */
    static String matchRegion(String name) {
        if (name == null || name.trim().isEmpty()) return null;
        String k = key(name);
        for (String r : UA_REGIONS) if (key(r).equals(k)) return r;
        String low = name.toLowerCase(new Locale("uk"));
        if (low.contains("крим")) return UA_REGIONS[UA_REGIONS.length - 1];
        String en = normEn(name);
        String hit = EN_REGIONS.get(en);
        if (hit == null && en.contains("crimea")) hit = "Автономна Республіка Крим";
        if (hit == null) {
            int sp = en.indexOf(' ');
            if (sp > 0) hit = EN_REGIONS.get(en.substring(0, sp));
        }
        return hit;
    }

    /** Shown for Ukrainian language or a Ukrainian SIM/network. */
    boolean alertsEnabled() {
        android.content.SharedPreferences p = ctx.getSharedPreferences("diagonal", Context.MODE_PRIVATE);
        if (!p.getBoolean("alerts_on", true)) return false;
        if ("uk".equals(Locale.getDefault().getLanguage()) || "UA".equals(Locale.getDefault().getCountry())) return true;
        try {
            android.telephony.TelephonyManager tm = ctx.getSystemService(android.telephony.TelephonyManager.class);
            return tm != null && ("ua".equalsIgnoreCase(tm.getNetworkCountryIso()) || "ua".equalsIgnoreCase(tm.getSimCountryIso()));
        } catch (RuntimeException e) {
            return false;
        }
    }

    String region() {
        String chosen = ctx.getSharedPreferences("diagonal", Context.MODE_PRIVATE).getString("alert_region", "");
        if (!chosen.isEmpty()) return chosen;
        return detectedRegion;
    }

    void resetAlerts() { alertAt = 0; }

    /** "Київська область" → "київська", "м. Київ" / "Київ" → "київ". */
    private static String key(String name) {
        if (name == null) return "";
        String s = name.toLowerCase(new Locale("uk")).replace("м.", "").replace("місто", "").trim();
        int sp = s.indexOf(' ');
        return sp > 0 ? s.substring(0, sp) : s;
    }

    private void fetchAlerts() {
        if (net.isShutdown()) return;
        alertAt = System.currentTimeMillis();
        double[] ll = location();
        net.execute(() -> {
            String reg = region();
            if (reg == null) {
                try {
                    List<android.location.Address> a = new android.location.Geocoder(ctx, new Locale("uk"))
                            .getFromLocation(ll[0], ll[1], 1);
                    if (a != null && !a.isEmpty()) {
                        String found = matchRegion(a.get(0).getAdminArea());
                        if (found != null) detectedRegion = found;   // cache only a real match
                    }
                } catch (Exception ignored) { }
                reg = detectedRegion;
                if (reg == null) reg = "м. Київ";   // fallback for this fetch only, retried next time
            }
            String level = null;
            HttpURLConnection con = null;
            try {
                // public report, no token; "Alert level: yellow" = drones, otherwise red (missiles)
                con = (HttpURLConnection) new URL("https://api.alerts.in.ua/v3/alerts/active.md").openConnection();
                con.setConnectTimeout(8000);
                con.setReadTimeout(8000);
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(con.getInputStream(), "UTF-8"))) {
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line).append('\n');
                }
                String want = key(reg);
                java.util.regex.Pattern head = java.util.regex.Pattern.compile("\\*\\*[^*(]*\\(([^)]+)\\)\\*\\*");
                for (String para : sb.toString().split("\n\\s*\n")) {
                    if (!para.contains("in effect since")) continue;      // active alerts only
                    java.util.regex.Matcher m = head.matcher(para);
                    if (!m.find() || !key(m.group(1)).equals(want)) continue;
                    if (!para.contains("air raid")) continue;
                    level = para.contains("Alert level: yellow") ? "yellow" : "red";
                    break;
                }
                alertWait = 120_000L;
                lastAlertOk = System.currentTimeMillis();
            } catch (Exception e) {
                alertAt = System.currentTimeMillis();   // back off: 4 min, then capped at 5 min while offline
                alertWait = Math.min(alertWait * 2, 5 * 60_000L);   // alerts matter: at most 5 min
                if (System.currentTimeMillis() - lastAlertOk > ALERT_STALE_MS) {
                    // offline too long: an old alert state would be misleading, hide it
                    main.post(() -> {
                        boolean changed = alertLevel != null;
                        alertLevel = null;
                        if (!started || listener == null) return;
                        if (changed) listener.onInfoChanged();
                    });
                }
                return;
            } finally {
                if (con != null) con.disconnect();
            }
            final String lv = level;
            main.post(() -> {
                boolean changed = lv == null ? alertLevel != null : !lv.equals(alertLevel);
                alertLevel = lv;
                if (!started || listener == null) return;
                if (changed) listener.onInfoChanged();
            });
        });
    }

    void destroy() {
        stop();
        listener = null;
        main.removeCallbacksAndMessages(null);
        net.shutdownNow();
    }

    /** Called when location permission is granted: re-detect the alert region too. */
    void resetWeather() { weatherAt = 0; detectedRegion = null; }

    private final Runnable expire = this::refresh;

    /** Coalesced: players and notification bursts fire many callbacks a second, one update is enough. */
    private final Runnable doRefresh = this::refreshNow;

    private boolean refreshPending;

    void refresh() {   // throttle (not debounce): a constant stream of callbacks still updates every 200 ms
        if (refreshPending) return;
        refreshPending = true;
        main.postDelayed(doRefresh, 200);
    }

    private volatile long alertWait = 120_000L, weatherRetry = 60_000L;

    /** Network is back / launcher shown again: forget the offline back-off. */
    void resetBackoff() {
        if (alertWait > 120_000L) { alertWait = 120_000L; alertAt = 0; }
        if (weatherRetry > 60_000L) { weatherRetry = 60_000L; weatherAt = 0; }
    }

    private void refreshNow() {
        refreshPending = false;
        if (!started) return;
        readMedia();
        readNotification();
        if (System.currentTimeMillis() - weatherAt > WEATHER_EVERY_MS) fetchWeather();
        boolean alerts = alertsEnabled();
        if (alerts && System.currentTimeMillis() - alertAt > alertWait) fetchAlerts();
        if (!alerts) alertLevel = null;
        if (listener != null) listener.onInfoChanged();
    }

    // ---- clock ----------------------------------------------------------

    String time() { return new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date()); }

    String date() { return new SimpleDateFormat("EEE, d MMM", Locale.getDefault()).format(new Date()); }

    // ---- music ----------------------------------------------------------

    private void watchSessions() {
        if (!hasNotificationAccess()) return;
        MediaSessionManager msm = ctx.getSystemService(MediaSessionManager.class);
        if (msm == null) return;
        boolean added = false;
        try {
            sessionsListener = controllers -> { rewireCallbacks(controllers); refresh(); };
            msm.addOnActiveSessionsChangedListener(sessionsListener, listenerCn, main);
            added = true;
            rewireCallbacks(msm.getActiveSessions(listenerCn));
        } catch (RuntimeException ignored) {
            if (added) {
                try { msm.removeOnActiveSessionsChangedListener(sessionsListener); } catch (RuntimeException ignored2) { }
            }
            sessionsListener = null;
        }
    }

    private void unwatchSessions() {
        try {
            if (sessionsListener != null) {
                ctx.getSystemService(MediaSessionManager.class).removeOnActiveSessionsChangedListener(sessionsListener);
            }
        } catch (RuntimeException ignored) { }
        sessionsListener = null;
        for (Map.Entry<MediaController, MediaController.Callback> e : callbacks.entrySet()) {
            try { e.getKey().unregisterCallback(e.getValue()); } catch (RuntimeException ignored) { }
        }
        callbacks.clear();
    }

    private void rewireCallbacks(List<MediaController> controllers) {
        for (Map.Entry<MediaController, MediaController.Callback> e : callbacks.entrySet()) {
            try { e.getKey().unregisterCallback(e.getValue()); } catch (RuntimeException ignored) { }
        }
        callbacks.clear();
        if (controllers == null) return;
        for (MediaController c : controllers) {
            MediaController.Callback cb = new MediaController.Callback() {
                @Override public void onPlaybackStateChanged(PlaybackState state) { refresh(); }
                @Override public void onMetadataChanged(MediaMetadata metadata) { refresh(); }
                @Override public void onSessionDestroyed() { refresh(); }
            };
            try { c.registerCallback(cb, main); callbacks.put(c, cb); } catch (RuntimeException ignored) { }
        }
    }

    /** Every player that has something loaded (for paging through them on the tablet). */
    final List<Media> allMedia = new ArrayList<>();
    private final Map<String, Media> lastByPkg = new HashMap<>();

    private void readMedia() {
        media = null;
        allMedia.clear();
        if (!hasNotificationAccess()) return;
        if (sessionsListener == null && started) watchSessions();
        List<MediaController> list;
        try {
            list = ctx.getSystemService(MediaSessionManager.class).getActiveSessions(listenerCn);
        } catch (RuntimeException e) {
            return;
        }
        long now = System.currentTimeMillis();
        Media best = null;
        java.util.Set<String> live = new java.util.HashSet<>();
        for (MediaController c : list) {
            try { live.add(c.getPackageName()); } catch (RuntimeException ignored) { }
            MediaMetadata md;
            try { md = c.getMetadata(); } catch (RuntimeException e) { continue; }
            if (md == null) continue;
            Media m = build(c, md, now);
            allMedia.add(m);
            if (best == null || (m.playing && !best.playing)) best = m;
        }
        lastByPkg.keySet().retainAll(live);   // forget players whose session is gone
        if (best == null) return;
        if (best.playing) lastPlayingAt = now;
        best.stale = !best.playing && now - lastPlayingAt > SHOW_PAUSED_MS;   // paused for a long time
        media = best;
    }

    private Media build(MediaController c, MediaMetadata md, long now) {
        Media m = new Media();
        m.controller = c;
        m.pkg = c.getPackageName();
        PlaybackState ps = c.getPlaybackState();
        m.playing = ps != null && ps.getState() == PlaybackState.STATE_PLAYING;
        if (ps != null) {
            m.position = ps.getPosition();
            m.updateTime = ps.getLastPositionUpdateTime();
            m.speed = ps.getPlaybackSpeed() == 0 ? 1f : ps.getPlaybackSpeed();
        }
        m.duration = Math.max(0, md.getLong(MediaMetadata.METADATA_KEY_DURATION));
        m.title = md.getString(MediaMetadata.METADATA_KEY_TITLE);
        if (m.title == null) m.title = md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
        m.artist = md.getString(MediaMetadata.METADATA_KEY_ARTIST);
        if (m.artist == null) m.artist = md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
        m.art = md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
        if (m.art == null) m.art = md.getBitmap(MediaMetadata.METADATA_KEY_ART);
        if (m.title == null) m.title = "";
        if (m.artist == null) m.artist = "";
        // Same track but the player dropped the art for a moment: keep the previous cover.
        // When the new metadata has art, always use it (the cover may have changed).
        Media prev = lastByPkg.get(m.pkg);
        if (m.art == null && prev != null && prev.art != null
                && m.title.equals(prev.title) && m.artist.equals(prev.artist)) m.art = prev.art;
        lastByPkg.put(m.pkg, m);
        return m;
    }

    void playPause() { playPause(media); }

    void playPause(Media target) {
        if (target == null || target.controller == null) {
            // nothing active: ask the last music app to resume
            mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PLAY);
            return;
        }
        try {
            PlaybackState ps = target.controller.getPlaybackState();   // live state, not the cached one
            boolean playing = ps != null && (ps.getState() == PlaybackState.STATE_PLAYING
                    || ps.getState() == PlaybackState.STATE_BUFFERING);
            if (playing) target.controller.getTransportControls().pause();
            else target.controller.getTransportControls().play();
        } catch (RuntimeException ignored) { }
    }

    void next() { next(media); }

    void next(Media target) {
        if (target != null && target.controller != null) {
            try { target.controller.getTransportControls().skipToNext(); } catch (RuntimeException ignored) { }
        } else {
            mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_NEXT);
        }
    }

    void previous() { previous(media); }

    void previous(Media target) {
        if (target != null && target.controller != null) {
            try { target.controller.getTransportControls().skipToPrevious(); } catch (RuntimeException ignored) { }
        } else {
            mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS);
        }
    }

    /** No controllable session: send the key to whichever app last played media. */
    private void mediaKey(int code) {
        android.media.AudioManager am = ctx.getSystemService(android.media.AudioManager.class);
        if (am == null) return;
        try {
            am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code));
            am.dispatchMediaKeyEvent(new android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code));
        } catch (RuntimeException ignored) { }
    }

    // ---- notifications --------------------------------------------------

    private void readNotification() {
        notif = null;
        // Only the notification that has *just* arrived, for a few seconds — not ones that sit in the shade.
        StatusBarNotification best = NotifService.lastPosted;
        long age = System.currentTimeMillis() - NotifService.lastPostedAt;
        if (best == null || age > NOTIF_SHOW_MS) return;
        Notification bn = best.getNotification();
        if (bn == null || best.isOngoing() || !best.isClearable()) return;
        if (best.getPackageName().equals(ctx.getPackageName())) return;
        if ((bn.flags & Notification.FLAG_GROUP_SUMMARY) != 0) return;
        if (Notification.CATEGORY_TRANSPORT.equals(bn.category)) return;
        main.removeCallbacks(expire);
        main.postDelayed(expire, NOTIF_SHOW_MS - age + 50);
        Notification n = best.getNotification();
        Bundle ex = n.extras;
        Notif out = new Notif();
        out.pkg = best.getPackageName();
        out.key = best.getKey();
        out.intent = n.contentIntent;
        out.autoCancel = (n.flags & Notification.FLAG_AUTO_CANCEL) != 0;
        CharSequence title = ex == null ? null : ex.getCharSequence(Notification.EXTRA_TITLE);
        CharSequence text = ex == null ? null : ex.getCharSequence(Notification.EXTRA_TEXT);
        out.title = title == null ? "" : title.toString();
        out.text = text == null ? "" : text.toString();
        if (out.title.isEmpty() && out.text.isEmpty()) return;
        notif = out;
    }

    /** Opens the notification; returns false if it couldn't (then the caller opens the app itself). */
    boolean openNotification() {
        Notif n = notif;
        if (n == null) return false;
        boolean ok = false;
        try {
            if (n.intent != null) { sendAllowingStart(ctx, n.intent); ok = true; }
        } catch (PendingIntent.CanceledException ignored) { }
        NotifService svc = NotifService.instance;
        if (n.autoCancel && svc != null) {
            try { svc.cancelNotification(n.key); } catch (RuntimeException ignored) { }
        }
        return ok;
    }

    /** Android 14+ blocks activity starts from PendingIntents unless the sender opts in. */
    static void sendAllowingStart(Context c, PendingIntent pi) throws PendingIntent.CanceledException {
        Bundle o = null;
        if (Build.VERSION.SDK_INT >= 34) {
            o = android.app.ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                    android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle();
        }
        pi.send(c, 0, null, null, null, null, o);
    }

    void dismissNotification() {
        Notif n = notif;
        NotifService svc = NotifService.instance;
        if (n != null && svc != null) {
            try { svc.cancelNotification(n.key); } catch (RuntimeException ignored) { }
        }
    }

    // ---- weather (Open-Meteo, no key needed) -----------------------------

    private void fetchWeather() {
        if (net.isShutdown()) return;
        weatherAt = System.currentTimeMillis();
        double[] ll = location();
        net.execute(() -> {
            String result = null;
            HttpURLConnection con = null;
            try {
                URL url = new URL(String.format(Locale.US,
                        "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f"
                                + "&current=temperature_2m,weather_code,is_day&hourly=temperature_2m,weather_code"
                                + "&daily=sunrise,sunset&forecast_days=2&timezone=auto", ll[0], ll[1]));
                con = (HttpURLConnection) url.openConnection();
                con.setConnectTimeout(8000);
                con.setReadTimeout(8000);
                StringBuilder sb = new StringBuilder();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(con.getInputStream()))) {
                    String line;
                    while ((line = r.readLine()) != null) sb.append(line);
                }
                JSONObject root = new JSONObject(sb.toString());
                JSONObject cur = root.getJSONObject("current");
                long t = Math.round(cur.getDouble("temperature_2m"));
                int code = cur.getInt("weather_code");
                result = t + "° · " + describe(code);
                weatherCode = code;
                weatherIsDay = cur.optInt("is_day", 1) == 1;
                // sunrise / sunset today (local "yyyy-MM-ddTHH:mm" strings) → minutes of the day
                try {
                    JSONObject daily = root.getJSONObject("daily");
                    sunriseMin = minutesOf(daily.getJSONArray("sunrise").getString(0));
                    sunsetMin = minutesOf(daily.getJSONArray("sunset").getString(0));
                } catch (Exception ignored) { }
                // the next hours, every 3 h: "15:00 4° ☁"
                try {
                    JSONObject h = root.getJSONObject("hourly");
                    org.json.JSONArray times = h.getJSONArray("time"), temps = h.getJSONArray("temperature_2m"),
                            codes = h.getJSONArray("weather_code");
                    String nowIso = cur.optString("time", "");
                    StringBuilder hs = new StringBuilder();
                    int shown = 0;
                    for (int i = 0; i < times.length() && shown < 5; i++) {
                        String ti = times.getString(i);
                        if (ti.compareTo(nowIso) <= 0) continue;
                        int hour = Integer.parseInt(ti.substring(11, 13));
                        if (hour % 3 != 0) continue;
                        if (hs.length() > 0) hs.append("   ");
                        hs.append(ti.substring(11, 16)).append(' ').append(Math.round(temps.getDouble(i))).append("° ")
                                .append(symbol(codes.getInt(i)));
                        shown++;
                    }
                    hourly = hs.toString();
                } catch (Exception ignored) { }
                weatherRetry = 60_000L;
            } catch (Exception e) {
                // back off while offline: retry after 1, 2, 4 … 30 min
                weatherAt = System.currentTimeMillis() - WEATHER_EVERY_MS + weatherRetry;
                weatherRetry = Math.min(weatherRetry * 2, 30 * 60_000L);
            } finally {
                if (con != null) con.disconnect();
            }
            if (result != null) {
                final String w = result;
                main.post(() -> {
                    weather = w;
                    if (!started || listener == null) return;
                    listener.onInfoChanged();
                });
            }
        });
    }

    /** Latest weather details for the tablet's sky and its forecast page. */
    volatile int weatherCode = -1;
    volatile boolean weatherIsDay = true;
    volatile int sunriseMin = 6 * 60, sunsetMin = 18 * 60;
    volatile String hourly = "";

    private static int minutesOf(String iso) {
        int i = iso.indexOf('T');
        return Integer.parseInt(iso.substring(i + 1, i + 3)) * 60 + Integer.parseInt(iso.substring(i + 4, i + 6));
    }

    static String symbol(int code) {
        if (code == 0) return "☀";
        if (code <= 2) return "⛅";
        if (code == 3) return "☁";
        if (code == 45 || code == 48) return "🌫";
        if (code >= 95) return "⛈";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "❄";
        return "🌧";
    }

    /** Sky kind for the animated tablet background (TabletBg constants: 0 clear … 5 storm). */
    int skyKind() {
        int c = weatherCode;
        if (c < 0 || c <= 1) return 0;
        if (c <= 3) return 1;
        if (c == 45 || c == 48) return 4;
        if (c >= 95) return 5;
        if ((c >= 71 && c <= 77) || c == 85 || c == 86) return 3;
        return 2;
    }

    private double[] location() {
        double[] kyiv = {50.45, 30.52};
        if (ctx.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            return kyiv;
        }
        try {
            LocationManager lm = ctx.getSystemService(LocationManager.class);
            Location best = null;
            for (String p : new String[]{LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER,
                    LocationManager.GPS_PROVIDER}) {
                try {
                    Location l = lm.getLastKnownLocation(p);
                    if (l != null && (best == null || l.getTime() > best.getTime())) best = l;
                } catch (RuntimeException ignored) { }   // some providers need FINE location
            }
            if (best != null) return new double[]{best.getLatitude(), best.getLongitude()};
        } catch (RuntimeException ignored) { }
        return kyiv;
    }

    private String describe(int code) {
        int id;
        if (code == 0) id = R.string.w_clear;
        else if (code <= 2) id = R.string.w_partly;
        else if (code == 3) id = R.string.w_cloudy;
        else if (code == 45 || code == 48) id = R.string.w_fog;
        else if (code >= 51 && code <= 57) id = R.string.w_drizzle;
        else if (code >= 61 && code <= 67) id = R.string.w_rain;
        else if (code >= 71 && code <= 77) id = R.string.w_snow;
        else if (code >= 80 && code <= 82) id = R.string.w_showers;
        else if (code == 85 || code == 86) id = R.string.w_snowfall;
        else if (code >= 95) id = R.string.w_storm;
        else return "";
        return ctx.getString(id);
    }

    static List<String> nothing() { return new ArrayList<>(); }
}

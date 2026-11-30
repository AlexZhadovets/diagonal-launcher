package com.diagonal.launcher;

import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;

import java.util.HashMap;

/**
 * Curated "main action" per app: one intent that opens the app's most useful function,
 * using only public intents / deep links that need no runtime permission from a launcher.
 *
 * Confidence: HI = standard Android action or documented / widely used deep link.
 *             MED = commonly used but undocumented, or may fall back to the app's home screen.
 *
 * Notes:
 * - bind = true  -> intent.setPackage(pkg) (the action is aimed at that exact app).
 *   bind = false -> left implicit (system intents such as dialer USSD, Wi-Fi settings, downloads).
 * - Clock SHOW_ALARMS: AOSP/Google DeskClock guards its API activity with the *normal*
 *   permission com.android.alarm.permission.SET_ALARM (auto-granted, but must be declared
 *   in the manifest); without it the start throws SecurityException -> use resolve()+try/catch.
 * - Always start via try/catch (ActivityNotFoundException / SecurityException) and fall back
 *   to the app's normal launch intent.
 */
final class AppActions {
    private AppActions() {}

    static final class Action {
        final String pkg, en, uk, action, data, mime, extraKey, extraVal;
        final boolean bind; // setPackage(pkg) when building the intent
        final boolean high; // confidence: true = high, false = medium

        Action(String pkg, String en, String uk, String action, String data, String mime,
               String extraKey, String extraVal, boolean bind, boolean high) {
            this.pkg = pkg; this.en = en; this.uk = uk; this.action = action; this.data = data;
            this.mime = mime; this.extraKey = extraKey; this.extraVal = extraVal;
            this.bind = bind; this.high = high;
        }

        String label(boolean ukrainian) { return ukrainian ? uk : en; }
    }

    // ---- shorthand constants ----
    private static final boolean B = true, U = false;     // bind to package / unbound
    private static final boolean HI = true, MED = false;  // confidence

    private static final String VIEW = Intent.ACTION_VIEW;
    private static final String SEND = Intent.ACTION_SEND;
    private static final String SENDTO = Intent.ACTION_SENDTO;
    private static final String DIAL = Intent.ACTION_DIAL;
    private static final String INSERT = Intent.ACTION_INSERT;
    private static final String CAMERA = "android.media.action.STILL_IMAGE_CAMERA";       // MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA
    private static final String PLAY_FROM_SEARCH = "android.media.action.MEDIA_PLAY_FROM_SEARCH"; // MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH
    private static final String SHOW_ALARMS = "android.intent.action.SHOW_ALARMS";      // AlarmClock.ACTION_SHOW_ALARMS
    private static final String WIFI = "android.settings.WIFI_SETTINGS";               // Settings.ACTION_WIFI_SETTINGS
    private static final String DOWNLOADS = "android.intent.action.VIEW_DOWNLOADS";    // DownloadManager.ACTION_VIEW_DOWNLOADS
    private static final String WEB_SEARCH = Intent.ACTION_WEB_SEARCH;
    private static final String VOICE_COMMAND = Intent.ACTION_VOICE_COMMAND;
    private static final String TEXT = "text/plain";
    private static final String Q = "query"; // SearchManager.QUERY
    private static final String EXTRA_TEXT = Intent.EXTRA_TEXT;
    private static final String EVENTS = "content://com.android.calendar/events";     // CalendarContract.Events.CONTENT_URI
    private static final String RAW_CONTACT = "vnd.android.cursor.dir/raw_contact";   // ContactsContract.RawContacts.CONTENT_TYPE
    private static final String IMAGES = "content://media/external/images/media";     // MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    private static final String IMAGE_DIR = "vnd.android.cursor.dir/image";

    static final Action[] ALL = {
        // ================= Cameras: take photo =================
        new Action("com.google.android.GoogleCamera", "Photo", "Фото", CAMERA, null, null, null, null, B, HI), // HI
        new Action("com.android.camera", "Photo", "Фото", CAMERA, null, null, null, null, B, HI),              // HI (Xiaomi/AOSP)
        new Action("com.android.camera2", "Photo", "Фото", CAMERA, null, null, null, null, B, HI),             // HI (AOSP)
        new Action("com.sec.android.app.camera", "Photo", "Фото", CAMERA, null, null, null, null, B, HI),      // HI (Samsung)
        new Action("com.huawei.camera", "Photo", "Фото", CAMERA, null, null, null, null, B, HI),               // HI
        new Action("com.oplus.camera", "Photo", "Фото", CAMERA, null, null, null, null, B, HI),                // HI (Oppo/Realme/OnePlus)
        new Action("com.oneplus.camera", "Photo", "Фото", CAMERA, null, null, null, null, B, HI),              // HI (older OnePlus)
        new Action("net.sourceforge.opencamera", "Photo", "Фото", CAMERA, null, null, null, null, B, HI),      // HI

        // ================= Phone: dial pad =================
        new Action("com.google.android.dialer", "Keypad", "Набрати", DIAL, null, null, null, null, B, HI),     // HI
        new Action("com.samsung.android.dialer", "Keypad", "Набрати", DIAL, null, null, null, null, B, HI),    // HI
        new Action("com.android.dialer", "Keypad", "Набрати", DIAL, null, null, null, null, B, HI),            // HI

        // ================= SMS: new message =================
        new Action("com.google.android.apps.messaging", "New SMS", "Нове SMS", SENDTO, "smsto:", null, null, null, B, HI), // HI
        new Action("com.samsung.android.messaging", "New SMS", "Нове SMS", SENDTO, "smsto:", null, null, null, B, HI),     // HI
        new Action("com.android.mms", "New SMS", "Нове SMS", SENDTO, "smsto:", null, null, null, B, HI),                   // HI (Xiaomi/AOSP)

        // ================= Contacts: new contact =================
        new Action("com.google.android.contacts", "New contact", "Новий контакт", INSERT, null, RAW_CONTACT, null, null, B, HI),      // HI
        new Action("com.samsung.android.app.contacts", "New contact", "Новий контакт", INSERT, null, RAW_CONTACT, null, null, B, HI), // HI
        new Action("com.android.contacts", "New contact", "Новий контакт", INSERT, null, RAW_CONTACT, null, null, B, HI),             // HI (Xiaomi/AOSP)

        // ================= Calendar: new event =================
        new Action("com.google.android.calendar", "New event", "Нова подія", INSERT, EVENTS, null, null, null, B, HI),   // HI
        new Action("com.samsung.android.calendar", "New event", "Нова подія", INSERT, EVENTS, null, null, null, B, HI),  // HI
        new Action("com.android.calendar", "New event", "Нова подія", INSERT, EVENTS, null, null, null, B, HI),          // HI (Xiaomi/AOSP)

        // ================= Clock: alarms list (needs SET_ALARM normal perm in manifest) =================
        new Action("com.google.android.deskclock", "Alarms", "Будильники", SHOW_ALARMS, null, null, null, null, B, MED),     // MED
        new Action("com.sec.android.app.clockpackage", "Alarms", "Будильники", SHOW_ALARMS, null, null, null, null, B, MED), // MED
        new Action("com.android.deskclock", "Alarms", "Будильники", SHOW_ALARMS, null, null, null, null, B, MED),            // MED

        // ================= Settings / files / gallery =================
        new Action("com.android.settings", "Wi-Fi", "Wi-Fi", WIFI, null, null, null, null, U, HI),                                   // HI
        new Action("com.google.android.apps.nbu.files", "Downloads", "Завантаження", DOWNLOADS, null, null, null, null, U, HI),      // HI (system handler)
        new Action("com.google.android.documentsui", "Downloads", "Завантаження", DOWNLOADS, null, null, null, null, U, HI),         // HI
        new Action("com.android.documentsui", "Downloads", "Завантаження", DOWNLOADS, null, null, null, null, U, HI),                // HI
        new Action("com.sec.android.app.myfiles", "Downloads", "Завантаження", DOWNLOADS, null, null, null, null, U, HI),            // HI
        new Action("com.mi.android.globalFileexplorer", "Downloads", "Завантаження", DOWNLOADS, null, null, null, null, U, HI),      // HI
        new Action("com.google.android.apps.photos", "All photos", "Усі фото", VIEW, IMAGES, IMAGE_DIR, null, null, B, MED),        // MED
        new Action("com.sec.android.gallery3d", "All photos", "Усі фото", VIEW, IMAGES, IMAGE_DIR, null, null, B, MED),             // MED
        new Action("com.miui.gallery", "All photos", "Усі фото", VIEW, IMAGES, IMAGE_DIR, null, null, B, MED),                      // MED

        // ================= Google apps =================
        new Action("com.google.android.apps.maps", "Search", "Пошук", VIEW, "geo:0,0?q=", null, null, null, B, MED),         // MED: opens the map ready for a search ("Home" as text could pick a random place)
        new Action("com.google.android.youtube", "Subscriptions", "Підписки", VIEW, "https://www.youtube.com/feed/subscriptions", null, null, null, B, HI), // HI
        new Action("com.google.android.apps.youtube.music", "Play music", "Грати музику", PLAY_FROM_SEARCH, null, null, Q, "", B, MED),         // MED
        new Action("com.google.android.gm", "Compose", "Новий лист", SENDTO, "mailto:", null, null, null, B, HI),                                // HI
        new Action("com.google.android.keep", "New note", "Нова нотатка", SEND, null, TEXT, EXTRA_TEXT, "", B, HI),                              // HI
        new Action("com.google.android.apps.translate", "Translate", "Перекласти", VIEW, "https://translate.google.com/?sl=auto&tl=uk", null, null, null, B, MED), // MED
        new Action("com.google.android.googlequicksearchbox", "Search", "Пошук", WEB_SEARCH, null, null, Q, "", B, HI),                          // HI
        new Action("com.google.android.apps.googleassistant", "Assistant", "Асистент", VOICE_COMMAND, null, null, null, null, U, MED),          // MED (system default assistant)
        new Action("com.google.android.apps.bard", "New chat", "Новий чат", VIEW, "https://gemini.google.com/app", null, null, null, B, MED),    // MED
        new Action("com.android.vending", "App updates", "Оновлення", "com.google.android.finsky.VIEW_MY_DOWNLOADS", null, null, null, null, B, MED), // MED
        new Action("com.google.android.apps.docs.editors.docs", "New doc", "Новий документ", VIEW, "https://docs.google.com/document/create", null, null, null, B, MED),       // MED
        new Action("com.google.android.apps.docs.editors.sheets", "New sheet", "Нова таблиця", VIEW, "https://docs.google.com/spreadsheets/create", null, null, null, B, MED), // MED
        new Action("com.google.android.apps.tachyon", "New meeting", "Нова зустріч", VIEW, "https://meet.google.com/new", null, null, null, B, MED),    // MED (Google Meet)
        new Action("com.google.android.apps.meetings", "New meeting", "Нова зустріч", VIEW, "https://meet.google.com/new", null, null, null, B, MED),   // MED (legacy Meet)

        // ================= Browsers: new tab =================
        new Action("com.android.chrome", "New tab", "Нова вкладка", VIEW, "https://www.google.com/", null, null, null, B, HI),               // HI
        new Action("org.mozilla.firefox", "New tab", "Нова вкладка", VIEW, "https://www.google.com/", null, null, null, B, HI),              // HI
        new Action("org.mozilla.focus", "New tab", "Нова вкладка", VIEW, "https://www.google.com/", null, null, null, B, HI),                // HI
        new Action("com.opera.browser", "New tab", "Нова вкладка", VIEW, "https://www.google.com/", null, null, null, B, HI),                // HI
        new Action("com.opera.mini.native", "New tab", "Нова вкладка", VIEW, "https://www.google.com/", null, null, null, B, HI),            // HI
        new Action("com.sec.android.app.sbrowser", "New tab", "Нова вкладка", VIEW, "https://www.google.com/", null, null, null, B, HI),     // HI
        new Action("com.microsoft.emmx", "New tab", "Нова вкладка", VIEW, "https://www.google.com/", null, null, null, B, HI),               // HI
        new Action("com.brave.browser", "New tab", "Нова вкладка", VIEW, "https://www.google.com/", null, null, null, B, HI),                // HI
        new Action("com.duckduckgo.mobile.android", "New tab", "Нова вкладка", VIEW, "https://duckduckgo.com/", null, null, null, B, HI),    // HI

        // ================= Mail: compose =================
        new Action("com.microsoft.office.outlook", "Compose", "Новий лист", SENDTO, "mailto:", null, null, null, B, HI),          // HI
        new Action("ch.protonmail.android", "Compose", "Новий лист", SENDTO, "mailto:", null, null, null, B, HI),                 // HI
        new Action("com.samsung.android.email.provider", "Compose", "Новий лист", SENDTO, "mailto:", null, null, null, B, HI),    // HI
        new Action("com.yahoo.mobile.client.android.mail", "Compose", "Новий лист", SENDTO, "mailto:", null, null, null, B, HI),  // HI
        new Action("com.fsck.k9", "Compose", "Новий лист", SENDTO, "mailto:", null, null, null, B, HI),                           // HI (K-9 / Thunderbird)

        // ================= Messengers & social =================
        new Action("org.telegram.messenger", "New message", "Нове повідомлення", VIEW, "tg://msg?text=", null, null, null, B, MED),     // MED (opens chat picker)
        new Action("org.telegram.messenger.web", "New message", "Нове повідомлення", VIEW, "tg://msg?text=", null, null, null, B, MED), // MED
        new Action("org.thunderdog.challegram", "New message", "Нове повідомлення", VIEW, "tg://msg?text=", null, null, null, B, MED),  // MED (Telegram X)
        new Action("com.whatsapp", "New message", "Нове повідомлення", VIEW, "whatsapp://send?text=", null, null, null, B, HI),         // HI (contact picker)
        new Action("com.whatsapp.w4b", "New message", "Нове повідомлення", VIEW, "whatsapp://send?text=", null, null, null, B, HI),     // HI
        new Action("com.viber.voip", "New message", "Нове повідомлення", VIEW, "viber://forward?text=", null, null, null, B, MED),      // MED
        new Action("org.thoughtcrime.securesms", "New message", "Нове повідомлення", SEND, null, TEXT, EXTRA_TEXT, "", B, MED),         // MED (Signal share picker)
        new Action("com.facebook.orca", "New message", "Нове повідомлення", SEND, null, TEXT, EXTRA_TEXT, "", B, MED),                  // MED (Messenger share picker)
        new Action("com.discord", "Direct messages", "Особисті", VIEW, "https://discord.com/channels/@me", null, null, null, B, MED),    // MED
        new Action("com.facebook.katana", "Notifications", "Сповіщення", VIEW, "fb://notifications", null, null, null, B, MED),         // MED
        new Action("com.instagram.android", "Direct", "Директ", VIEW, "https://www.instagram.com/direct/inbox/", null, null, null, B, MED), // MED
        new Action("com.instagram.barcelona", "New post", "Новий пост", VIEW, "https://www.threads.net/intent/post", null, null, null, B, MED), // MED (Threads)
        new Action("com.zhiliaoapp.musically", "Following", "Підписки", VIEW, "https://www.tiktok.com/following", null, null, null, B, MED),    // MED (TikTok)
        new Action("com.twitter.android", "New post", "Новий пост", VIEW, "twitter://post?message=", null, null, null, B, MED),         // MED (X compose)
        new Action("com.reddit.frontpage", "New post", "Новий пост", VIEW, "https://www.reddit.com/submit", null, null, null, B, MED),   // MED
        new Action("com.linkedin.android", "Messages", "Повідомлення", VIEW, "https://www.linkedin.com/messaging/", null, null, null, B, MED), // MED
        new Action("us.zoom.videomeetings", "Join meeting", "Приєднатися", VIEW, "zoomus://zoom.us/join", null, null, null, B, MED),    // MED

        // ================= Media =================
        new Action("com.spotify.music", "Liked songs", "Улюблені треки", VIEW, "spotify:collection:tracks", null, null, null, B, HI),    // HI
        new Action("tv.twitch.android.app", "Following", "Відстежувані", VIEW, "twitch://following", null, null, null, B, HI),         // HI (documented Twitch deep link)
        new Action("com.netflix.mediaclient", "My List", "Мій список", VIEW, "https://www.netflix.com/browse/my-list", null, null, null, B, MED), // MED
        new Action("com.shazam.android", "Recognize song", "Розпізнати пісню", "com.shazam.android.intent.actions.START_TAGGING", null, null, null, null, B, MED), // MED

        // ================= Navigation / transport =================
        new Action("com.waze", "Drive home", "Додому", VIEW, "https://waze.com/ul?favorite=home&navigate=yes", null, null, null, B, HI), // HI (Waze deep-link docs)
        new Action("com.ubercab", "Request ride", "Замовити поїздку", VIEW, "uber://?action=setPickup&pickup=my_location", null, null, null, B, HI), // HI (Uber deep-link docs)

        // ================= AI / productivity / misc =================
        new Action("com.openai.chatgpt", "New chat", "Новий чат", VIEW, "https://chatgpt.com/", null, null, null, B, MED),             // MED
        new Action("com.anthropic.claude", "New chat", "Новий чат", VIEW, "https://claude.ai/new", null, null, null, B, MED),          // MED
        new Action("com.todoist", "Add task", "Нове завдання", VIEW, "todoist://addtask", null, null, null, B, MED),                  // MED
        new Action("com.duolingo", "Learn", "Навчання", VIEW, "https://www.duolingo.com/learn", null, null, null, B, MED),            // MED
        new Action("com.chess", "Play online", "Грати онлайн", VIEW, "https://www.chess.com/play/online", null, null, null, B, MED),  // MED
        new Action("com.paypal.android.p2pmobile", "Send money", "Надіслати гроші", VIEW, "https://www.paypal.com/myaccount/transfer/homepage", null, null, null, B, MED), // MED

        // ================= Ukraine =================
        new Action("com.kyivstar.mykyivstar", "Balance", "Баланс", DIAL, "tel:*111%23", null, null, null, U, HI),  // HI (USSD *111#, user presses call)
        new Action("com.mts.mymts", "Balance", "Баланс", DIAL, "tel:*101%23", null, null, null, U, MED),           // MED: action is HI (*101#), My Vodafone UA package id unverified
        new Action("com.life.my", "Balance", "Баланс", DIAL, "tel:*111%23", null, null, null, U, HI),              // HI (lifecell *111#)
        new Action("ua.privatbank.ap24", "Call bank", "Дзвінок у банк", DIAL, "tel:3700", null, null, null, U, HI), // HI (PrivatBank short number 3700, prefilled only)
        new Action("ua.novaposhtaa", "Track parcel", "Відстежити", VIEW, "https://tracking.novaposhta.ua/", null, null, null, U, MED), // MED (opens app if it claims the link, else browser)
    };

    private static final HashMap<String, Action> BY_PKG = new HashMap<>();
    static {
        for (Action a : ALL) BY_PKG.put(a.pkg, a);
    }

    /** Main action for a package, or null if none is known. */
    static Action find(String pkg) {
        return pkg == null ? null : BY_PKG.get(pkg);
    }

    /** Builds the intent for an action (package set when bound, FLAG_ACTIVITY_NEW_TASK). */
    static Intent intent(Action a) {
        Intent i = new Intent(a.action);
        Uri uri = a.data != null ? Uri.parse(a.data) : null;
        if (uri != null && a.mime != null) i.setDataAndType(uri, a.mime);
        else if (uri != null) i.setData(uri);
        else if (a.mime != null) i.setType(a.mime);
        if (a.extraKey != null) i.putExtra(a.extraKey, a.extraVal);
        if (a.bind) i.setPackage(a.pkg);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return i;
    }

    /** Intent for the package's main action if something can handle it, else null (launch app normally). */
    static Intent resolve(PackageManager pm, String pkg) {
        Action a = find(pkg);
        if (a == null) return null;
        Intent i = intent(a);
        return i.resolveActivity(pm) != null ? i : null;
    }
}

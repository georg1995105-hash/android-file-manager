package io.personal.filemanager.data;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Recent-only presentation policy. Neither indexes nor files are changed. */
public final class RecentFilePolicy {
    public static final int WINDOW_DAYS = 14;
    private static final long DAY_MS = 24L * 60L * 60L * 1000L;
    private static final Set<String> SERVICE_DIRS = new HashSet<>(Arrays.asList(
            "cache", "caches", "thumbnail", "thumbnails", "thumbs", "lost.dir"));
    // Known messenger-owned Android/media package roots. A copy to a normal
    // user directory is not in this exclusion; arbitrary other roots are allowed.
    private static final Set<String> MESSENGER_PACKAGES = new HashSet<>(Arrays.asList(
            "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger",
            "org.telegram.messenger.web", "org.telegram.plus", "org.thunderdog.challegram",
            "com.viber.voip", "org.thoughtcrime.securesms", "com.facebook.orca",
            "com.facebook.mlite", "com.discord", "com.skype.raider", "com.tencent.mm",
            "com.tencent.mobileqq", "com.imo.android.imoim", "jp.naver.line.android",
            "com.instagram.android", "com.snapchat.android", "ru.ok.messages",
            "com.vkontakte.android", "ru.oneme.app", "com.google.android.apps.messaging",
            "com.samsung.android.messaging", "com.android.mms"));
    private static final Set<String> LEGACY_TELEGRAM_MEDIA = new HashSet<>(Arrays.asList(
            "telegram images", "telegram video", "telegram audio", "telegram voice",
            "telegram voice messages"));
    private static final Set<String> LEGACY_VIBER_MEDIA = new HashSet<>(Arrays.asList(
            "media", "viber images", "viber videos", "viber audio"));

    private RecentFilePolicy() {}

    public static long windowStart(long nowMs) {
        return Math.max(1L, nowMs - WINDOW_DAYS * DAY_MS);
    }

    /** DATE_ADDED is never evidence of a recent event. Converts only actual second-based columns. */
    public static Long millisFromSeconds(long seconds) {
        return seconds > 0 && seconds <= Long.MAX_VALUE / 1000L ? seconds * 1000L : null;
    }

    private static Long valid(Long value, long nowMs) {
        return value != null && value > 0L && value <= nowMs ? value : null;
    }

    /**
     * Choose the latest credible file event. A known old filesystem mtime
     * overrides a conflicting newer index modification. Unknown/future times
     * are not replaced with the indexing time or the current clock.
     */
    public static Long recentAt(long nowMs, long minMs, Long actualModifiedMs,
                                Long creationMs, Long indexedModifiedMs, Long takenMs) {
        Long modified = actualModifiedMs != null && actualModifiedMs > 0L
                ? valid(actualModifiedMs, nowMs) : valid(indexedModifiedMs, nowMs);
        Long result = null;
        for (Long candidate : Arrays.asList(modified, valid(creationMs, nowMs), valid(takenMs, nowMs))) {
            if (candidate != null && (result == null || candidate > result)) result = candidate;
        }
        return result != null && result >= Math.max(windowStart(nowMs), minMs) ? result : null;
    }

    public static boolean allowsPath(String path) {
        if (path == null || path.isEmpty()) return false;
        List<String> all = new ArrayList<>();
        for (String part : path.split("/")) {
            if (!part.isEmpty()) all.add(part.toLowerCase(Locale.ROOT));
        }
        if (all.isEmpty()) return false;
        int offset = 0;
        if ("sdcard".equals(all.get(0))) offset = 1;
        else if (all.size() >= 3 && "storage".equals(all.get(0))) {
            if ("emulated".equals(all.get(1)) ||
                    ("self".equals(all.get(1)) && "primary".equals(all.get(2)))) offset = 3;
            else offset = 2;  // /storage/<removable volume>
        } else if (all.size() >= 3 && "mnt".equals(all.get(0)) && "media_rw".equals(all.get(1))) offset = 3;
        else if (all.size() >= 2 && "mnt".equals(all.get(0)) && "sdcard".equals(all.get(1))) offset = 2;
        if (offset >= all.size()) return false;
        List<String> parts = all.subList(offset, all.size());
        for (int i = 0; i < parts.size(); i++) {
            String part = parts.get(i);
            // Same hidden-segment behavior as the existing media list.
            if (part.length() > 1 && part.startsWith(".")) return false;
            if (i < parts.size() - 1 && SERVICE_DIRS.contains(part)) return false;
        }
        if (parts.size() > 2 && "android".equals(parts.get(0))) {
            final String area = parts.get(1);
            if ("data".equals(area) || "obb".equals(area)) return false;
            if ("media".equals(area) && parts.size() > 3 && MESSENGER_PACKAGES.contains(parts.get(2))) return false;
        }
        // Narrow legacy auto-media roots; don't ban a user-created folder
        // named Telegram under Downloads, Documents, Pictures, etc.
        if (parts.size() > 2) {
            String root = parts.get(0);
            String dir = parts.get(1);
            if (("whatsapp".equals(root) || "whatsapp business".equals(root)) && "media".equals(dir)) return false;
            if ("telegram".equals(root) && LEGACY_TELEGRAM_MEDIA.contains(dir)) return false;
            if ("viber".equals(root) && LEGACY_VIBER_MEDIA.contains(dir)) return false;
        }
        return true;
    }
}

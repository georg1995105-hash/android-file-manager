package io.personal.filemanager.data;

import org.junit.Test;

public final class RecentFilePolicyTest {
    private static final long DAY = 24L * 60L * 60L * 1000L;
    private static final long NOW = 1_798_000_000_000L;
    private static final long CUT = NOW - 14 * DAY;
    private static final long OLD = NOW - 80 * DAY;
    private static final long FRESH = NOW - DAY;

    private static void require(boolean value, String test) {
        if (!value) throw new AssertionError(test);
    }

    private static void paths() {
        for (String path : new String[] {
                "/storage/emulated/0/Download/Telegram/exported.jpg",
                "/storage/emulated/0/Download/Передача/received.txt",
                "/storage/emulated/0/Documents/project/cache-notes.txt",
                "/storage/emulated/0/DCIM/Camera/new.jpg",
                "/storage/emulated/0/Pictures/own.png",
                "/storage/emulated/0/Camera/family.png",
                "/storage/emulated/0/Pictures/Telegram/saved.jpg",
                "/storage/emulated/0/PersonalFolder/file.pdf",
                "/storage/emulated/0/Documents/Android/data/notes.xml",
                "/storage/ABC1-2345/Download/document.pdf",
                "/mnt/media_rw/ABC1-2345/Documents/sd.txt",
                "/sdcard/Android/media/non.messenger.recorder/recording.wav",
                "/sdcard/Telegram/Telegram Documents/user-document.pdf"
        }) require(RecentFilePolicy.allowsPath(path), "must retain " + path);

        for (String path : new String[] {
                "/storage/emulated/0/Android/media/com.whatsapp/WhatsApp/Media/pic.jpg",
                "/storage/emulated/0/ANDROID/MEDIA/ORG.TELEGRAM.MESSENGER/Telegram/photo.jpg",
                "/storage/emulated/10/Android/media/com.whatsapp.w4b/WhatsApp Business/Media/pic.jpg",
                "/storage/ABC1-2345/Android/media/com.viber.voip/video.mp4",
                "/mnt/media_rw/ABC1-2345/Android/media/org.thoughtcrime.securesms/file.jpg",
                "/sdcard/WhatsApp/Media/WhatsApp Images/photo.jpg",
                "/sdcard/Telegram/Telegram Video/clip.mp4",
                "/storage/emulated/0/Pictures/.thumbnails/1.jpg",
                "/storage/emulated/0/Download/Cache/cached.bin",
                "/storage/emulated/0/Download/Передача/.staging/partial",
                "/storage/emulated/0/Android/data/com.example/file.bin",
                "/storage/emulated/0/Android/obb/app/main.obb",
                "/storage/ABC1-2345/LOST.DIR/recovered.file"
        }) require(!RecentFilePolicy.allowsPath(path), "must exclude from recent only " + path);
    }

    private static void timestamps() {
        require(RecentFilePolicy.windowStart(NOW) == CUT, "exact window");
        // New index-add time can make a row a candidate, but it never becomes a
        // chronological event or rescues an old actual mtime.
        require(RecentFilePolicy.recentAt(NOW, CUT, OLD, OLD, FRESH, OLD) == null,
                "old actual file, incorrectly recent indexed modified/added");
        require(RecentFilePolicy.recentAt(NOW, CUT, CUT, CUT, CUT, null) == CUT,
                "14-day inclusive boundary");
        require(RecentFilePolicy.recentAt(NOW, CUT, CUT-1L, CUT-1L, FRESH, null) == null,
                "one millisecond older is excluded");
        require(RecentFilePolicy.recentAt(NOW, CUT, FRESH, OLD, OLD, OLD) == FRESH,
                "real recent modification");
        require(RecentFilePolicy.recentAt(NOW, CUT, OLD, FRESH, OLD, OLD) == FRESH,
                "actual freshly created copy retaining original mtime");
        require(RecentFilePolicy.recentAt(NOW, CUT, OLD, OLD, OLD, FRESH) == FRESH,
                "credible date taken");
        require(RecentFilePolicy.recentAt(NOW, CUT, 0L, null, FRESH, null) == FRESH,
                "indexed modified only when real mtime unknown");
        require(RecentFilePolicy.recentAt(NOW, CUT, null, null, null, null) == null,
                "missing timestamps never become now");
        require(RecentFilePolicy.recentAt(NOW, CUT, NOW+1L, null, OLD, NOW+2L) == null,
                "future metadata never becomes now");
        require(RecentFilePolicy.recentAt(NOW, NOW-1000L, FRESH, FRESH, FRESH, FRESH) == null,
                "optional narrower caller cutoff");
        require(RecentFilePolicy.millisFromSeconds(1798000000L) == NOW, "seconds to millis");
        require(RecentFilePolicy.millisFromSeconds(0L) == null, "unknown zero");
        require(RecentFilePolicy.millisFromSeconds(Long.MAX_VALUE) == null, "no overflow");
    }

    @Test public void actualPaths() { paths(); }
    @Test public void actualDates() { timestamps(); }

    // Same assertions can run in a plain JDK without Android/Gradle or downloads.
    public static void main(String[] args) {
        paths();
        timestamps();
        System.out.println("RecentFilePolicy: 26 path and 14 timestamp assertions passed");
    }
}

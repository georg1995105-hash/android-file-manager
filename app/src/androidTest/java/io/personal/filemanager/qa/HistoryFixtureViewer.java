package io.personal.filemanager.qa;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.widget.TextView;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;

/** The separate test APK runs outside the app's Kotlin runtime. */
public final class HistoryFixtureViewer extends Activity {
    private static void require(boolean valid) {
        if (!valid) throw new IllegalStateException();
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TextView label = new TextView(this);
        label.setTextSize(20f);
        setContentView(label);
        try {
            Intent intent = getIntent();
            Uri value = intent.getData();
            require(value != null && Intent.ACTION_VIEW.equals(intent.getAction())
                    && "content".equals(value.getScheme())
                    && "io.personal.filemanager.files".equals(value.getAuthority())
                    && value.getPathSegments().size() == 2
                    && "received".equals(value.getPathSegments().get(0)));
            String name = value.getLastPathSegment();
            require(name != null && name.matches("history-v82-[a-f0-9-]+-(sent|received)-binary\\.bin"));
            int read = Intent.FLAG_GRANT_READ_URI_PERMISSION;
            require((intent.getFlags() & read) != 0);
            require(checkUriPermission(value, Process.myPid(), Process.myUid(), read)
                    == PackageManager.PERMISSION_GRANTED);
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            int size = 0;
            try (InputStream input = getContentResolver().openInputStream(value)) {
                require(input != null);
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    size += count;
                    require(size <= 1024);
                    digest.update(buffer, 0, count);
                }
            }
            StringBuilder hash = new StringBuilder(64);
            for (byte b : digest.digest()) hash.append(String.format(Locale.ROOT, "%02x", b & 255));
            label.setText("History QA verified " + name + " bytes=" + size
                    + " sha256=" + hash + " uid=" + Process.myUid());
        } catch (Exception ignored) {
            label.setText("History QA fixture grant failed");
        }
    }
}

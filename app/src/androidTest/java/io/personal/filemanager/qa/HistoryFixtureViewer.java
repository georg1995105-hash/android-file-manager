package io.personal.filemanager.qa;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Process;
import android.util.Log;
import android.widget.TextView;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.List;

/**
 * Independent androidTest APK activity. Only platform Java APIs: the standalone
 * test process does not have the instrumented target APK's Kotlin runtime.
 */
public final class HistoryFixtureViewer extends Activity {
    private static final String TAG = "HistoryFixtureViewer";

    @Override public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TextView label = new TextView(this);
        label.setTextSize(20f);
        setContentView(label);
        Log.i(TAG, "HISTORY_FIXTURE_VIEW launched");
        try {
            Intent incoming = getIntent();
            Uri uri = incoming == null ? null : incoming.getData();
            require(incoming != null && Intent.ACTION_VIEW.equals(incoming.getAction()) &&
                    "application/octet-stream".equals(incoming.getType()) &&
                    uri != null && "content".equals(uri.getScheme()) &&
                    "io.personal.filemanager.files".equals(uri.getAuthority()));
            List<String> segments = uri.getPathSegments();
            require(segments.size() == 2 && "received".equals(segments.get(0)));
            String name = segments.get(1);
            // Only our uniquely named synthetic fixture, never arbitrary content.
            require(name.matches("history-v82-[a-f0-9-]+-(sent|received)-binary\\.bin"));
            require((incoming.getFlags() & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0);
            require(checkUriPermission(uri, Process.myPid(), Process.myUid(),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED);
            Log.i(TAG, "HISTORY_FIXTURE_VIEW exact read grant verified");

            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            int size = 0;
            try (InputStream stream = getContentResolver().openInputStream(uri)) {
                require(stream != null);
                byte[] buffer = new byte[256];
                int n;
                while ((n = stream.read(buffer)) != -1) {
                    size += n;
                    require(size <= 1024);
                    digest.update(buffer, 0, n);
                }
            }
            StringBuilder hex = new StringBuilder(64);
            for (byte b : digest.digest()) hex.append(String.format(Locale.ROOT, "%02x", b & 255));
            String receipt = "History QA verified " + name + " bytes=" + size +
                    " sha256=" + hex.toString() + " uid=" + Process.myUid();
            label.setText(receipt);
            Log.i(TAG, "HISTORY_FIXTURE_VIEW synthetic bytes hashed, uid=" + Process.myUid());
        } catch (Exception failure) {
            // No URI values, arbitrary filenames, file bytes or user data in logs.
            Log.e(TAG, "HISTORY_FIXTURE_VIEW failed: " + failure.getClass().getName());
            label.setText("History QA fixture grant failed");
        }
    }

    private static void require(boolean valid) {
        if (!valid) throw new SecurityException("Unexpected synthetic fixture or grant");
    }
}

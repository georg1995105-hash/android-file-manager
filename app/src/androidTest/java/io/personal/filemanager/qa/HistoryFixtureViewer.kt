package io.personal.filemanager.qa

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Process
import android.widget.TextView
import java.security.MessageDigest

/** Only in the separate androidTest APK. Reads one explicitly granted synthetic URI. */
class HistoryFixtureViewer : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val label = TextView(this).apply { textSize=20f }
        setContentView(label)
        try {
            val value=checkNotNull(intent.data)
            check(intent.action==Intent.ACTION_VIEW && value.scheme=="content" &&
                value.authority=="io.personal.filemanager.files" && value.pathSegments.size==2 &&
                value.pathSegments[0]=="received")
            val name=checkNotNull(value.lastPathSegment)
            check(Regex("history-v82-[a-f0-9-]+-(sent|received)-binary\\.bin").matches(name))
            check((intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
            check(checkUriPermission(value,Process.myPid(),Process.myUid(),Intent.FLAG_GRANT_READ_URI_PERMISSION)==PackageManager.PERMISSION_GRANTED)
            val digest=MessageDigest.getInstance("SHA-256")
            var size=0
            checkNotNull(contentResolver.openInputStream(value)).use {
                val buf=ByteArray(4096)
                while(true) {
                    val n=it.read(buf)
                    if(n<0)break
                    size+=n;check(size<=1024);digest.update(buf,0,n)
                }
            }
            val hash=digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
            label.text="History QA verified $name bytes=$size sha256=$hash uid=${Process.myUid()}"
        } catch (_: Exception) {
            // No URI strings, path names, user messages or bytes are logged.
            label.text="History QA fixture grant failed"
        }
    }
}

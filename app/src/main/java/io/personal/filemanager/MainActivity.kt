package io.personal.filemanager

import android.os.Bundle
import android.content.Intent
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import io.personal.filemanager.data.IncomingFiles
import io.personal.filemanager.data.IncomingResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import io.personal.filemanager.ui.AppRoot
import io.personal.filemanager.ui.theme.FileManagerTheme
import io.personal.filemanager.ui.theme.AppColors
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {
    private var incomingPath by mutableStateOf<String?>(null)
    private var incomingShared by mutableStateOf<List<android.net.Uri>>(emptyList())
    private var importJob: Job? = null

    @Suppress("DEPRECATION")
    private fun openIncoming(incoming: Intent?) {
        if (incoming?.action == Intent.ACTION_SEND || incoming?.action == Intent.ACTION_SEND_MULTIPLE) {
            val uris = ArrayList<android.net.Uri>()
            runCatching {
                if (incoming.action == Intent.ACTION_SEND) incoming.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM)?.let(uris::add)
                else incoming.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM)?.let(uris::addAll)
                val clips = incoming.clipData
                if (clips != null) for (i in 0 until minOf(clips.itemCount,100)) clips.getItemAt(i).uri?.let(uris::add)
            }
            incomingShared = uris.filter { it.scheme == "content" }.distinct().take(100)
            if (incomingShared.isEmpty()) Toast.makeText(this,"Нет файлов для отправки",Toast.LENGTH_SHORT).show()
            return
        }
        if (incoming?.action != Intent.ACTION_VIEW) return
        importJob?.cancel()
        importJob = lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { IncomingFiles.receive(this@MainActivity, incoming) }
            when (result) {
                is IncomingResult.Imported -> {
                    incomingPath = result.file.absolutePath
                    Toast.makeText(this@MainActivity,
                        "Открыта копия документа: исходный файл не изменяется.", Toast.LENGTH_LONG).show()
                }
                is IncomingResult.Error ->
                    Toast.makeText(this@MainActivity, result.message, Toast.LENGTH_LONG).show()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openIncoming(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        super.onCreate(savedInstanceState)
        val settings = (application as FileManagerApp).container.settings
        lifecycleScope.launch {
            // Resolve the real persisted preference before the first app
            // composition. In particular, do not flash the new default
            // on an update or recreation with another explicit palette.
            val initialTheme = (try {
                withTimeoutOrNull(400L) { settings.nexusTheme.first() }
            } catch (_: IOException) {
                null
            }) ?: AppColors.theme
            AppColors.applyTheme(initialTheme)
            setContent {
                val theme by settings.nexusTheme.collectAsStateWithLifecycle(initialValue = initialTheme)
                FileManagerTheme(theme) {
                    AppRoot(incomingPath = incomingPath, onIncomingConsumed = { incomingPath = null },
                        incomingShared = incomingShared, onSharedConsumed = { incomingShared = emptyList() })
                }
            }
        }
        openIncoming(intent)
    }
}

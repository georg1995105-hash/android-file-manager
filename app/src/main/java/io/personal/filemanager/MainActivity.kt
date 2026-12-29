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
    private var shareId by mutableStateOf(0L)
    private var shareConsumed = false

    @Suppress("DEPRECATION")
    private fun openIncoming(incoming: Intent?) {
        if (incoming?.action == Intent.ACTION_SEND || incoming?.action == Intent.ACTION_SEND_MULTIPLE) {
            shareConsumed = false
            shareId++
            // Extras and ClipData can describe the same batch. Reject an oversized
            // or invalid handoff as a whole; never silently send only the first files.
            incomingShared = runCatching {
                val unique = linkedSetOf<android.net.Uri>()
                fun add(uri: android.net.Uri?) {
                    if (uri == null) return
                    require(uri.scheme == "content" && !uri.authority.isNullOrBlank())
                    unique.add(uri)
                    require(unique.size <= 100)
                }
                if (incoming.action == Intent.ACTION_SEND)
                    add(incoming.getParcelableExtra<android.net.Uri>(Intent.EXTRA_STREAM))
                else incoming.getParcelableArrayListExtra<android.net.Uri>(Intent.EXTRA_STREAM)?.let {
                    require(it.size <= 100); it.forEach(::add)
                }
                incoming.clipData?.let { clip ->
                    require(clip.itemCount <= 100)
                    for (i in 0 until clip.itemCount) add(clip.getItemAt(i).uri)
                }
                unique.toList()
            }.getOrElse { emptyList() }
            if (incomingShared.isEmpty()) Toast.makeText(this, "Выберите до 100 доступных файлов", Toast.LENGTH_SHORT).show()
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("pfm.share.consumed", shareConsumed)
        outState.putLong("pfm.share.id", shareId)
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
        shareConsumed = savedInstanceState?.getBoolean("pfm.share.consumed") ?: false
        shareId = savedInstanceState?.getLong("pfm.share.id") ?: 0L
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
                    val renderedShare = shareId
                    AppRoot(incomingPath = incomingPath, onIncomingConsumed = { incomingPath = null },
                        incomingShared = incomingShared, incomingShareId = renderedShare, onSharedConsumed = {
                            if (shareId == renderedShare) { shareConsumed = true; incomingShared = emptyList() }
                        })
                }
            }
        }
        if (!shareConsumed || (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE))
            openIncoming(intent)
    }
}

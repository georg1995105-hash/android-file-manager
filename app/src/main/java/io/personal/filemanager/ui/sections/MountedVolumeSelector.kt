package io.personal.filemanager.ui.sections

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.StatFs
import android.os.storage.StorageManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.data.RemovableVolume
import io.personal.filemanager.data.StorageInfo
import io.personal.filemanager.ui.LocalNavigator
import io.personal.filemanager.ui.Routes
import io.personal.filemanager.ui.appContainer
import io.personal.filemanager.ui.components.RefreshWhileVisible
import io.personal.filemanager.ui.components.tvRemoteFocus
import io.personal.filemanager.ui.isTelevisionUi
import io.personal.filemanager.ui.theme.AppColors
import io.personal.filemanager.ui.theme.NexusLayer
import io.personal.filemanager.ui.theme.nexusMaterial
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class MountedVolume(val volume: RemovableVolume, val info: StorageInfo?)

private fun readVolumeInfo(path: String): StorageInfo? = runCatching {
    val fs = StatFs(path)
    val total = fs.totalBytes
    val available = fs.availableBytes
    if (total <= 0L || available < 0L || available > total) null
    else StorageInfo(totalBytes = total, freeBytes = available)
}.getOrNull()

/** Treat only a matching filesystem UUID or canonical mount path as an alias. */
private fun distinctMountedVolumes(context: Context, volumes: List<RemovableVolume>): List<RemovableVolume> {
    val manager = context.getSystemService(StorageManager::class.java)
    val seenPaths = mutableSetOf<String>()
    val seenUuids = mutableSetOf<String>()
    return volumes.filter { volume ->
        val file = File(volume.path)
        val canonical = runCatching { file.canonicalPath }.getOrDefault(file.absolutePath)
        val uuid = runCatching { manager?.getStorageVolume(file)?.uuid }
            .getOrNull()?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()
        // Record both identifiers even for an alias so a later path-only
        // alias also cannot introduce a duplicate. Never compare descriptions.
        val knownPath = !seenPaths.add(canonical)
        val knownUuid = uuid != null && !seenUuids.add(uuid)
        !knownPath && !knownUuid
    }
}

/** Real removable destinations live in the internal-memory browser, not Home. */
@Composable
internal fun MountedVolumeSelector(rootPath: String) {
    val storage = appContainer().storage
    // Keep this control in the actual primary-volume browser, even when it
    // restores a nested folder. Other roots and received folders stay intact.
    if (File(rootPath).absolutePath != File(storage.rootPath).absolutePath) return
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val tablet = !isTelevisionUi() && LocalConfiguration.current.smallestScreenWidthDp >= 600
    var revision by remember { mutableIntStateOf(0) }
    var choosing by remember { mutableStateOf(false) }
    // Same mount/unmount observation previously used by the Home cards.
    RefreshWhileVisible(null) { revision++ }
    DisposableEffect(context) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) { revision++ }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addAction(Intent.ACTION_MEDIA_EJECT)
            addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
            addDataScheme("file")
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        }.isSuccess
        onDispose { if (registered) context.unregisterReceiver(receiver) }
    }
    val volumes by produceState<List<MountedVolume>>(emptyList(), revision, tablet) {
        value = withContext(Dispatchers.IO) {
            distinctMountedVolumes(context, storage.removableVolumes()).map { volume ->
                MountedVolume(volume, if (tablet) readVolumeInfo(volume.path) else null)
            }
        }
    }
    LaunchedEffect(volumes.isEmpty()) { if (volumes.isEmpty()) choosing = false }
    if (volumes.isEmpty()) return
    fun open(volume: RemovableVolume) {
        choosing = false
        // The same existing browser route previously used by Home's cards,
        // with each external mount as its own file-system root.
        navigator.open(Routes.browser(volume.path))
    }
    if (tablet) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
            val paired = maxWidth >= 740.dp && volumes.size > 1
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (paired) {
                    volumes.indices.toList().chunked(2).forEach { pair ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            pair.forEach { index ->
                                val item = volumes[index]
                                MountedVolumeStats(item, index, Modifier.weight(1f)) { open(item.volume) }
                            }
                            if (pair.size == 1) Spacer(Modifier.weight(1f))
                        }
                    }
                } else {
                    volumes.forEachIndexed { index, item ->
                        MountedVolumeStats(item, index, Modifier.widthIn(max = 540.dp).fillMaxWidth()) { open(item.volume) }
                    }
                }
            }
        }
    } else {
        val shape = RoundedCornerShape(14.dp)
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                .nexusMaterial(shape, NexusLayer.Recess).tvRemoteFocus(shape)
                .testTag("nexus-browser-volumes").clickable(role = Role.Button) { choosing = true }
                .heightIn(min = 46.dp).padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Outlined.Storage, null, tint = AppColors.Accent, modifier = Modifier.size(22.dp))
            Text("Накопители", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = AppColors.TextPrimary)
            Icon(Icons.Outlined.ChevronRight, null, tint = AppColors.TextSecondary)
        }
    }

    if (choosing && !tablet) {
        AlertDialog(
            onDismissRequest = { choosing = false },
            title = { Text("Накопители") },
            text = {
                Column(Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    volumes.forEachIndexed { index, item ->
                        val volume = item.volume
                        val shape = RoundedCornerShape(13.dp)
                        Row(
                            Modifier.fillMaxWidth().clip(shape).tvRemoteFocus(shape)
                                .testTag("nexus-browser-mounted-volume-$index")
                                .clickable(role = Role.Button) { open(volume) }
                                .heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(Icons.Outlined.Storage, null, tint = AppColors.Accent)
                            Column(Modifier.weight(1f)) {
                                Text(volume.title, color = AppColors.TextPrimary)
                                Text(volume.path, color = AppColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
                                if (volume.readOnly) Text("Только чтение", color = AppColors.TextSecondary,
                                    style = MaterialTheme.typography.labelSmall)
                            }
                            Icon(Icons.Outlined.ChevronRight, null, tint = AppColors.TextSecondary)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { choosing = false }, modifier = Modifier.tvRemoteFocus()) { Text("Закрыть") }
            },
        )
    }
}

@Composable
private fun MountedVolumeStats(item: MountedVolume, index: Int, modifier: Modifier, onClick: () -> Unit) {
    val volume = item.volume
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier.nexusMaterial(shape, NexusLayer.Tile).tvRemoteFocus(shape)
            .testTag("nexus-browser-mounted-volume-$index")
            .clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(Icons.Outlined.Storage, null, tint = AppColors.Accent, modifier = Modifier.size(26.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            val info = item.info
            val fraction = info?.let { it.usedBytes.toDouble() / it.totalBytes.toDouble() }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(volume.title, modifier = Modifier.weight(1f), color = AppColors.TextPrimary,
                    style = MaterialTheme.typography.titleSmall)
                if (fraction != null) Text((fraction * 100).roundToInt().toString() + "%",
                    color = AppColors.Accent, style = MaterialTheme.typography.titleSmall)
            }
            if (info == null) {
                Text("Объём недоступен", color = AppColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
            } else {
                Text(formatSize(info.usedBytes) + " занято · " + formatSize(info.freeBytes) + " свободно · " + formatSize(info.totalBytes) + " всего",
                    color = AppColors.TextSecondary, style = MaterialTheme.typography.bodySmall)
                Box(Modifier.fillMaxWidth().height(5.dp).clip(CircleShape).background(AppColors.Surface)) {
                    Box(Modifier.fillMaxWidth((fraction ?: 0.0).toFloat().coerceIn(0f, 1f))
                        .fillMaxHeight().background(AppColors.Accent))
                }
            }
            if (volume.readOnly) Text("Только чтение", color = AppColors.TextSecondary, style = MaterialTheme.typography.labelSmall)
            Text(volume.path, color = AppColors.TextSecondary, style = MaterialTheme.typography.labelSmall)
        }
        Icon(Icons.Outlined.ChevronRight, null, tint = AppColors.TextSecondary)
    }
}

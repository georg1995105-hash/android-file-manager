package io.personal.filemanager.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.personal.filemanager.core.formatSize
import io.personal.filemanager.data.analyzer.CleanupInsight
import io.personal.filemanager.data.analyzer.CleanupInsightPolicy
import io.personal.filemanager.data.analyzer.CleanupTarget
import io.personal.filemanager.ui.LocalNavigator
import io.personal.filemanager.ui.Routes
import io.personal.filemanager.ui.analyzer.AnalyzerViewModel
import io.personal.filemanager.ui.appContainer
import io.personal.filemanager.ui.components.RefreshWhileVisible
import io.personal.filemanager.ui.theme.AppColors
import io.personal.filemanager.ui.theme.NexusLayer
import io.personal.filemanager.ui.theme.nexusMaterial
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Only composed when a phone root-settings viewport has measured space above its controls. */
@Composable
internal fun StorageCleanupCard() {
    val container = appContainer()
    val nav = LocalNavigator.current
    val snapshot by AnalyzerViewModel.latestAnalysis.collectAsStateWithLifecycle()
    val mediaChanges = remember(container) { container.media.changes() }
    var revision by remember { mutableIntStateOf(0) }
    RefreshWhileVisible(mediaChanges) { revision++ }
    val current = snapshot
    // Revalidate only a bounded set of paths already discovered by the last explicit scan.
    // Keying the state prevents an old recommendation leaking across revisions.
    val insight by key(current, revision) {
        produceState<CleanupInsight?>(null) {
            if (current != null && current.rootPath == container.storage.rootPath &&
                container.storage.hasAllFilesAccess()
            ) {
                value = withContext(Dispatchers.IO) { CleanupInsightPolicy.choose(current) }
            }
        }
    }
    val finding = insight
    if (current != null && finding == null) return

    val title = when (finding?.target) {
        CleanupTarget.DUPLICATES -> "Одинаковые медиа"
        CleanupTarget.OLD_APK -> "APK не менялись 30+ дн."
        CleanupTarget.LARGE_DOWNLOADS -> "Загрузки ≥100 МиБ"
        null -> "Проверить память"
    }
    val detail = finding?.let {
        when (it.target) {
            CleanupTarget.DUPLICATES -> "Копии: ${it.count} · до ${formatSize(it.bytes)}"
            CleanupTarget.OLD_APK, CleanupTarget.LARGE_DOWNLOADS ->
                "Найдено: ${it.count} · ${formatSize(it.bytes)}"
        }
    } ?: "Найти одинаковые и крупные файлы"
    val shape = RoundedCornerShape(18.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).nexusMaterial(shape, NexusLayer.Instrument)
            .clickable {
                nav.open(finding?.let { Routes.analyzerFocused(it.target.routeKey) } ?: Routes.ANALYZER)
            }.testTag("settings_storage_cleanup").padding(horizontal = 12.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Outlined.Storage, contentDescription = null, modifier = Modifier.size(24.dp), tint = AppColors.Accent)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                color = AppColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = AppColors.TextPrimary,
                maxLines = if (finding == null) 2 else 1, overflow = TextOverflow.Ellipsis)
            if (finding != null) {
                Text(
                    if (finding.partialAnalysis) "По неполному анализу" else "По последнему анализу",
                    style = MaterialTheme.typography.bodySmall, color = AppColors.TextSecondary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = AppColors.TextSecondary, modifier = Modifier.size(20.dp))
    }
}

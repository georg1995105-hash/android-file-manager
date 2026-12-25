package io.personal.filemanager.ui.transfer

import android.content.Intent
import android.net.Uri

internal enum class TransferSource { GALLERY, FILES }

/** Open the user's compatible installed provider rather than hard-coding a
 * package or forcing DocumentsUI. Temporary grants are consumed immediately. */
internal fun transferSourceIntent(source: TransferSource): Intent =
    Intent(Intent.ACTION_GET_CONTENT).apply {
        type = "*/*"
        addCategory(Intent.CATEGORY_OPENABLE)
        putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (source == TransferSource.GALLERY)
            putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
    }

internal fun selectedTransferUris(result: Intent?): List<Uri> {
    if (result == null) return emptyList()
    val values = buildList {
        result.data?.let { add(it) }
        result.clipData?.let { clip -> for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let { add(it) } }
    }.distinct()
    require(values.size <= 100 && values.all { it.scheme == "content" }) { "Выберите до 100 доступных файлов" }
    return values
}

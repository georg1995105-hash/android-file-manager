package io.personal.filemanager.data.transfer

import android.content.Context
import java.io.File

/** The peer never chooses a staging path. A record is scoped to one identity, volume and exact offer. */
internal class TransferPartials(context: Context) {
    private val saved = context.getSharedPreferences("transfer-partials", Context.MODE_PRIVATE)
    fun key(identity: String, target: File, name: String, size: Long, hash: String) =
        listOf(identity, target.absolutePath, name, size.toString(), hash).joinToString("\u0000").transferHash()

    fun find(key: String, target: File): String? {
        val name = saved.getString(key, null) ?: return null
        return name.takeIf { it.matches(Regex("incoming-[0-9]+[.]part")) && File(target, ".staging/$it").isFile }
    }

    fun remember(key: String, receiver: IncomingTransfer) {
        saved.edit().putString(key, receiver.partialName()).apply()
    }

    fun remove(key: String?) {
        if (key != null) saved.edit().remove(key).apply()
    }
}

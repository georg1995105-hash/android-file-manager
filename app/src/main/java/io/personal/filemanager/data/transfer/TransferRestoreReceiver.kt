package io.personal.filemanager.data.transfer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restore only the user's enabled local receiver; never restore pairing/browser access. */
class TransferRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)
            TransferService.startRemembered(context)
    }
}

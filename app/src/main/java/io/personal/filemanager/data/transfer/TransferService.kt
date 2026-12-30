package io.personal.filemanager.data.transfer

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import io.personal.filemanager.FileManagerApp
import io.personal.filemanager.MainActivity
import io.personal.filemanager.R
import kotlinx.coroutines.*

/** Local device communication survives leaving the UI. Restart accepts remembered peers only. */
class TransferService : Service() {
    private val manager get() = (application as FileManagerApp).container.transfer
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var wake: PowerManager.WakeLock? = null
    private var multicast: WifiManager.MulticastLock? = null
    override fun onCreate() {
        super.onCreate()
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(NotificationChannel("transfer", "Передача файлов", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, TransferService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, "transfer").setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("Передача работает в фоне").setContentText("Доверенные устройства могут присылать файлы без открытия приложения")
            .setContentIntent(open).setOngoing(true).addAction(Notification.Action.Builder(null, "Остановить", stop).build()).build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(40, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else startForeground(40, notification)
        multicast = (applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager)
            ?.createMulticastLock("filemanager:discovery")?.apply { setReferenceCounted(false); acquire() }
        wake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "filemanager:transfer")
            .apply { setReferenceCounted(false) }
        // Keep the CPU awake only for actual transfer/preparation, never for idle listening.
        serviceScope.launch {
            while (isActive) {
                val active = manager.state.value.receiving.isNotEmpty() || manager.peerSession.busy ||
                    manager.peerSession.preparingSelection || manager.peerSession.queue?.running == true
                wake?.let { if (active) it.acquire(60_000L) else if (it.isHeld) it.release() }
                delay(5000L)
            }
        }
    }
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            preferences(this).edit().putBoolean("enabled", false).commit()
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null || intent.action == BACKGROUND) {
            if (!enabled(this) || !manager.access.hasKnown()) {
                stopSelf()
                return START_NOT_STICKY
            }
            manager.backgroundOpened()
        } else {
            preferences(this).edit().putBoolean("enabled", true).commit()
            manager.start()
        }
        return START_STICKY
    }
    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }
    override fun onDestroy() {
        serviceScope.cancel()
        manager.stop()
        wake?.let { if (it.isHeld) it.release() }
        multicast?.let { if (it.isHeld) it.release() }
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val BACKGROUND = "io.personal.filemanager.transfer.BACKGROUND"
        private fun preferences(context: Context) = context.getSharedPreferences("transfer-background", Context.MODE_PRIVATE)
        internal fun enabled(context: Context) = preferences(context).getBoolean("enabled", true)
        internal fun startRemembered(context: Context) {
            if (!enabled(context) || !TransferAccess(context).hasKnown()) return
            // Android may deny a start in restricted/OEM states; foreground resume can retry.
            runCatching { context.startForegroundService(Intent(context, TransferService::class.java).setAction(BACKGROUND)) }
                .onFailure {
                    (context.applicationContext as? FileManagerApp)?.container?.transfer
                        ?.message("Android не разрешил фоновый приём. Откройте приложение для восстановления.")
                }
        }
    }
}

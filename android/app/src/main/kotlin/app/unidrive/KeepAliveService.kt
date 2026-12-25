package app.unidrive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Keeps UniDrive's process in the "foreground" class while it works with the screen elsewhere
 * (the browser during Google sign-in, later also uploads and downloads). Without it Android cuts
 * the network of a background app, and every request fails with "unable to resolve host".
 */
class KeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "UniDrive activity", NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(this, CHANNEL)
            .setContentTitle("UniDrive")
            .setContentText(intent?.getStringExtra(TEXT) ?: "Working…")
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setOngoing(true)
            .build()
        // The service type is only accepted from Android 10; on 8 and 9 the plain call is the only one.
        if (android.os.Build.VERSION.SDK_INT >= 29) startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else startForeground(1, note)
        return START_NOT_STICKY
    }

    companion object {
        private const val CHANNEL = "activity"
        private const val TEXT = "text"

        /** Call while the app is visible (Android refuses to start it from the background). */
        fun start(context: Context, text: String) =
            context.startForegroundService(Intent(context, KeepAliveService::class.java).putExtra(TEXT, text))

        fun stop(context: Context) = context.stopService(Intent(context, KeepAliveService::class.java))
    }
}

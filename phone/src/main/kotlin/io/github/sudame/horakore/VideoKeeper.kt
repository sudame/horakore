package io.github.sudame.horakore

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import android.util.Log

/**
 * 動画を変換したり配ったりしている間、画面を消したり別のアプリに移ったりしても、このアプリを動かし続ける。
 * 仕事そのものは [PhoneViewModel] がする。通知の許可は求めないので、通知は出ないことがある。
 */
class VideoKeeper : Service() {
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var wifiLock: WifiManager.WifiLock

    override fun onCreate() {
        super.onCreate()
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "horakore:video")
            .apply { acquire(MAX_MILLIS) }
        @Suppress("DEPRECATION") // 代わりの LOW_LATENCY は、画面が消えていると効かない。
        wifiLock = getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "horakore:video")
            .apply { acquire() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.video_channel), NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(getString(R.string.video_notification))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        try {
            startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (e: IllegalStateException) {
            // 始まるまでの間に、アプリが裏に回った。
            Log.w("VideoKeeper", "裏では始められない", e)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    /** 履歴からアプリを消したら、動画も終わりにする。 */
    override fun onTaskRemoved(rootIntent: Intent?) = stopSelf()

    override fun onDestroy() {
        if (wakeLock.isHeld) wakeLock.release()
        if (wifiLock.isHeld) wifiLock.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL = "video"
        private const val MAX_MILLIS = 3 * 60 * 60 * 1000L

        /** アプリが裏にいる間は始められない。そのときは、次に表に出たときにまた試せばよい。 */
        fun start(context: Context): Boolean = try {
            context.startService(Intent(context, VideoKeeper::class.java))
            true
        } catch (e: IllegalStateException) {
            Log.w("VideoKeeper", "裏では始められない", e)
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, VideoKeeper::class.java))
        }
    }
}

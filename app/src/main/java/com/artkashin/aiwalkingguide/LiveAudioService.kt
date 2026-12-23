package com.artkashin.aiwalkingguide

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.lang.ref.WeakReference

/** One visible, user-started call. Never recreate the microphone or a paid call after process death. */
class LiveAudioService : Service() {
    companion object {
        private const val CHANNEL = "live-speech"
        private const val STOP_GROUP = "live.stop.group"
        private const val STOP = "live.stop"
        private var running = WeakReference<LiveAudioService>(null)
        fun paid(value: Boolean) { running.get()?.updateNotice(value) }
        private var owner = WeakReference<LiveWalkActivity>(null)

        fun start(activity: LiveWalkActivity) {
            check(owner.get() == null)
            owner = WeakReference(activity)
            try {
                activity.startForegroundService(Intent(activity, LiveAudioService::class.java))
            } catch (e: Exception) {
                owner.clear()
                throw e
            }
        }

        fun release(activity: LiveWalkActivity) {
            if (owner.get() !== activity) return
            owner.clear()
            running.clear()
            activity.stopService(Intent(activity, LiveAudioService::class.java))
        }

        fun notificationsAvailable(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            return manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }
    }

    private lateinit var builder: NotificationCompat.Builder
    private fun updateNotice(paid: Boolean) {
        if (!::builder.isInitialized) return
        val label = owner.get()?.groupNotice.orEmpty()
        val recovering = owner.get()?.recovering == true && !paid
        builder.clearActions()
        val options = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        if (label.isNotEmpty()) builder.addAction(0,"Остановить эфир",
            PendingIntent.getService(this,49,Intent(this,LiveAudioService::class.java).setAction(STOP_GROUP),options))
        builder.addAction(0,"Завершить Live",
            PendingIntent.getService(this,47,Intent(this,LiveAudioService::class.java).setAction(STOP),options))
        val note = builder.setContentTitle(if (label.isNotEmpty()) label else if (recovering) "Live · связь потеряна" else if (paid) "GPT-Live · платный сеанс" else if (owner.get()?.autoTour == true) "Автоэкскурсия · ищу места рядом" else "Ожидаю «Окей, Лайв»")
            .setContentText(if (recovering) "Микрофон отключён. Откройте Live для управления подключением." else if (paid) "Платный сеанс · звук передаётся в OpenAI" else if (owner.get()?.autoTour == true) "GPS и микрофон · платный сеанс закрыт" else "Микрофон работает локально · Live отключён")
            .build()
        runCatching { getSystemService(NotificationManager::class.java).notify(47,note) }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val activity = owner.get()
        if (intent?.action == STOP_GROUP && activity != null) {
            activity.stopGroup()
            return START_NOT_STICKY
        }
        if (intent?.action == STOP || activity == null) {
            activity?.stopLive("Разговор завершён из уведомления")
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Голос GPT-Live", NotificationManager.IMPORTANCE_LOW))
            check(notificationsAvailable(this))
            val options = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            val stop = PendingIntent.getService(this, 47, Intent(this, LiveAudioService::class.java).setAction(STOP), options)
            val open = PendingIntent.getActivity(this, 48, Intent(this, LiveWalkActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP), options)
            builder = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_guide)
                .setContentTitle(if (activity.autoTour) "Автоэкскурсия · ищу места рядом" else "Ожидаю «Окей, Лайв»")
                .setContentText("Микрофон работает локально · Live отключён")
                .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .addAction(0, "Завершить Live", stop)
            val types = when {
                Build.VERSION.SDK_INT >= 30 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                else -> 0
            }
            val location = if (activity.needsLocation && Build.VERSION.SDK_INT >= 29)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            ServiceCompat.startForeground(this, 47, builder.build(), types or location)
            running = WeakReference(this)
            activity.audioReady()
        } catch (_: Exception) {
            activity.stopLive("Не удалось включить фоновый звук. Проверьте разрешения.")
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // An old service can finish after the user already started another walk.
        if (running.get() === this) {
            running.clear()
            owner.get()?.stopLive("Фоновая служба остановлена")
        }
        super.onDestroy()
    }
}

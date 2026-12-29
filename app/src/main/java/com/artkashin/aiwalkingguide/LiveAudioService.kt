package com.artkashin.aiwalkingguide

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.UUID

/**
 * One in-process handoff on the main thread. The ticket is a per-activation
 * identity, not a credential. No persisted state can resurrect a microphone.
 */
internal class LiveHandoff {
    private var pending: LiveRuntime? = null
    private var owner: LiveAudioService? = null
    private var ticket: String? = null
    val current get() = pending ?: owner?.session

    fun start(context: Context, runtime: LiveRuntime) {
        check(current == null)
        pending = runtime
        val id = UUID.randomUUID().toString()
        ticket = id
        try {
            checkNotNull(context.startForegroundService(LiveAudioService.command(context, id)))
        } catch (e: Exception) {
            pending = null
            ticket = null
            throw e
        }
    }

    fun claim(service: LiveAudioService, id: String): LiveRuntime? {
        val runtime = pending ?: return null
        if (ticket != id) return null
        owner = service
        pending = null
        return runtime
    }

    fun refresh(runtime: LiveRuntime) {
        if (current === runtime) owner?.refresh()
    }

    fun release(runtime: LiveRuntime) {
        if (current !== runtime) return
        val service = owner
        pending = null
        owner = null
        ticket = null
        service?.retire()
    }

    fun serviceDestroyed(service: LiveAudioService) {
        if (owner !== service) return
        owner = null
        ticket = null
        service.session?.serviceLost()
    }
}

/** Holds the running session, WebRTC page, recognition and group until explicit shutdown. */
class LiveAudioService : Service() {
    companion object {
        private const val CHANNEL = "live-speech"
        private const val STOP_GROUP = "live.stop.group"
        private const val STOP = "live.stop"
        private const val START = "live.start"
        internal fun command(context: Context, ticket: String, action: String = START) =
            Intent(context, LiveAudioService::class.java).setAction(action)
                .setData(Uri.Builder().scheme("guide-live").authority("session").appendPath(ticket).build())

        fun notificationsAvailable(context: Context): Boolean {
            val manager = context.getSystemService(NotificationManager::class.java)
            return manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }
    }

    private val handoff get() = (application as GuideApp).live
    internal var session: LiveRuntime? = null
        private set
    private var ticket: String? = null

    private fun notification(runtime: LiveRuntime): android.app.Notification {
        val id = requireNotNull(ticket)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        fun control(action: String) = PendingIntent.getService(this, 47, command(this,id,action),flags)
        val open = PendingIntent.getActivity(this, 48, Intent(this, LiveWalkActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP), flags)
        val label = runtime.groupNotice
        val paid = runtime.callActive
        val recovering = runtime.recovering && !paid
        val builder = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_guide)
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (label.isNotEmpty()) builder.addAction(0,"Остановить эфир",control(STOP_GROUP))
        builder.addAction(0,"Завершить Live",control(STOP))
        return builder.setContentTitle(when {
            label.isNotEmpty() -> label
            recovering -> "Live · связь потеряна"
            paid -> "GPT-Live · платный сеанс"
            runtime.autoTour -> "Автоэкскурсия · ищу места рядом"
            else -> "Ожидаю «Окей, Лайв»"
        }).setContentText(when {
            recovering -> "Микрофон отключён. Откройте Live для управления подключением."
            paid -> "Платный сеанс · звук передаётся в OpenAI"
            runtime.autoTour -> "GPS и микрофон · платный сеанс закрыт"
            else -> "Микрофон работает локально · Live отключён"
        }).build()
    }

    internal fun refresh() {
        val active = session ?: return
        runCatching { getSystemService(NotificationManager::class.java).notify(47,notification(active)) }
    }

    internal fun retire() {
        session = null
        ticket = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.data?.lastPathSegment
        val active = session
        if (active != null) {
            // A delayed notification action cannot terminate the next walk.
            if (id == ticket) when (intent?.action) {
                STOP_GROUP -> active.stopGroup()
                STOP -> active.stopLive("Разговор завершён из уведомления")
            }
            return START_NOT_STICKY
        }
        val runtime = if (id != null && intent?.action == START) handoff.claim(this,id) else null
        if (runtime == null) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        session = runtime
        ticket = id
        try {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, "Голос GPT-Live", NotificationManager.IMPORTANCE_LOW))
            check(notificationsAvailable(this))
            val types = when {
                Build.VERSION.SDK_INT >= 30 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                Build.VERSION.SDK_INT >= 29 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                else -> 0
            }
            val location = if (runtime.needsLocation && Build.VERSION.SDK_INT >= 29)
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
            ServiceCompat.startForeground(this, 47, notification(runtime), types or location)
            runtime.audioReady()
        } catch (_: Exception) {
            runtime.stopLive("Не удалось включить фоновый звук. Проверьте разрешения.")
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        handoff.serviceDestroyed(this)
        session = null
        ticket = null
        super.onDestroy()
    }
}

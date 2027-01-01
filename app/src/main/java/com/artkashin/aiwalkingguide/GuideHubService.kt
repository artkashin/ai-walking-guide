package com.artkashin.aiwalkingguide

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.*
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat

/** Only a visible, user-started walk may hand off an existing runtime. */
class GuideHubService : Service() {
    companion object {
        private const val CHANNEL="guide-walk"
        private const val ID=57
        private const val START="walk.start"
        private const val STOP_GROUP="walk.stop.group"
        private const val STOP="walk.stop"
        fun command(ctx: Context, ticket: String, action: String=START) =
            Intent(ctx,GuideHubService::class.java).setAction(action)
                .setData(Uri.parse("guide-hub://walk/$ticket"))
        fun allowed(ctx: Context): Boolean {
            val manager=ctx.getSystemService(NotificationManager::class.java)
            return manager.areNotificationsEnabled() &&
                manager.getNotificationChannel(CHANNEL)?.importance!=NotificationManager.IMPORTANCE_NONE
        }
    }
    private var walk: HubRuntime?=null
    private var lock: PowerManager.WakeLock?=null
    private val main=Handler(Looper.getMainLooper())
    private var last=""
    private val renew=object:Runnable {
        override fun run() {
            if(walk==null) return
            lock?.acquire(600000L)
            main.postDelayed(this,480000L)
        }
    }

    private fun notification(session: HubRuntime, status: String): Notification {
        val flags=PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val open=PendingIntent.getActivity(this,ID,Intent(this,GuideHubActivity::class.java)
            .putExtra("resume",session.ticket)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP),flags)
        val stop=PendingIntent.getService(this,ID,command(this,session.ticket,STOP),flags)
        return NotificationCompat.Builder(this,CHANNEL)
            .setContentTitle("Прогулка с гидом").setContentText(status)
            .setSmallIcon(R.drawable.ic_guide).setContentIntent(open)
            .setOnlyAlertOnce(true).setOngoing(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                if(session.broadcasting) addAction(0,"Остановить эфир",
                    PendingIntent.getService(this@GuideHubService,ID,command(this@GuideHubService,session.ticket,STOP_GROUP),flags))
            }
            .addAction(0,"Завершить прогулку",stop).build()
    }

    internal fun update(status: String) {
        val session=walk ?: return
        if(status==last) return
        last=status
        runCatching { getSystemService(NotificationManager::class.java).notify(ID,notification(session,status)) }
    }

    // Only counters. Never include a transcript, account, GPS or device address.
    override fun dump(fd: java.io.FileDescriptor, writer: java.io.PrintWriter, args: Array<out String>) {
        writer.println("guideWebPulses=${walk?.webPulses ?: 0} wakeHeld=${lock?.isHeld==true}")
    }

    override fun onBind(intent: Intent?): IBinder?=null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ticket=intent?.data?.lastPathSegment
        val session=(application as GuideApp).walk
        if(session==null || session.ticket!=ticket) {
            if(walk==null) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if(intent?.action==STOP) session.end()
        else if(intent?.action==STOP_GROUP) session.stopGroup()
        else if(intent?.action==START && walk==null) {
            walk=session
            try {
                getSystemService(NotificationManager::class.java).createNotificationChannel(
                    NotificationChannel(CHANNEL,"Прогулка с гидом",NotificationManager.IMPORTANCE_LOW))
                check(allowed(this))
                var types=0
                if(Build.VERSION.SDK_INT>=29) {
                    if(session.gpsEnabled) types=types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                    if(session.bluetoothEnabled) types=types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                    if(session.micEnabled || session.narrationEnabled)
                        types=types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                    if(session.micEnabled) {
                        if(Build.VERSION.SDK_INT>=30) types=types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                    }
                    check(types!=0)
                }
                ServiceCompat.startForeground(this,ID,notification(session,"Подключаю инструменты"),types)
                lock=getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,
                    "AIWalkingGuide:Walk").apply { setReferenceCounted(false) }
                renew.run()
            } catch(_:Exception) {
                retire()
                session.foregroundOnly()
                return START_NOT_STICKY
            }
            session.promoted(this)
        }
        return START_NOT_STICKY
    }
    internal fun retire() {
        walk=null
        main.removeCallbacks(renew)
        lock?.let { if(it.isHeld) it.release() }
        lock=null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }
    override fun onDestroy() {
        val active=walk
        if(active!=null) {
            retire()
            active.end()
        }
        super.onDestroy()
    }
}

package com.artkashin.aiwalkingguide.tour

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import android.os.SystemClock

class PhoneLocation(context: Context,private val update: (Position)->Unit,private val problem: (String)->Unit, private val allowTestLocations: Boolean = false, private val useFused: Boolean = false): LocationListener {
    private val app=context.applicationContext
    private val manager=app.getSystemService(LocationManager::class.java)
    private var subscribedAt = Long.MAX_VALUE
    private var lastStamp = 0L
    private var warnedMock = false
    fun start() {
        stop()
        val fine=ContextCompat.checkSelfPermission(app,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
        val coarse=ContextCompat.checkSelfPermission(app,Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED
        if(!fine && !coarse) { problem("Разрешите геолокацию, чтобы искать места рядом.");return }
        try {
            val providers=manager.getProviders(true).filter {
                it==LocationManager.NETWORK_PROVIDER || (fine && it==LocationManager.GPS_PROVIDER) ||
                    (useFused && it=="fused")
            }
            if(providers.isEmpty()) { problem("Включите геолокацию в настройках телефона.");return }
            subscribedAt = SystemClock.elapsedRealtimeNanos()
            lastStamp = 0L
            warnedMock = false
            var registered=false
            for(provider in providers) {
                try {
                    manager.requestLocationUpdates(provider,3000,0f,this,Looper.getMainLooper())
                    registered=true
                } catch(_:IllegalArgumentException) { /* provider changed during registration */ }
                catch(_:SecurityException) { /* another provider can still work */ }
            }
            if(!registered) problem("Нет доступного источника позиции. Проверьте разрешение GPS.")
        } catch(_: SecurityException) { problem("Разрешение геолокации отозвано.") }
    }
    fun stop() { subscribedAt = Long.MAX_VALUE; manager.removeUpdates(this) }
    override fun onLocationChanged(location: Location) {
        // No last-known or stale fixes are used to trigger a story.
        if (location.elapsedRealtimeNanos < subscribedAt || location.elapsedRealtimeNanos <= lastStamp) return
        val age=(SystemClock.elapsedRealtimeNanos()-location.elapsedRealtimeNanos)/1_000_000
        if(age !in 0..FIX_TTL_MS || !location.hasAccuracy() || !location.accuracy.isFinite() || location.accuracy<=0)return
        if(!location.latitude.isFinite() || !location.longitude.isFinite() || location.latitude !in -90.0..90.0 || location.longitude !in -180.0..180.0)return
        if (location.isFromMockProvider && !allowTestLocations) {
            if (!warnedMock) problem("Тестовая геолокация отключена. Ждём GPS телефона.")
            warnedMock = true
            return
        }
        lastStamp = location.elapsedRealtimeNanos
        update(Position(location.latitude,location.longitude,location.accuracy,location.elapsedRealtimeNanos/1_000_000))
    }
    override fun onProviderDisabled(provider: String) { problem("Источник геолокации отключён. Ожидаем новую позицию.") }
    override fun onProviderEnabled(provider: String)=Unit
    @Deprecated("Legacy API") override fun onStatusChanged(provider: String?,status: Int,extras: Bundle?)=Unit
}

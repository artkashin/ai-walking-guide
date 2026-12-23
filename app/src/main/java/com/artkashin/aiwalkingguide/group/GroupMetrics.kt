package com.artkashin.aiwalkingguide.group

import android.content.Context
import android.net.TrafficStats
import android.os.*

/** Process and UID totals include Live. They are not isolated hotspot or codec costs. */
internal class GroupMetrics(context: Context) {
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val initial = battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
    private var time = SystemClock.elapsedRealtime()
    private var cpu = android.os.Process.getElapsedCpuTime()
    private var tx = TrafficStats.getUidTxBytes(android.os.Process.myUid())

    fun sample(server: GroupSession): String? {
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - time
        if (elapsed < 950L) return null
        val current = android.os.Process.getElapsedCpuTime()
        val bytes = TrafficStats.getUidTxBytes(android.os.Process.myUid())
        val load = (current-cpu)*100/elapsed
        val traffic = if (tx >= 0 && bytes >= tx) ((bytes-tx)*8/elapsed).toString() else "—"
        val charge = battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)
        val heat = if (Build.VERSION.SDK_INT >= 29) power.currentThermalStatus.toString() else "—"
        time = now
        cpu = current
        tx = bytes
        return buildString {
            val stats = server.relay?.stats()
            append(if (stats == null) "PCM 24 кГц" else "SFU · Opus")
            append(" · CPU процесса $load% ядра · отправка приложения $traffic кбит/с")
            append(" · нагрев Android $heat/6")
            if (initial > 0 && charge > 0) append(" · расход телефона " + (initial-charge) + " мкА·ч")
            append(" · возвратов сети " + server.restores)
            if (stats != null && stats and 255L != 0L) {
                val loss = (stats shr 8) and 4095
                append(" · RTCP макс. потери " + loss/10.0 + "% · джиттер " + (stats shr 20) + " мс")
            }
        }
    }
}

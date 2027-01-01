package com.artkashin.aiwalkingguide.group

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.TetheringInterface
import android.net.TetheringManager
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi
import java.net.Inet4Address
import java.net.NetworkInterface

internal data class HotspotSnapshot(val choices: List<Hotspot>, val message: String = "", val confirmed:Boolean=false)

/** A system-reported Wi-Fi downstream may also appear in ConnectivityManager on vendor builds. */
internal object HotspotPolicy {
    private val wifiName = Regex("(wlan|swlan|wifi|ap|softap|br|bridge|sap|wl)[a-zA-Z0-9_.-]*",RegexOption.IGNORE_CASE)

    // Null means the Android callback is unavailable. An empty set explicitly means no Wi-Fi tether.
    fun select(reported: Set<String>?, addresses: List<Hotspot>, managed: Set<String>,
               upstream: Set<String>): List<Hotspot> = addresses.filter { item ->
        item.name !in upstream && item.ip.isSiteLocalAddress && item.prefix in 16..30 &&
            if (reported != null) item.name in reported
            else item.name !in managed && wifiName.matches(item.name)
    }.distinct().sortedWith(compareBy<Hotspot> { it.name }.thenBy { it.ip.hostAddress })
}

/** Only watched during explicit group setup and while its local server is running. */
internal class HotspotDiscovery(private val context: Context) {
    @Volatile private var reported: Set<String>? = null
    private var unregister: (() -> Unit)? = null
    private var epoch = 0
    private var waitUntil = 0L

    fun begin() {
        close()
        if (Build.VERSION.SDK_INT >= 36) {
            val ticket = epoch
            waitUntil = SystemClock.elapsedRealtime() + 2000L
            unregister = runCatching {
                Android16.observe(context) { names -> if (epoch == ticket) reported = names }
            }.getOrNull()
            if (unregister == null) waitUntil = 0L
        }
    }

    fun close() {
        epoch++
        unregister?.let { runCatching(it) }
        unregister = null
        reported = null
        waitUntil = 0L
    }

    @Suppress("DEPRECATION")
    fun read(): HotspotSnapshot {
        val names = reported
        fun waiting(message: String) = HotspotSnapshot(emptyList(),message)
        if (names == null && SystemClock.elapsedRealtime() < waitUntil)
            return waiting("Запрашиваю состояние Portable hotspot у Android…")
        if (names != null && names.isEmpty())
            return waiting("Android не сообщает о раздаче Wi-Fi. Включите Portable hotspot с паролем. Мобильных данных без точки доступа недостаточно.")
        return try {
            val cm = requireNotNull(context.getSystemService(ConnectivityManager::class.java))
            val managed = mutableSetOf<String>()
            val upstream = mutableSetOf<String>()
            val addresses = mutableListOf<Hotspot>()
            val active = cm.activeNetwork
            for (network in cm.allNetworks) {
                val link = cm.getLinkProperties(network) ?: continue
                val name = link.interfaceName ?: continue
                managed.add(name)
                val caps = cm.getNetworkCapabilities(network)
                if (active == network || caps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true ||
                    caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true ||
                    caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true)
                    upstream.add(name)
                if (names != null && name in names) {
                    for (ip in link.linkAddresses)
                        (ip.address as? Inet4Address)?.let { addresses.add(Hotspot(name,it,ip.prefixLength)) }
                }
            }
            // Read only the downstream named by Android when available. Do not rely on vendor naming.
            val links = if (names != null) names.mapNotNull { name ->
                runCatching { NetworkInterface.getByName(name) }.getOrNull()
            } else NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (link in links) {
                val entries = runCatching { link.interfaceAddresses }.getOrNull() ?: continue
                for (entry in entries) {
                    val ip = entry.address as? Inet4Address ?: continue
                    addresses.add(Hotspot(link.name,ip,entry.networkPrefixLength.toInt()))
                }
            }
            val candidates = HotspotPolicy.select(names,addresses,managed,upstream)
            when {
                candidates.isNotEmpty() -> HotspotSnapshot(candidates,confirmed=names!=null)
                names != null -> waiting("Android видит Portable hotspot, но безопасный локальный адрес IPv4 пока недоступен. Подключите слушателя к этой точке.")
                else -> waiting("Android не передал данные о раздаче. Проверяю локальные адреса Wi-Fi. Проверьте Portable hotspot на телефоне ведущего.")
            }
        } catch (_: Exception) {
            waiting("Не удалось прочитать сетевые адреса Android. Проверьте настройки локальной сети.")
        }
    }

    @RequiresApi(36)
    private object Android16 {
        fun observe(context: Context, update: (Set<String>) -> Unit): () -> Unit {
            val manager = requireNotNull(context.getSystemService(TetheringManager::class.java))
            val callback = object : TetheringManager.TetheringEventCallback {
                override fun onTetheredInterfacesChanged(interfaces: MutableSet<TetheringInterface>) {
                    update(interfaces.filter { it.type == TetheringManager.TETHERING_WIFI }
                        .map { it.getInterface() }.toSet())
                }
            }
            manager.registerTetheringEventCallback(context.mainExecutor,callback)
            return { manager.unregisterTetheringEventCallback(callback) }
        }
    }
}

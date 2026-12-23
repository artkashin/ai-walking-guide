package com.artkashin.aiwalkingguide

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler

/** Default internet path only. The group hotspot is a separate downstream.
 * Keep the activity pulse as a fallback if Android throttles callbacks. */
internal class LiveNetwork(context: Context, private val changed: () -> Unit) {
    private val manager = context.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(context.mainLooper)
    private var observer: ConnectivityManager.NetworkCallback? = null

    fun online(manual: Boolean): Boolean = runCatching {
        val caps = manager.getNetworkCapabilities(manager.activeNetwork)
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            (manual || caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
    }.getOrDefault(false)

    fun start() {
        if (observer != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var last: Pair<Network,Boolean>? = null
            override fun onLost(network: Network) {
                if (observer === this && last?.first == network) {
                    last = null
                    changed()
                }
            }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val state = network to caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (observer === this && last != state) {
                    last = state
                    changed()
                }
            }
        }
        runCatching {
            manager.registerDefaultNetworkCallback(callback, main)
            observer = callback
        }
    }

    fun stop() {
        val old = observer ?: return
        observer = null
        runCatching { manager.unregisterNetworkCallback(old) }
    }
}

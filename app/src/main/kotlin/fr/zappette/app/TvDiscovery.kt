package fr.zappette.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import org.json.JSONArray
import org.json.JSONObject
import java.net.Inet6Address

/** Looks for Android TVs on the Wi-Fi through mDNS. */
class TvDiscovery(context: Context, private val onDevices: (JSONObject) -> Unit) {
    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val multicast = wifi.createMulticastLock("zappette").apply { setReferenceCounted(false) }
    private val found = LinkedHashMap<String, String>()
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null

    @Synchronized
    fun start() {
        publish()
        if (listener != null) return
        multicast.acquire()
        listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) = enqueue(info)
            override fun onServiceLost(info: NsdServiceInfo) = lost(info.serviceName)
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) = failed()
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
        }.also { nsd.discoverServices("_androidtvremote2._tcp", NsdManager.PROTOCOL_DNS_SD, it) }
    }

    @Synchronized
    fun stop() {
        listener?.let { try { nsd.stopServiceDiscovery(it) } catch (_: IllegalArgumentException) {} }
        listener = null
        queue.clear()
        if (multicast.isHeld) multicast.release()
    }

    @Synchronized
    private fun failed() {
        listener = null
        if (multicast.isHeld) multicast.release()
    }

    @Synchronized
    private fun lost(name: String) {
        if (found.remove(name) != null) publish()
    }

    @Synchronized
    private fun enqueue(info: NsdServiceInfo) {
        queue.addLast(info)
        resolveNext()
    }

    /** NsdManager only resolves one service at a time. */
    private fun resolveNext() {
        if (resolving || queue.isEmpty()) return
        resolving = true
        nsd.resolveService(queue.removeFirst(), object : NsdManager.ResolveListener {
            override fun onServiceResolved(info: NsdServiceInfo) = resolved(info)
            override fun onResolveFailed(info: NsdServiceInfo, code: Int) = resolved(null)
        })
    }

    @Synchronized
    private fun resolved(info: NsdServiceInfo?) {
        resolving = false
        val host = info?.host
        if (host != null && !(host is Inet6Address && host.isLinkLocalAddress)) {
            found[info.serviceName] = host.hostAddress
            publish()
        }
        resolveNext()
    }

    private fun publish() {
        val items = JSONArray()
        for ((name, host) in found) { items.put(JSONObject().put("name", name).put("host", host)) }
        onDevices(JSONObject().put("items", items))
    }
}

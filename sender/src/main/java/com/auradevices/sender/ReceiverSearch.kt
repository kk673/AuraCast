package com.auradevices.sender

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.auradevices.wire.MirrorService
import java.net.Inet4Address

internal class ReceiverSearch(context: Context, private val changed: (List<Receiver>, Boolean) -> Unit) {
    data class Receiver(val name: String, val identity: String?, val address: String, val port: Int)

    private val manager = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val pending = ArrayDeque<NsdServiceInfo>()
    private val resolved = linkedMapOf<String, Receiver>()
    private val available = mutableSetOf<String>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null

    @Suppress("DEPRECATION")
    fun start() {
        if (listener != null) return
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStopDiscoveryFailed(type: String, error: Int) = Unit
            override fun onStartDiscoveryFailed(type: String, error: Int) {
                main.post {
                    if (listener !== this) return@post
                    stop()
                    changed(emptyList(), true)
                }
            }

            override fun onServiceFound(info: NsdServiceInfo) {
                main.post {
                    if (listener !== this || !available.add(info.serviceName)) return@post
                    pending.addLast(info)
                    resolveNext(this)
                }
            }

            override fun onServiceLost(info: NsdServiceInfo) {
                main.post {
                    if (listener !== this) return@post
                    available.remove(info.serviceName)
                    pending.removeAll { it.serviceName == info.serviceName }
                    if (resolved.remove(info.serviceName) != null) changed(resolved.values.toList(), false)
                }
            }
        }
        listener = discovery
        try {
            manager.discoverServices(MirrorService.TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
        } catch (_: RuntimeException) {
            stop()
            changed(emptyList(), true)
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveNext(discovery: NsdManager.DiscoveryListener) {
        if (resolving || listener !== discovery) return
        val candidate = pending.removeFirstOrNull() ?: return
        resolving = true
        val resolver = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, error: Int) = finish(null)
            override fun onServiceResolved(info: NsdServiceInfo) = finish(info)

            private fun finish(info: NsdServiceInfo?) {
                main.post {
                    if (listener !== discovery) return@post
                    resolving = false
                    if (info != null && candidate.serviceName in available) {
                        val address = if (Build.VERSION.SDK_INT >= 34) {
                            info.hostAddresses.filterIsInstance<Inet4Address>().firstOrNull()
                        } else info.host as? Inet4Address
                        val identity = info.attributes[MirrorService.IDENTITY]?.toString(Charsets.US_ASCII)
                            ?.takeIf { it.matches(Regex("[0-9A-F]{64}")) }
                        if (address != null && info.port in 1..65535) {
                            resolved[candidate.serviceName] = Receiver(info.serviceName, identity, address.hostAddress!!, info.port)
                            changed(resolved.values.toList(), false)
                        }
                    } else if (info == null) available.remove(candidate.serviceName)
                    resolveNext(discovery)
                }
            }
        }
        try {
            manager.resolveService(candidate, resolver)
        } catch (_: RuntimeException) {
            resolver.onResolveFailed(candidate, NsdManager.FAILURE_INTERNAL_ERROR)
        }
    }

    fun stop() {
        val active = listener ?: return
        listener = null
        pending.clear()
        available.clear()
        resolved.clear()
        resolving = false
        runCatching { manager.stopServiceDiscovery(active) }
    }
}

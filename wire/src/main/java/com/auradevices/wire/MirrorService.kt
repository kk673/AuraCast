package com.auradevices.wire

import android.content.Context
import android.net.Network
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log

object MirrorService {
    const val TYPE = "_auraphone._tcp."
    const val IDENTITY = "id"

    fun advertise(
        context: Context,
        network: Network,
        host: MirrorTls.Host,
        displayName: String,
        onRegistered: (String) -> Unit,
    ): AutoCloseable {
        val manager = context.getSystemService(NsdManager::class.java)
        val info = NsdServiceInfo().apply {
            serviceName = displayName
            serviceType = TYPE
            port = host.socket.localPort
            setAttribute(IDENTITY, host.identity)
            if (Build.VERSION.SDK_INT >= 33) setNetwork(network)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                Log.i("AuraMirrorDiscovery", "Android receiver ${info.serviceName} advertised on port ${host.socket.localPort}")
                onRegistered(info.serviceName)
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w("AuraMirrorDiscovery", "Could not advertise Android receiver ($errorCode)")
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        return AutoCloseable { runCatching { manager.unregisterService(listener) } }
    }
}

package com.nexusz.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.*
import java.util.concurrent.ConcurrentHashMap

class MeshManager(
    ctx: Context,
    private val onPacket: (String) -> Unit,
    private val onPeer: () -> Unit,
    private val onPeerDisconnected: () -> Unit,
    private val onConnectionStateChanged: (ConnectionState) -> Unit
) {
    enum class ConnectionState { DISCONNECTED, CONNECTING, CONNECTED }

    private val client = Nearby.getConnectionsClient(ctx)
    private val endpoints: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val pendingConnections: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var myName = "nx"
    
    // IMPORTANT: Service ID must be exactly same on both devices
    private val serviceId = "com.nexusz.mesh" 
    private val strategy = Strategy.P2P_STAR

    private val handler = Handler(Looper.getMainLooper())
    private var connectionState = ConnectionState.DISCONNECTED
    private var advertisingStarted = false
    private var discoveryStarted = false
    private var refreshRunnable: Runnable? = null

    private val payloadCb = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, p: Payload) {
            p.asBytes()?.let { onPacket(String(it, Charsets.UTF_8)) }
        }
        override fun onPayloadTransferUpdate(id: String, u: PayloadTransferUpdate) {}
    }

    private val connCb = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            client.acceptConnection(id, payloadCb)
        }

        override fun onConnectionResult(id: String, r: ConnectionResolution) {
            pendingConnections.remove(id)
            if (r.status.isSuccess) {
                endpoints.add(id)
                connectionState = ConnectionState.CONNECTED
                onConnectionStateChanged(connectionState)
                onPeer()
            } else {
                if (endpoints.isEmpty()) {
                    connectionState = ConnectionState.DISCONNECTED
                    onConnectionStateChanged(connectionState)
                }
            }
        }

        override fun onDisconnected(id: String) {
            endpoints.remove(id)
            pendingConnections.remove(id)
            onPeerDisconnected()
            if (endpoints.isEmpty()) {
                connectionState = ConnectionState.DISCONNECTED
                onConnectionStateChanged(connectionState)
            }
        }
    }

    private val discCb = object : EndpointDiscoveryCallback() {
        override fun onEndpointFound(id: String, info: DiscoveredEndpointInfo) {
            if (!endpoints.contains(id) && !pendingConnections.contains(id)) {
                pendingConnections.add(id)
                client.requestConnection(myName, id, connCb)
            }
        }
        override fun onEndpointLost(id: String) {
            pendingConnections.remove(id)
        }
    }

    // Fixed Runnable bug using object expression
    private val refreshTask = object : Runnable {
        override fun run() {
            if (endpoints.isEmpty() && discoveryStarted) {
                try {
                    client.stopDiscovery()
                    client.startDiscovery(serviceId, discCb, DiscoveryOptions.Builder().setStrategy(strategy).build())
                } catch (e: Exception) { Log.e("Mesh", "Refresh err", e) }
            }
            handler.postDelayed(this, 5000)
        }
    }

    fun start(name: String) {
        stop()
        myName = name
        connectionState = ConnectionState.CONNECTING
        onConnectionStateChanged(connectionState)

        try {
            client.startAdvertising(myName, serviceId, connCb, AdvertisingOptions.Builder().setStrategy(strategy).build())
            advertisingStarted = true
        } catch (e: Exception) { advertisingStarted = false }

        try {
            client.startDiscovery(serviceId, discCb, DiscoveryOptions.Builder().setStrategy(strategy).build())
            discoveryStarted = true
        } catch (e: Exception) { discoveryStarted = false }

        refreshRunnable = refreshTask
        handler.postDelayed(refreshTask, 5000)
    }

    fun broadcast(json: String): Int {
        val list = endpoints.toList()
        if (list.isEmpty()) return 0
        try {
            client.sendPayload(list, Payload.fromBytes(json.toByteArray(Charsets.UTF_8)))
            return list.size
        } catch (e: Exception) { return 0 }
    }

    fun getEndpointCount(): Int = endpoints.size
    fun getConnectionState(): ConnectionState = connectionState
    fun isAdvertising(): Boolean = advertisingStarted
    fun isDiscovering(): Boolean = discoveryStarted

    fun getDebugInfo(): String = """
        State: ${connectionState.name}
        Service ID: $serviceId
        Strategy: P2P_STAR
        Advertising: $advertisingStarted
        Discovering: $discoveryStarted
        Endpoints: ${endpoints.size}
        My Name: $myName
    """.trimIndent()

    fun stop() {
        refreshRunnable?.let { handler.removeCallbacks(it) }
        try { client.stopAdvertising() } catch (e: Exception) {}
        try { client.stopDiscovery() } catch (e: Exception) {}
        try { client.stopAllEndpoints() } catch (e: Exception) {}
        endpoints.clear()
        pendingConnections.clear()
        connectionState = ConnectionState.DISCONNECTED
        advertisingStarted = false
        discoveryStarted = false
    }
}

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
    enum class ConnectionState {
        DISCONNECTED, CONNECTING, CONNECTED
    }

    private val client = Nearby.getConnectionsClient(ctx)
    private val endpoints: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val pendingConnections: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private var myName = "nx"
    private val serviceId = "nexusz"
    private val strategy = Strategy.P2P_STAR
    private val strategyName = "P2P_STAR"

    private val handler = Handler(Looper.getMainLooper())
    private var connectionState = ConnectionState.DISCONNECTED
    private var retryCount = 0
    private var advertisingStarted = false
    private var discoveryStarted = false
    private var refreshRunnable: Runnable? = null

    private val payloadCb = object : PayloadCallback() {
        override fun onPayloadReceived(id: String, p: Payload) {
            Log.d("MeshManager", "📥 Payload from: $id")
            p.asBytes()?.let {
                val msg = String(it, Charsets.UTF_8)
                Log.d("MeshManager", "📥 Message: ${msg.take(50)}")
                onPacket(msg)
            }
        }
        override fun onPayloadTransferUpdate(id: String, u: PayloadTransferUpdate) {}
    }

    private val connCb = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
            Log.d("MeshManager", "🤝 Connection initiated: $id from ${info.endpointName}")
            client.acceptConnection(id, payloadCb)
        }

        override fun onConnectionResult(id: String, r: ConnectionResolution) {
            Log.d("MeshManager", "🔗 Result for $id: ${r.status.statusCode} - ${r.status.statusMessage}")
            pendingConnections.remove(id)

            if (r.status.isSuccess) {
                endpoints.add(id)
                connectionState = ConnectionState.CONNECTED
                retryCount = 0
                Log.d("MeshManager", "✅ CONNECTED! Total: ${endpoints.size}")
                onConnectionStateChanged(connectionState)
                onPeer()
            } else {
                Log.d("MeshManager", "❌ Connection failed for $id")
                if (endpoints.isEmpty()) {
                    connectionState = ConnectionState.DISCONNECTED
                    onConnectionStateChanged(connectionState)
                }
            }
        }

        override fun onDisconnected(id: String) {
            Log.d("MeshManager", "👋 Disconnected: $id")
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
            Log.d("MeshManager", "🔍 Endpoint found: $id (${info.endpointName}) - Service: ${info.serviceId}")
            if (!endpoints.contains(id) && !pendingConnections.contains(id)) {
                pendingConnections.add(id)
                Log.d("MeshManager", "📤 Requesting connection to: $id")
                client.requestConnection(myName, id, connCb)
            }
        }

        override fun onEndpointLost(id: String) {
            Log.d("MeshManager", "❌ Endpoint lost: $id")
            pendingConnections.remove(id)
        }
    }

    // ✅ FIX: object : Runnable use kiya taaki "this" Runnable ko refer kare
    private val refreshTask = object : Runnable {
        override fun run() {
            if (endpoints.isEmpty()) {
                Log.d("MeshManager", "🔄 Refreshing... (endpoints: ${endpoints.size})")
                try {
                    if (discoveryStarted) {
                        client.stopDiscovery()
                        client.startDiscovery(
                            serviceId, discCb,
                            DiscoveryOptions.Builder().setStrategy(strategy).build()
                        )
                    }
                } catch (e: Exception) {
                    Log.e("MeshManager", "❌ Refresh failed", e)
                }
            }
            handler.postDelayed(this, 3000)
        }
    }

    fun start(name: String) {
        Log.d("MeshManager", "🚀 Starting mesh: $name")
        Log.d("MeshManager", "   Service ID: $serviceId")
        Log.d("MeshManager", "   Strategy: $strategyName")
        
        stop()
        myName = name
        connectionState = ConnectionState.CONNECTING
        onConnectionStateChanged(connectionState)

        try {
            client.startAdvertising(
                myName, serviceId, connCb,
                AdvertisingOptions.Builder().setStrategy(strategy).build()
            )
            advertisingStarted = true
            Log.d("MeshManager", "✅ Advertising started")
        } catch (e: Exception) {
            Log.e("MeshManager", "❌ Advertising failed", e)
            advertisingStarted = false
        }

        try {
            client.startDiscovery(
                serviceId, discCb,
                DiscoveryOptions.Builder().setStrategy(strategy).build()
            )
            discoveryStarted = true
            Log.d("MeshManager", "✅ Discovery started")
        } catch (e: Exception) {
            Log.e("MeshManager", "❌ Discovery failed", e)
            discoveryStarted = false
        }

        // ✅ FIX: refreshTask use kiya
        refreshRunnable = refreshTask
        handler.postDelayed(refreshTask, 3000)
    }

    fun broadcast(json: String): Int {
        val list = endpoints.toList()
        if (list.isEmpty()) return 0
        try {
            client.sendPayload(list, Payload.fromBytes(json.toByteArray(Charsets.UTF_8)))
            Log.d("MeshManager", "📡 Broadcast to ${list.size} devices")
            return list.size
        } catch (e: Exception) {
            Log.e("MeshManager", "❌ Broadcast failed", e)
            return 0
        }
    }

    fun getEndpointCount(): Int = endpoints.size
    fun getConnectionState(): ConnectionState = connectionState
    fun isAdvertising(): Boolean = advertisingStarted
    fun isDiscovering(): Boolean = discoveryStarted

    fun getDebugInfo(): String {
        return """
            State: ${connectionState.name}
            Strategy: $strategyName
            Service ID: $serviceId
            Advertising: $advertisingStarted
            Discovering: $discoveryStarted
            Endpoints: ${endpoints.size}
            Pending: ${pendingConnections.size}
            Retry: $retryCount
            My Name: $myName
        """.trimIndent()
    }

    fun stop() {
        Log.d("MeshManager", "🛑 Stopping mesh")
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

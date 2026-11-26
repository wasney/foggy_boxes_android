package com.wasney.foggyboxes.net

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsStatusCodes
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy

class NearbyTransport(
    context: Context,
    private val listener: P2pTransportListener
) : P2pTransport {

    override val mode: P2pMode = P2pMode.NEARBY_LOCAL

    private val client = Nearby.getConnectionsClient(context.applicationContext)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var connectedEndpointId: String? = null
    private var pendingPeerName: String = "Nearby Player"
    private var isHostRole: Boolean = false

    private val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (payload.type == Payload.Type.BYTES) {
                val bytes = payload.asBytes() ?: return
                val text = String(bytes, Charsets.UTF_8)
                val msg = NetMessage.fromJson(text) ?: return
                mainHandler.post { listener.onMessageReceived(msg) }
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) {
            // Byte payloads arrive in a single chunk
        }
    }

    private val connectionLifecycleCallback = object : ConnectionLifecycleCallback() {
        override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
            pendingPeerName = info.endpointName.ifBlank { "Nearby Player" }
            mainHandler.post { listener.onStatusChanged("Connecting to $pendingPeerName…") }
            client.acceptConnection(endpointId, payloadCallback)
        }

        override fun onConnectionResult(endpointId: String, result: ConnectionResolution) {
            when (result.status.statusCode) {
                ConnectionsStatusCodes.STATUS_OK -> {
                    connectedEndpointId = endpointId
                    client.stopAdvertising()
                    client.stopDiscovery()
                    mainHandler.post { listener.onConnected(pendingPeerName, isHostRole) }
                }
                ConnectionsStatusCodes.STATUS_CONNECTION_REJECTED -> {
                    mainHandler.post { listener.onError("Connection rejected by peer.") }
                }
                else -> {
                    mainHandler.post { listener.onError("Nearby connection failed (${result.status.statusCode}).") }
                }
            }
        }

        override fun onDisconnected(endpointId: String) {
            if (connectedEndpointId == endpointId) {
                connectedEndpointId = null
                mainHandler.post { listener.onDisconnected("Nearby player disconnected.") }
            }
        }
    }

    fun startHosting(myName: String) {
        disconnectInternal()
        isHostRole = true
        val options = AdvertisingOptions.Builder()
            .setStrategy(Strategy.P2P_POINT_TO_POINT)
            .build()
        mainHandler.post { listener.onStatusChanged("Hosting nearby as \"$myName\"… Waiting for a friend.") }
        client.startAdvertising(myName, SERVICE_ID, connectionLifecycleCallback, options)
            .addOnFailureListener { e ->
                mainHandler.post {
                    listener.onError("Unable to start Nearby host: ${e.message ?: "Check Bluetooth & Wi-Fi"}")
                }
            }
    }

    fun startDiscovery(
        onHostFound: (endpointId: String, hostName: String) -> Unit,
        onHostLost: (endpointId: String) -> Unit
    ) {
        disconnectInternal()
        isHostRole = false
        val options = DiscoveryOptions.Builder()
            .setStrategy(Strategy.P2P_POINT_TO_POINT)
            .build()
        mainHandler.post { listener.onStatusChanged("Scanning for nearby Foggy Boxes hosts…") }
        val discoveryCallback = object : EndpointDiscoveryCallback() {
            override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
                mainHandler.post { onHostFound(endpointId, info.endpointName.ifBlank { "Nearby Host" }) }
            }

            override fun onEndpointLost(endpointId: String) {
                mainHandler.post { onHostLost(endpointId) }
            }
        }
        client.startDiscovery(SERVICE_ID, discoveryCallback, options)
            .addOnFailureListener { e ->
                mainHandler.post {
                    listener.onError("Unable to scan nearby: ${e.message ?: "Check Bluetooth & Wi-Fi"}")
                }
            }
    }

    fun connectToHost(endpointId: String, myName: String) {
        isHostRole = false
        mainHandler.post { listener.onStatusChanged("Requesting connection…") }
        client.requestConnection(myName, endpointId, connectionLifecycleCallback)
            .addOnFailureListener { e ->
                mainHandler.post {
                    listener.onError("Failed to connect: ${e.message ?: "Try again"}")
                }
            }
    }

    override fun send(message: NetMessage) {
        val target = connectedEndpointId ?: return
        val bytes = message.toJson().toByteArray(Charsets.UTF_8)
        client.sendPayload(target, Payload.fromBytes(bytes))
    }

    override fun disconnect() {
        disconnectInternal()
    }

    private fun disconnectInternal() {
        try {
            client.stopAdvertising()
            client.stopDiscovery()
            client.stopAllEndpoints()
        } catch (_: Throwable) {
        }
        connectedEndpointId = null
    }

    companion object {
        private const val SERVICE_ID = "com.wasney.foggyboxes.NEARBY"
    }
}

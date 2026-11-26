package com.wasney.foggyboxes.net

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONObject
import org.webrtc.DataChannel
import org.webrtc.IceCandidate
import org.webrtc.MediaConstraints
import org.webrtc.MediaStream
import org.webrtc.PeerConnection
import org.webrtc.PeerConnectionFactory
import org.webrtc.RtpReceiver
import org.webrtc.SdpObserver
import org.webrtc.SessionDescription
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * Serverless Worldwide P2P transport using WebRTC DataChannels + public Google STUN servers.
 * Signaling uses compact GZIP+Base64 invite/reply codes (FB1:... / FB2:...) exchanged over
 * any messaging app, requiring zero backend servers.
 */
class WebRtcTransport(
    context: Context,
    private val listener: P2pTransportListener
) : P2pTransport {

    override val mode: P2pMode = P2pMode.WEBRTC_ONLINE

    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private var factory: PeerConnectionFactory? = null
    private var peerConnection: PeerConnection? = null
    private var dataChannel: DataChannel? = null
    private var isHostRole: Boolean = false
    private var notifiedConnected = AtomicBoolean(false)

    private val iceServers = listOf(
        PeerConnection.IceServer.builder("stun:stun.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun1.l.google.com:19302").createIceServer(),
        PeerConnection.IceServer.builder("stun:stun2.l.google.com:19302").createIceServer()
    )

    private fun ensureFactory(): PeerConnectionFactory {
        factory?.let { return it }
        synchronized(WebRtcTransport::class.java) {
            if (!sdkInitialized) {
                val initOptions = PeerConnectionFactory.InitializationOptions.builder(appContext)
                    .setEnableInternalTracer(false)
                    .createInitializationOptions()
                PeerConnectionFactory.initialize(initOptions)
                sdkInitialized = true
            }
        }
        val created = PeerConnectionFactory.builder().createPeerConnectionFactory()
        factory = created
        return created
    }

    fun createHostOffer(onOfferCodeReady: (String) -> Unit) {
        executor.execute {
            try {
                closePeerOnly()
                isHostRole = true
                notifiedConnected.set(false)
                postStatus("Gathering network candidates (STUN)…")

                val codeDelivered = AtomicBoolean(false)
                val deliverOffer = Runnable {
                    if (codeDelivered.compareAndSet(false, true)) {
                        val sdp = peerConnection?.localDescription?.description
                        if (sdp.isNullOrBlank()) {
                            postError("Could not build invite code. Check your internet connection.")
                        } else {
                            val code = encodeCode(PREFIX_OFFER, "offer", sdp)
                            postStatus("Invite code ready! Send it to your friend, then paste their reply code.")
                            mainHandler.post { onOfferCodeReady(code) }
                        }
                    }
                }

                val pc = createPeerConnection(
                    onIceGatheringComplete = { executor.execute(deliverOffer) },
                    onRemoteDataChannel = { }
                ) ?: run {
                    postError("Failed to initialize WebRTC peer connection.")
                    return@execute
                }
                peerConnection = pc

                val dcInit = DataChannel.Init().apply { ordered = true }
                val dc = pc.createDataChannel("foggyboxes", dcInit)
                attachDataChannel(dc)

                pc.createOffer(object : SimpleSdpObserver() {
                    override fun onCreateSuccess(desc: SessionDescription) {
                        pc.setLocalDescription(object : SimpleSdpObserver() {
                            override fun onSetSuccess() {
                                // Fallback timeout in case trickle ICE takes >3.5s on restrictive NAT
                                mainHandler.postDelayed({ executor.execute(deliverOffer) }, 3500L)
                            }

                            override fun onSetFailure(error: String?) {
                                postError("Offer setup failed: ${error ?: "unknown"}")
                            }
                        }, desc)
                    }

                    override fun onCreateFailure(error: String?) {
                        postError("Offer creation failed: ${error ?: "unknown"}")
                    }
                }, MediaConstraints())
            } catch (e: Exception) {
                postError("WebRTC host error: ${e.message ?: "unknown"}")
            }
        }
    }

    fun applyGuestAnswer(rawCode: String) {
        executor.execute {
            try {
                val (type, sdp) = decodeCode(rawCode, PREFIX_ANSWER)
                if (type != "answer") {
                    postError("That doesn't look like a Guest Reply Code (should start with $PREFIX_ANSWER).")
                    return@execute
                }
                val pc = peerConnection ?: run {
                    postError("No active host session. Tap 'Host Online' first.")
                    return@execute
                }
                postStatus("Connecting directly to friend…")
                val remoteDesc = SessionDescription(SessionDescription.Type.ANSWER, sdp)
                pc.setRemoteDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        postStatus("Handshake accepted! Waiting for P2P channel to open…")
                    }

                    override fun onSetFailure(error: String?) {
                        postError("Failed to apply reply code: ${error ?: "invalid code"}")
                    }
                }, remoteDesc)
            } catch (e: Exception) {
                postError("Invalid Reply Code: ${e.message ?: "please copy the full code"}")
            }
        }
    }

    fun acceptHostOffer(rawCode: String, onAnswerCodeReady: (String) -> Unit) {
        executor.execute {
            try {
                closePeerOnly()
                isHostRole = false
                notifiedConnected.set(false)

                val (type, sdp) = decodeCode(rawCode, PREFIX_OFFER)
                if (type != "offer") {
                    postError("That doesn't look like a Host Invite Code (should start with $PREFIX_OFFER).")
                    return@execute
                }

                postStatus("Joining host and gathering network candidates…")
                val codeDelivered = AtomicBoolean(false)
                val deliverAnswer = Runnable {
                    if (codeDelivered.compareAndSet(false, true)) {
                        val localSdp = peerConnection?.localDescription?.description
                        if (localSdp.isNullOrBlank()) {
                            postError("Could not build reply code. Check your internet connection.")
                        } else {
                            val code = encodeCode(PREFIX_ANSWER, "answer", localSdp)
                            postStatus("Reply code ready! Send it back to the host to start playing.")
                            mainHandler.post { onAnswerCodeReady(code) }
                        }
                    }
                }

                val pc = createPeerConnection(
                    onIceGatheringComplete = { executor.execute(deliverAnswer) },
                    onRemoteDataChannel = { dc -> attachDataChannel(dc) }
                ) ?: run {
                    postError("Failed to initialize WebRTC peer connection.")
                    return@execute
                }
                peerConnection = pc

                val remoteOffer = SessionDescription(SessionDescription.Type.OFFER, sdp)
                pc.setRemoteDescription(object : SimpleSdpObserver() {
                    override fun onSetSuccess() {
                        pc.createAnswer(object : SimpleSdpObserver() {
                            override fun onCreateSuccess(answerDesc: SessionDescription) {
                                pc.setLocalDescription(object : SimpleSdpObserver() {
                                    override fun onSetSuccess() {
                                        mainHandler.postDelayed({ executor.execute(deliverAnswer) }, 3500L)
                                    }

                                    override fun onSetFailure(error: String?) {
                                        postError("Answer setup failed: ${error ?: "unknown"}")
                                    }
                                }, answerDesc)
                            }

                            override fun onCreateFailure(error: String?) {
                                postError("Answer creation failed: ${error ?: "unknown"}")
                            }
                        }, MediaConstraints())
                    }

                    override fun onSetFailure(error: String?) {
                        postError("Invalid invite code: ${error ?: "failed to parse offer"}")
                    }
                }, remoteOffer)
            } catch (e: Exception) {
                postError("Invalid Invite Code: ${e.message ?: "please copy the full code"}")
            }
        }
    }

    private fun createPeerConnection(
        onIceGatheringComplete: () -> Unit,
        onRemoteDataChannel: (DataChannel) -> Unit
    ): PeerConnection? {
        val rtcConfig = PeerConnection.RTCConfiguration(iceServers).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
        }
        return ensureFactory().createPeerConnection(rtcConfig, object : PeerConnection.Observer {
            override fun onSignalingChange(state: PeerConnection.SignalingState?) {}

            override fun onIceConnectionChange(state: PeerConnection.IceConnectionState?) {
                when (state) {
                    PeerConnection.IceConnectionState.FAILED -> {
                        postError("P2P connection failed (strict firewall/NAT). Try Wi-Fi or Nearby mode.")
                    }
                    PeerConnection.IceConnectionState.DISCONNECTED,
                    PeerConnection.IceConnectionState.CLOSED -> {
                        if (notifiedConnected.getAndSet(false)) {
                            mainHandler.post { listener.onDisconnected("Online peer disconnected.") }
                        }
                    }
                    else -> {}
                }
            }

            override fun onIceConnectionReceivingChange(receiving: Boolean) {}

            override fun onIceGatheringChange(state: PeerConnection.IceGatheringState?) {
                if (state == PeerConnection.IceGatheringState.COMPLETE) {
                    onIceGatheringComplete()
                }
            }

            override fun onIceCandidate(candidate: IceCandidate?) {
                // Candidates are automatically bundled into localDescription SDP
            }

            override fun onIceCandidatesRemoved(candidates: Array<out IceCandidate>?) {}
            override fun onAddStream(stream: MediaStream?) {}
            override fun onRemoveStream(stream: MediaStream?) {}

            override fun onDataChannel(dc: DataChannel?) {
                if (dc != null) {
                    onRemoteDataChannel(dc)
                }
            }

            override fun onRenegotiationNeeded() {}
            override fun onAddTrack(receiver: RtpReceiver?, streams: Array<out MediaStream>?) {}
        })
    }

    private fun attachDataChannel(dc: DataChannel) {
        dataChannel = dc
        dc.registerObserver(object : DataChannel.Observer {
            override fun onBufferedAmountChange(previousAmount: Long) {}

            override fun onStateChange() {
                when (dc.state()) {
                    DataChannel.State.OPEN -> {
                        if (notifiedConnected.compareAndSet(false, true)) {
                            val defaultPeer = if (isHostRole) "Online Guest" else "Online Host"
                            mainHandler.post { listener.onConnected(defaultPeer, isHostRole) }
                        }
                    }
                    DataChannel.State.CLOSED -> {
                        if (notifiedConnected.getAndSet(false)) {
                            mainHandler.post { listener.onDisconnected("Online match ended.") }
                        }
                    }
                    else -> {}
                }
            }

            override fun onMessage(buffer: DataChannel.Buffer) {
                val data = buffer.data
                val bytes = ByteArray(data.remaining())
                data.get(bytes)
                val msg = NetMessage.fromJson(String(bytes, Charsets.UTF_8)) ?: return
                mainHandler.post { listener.onMessageReceived(msg) }
            }
        })
    }

    override fun send(message: NetMessage) {
        executor.execute {
            val dc = dataChannel ?: return@execute
            if (dc.state() != DataChannel.State.OPEN) return@execute
            val bytes = message.toJson().toByteArray(Charsets.UTF_8)
            dc.send(DataChannel.Buffer(ByteBuffer.wrap(bytes), false))
        }
    }

    override fun disconnect() {
        executor.execute {
            closePeerOnly()
        }
    }

    private fun closePeerOnly() {
        notifiedConnected.set(false)
        try {
            dataChannel?.unregisterObserver()
            dataChannel?.close()
            dataChannel?.dispose()
        } catch (_: Throwable) {
        }
        dataChannel = null
        try {
            peerConnection?.close()
            peerConnection?.dispose()
        } catch (_: Throwable) {
        }
        peerConnection = null
    }

    private fun postStatus(msg: String) {
        mainHandler.post { listener.onStatusChanged(msg) }
    }

    private fun postError(msg: String) {
        mainHandler.post { listener.onError(msg) }
    }

    private fun encodeCode(prefix: String, type: String, sdp: String): String {
        val json = JSONObject().apply {
            put("t", type)
            put("s", sdp)
        }.toString()
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { it.write(json.toByteArray(Charsets.UTF_8)) }
        val b64 = Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP or Base64.URL_SAFE)
        return "$prefix$b64"
    }

    private fun decodeCode(raw: String, expectedPrefix: String): Pair<String, String> {
        val cleaned = raw.trim().replace("\\s+".toRegex(), "")
        val payload = if (cleaned.startsWith(expectedPrefix, ignoreCase = true)) {
            cleaned.substring(expectedPrefix.length)
        } else if (cleaned.startsWith(PREFIX_OFFER, ignoreCase = true)) {
            cleaned.substring(PREFIX_OFFER.length)
        } else if (cleaned.startsWith(PREFIX_ANSWER, ignoreCase = true)) {
            cleaned.substring(PREFIX_ANSWER.length)
        } else {
            cleaned
        }
        val compressed = Base64.decode(payload, Base64.URL_SAFE or Base64.NO_WRAP)
        val jsonStr = GZIPInputStream(ByteArrayInputStream(compressed)).bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
        val obj = JSONObject(jsonStr)
        return obj.getString("t") to obj.getString("s")
    }

    private open class SimpleSdpObserver : SdpObserver {
        override fun onCreateSuccess(desc: SessionDescription) {}
        override fun onSetSuccess() {}
        override fun onCreateFailure(error: String?) {}
        override fun onSetFailure(error: String?) {}
    }

    companion object {
        private const val PREFIX_OFFER = "FB1:"
        private const val PREFIX_ANSWER = "FB2:"
        @Volatile
        private var sdkInitialized = false
    }
}

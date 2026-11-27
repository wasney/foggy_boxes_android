package com.wasney.foggyboxes.net

import android.os.Handler
import android.os.Looper
import com.wasney.foggyboxes.BuildConfig
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Zero-server worldwide online transport using ntfy.sh HTTPS JSON streaming pub/sub.
 * Automatically reconnects with ?since= replay when Android backgrounds the app (e.g., while
 * switching to SMS/Messenger to share an invite link), so neither player is dropped.
 */
class OnlineRelayTransport(
    private val listener: P2pTransportListener
) : P2pTransport {

    override val mode: P2pMode = P2pMode.ONLINE_LINK

    private val mainHandler = Handler(Looper.getMainLooper())
    private val sendExecutor = Executors.newSingleThreadExecutor()
    private val senderId = UUID.randomUUID().toString().replace("-", "").take(10)

    @Volatile
    private var active = false
    @Volatile
    private var streamConnection: HttpURLConnection? = null
    @Volatile
    private var lastEventId: String? = null
    private var streamThread: Thread? = null

    private var roomCode: String = ""
    private var isHostRole: Boolean = false
    private val connectedNotified = AtomicBoolean(false)
    private val roomReadyNotified = AtomicBoolean(false)
    private var myDisplayName: String = "Player"
    private val seenEventIds = Collections.synchronizedSet(HashSet<String>())

    private val guestHelloRetryRunnable = object : Runnable {
        override fun run() {
            if (active && !isHostRole && !connectedNotified.get()) {
                send(NetMessage.Hello(myDisplayName))
                mainHandler.postDelayed(this, 3000L)
            }
        }
    }

    fun hostRoom(myName: String, onRoomReady: (code: String, inviteUrl: String) -> Unit) {
        disconnect()
        myDisplayName = myName.ifBlank { "Host" }
        isHostRole = true
        connectedNotified.set(false)
        roomReadyNotified.set(false)
        lastEventId = null
        seenEventIds.clear()
        roomCode = generateRoomCode()
        val inviteUrl = buildInviteUrl(roomCode)

        postStatus("Opening online room $roomCode…")
        startResilientStream(
            onFirstOpen = {
                if (roomReadyNotified.compareAndSet(false, true)) {
                    postStatus("Room $roomCode is live! Share the link—you can switch to your texting app and come right back.")
                    mainHandler.post { onRoomReady(roomCode, inviteUrl) }
                }
            }
        )
    }

    fun joinRoom(rawCodeOrUrl: String, myName: String) {
        disconnect()
        val parsed = extractRoomCode(rawCodeOrUrl)
        if (parsed.length < 4) {
            postError("Please enter a valid 6-character room code or invite link.")
            return
        }
        myDisplayName = myName.ifBlank { "Guest" }
        isHostRole = false
        connectedNotified.set(false)
        roomReadyNotified.set(false)
        lastEventId = null
        seenEventIds.clear()
        roomCode = parsed

        postStatus("Joining room $roomCode…")
        startResilientStream(
            onFirstOpen = {
                if (roomReadyNotified.compareAndSet(false, true)) {
                    postStatus("Connected to room $roomCode! Waiting for host to start…")
                    send(NetMessage.Hello(myDisplayName))
                    mainHandler.removeCallbacks(guestHelloRetryRunnable)
                    mainHandler.postDelayed(guestHelloRetryRunnable, 3000L)
                }
            }
        )
    }

    /**
     * Called from Activity.onResume() when returning from SMS/Messenger.
     * Interrupts any stale backgrounded socket so the loop immediately reconnects and replays
     * any missed messages via ?since=.
     */
    fun resumeIfNeeded() {
        if (!active || roomCode.isBlank()) return
        sendExecutor.execute {
            try {
                streamConnection?.disconnect()
            } catch (_: Throwable) {
            }
        }
    }

    private fun startResilientStream(onFirstOpen: () -> Unit) {
        active = true
        val topic = topicFor(roomCode)

        streamThread = Thread {
            var consecutiveFailures = 0
            while (active) {
                try {
                    val sinceParam = lastEventId ?: "2m"
                    val urlStr = "$RELAY_BASE/$topic/json?since=$sinceParam"
                    val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 12_000
                        readTimeout = 65_000 // ntfy sends keepalive every ~45s
                        setRequestProperty("Accept", "application/x-ndjson")
                        setRequestProperty("User-Agent", "FoggyBoxes-Android/${BuildConfig.VERSION_NAME}")
                    }
                    streamConnection = conn

                    val code = conn.responseCode
                    if (code !in 200..299) {
                        conn.disconnect()
                        consecutiveFailures++
                        if (consecutiveFailures >= 5 && !connectedNotified.get()) {
                            postError("Online relay returned HTTP $code. Please try again.")
                            return@Thread
                        }
                        sleepQuietly(1500L)
                        continue
                    }

                    consecutiveFailures = 0
                    BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                        while (active) {
                            val line = reader.readLine() ?: break
                            if (line.isBlank()) continue
                            val eventJson = try {
                                JSONObject(line)
                            } catch (_: Exception) {
                                continue
                            }
                            val eventType = eventJson.optString("event")
                            val eventId = eventJson.optString("id", "")
                            when (eventType) {
                                "open" -> {
                                    onFirstOpen()
                                }
                                "message" -> {
                                    if (eventId.isNotBlank()) {
                                        lastEventId = eventId
                                        if (!seenEventIds.add(eventId)) {
                                            continue // Already processed before reconnect
                                        }
                                    }
                                    val rawMsg = eventJson.optString("message", "")
                                    handleIncomingEnvelope(rawMsg)
                                }
                            }
                        }
                    }
                    conn.disconnect()
                } catch (_: Exception) {
                    // Socket aborted (e.g., user switched to SMS app) or transient network blip ->
                    // silently reconnect and replay missed messages via ?since=
                }

                if (active) {
                    sleepQuietly(1000L)
                }
            }
        }.apply {
            name = "FoggyBoxes-OnlineStream"
            isDaemon = true
            start()
        }
    }

    private fun sleepQuietly(ms: Long) {
        try {
            Thread.sleep(ms)
        } catch (_: InterruptedException) {
        }
    }

    private fun handleIncomingEnvelope(raw: String) {
        val env = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return
        }
        val fromSid = env.optString("sid", "")
        if (fromSid.isBlank() || fromSid == senderId) {
            return
        }
        val payloadStr = env.optString("payload", "")
        val message = NetMessage.fromJson(payloadStr) ?: return

        if (isHostRole && message is NetMessage.Hello) {
            if (connectedNotified.compareAndSet(false, true)) {
                mainHandler.post { listener.onConnected(message.playerName, true) }
                return
            }
        } else if (!isHostRole && message is NetMessage.StartGame) {
            mainHandler.removeCallbacks(guestHelloRetryRunnable)
            if (connectedNotified.compareAndSet(false, true)) {
                mainHandler.post {
                    listener.onConnected(message.hostName, false)
                    listener.onMessageReceived(message)
                }
                return
            }
        }

        mainHandler.post { listener.onMessageReceived(message) }
    }

    override fun send(message: NetMessage) {
        val currentRoom = roomCode
        if (!active || currentRoom.isBlank()) return

        val envelope = JSONObject().apply {
            put("sid", senderId)
            put("payload", message.toJson())
        }.toString()

        sendExecutor.execute {
            try {
                val url = URL("$RELAY_BASE/${topicFor(currentRoom)}")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    doOutput = true
                    connectTimeout = 10_000
                    readTimeout = 10_000
                    setRequestProperty("Content-Type", "text/plain; charset=utf-8")
                    setRequestProperty("User-Agent", "FoggyBoxes-Android/${BuildConfig.VERSION_NAME}")
                }
                conn.outputStream.use { it.write(envelope.toByteArray(Charsets.UTF_8)) }
                conn.responseCode
                conn.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    override fun disconnect() {
        active = false
        connectedNotified.set(false)
        roomReadyNotified.set(false)
        mainHandler.removeCallbacks(guestHelloRetryRunnable)
        try {
            streamConnection?.disconnect()
        } catch (_: Throwable) {
        }
        streamConnection = null
        streamThread?.interrupt()
        streamThread = null
    }

    private fun postStatus(msg: String) {
        mainHandler.post { listener.onStatusChanged(msg) }
    }

    private fun postError(msg: String) {
        mainHandler.post { listener.onError(msg) }
    }

    private fun topicFor(code: String): String = "foggyboxes-wasney-v1-${code.lowercase()}"

    companion object {
        private const val RELAY_BASE = "https://ntfy.sh"
        private const val ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

        fun generateRoomCode(): String {
            return buildString(6) {
                repeat(6) {
                    append(ALPHABET[Random.nextInt(ALPHABET.length)])
                }
            }
        }

        fun buildInviteUrl(code: String): String {
            return "https://${BuildConfig.GITHUB_OWNER}.github.io/${BuildConfig.GITHUB_REPO}/join.html?room=$code"
        }

        fun extractRoomCode(raw: String): String {
            val trimmed = raw.trim()
            val roomIdx = trimmed.indexOf("room=", ignoreCase = true)
            val candidate = if (roomIdx >= 0) {
                trimmed.substring(roomIdx + 5).substringBefore('&').substringBefore(' ')
            } else {
                trimmed
            }
            return candidate.uppercase().replace("[^A-Z0-9]".toRegex(), "").take(12)
        }
    }
}

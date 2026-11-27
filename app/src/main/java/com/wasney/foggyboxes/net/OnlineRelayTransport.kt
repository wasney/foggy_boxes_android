package com.wasney.foggyboxes.net

import android.os.Handler
import android.os.Looper
import com.wasney.foggyboxes.BuildConfig
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Zero-server worldwide online transport using ntfy.sh HTTPS JSON streaming pub/sub.
 * Works through 4G/5G carrier CGNAT and strict Wi-Fi firewalls where direct WebRTC fails,
 * and enables 1-tap shareable invite links with a short 6-character room code.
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
    private var streamThread: Thread? = null

    private var roomCode: String = ""
    private var isHostRole: Boolean = false
    private val connectedNotified = AtomicBoolean(false)
    private var myDisplayName: String = "Player"

    fun hostRoom(myName: String, onRoomReady: (code: String, inviteUrl: String) -> Unit) {
        disconnect()
        myDisplayName = myName.ifBlank { "Host" }
        isHostRole = true
        connectedNotified.set(false)
        roomCode = generateRoomCode()
        val inviteUrl = buildInviteUrl(roomCode)

        postStatus("Opening online room $roomCode…")
        startStream(
            onStreamOpened = {
                postStatus("Room $roomCode is live! Send the link to your friend—match starts as soon as they tap it.")
                mainHandler.post { onRoomReady(roomCode, inviteUrl) }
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
        roomCode = parsed

        postStatus("Joining room $roomCode…")
        startStream(
            onStreamOpened = {
                postStatus("Connected to room $roomCode! Waiting for host to start…")
                // Announce ourselves to the host
                send(NetMessage.Hello(myDisplayName))
                // Retry once after 2s in case host just opened the stream
                mainHandler.postDelayed({
                    if (active && !connectedNotified.get()) {
                        send(NetMessage.Hello(myDisplayName))
                    }
                }, 2000L)
            }
        )
    }

    private fun startStream(onStreamOpened: () -> Unit) {
        active = true
        val topic = topicFor(roomCode)
        val urlStr = "$RELAY_BASE/$topic/json"

        streamThread = Thread {
            try {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 12_000
                    readTimeout = 0 // Long-lived streaming response
                    setRequestProperty("Accept", "application/x-ndjson")
                    setRequestProperty("User-Agent", "FoggyBoxes-Android/${BuildConfig.VERSION_NAME}")
                }
                streamConnection = conn

                val code = conn.responseCode
                if (code !in 200..299) {
                    postError("Online relay returned HTTP $code. Please try again.")
                    return@Thread
                }

                BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { reader ->
                    var opened = false
                    while (active) {
                        val line = reader.readLine() ?: break
                        if (line.isBlank()) continue
                        val eventJson = try {
                            JSONObject(line)
                        } catch (_: Exception) {
                            continue
                        }
                        when (eventJson.optString("event")) {
                            "open" -> {
                                if (!opened) {
                                    opened = true
                                    onStreamOpened()
                                }
                            }
                            "message" -> {
                                val rawMsg = eventJson.optString("message", "")
                                handleIncomingEnvelope(rawMsg)
                            }
                        }
                    }
                }

                if (active && connectedNotified.getAndSet(false)) {
                    mainHandler.post { listener.onDisconnected("Online connection closed.") }
                }
            } catch (e: Exception) {
                if (active) {
                    if (connectedNotified.getAndSet(false)) {
                        mainHandler.post { listener.onDisconnected("Lost online connection.") }
                    } else {
                        val reason = e.message ?: "check internet"
                        postError("Unable to connect online: $reason")
                    }
                }
            }
        }.apply {
            name = "FoggyBoxes-OnlineStream"
            isDaemon = true
            start()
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
            return // Ignore our own echoed messages
        }
        val payloadStr = env.optString("payload", "")
        val message = NetMessage.fromJson(payloadStr) ?: return

        if (isHostRole && message is NetMessage.Hello) {
            if (connectedNotified.compareAndSet(false, true)) {
                mainHandler.post { listener.onConnected(message.playerName, true) }
                return
            }
        } else if (!isHostRole && message is NetMessage.StartGame) {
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
                conn.responseCode // Trigger send
                conn.disconnect()
            } catch (_: Exception) {
                // Keep session alive; transient failures can be retried
            }
        }
    }

    override fun disconnect() {
        active = false
        connectedNotified.set(false)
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

package com.wasney.foggyboxes.net

import com.wasney.foggyboxes.game.EdgeMove
import com.wasney.foggyboxes.game.EdgeOrientation
import org.json.JSONObject

enum class P2pMode {
    NEARBY_LOCAL,
    WEBRTC_ONLINE
}

sealed class NetMessage {
    data class Hello(val playerName: String) : NetMessage()
    data class StartGame(
        val gridSize: Int,
        val bonusEnabled: Boolean,
        val bonusSeed: Long,
        val hostName: String
    ) : NetMessage()
    data class Move(val move: EdgeMove) : NetMessage()
    data object Bye : NetMessage()

    fun toJson(): String {
        val obj = JSONObject()
        when (this) {
            is Hello -> {
                obj.put("type", "hello")
                obj.put("name", playerName)
            }
            is StartGame -> {
                obj.put("type", "start")
                obj.put("gridSize", gridSize)
                obj.put("bonusEnabled", bonusEnabled)
                obj.put("bonusSeed", bonusSeed)
                obj.put("hostName", hostName)
            }
            is Move -> {
                obj.put("type", "move")
                obj.put("orientation", move.orientation.name)
                obj.put("row", move.row)
                obj.put("col", move.col)
            }
            is Bye -> {
                obj.put("type", "bye")
            }
        }
        return obj.toString()
    }

    companion object {
        fun fromJson(raw: String): NetMessage? {
            return try {
                val obj = JSONObject(raw)
                when (obj.optString("type")) {
                    "hello" -> Hello(obj.optString("name", "Friend").ifBlank { "Friend" })
                    "start" -> StartGame(
                        gridSize = obj.optInt("gridSize", 6).coerceIn(4, 8),
                        bonusEnabled = obj.optBoolean("bonusEnabled", true),
                        bonusSeed = obj.optLong("bonusSeed", 0L),
                        hostName = obj.optString("hostName", "Host").ifBlank { "Host" }
                    )
                    "move" -> {
                        val orient = if (obj.optString("orientation") == EdgeOrientation.VERTICAL.name) {
                            EdgeOrientation.VERTICAL
                        } else {
                            EdgeOrientation.HORIZONTAL
                        }
                        Move(EdgeMove(orient, obj.optInt("row", 0), obj.optInt("col", 0)))
                    }
                    "bye" -> Bye
                    else -> null
                }
            } catch (_: Exception) {
                null
            }
        }
    }
}

interface P2pTransport {
    val mode: P2pMode
    fun send(message: NetMessage)
    fun disconnect()
}

interface P2pTransportListener {
    fun onStatusChanged(status: String)
    fun onConnected(peerName: String, isHost: Boolean)
    fun onMessageReceived(message: NetMessage)
    fun onDisconnected(reason: String)
    fun onError(message: String)
}

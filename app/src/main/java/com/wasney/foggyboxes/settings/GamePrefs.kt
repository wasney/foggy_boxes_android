package com.wasney.foggyboxes.settings

import android.content.Context
import android.graphics.Color
import com.wasney.foggyboxes.game.AiDifficulty
import com.wasney.foggyboxes.game.GameMode

data class LineColorOption(
    val name: String,
    val hex: String
) {
    val colorInt: Int get() = Color.parseColor(hex)
}

class GamePrefs(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var gameMode: GameMode
        get() = when (prefs.getString(KEY_GAME_MODE, GameMode.VS_AI.name)) {
            GameMode.PASS_AND_PLAY.name -> GameMode.PASS_AND_PLAY
            GameMode.TWO_DEVICE.name -> GameMode.TWO_DEVICE
            else -> GameMode.VS_AI
        }
        set(value) = prefs.edit().putString(KEY_GAME_MODE, value.name).apply()

    var aiDifficulty: AiDifficulty
        get() = when (prefs.getString(KEY_AI_DIFFICULTY, AiDifficulty.MEDIUM.name)) {
            AiDifficulty.EASY.name -> AiDifficulty.EASY
            AiDifficulty.HARD.name -> AiDifficulty.HARD
            else -> AiDifficulty.MEDIUM
        }
        set(value) = prefs.edit().putString(KEY_AI_DIFFICULTY, value.name).apply()

    var gridSize: Int
        get() = prefs.getInt(KEY_GRID_SIZE, 6).coerceIn(4, 8)
        set(value) = prefs.edit().putInt(KEY_GRID_SIZE, value.coerceIn(4, 8)).apply()

    var bonusBoxesEnabled: Boolean
        get() = prefs.getBoolean(KEY_BONUS_BOXES, true)
        set(value) = prefs.edit().putBoolean(KEY_BONUS_BOXES, value).apply()

    var soundEnabled: Boolean
        get() = prefs.getBoolean(KEY_SOUND_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_SOUND_ENABLED, value).apply()

    var hapticsEnabled: Boolean
        get() = prefs.getBoolean(KEY_HAPTICS_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_HAPTICS_ENABLED, value).apply()

    var player1Name: String
        get() = prefs.getString(KEY_P1_NAME, "Player 1")?.ifBlank { "Player 1" } ?: "Player 1"
        set(value) = prefs.edit().putString(KEY_P1_NAME, value.trim().ifBlank { "Player 1" }).apply()

    var player2Name: String
        get() = prefs.getString(KEY_P2_NAME, "Player 2")?.ifBlank { "Player 2" } ?: "Player 2"
        set(value) = prefs.edit().putString(KEY_P2_NAME, value.trim().ifBlank { "Player 2" }).apply()

    var player1ColorHex: String
        get() = prefs.getString(KEY_P1_COLOR, DEFAULT_P1_COLOR) ?: DEFAULT_P1_COLOR
        set(value) = prefs.edit().putString(KEY_P1_COLOR, value).apply()

    var player2ColorHex: String
        get() = prefs.getString(KEY_P2_COLOR, DEFAULT_P2_COLOR) ?: DEFAULT_P2_COLOR
        set(value) = prefs.edit().putString(KEY_P2_COLOR, value).apply()

    var distinctLinePatterns: Boolean
        get() = prefs.getBoolean(KEY_DISTINCT_PATTERNS, false)
        set(value) = prefs.edit().putBoolean(KEY_DISTINCT_PATTERNS, value).apply()

    val player1ColorInt: Int
        get() = parseSafeColor(player1ColorHex, DEFAULT_P1_COLOR)

    val player2ColorInt: Int
        get() = parseSafeColor(player2ColorHex, DEFAULT_P2_COLOR)

    var includePrereleases: Boolean
        get() = prefs.getBoolean(KEY_INCLUDE_PRERELEASES, false)
        set(value) = prefs.edit().putBoolean(KEY_INCLUDE_PRERELEASES, value).apply()

    var autoCheckUpdates: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATES, value).apply()

    var aiWins: Int
        get() = prefs.getInt(KEY_AI_WINS, 0)
        set(value) = prefs.edit().putInt(KEY_AI_WINS, value).apply()

    var aiLosses: Int
        get() = prefs.getInt(KEY_AI_LOSSES, 0)
        set(value) = prefs.edit().putInt(KEY_AI_LOSSES, value).apply()

    private fun parseSafeColor(hex: String, fallback: String): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: IllegalArgumentException) {
            Color.parseColor(fallback)
        }
    }

    companion object {
        private const val PREFS_NAME = "foggy_boxes_prefs"
        private const val KEY_GAME_MODE = "game_mode"
        private const val KEY_AI_DIFFICULTY = "ai_difficulty"
        private const val KEY_GRID_SIZE = "grid_size"
        private const val KEY_BONUS_BOXES = "bonus_boxes"
        private const val KEY_SOUND_ENABLED = "sound_enabled"
        private const val KEY_HAPTICS_ENABLED = "haptics_enabled"
        private const val KEY_P1_NAME = "player1_name"
        private const val KEY_P2_NAME = "player2_name"
        private const val KEY_P1_COLOR = "player1_color"
        private const val KEY_P2_COLOR = "player2_color"
        private const val KEY_DISTINCT_PATTERNS = "distinct_line_patterns"
        private const val KEY_INCLUDE_PRERELEASES = "include_prereleases"
        private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
        private const val KEY_AI_WINS = "ai_wins"
        private const val KEY_AI_LOSSES = "ai_losses"

        const val DEFAULT_P1_COLOR = "#38BDF8"
        const val DEFAULT_P2_COLOR = "#FB923C"

        /** High-luminance, dark-background-friendly palette including Okabe-Ito colorblind-safe hues. */
        val COLOR_PALETTE = listOf(
            LineColorOption("Sky Blue", "#38BDF8"),
            LineColorOption("Bright Orange", "#FB923C"),
            LineColorOption("Vivid Yellow", "#FACC15"),
            LineColorOption("Pure White", "#F8FAFC"),
            LineColorOption("Magenta", "#F472B6"),
            LineColorOption("Mint Green", "#34D399"),
            LineColorOption("Lavender", "#C084FC"),
            LineColorOption("Coral Red", "#F87171")
        )
    }
}

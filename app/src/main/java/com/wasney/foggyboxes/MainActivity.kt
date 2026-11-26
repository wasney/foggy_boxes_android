package com.wasney.foggyboxes

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.switchmaterial.SwitchMaterial
import com.wasney.foggyboxes.game.AiDifficulty
import com.wasney.foggyboxes.game.EdgeMove
import com.wasney.foggyboxes.game.FoggyBoardView
import com.wasney.foggyboxes.game.FoggyBoxesAi
import com.wasney.foggyboxes.game.FoggyBoxesEngine
import com.wasney.foggyboxes.game.GameMode
import com.wasney.foggyboxes.game.SoundEffects
import com.wasney.foggyboxes.settings.CrashLogger
import com.wasney.foggyboxes.settings.GamePrefs
import com.wasney.foggyboxes.update.AppUpdater
import com.wasney.foggyboxes.update.ReleaseInfo
import com.wasney.foggyboxes.update.UpdateCheckResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var prefs: GamePrefs
    private lateinit var engine: FoggyBoxesEngine
    private val soundEffects = SoundEffects()
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var aiJob: Job? = null

    private lateinit var foggyBoardView: FoggyBoardView
    private lateinit var toggleGameMode: MaterialButtonToggleGroup
    private lateinit var btnQuickOption: MaterialButton
    private lateinit var btnSettings: MaterialButton
    private lateinit var btnUndo: MaterialButton
    private lateinit var btnNewGame: MaterialButton
    private lateinit var tvP1Name: TextView
    private lateinit var tvP1Score: TextView
    private lateinit var tvP2Name: TextView
    private lateinit var tvP2Score: TextView
    private lateinit var tvTurnStatus: TextView
    private lateinit var tvStatsFooter: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLogger.install(this)
        setContentView(R.layout.activity_main)

        prefs = GamePrefs(this)
        bindViews()
        setupListeners()
        startNewGame()

        if (prefs.autoCheckUpdates) {
            checkForUpdates(manual = false, statusView = null)
        }
    }

    override fun onDestroy() {
        aiJob?.cancel()
        uiScope.cancel()
        soundEffects.release()
        super.onDestroy()
    }

    private fun bindViews() {
        foggyBoardView = findViewById(R.id.foggyBoardView)
        toggleGameMode = findViewById(R.id.toggleGameMode)
        btnQuickOption = findViewById(R.id.btnQuickOption)
        btnSettings = findViewById(R.id.btnSettings)
        btnUndo = findViewById(R.id.btnUndo)
        btnNewGame = findViewById(R.id.btnNewGame)
        tvP1Name = findViewById(R.id.tvP1Name)
        tvP1Score = findViewById(R.id.tvP1Score)
        tvP2Name = findViewById(R.id.tvP2Name)
        tvP2Score = findViewById(R.id.tvP2Score)
        tvTurnStatus = findViewById(R.id.tvTurnStatus)
        tvStatsFooter = findViewById(R.id.tvStatsFooter)

        val checkedId = if (prefs.gameMode == GameMode.PASS_AND_PLAY) {
            R.id.btnModePassPlay
        } else {
            R.id.btnModeAi
        }
        toggleGameMode.check(checkedId)
    }

    private fun setupListeners() {
        foggyBoardView.onEdgeSelected = { move ->
            handleHumanMove(move)
        }

        toggleGameMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val newMode = if (checkedId == R.id.btnModePassPlay) {
                GameMode.PASS_AND_PLAY
            } else {
                GameMode.VS_AI
            }
            if (prefs.gameMode != newMode) {
                prefs.gameMode = newMode
                startNewGame()
            }
        }

        btnQuickOption.setOnClickListener {
            if (prefs.gameMode == GameMode.VS_AI) {
                prefs.aiDifficulty = when (prefs.aiDifficulty) {
                    AiDifficulty.EASY -> AiDifficulty.MEDIUM
                    AiDifficulty.MEDIUM -> AiDifficulty.HARD
                    AiDifficulty.HARD -> AiDifficulty.EASY
                }
                Toast.makeText(this, "AI Difficulty: ${prefs.aiDifficulty.label}", Toast.LENGTH_SHORT).show()
                startNewGame()
            } else {
                prefs.gridSize = when (prefs.gridSize) {
                    4 -> 6
                    6 -> 8
                    else -> 4
                }
                Toast.makeText(this, "Board Size: ${prefs.gridSize}×${prefs.gridSize}", Toast.LENGTH_SHORT).show()
                startNewGame()
            }
        }

        btnNewGame.setOnClickListener {
            startNewGame()
        }

        btnUndo.setOnClickListener {
            handleUndo()
        }

        btnSettings.setOnClickListener {
            showSettingsDialog()
        }
    }

    private fun applyBoardPlayerStyles() {
        foggyBoardView.setPlayerStyle(
            p1Color = prefs.player1ColorInt,
            p2Color = prefs.player2ColorInt,
            dashedP2 = prefs.distinctLinePatterns
        )
    }

    private fun startNewGame() {
        aiJob?.cancel()
        val size = prefs.gridSize
        engine = FoggyBoxesEngine(
            boxRows = size,
            boxCols = size,
            bonusBoxesEnabled = prefs.bonusBoxesEnabled
        )
        foggyBoardView.engine = engine
        foggyBoardView.p1Badge = badgeFor(prefs.player1Name, "P1")
        foggyBoardView.p2Badge = if (prefs.gameMode == GameMode.VS_AI) {
            "AI"
        } else {
            badgeFor(prefs.player2Name, "P2")
        }
        applyBoardPlayerStyles()
        foggyBoardView.inputEnabled = true
        foggyBoardView.refreshBoard()
        updateHud()
    }

    private fun handleHumanMove(move: EdgeMove) {
        if (prefs.gameMode == GameMode.VS_AI && engine.currentPlayer == 2) return
        val result = engine.applyMove(move)
        if (!result.valid) return

        triggerFeedback(result.claimedBoxes.isNotEmpty(), result.bonusClaimed)
        foggyBoardView.refreshBoard()
        updateHud()

        if (result.gameOver) {
            handleGameOver()
        } else if (prefs.gameMode == GameMode.VS_AI && engine.currentPlayer == 2) {
            scheduleAiTurn()
        }
    }

    private fun scheduleAiTurn() {
        aiJob?.cancel()
        foggyBoardView.inputEnabled = false
        updateHud()

        aiJob = uiScope.launch {
            while (!engine.isGameOver() && engine.currentPlayer == 2 && prefs.gameMode == GameMode.VS_AI) {
                delay(360L)
                val aiMove = FoggyBoxesAi.chooseMove(engine, prefs.aiDifficulty) ?: break
                val result = engine.applyMove(aiMove)
                if (!result.valid) break

                triggerFeedback(result.claimedBoxes.isNotEmpty(), result.bonusClaimed)
                foggyBoardView.refreshBoard()
                updateHud()

                if (result.gameOver) {
                    handleGameOver()
                    return@launch
                }
            }
            foggyBoardView.inputEnabled = true
            updateHud()
        }
    }

    private fun handleUndo() {
        aiJob?.cancel()
        if (!engine.canUndo()) return

        if (prefs.gameMode == GameMode.VS_AI) {
            do {
                if (!engine.undoLastMove()) break
            } while (engine.currentPlayer == 2 && engine.canUndo())
        } else {
            engine.undoLastMove()
        }

        foggyBoardView.inputEnabled = true
        foggyBoardView.refreshBoard()
        updateHud()
    }

    private fun updateHud() {
        val isAi = prefs.gameMode == GameMode.VS_AI
        val p1Label = if (isAi) "You" else prefs.player1Name
        val p2Label = if (isAi) "Foggy AI (${prefs.aiDifficulty.label})" else prefs.player2Name

        val p1Color = prefs.player1ColorInt
        val p2Color = prefs.player2ColorInt
        val neutralColor = ContextCompat.getColor(this, R.color.text_primary)

        tvP1Name.text = p1Label
        tvP1Name.setTextColor(p1Color)
        tvP2Name.text = p2Label
        tvP2Name.setTextColor(p2Color)
        tvP1Score.text = engine.player1Score.toString()
        tvP2Score.text = engine.player2Score.toString()

        btnQuickOption.text = if (isAi) {
            prefs.aiDifficulty.label
        } else {
            "${prefs.gridSize}×${prefs.gridSize}"
        }

        btnUndo.isEnabled = engine.canUndo()
        btnUndo.alpha = if (engine.canUndo()) 1.0f else 0.45f

        if (engine.isGameOver()) {
            tvTurnStatus.text = when {
                engine.player1Score > engine.player2Score -> "$p1Label Wins!"
                engine.player2Score > engine.player1Score -> "$p2Label Wins!"
                else -> "Tie Game!"
            }
            tvTurnStatus.setTextColor(neutralColor)
        } else if (engine.currentPlayer == 1) {
            tvTurnStatus.text = if (isAi) "Your Turn" else "$p1Label's Turn"
            tvTurnStatus.setTextColor(p1Color)
        } else {
            tvTurnStatus.text = if (isAi) "AI Thinking…" else "Pass → $p2Label"
            tvTurnStatus.setTextColor(p2Color)
        }

        val remaining = engine.remainingBoxes()
        val bonusNote = if (prefs.bonusBoxesEnabled) " · ★2x On" else ""
        val recordNote = if (isAi) " · Record ${prefs.aiWins}W-${prefs.aiLosses}L" else ""
        tvStatsFooter.text = "${engine.boxRows}×${engine.boxCols} Grid · $remaining boxes left$bonusNote$recordNote"
    }

    private fun handleGameOver() {
        foggyBoardView.inputEnabled = false
        soundEffects.playGameOver(prefs.soundEnabled)

        val isAi = prefs.gameMode == GameMode.VS_AI
        val p1Label = if (isAi) "You" else prefs.player1Name
        val p2Label = if (isAi) "Foggy AI" else prefs.player2Name

        if (isAi) {
            if (engine.player1Score > engine.player2Score) {
                prefs.aiWins += 1
            } else if (engine.player2Score > engine.player1Score) {
                prefs.aiLosses += 1
            }
        }
        updateHud()

        val headline = when {
            engine.player1Score > engine.player2Score -> "$p1Label cleared the window!"
            engine.player2Score > engine.player1Score -> "$p2Label takes the window!"
            else -> "It's a foggy draw!"
        }
        val summary = "$p1Label: ${engine.player1Score} pts\n$p2Label: ${engine.player2Score} pts"

        MaterialAlertDialogBuilder(this)
            .setTitle(headline)
            .setMessage(summary)
            .setPositiveButton("Play Again") { _, _ -> startNewGame() }
            .setNegativeButton("Inspect Board", null)
            .show()
    }

    private fun triggerFeedback(claimedBox: Boolean, isBonus: Boolean) {
        if (claimedBox) {
            soundEffects.playBoxClaimed(prefs.soundEnabled, isBonus)
        } else {
            soundEffects.playLineWipe(prefs.soundEnabled)
        }

        if (!prefs.hapticsEnabled) return
        try {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                vm.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            val duration = if (isBonus) 45L else if (claimedBox) 28L else 12L
            vibrator.vibrate(VibrationEffect.createOneShot(duration, VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Throwable) {
        }
    }

    private fun showSettingsDialog() {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_settings, null)

        val rgGrid = view.findViewById<RadioGroup>(R.id.rgGridSize)
        val rgAi = view.findViewById<RadioGroup>(R.id.rgAiDifficulty)
        val switchBonus = view.findViewById<SwitchMaterial>(R.id.switchBonusBoxes)
        val switchSound = view.findViewById<SwitchMaterial>(R.id.switchSound)
        val switchHaptics = view.findViewById<SwitchMaterial>(R.id.switchHaptics)
        val tvP1ColorLabel = view.findViewById<TextView>(R.id.tvP1ColorLabel)
        val llP1Swatches = view.findViewById<LinearLayout>(R.id.llP1ColorSwatches)
        val tvP2ColorLabel = view.findViewById<TextView>(R.id.tvP2ColorLabel)
        val llP2Swatches = view.findViewById<LinearLayout>(R.id.llP2ColorSwatches)
        val switchDistinctPatterns = view.findViewById<SwitchMaterial>(R.id.switchDistinctPatterns)
        val etP1 = view.findViewById<EditText>(R.id.etPlayer1Name)
        val etP2 = view.findViewById<EditText>(R.id.etPlayer2Name)

        val tvVersion = view.findViewById<TextView>(R.id.tvVersionInfo)
        val switchPrerelease = view.findViewById<SwitchMaterial>(R.id.switchIncludePrereleases)
        val switchAutoUpdate = view.findViewById<SwitchMaterial>(R.id.switchAutoCheckUpdates)
        val btnCheckUpdates = view.findViewById<MaterialButton>(R.id.btnCheckUpdates)
        val tvUpdateStatus = view.findViewById<TextView>(R.id.tvUpdateStatus)
        val btnOpenGithub = view.findViewById<MaterialButton>(R.id.btnOpenGithub)
        val btnViewCrashLog = view.findViewById<MaterialButton>(R.id.btnViewCrashLog)

        var selectedP1Hex = prefs.player1ColorHex
        var selectedP2Hex = prefs.player2ColorHex

        fun colorNameFor(hex: String): String {
            return GamePrefs.COLOR_PALETTE.firstOrNull { it.hex.equals(hex, ignoreCase = true) }?.name ?: hex
        }

        fun rebuildSwatches() {
            tvP1ColorLabel.text = "Player 1 / Your Line Color: ${colorNameFor(selectedP1Hex)}"
            tvP2ColorLabel.text = "Player 2 / AI Line Color: ${colorNameFor(selectedP2Hex)}"

            populateColorSwatches(llP1Swatches, selectedP1Hex) { chosenHex ->
                selectedP1Hex = chosenHex
                rebuildSwatches()
            }
            populateColorSwatches(llP2Swatches, selectedP2Hex) { chosenHex ->
                selectedP2Hex = chosenHex
                rebuildSwatches()
            }
        }
        rebuildSwatches()

        rgGrid.check(
            when (prefs.gridSize) {
                4 -> R.id.rbGrid4
                8 -> R.id.rbGrid8
                else -> R.id.rbGrid6
            }
        )
        rgAi.check(
            when (prefs.aiDifficulty) {
                AiDifficulty.EASY -> R.id.rbAiEasy
                AiDifficulty.HARD -> R.id.rbAiHard
                else -> R.id.rbAiMedium
            }
        )
        switchBonus.isChecked = prefs.bonusBoxesEnabled
        switchSound.isChecked = prefs.soundEnabled
        switchHaptics.isChecked = prefs.hapticsEnabled
        switchDistinctPatterns.isChecked = prefs.distinctLinePatterns
        etP1.setText(prefs.player1Name)
        etP2.setText(prefs.player2Name)

        tvVersion.text = "Foggy Boxes v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})"
        switchPrerelease.isChecked = prefs.includePrereleases
        switchAutoUpdate.isChecked = prefs.autoCheckUpdates

        switchPrerelease.setOnCheckedChangeListener { _, isChecked ->
            prefs.includePrereleases = isChecked
        }
        switchAutoUpdate.setOnCheckedChangeListener { _, isChecked ->
            prefs.autoCheckUpdates = isChecked
        }

        btnCheckUpdates.setOnClickListener {
            tvUpdateStatus.visibility = View.VISIBLE
            tvUpdateStatus.text = "Checking GitHub (${if (prefs.includePrereleases) "Standard + Beta" else "Standard only"})…"
            checkForUpdates(manual = true, statusView = tvUpdateStatus)
        }

        btnOpenGithub.setOnClickListener {
            AppUpdater.openRepository(this)
        }

        btnViewCrashLog.setOnClickListener {
            showCrashLogDialog()
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.settings_title)
            .setView(view)
            .setPositiveButton("Save & Apply") { _, _ ->
                val newGrid = when (rgGrid.checkedRadioButtonId) {
                    R.id.rbGrid4 -> 4
                    R.id.rbGrid8 -> 8
                    else -> 6
                }
                val newDiff = when (rgAi.checkedRadioButtonId) {
                    R.id.rbAiEasy -> AiDifficulty.EASY
                    R.id.rbAiHard -> AiDifficulty.HARD
                    else -> AiDifficulty.MEDIUM
                }
                val boardSettingsChanged =
                    newGrid != prefs.gridSize ||
                    newDiff != prefs.aiDifficulty ||
                    switchBonus.isChecked != prefs.bonusBoxesEnabled

                prefs.gridSize = newGrid
                prefs.aiDifficulty = newDiff
                prefs.bonusBoxesEnabled = switchBonus.isChecked
                prefs.soundEnabled = switchSound.isChecked
                prefs.hapticsEnabled = switchHaptics.isChecked
                prefs.player1ColorHex = selectedP1Hex
                prefs.player2ColorHex = selectedP2Hex
                prefs.distinctLinePatterns = switchDistinctPatterns.isChecked
                prefs.player1Name = etP1.text.toString()
                prefs.player2Name = etP2.text.toString()
                prefs.includePrereleases = switchPrerelease.isChecked
                prefs.autoCheckUpdates = switchAutoUpdate.isChecked

                if (boardSettingsChanged) {
                    startNewGame()
                } else {
                    foggyBoardView.p1Badge = badgeFor(prefs.player1Name, "P1")
                    foggyBoardView.p2Badge = if (prefs.gameMode == GameMode.VS_AI) {
                        "AI"
                    } else {
                        badgeFor(prefs.player2Name, "P2")
                    }
                    applyBoardPlayerStyles()
                    foggyBoardView.refreshBoard()
                    updateHud()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun populateColorSwatches(
        container: LinearLayout,
        selectedHex: String,
        onSelect: (String) -> Unit
    ) {
        container.removeAllViews()
        val density = resources.displayMetrics.density
        val sizePx = (36 * density).toInt()
        val marginPx = (8 * density).toInt()

        for (option in GamePrefs.COLOR_PALETTE) {
            val isSelected = option.hex.equals(selectedHex, ignoreCase = true)
            val swatch = View(this).apply {
                layoutParams = LinearLayout.LayoutParams(sizePx, sizePx).apply {
                    marginEnd = marginPx
                }
                contentDescription = option.name
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(option.colorInt)
                    if (isSelected) {
                        setStroke((3 * density).toInt(), Color.WHITE)
                    } else {
                        setStroke((1 * density).toInt(), Color.parseColor("#3B587A"))
                    }
                }
                scaleX = if (isSelected) 1.12f else 1.0f
                scaleY = if (isSelected) 1.12f else 1.0f
                setOnClickListener { onSelect(option.hex) }
            }
            container.addView(swatch)
        }
    }

    private fun checkForUpdates(manual: Boolean, statusView: TextView?) {
        uiScope.launch {
            when (val result = AppUpdater.checkForUpdates(prefs.includePrereleases)) {
                is UpdateCheckResult.UpdateAvailable -> {
                    val channelLabel = if (result.release.isPrerelease) "Beta / Pre-release" else "Standard Release"
                    statusView?.text = "Update found: ${result.release.tagName} ($channelLabel)"
                    showUpdateAvailableDialog(result.release)
                }
                is UpdateCheckResult.UpToDate -> {
                    statusView?.text = "Up to date (v${result.currentVersion})."
                    if (manual && statusView == null) {
                        Toast.makeText(this@MainActivity, "Up to date (v${result.currentVersion})", Toast.LENGTH_SHORT).show()
                    }
                }
                is UpdateCheckResult.NoReleasesYet -> {
                    statusView?.text = "No matching GitHub releases published yet."
                }
                is UpdateCheckResult.Error -> {
                    statusView?.text = "Update check failed: ${result.message}"
                }
            }
        }
    }

    private fun showUpdateAvailableDialog(release: ReleaseInfo) {
        val badge = if (release.isPrerelease) "Beta / Pre-release" else "Standard Release"
        val notes = release.body.ifBlank { "New build available on GitHub." }.take(600)
        val apkLine = release.apkAssetName?.let { "\n\nAPK: $it" } ?: ""
        val message = "Current: v${BuildConfig.VERSION_NAME}\nLatest: ${release.tagName} ($badge)$apkLine\n\n$notes"

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle("Update Available: ${release.tagName}")
            .setMessage(message)
            .setPositiveButton("Open GitHub Release") { _, _ ->
                AppUpdater.openReleaseOnGitHub(this, release, preferDirectApk = false)
            }
            .setNegativeButton("Later", null)

        if (!release.apkDownloadUrl.isNullOrBlank()) {
            builder.setNeutralButton("Download APK") { _, _ ->
                AppUpdater.openReleaseOnGitHub(this, release, preferDirectApk = true)
            }
        }

        builder.show()
    }

    private fun showCrashLogDialog() {
        val logText = CrashLogger.readLastCrash(this)
        MaterialAlertDialogBuilder(this)
            .setTitle("Last Crash Log")
            .setMessage(logText)
            .setPositiveButton("Copy") { _, _ ->
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("Foggy Boxes Crash Log", logText))
                Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("Clear") { _, _ ->
                CrashLogger.clearLastCrash(this)
                Toast.makeText(this, "Crash log cleared", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun badgeFor(name: String, fallback: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return fallback
        return trimmed.take(2).uppercase()
    }
}

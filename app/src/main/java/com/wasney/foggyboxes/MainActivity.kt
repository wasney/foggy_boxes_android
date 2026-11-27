package com.wasney.foggyboxes

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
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
import com.wasney.foggyboxes.net.NearbyTransport
import com.wasney.foggyboxes.net.NetMessage
import com.wasney.foggyboxes.net.OnlineRelayTransport
import com.wasney.foggyboxes.net.P2pMode
import com.wasney.foggyboxes.net.P2pTransport
import com.wasney.foggyboxes.net.P2pTransportListener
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

    private var activeGameMode: GameMode = GameMode.VS_AI

    private var activeTransport: P2pTransport? = null
    private var isP2pConnected: Boolean = false
    private var isP2pHost: Boolean = false
    private var remotePeerName: String = "Friend"
    private var activeP2pMode: P2pMode? = null
    private var multiplayerDialog: AlertDialog? = null
    private var activeStatusView: TextView? = null
    private var pendingNearbyAction: (() -> Unit)? = null
    private var suppressModeToggleCallback: Boolean = false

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

    private val nearbyPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val allGranted = grants.values.all { it }
        if (allGranted) {
            pendingNearbyAction?.invoke()
        } else {
            Toast.makeText(
                this,
                "Bluetooth & Nearby Wi-Fi permissions are needed for Local Nearby play.",
                Toast.LENGTH_LONG
            ).show()
        }
        pendingNearbyAction = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CrashLogger.install(this)
        setContentView(R.layout.activity_main)

        prefs = GamePrefs(this)
        activeGameMode = if (prefs.gameMode == GameMode.PASS_AND_PLAY) {
            GameMode.PASS_AND_PLAY
        } else {
            GameMode.VS_AI
        }
        prefs.gameMode = activeGameMode

        bindViews()
        setupListeners()
        startNewGame()

        if (prefs.autoCheckUpdates) {
            checkForUpdates(manual = false, statusView = null)
        }

        handleIncomingInviteIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        (activeTransport as? OnlineRelayTransport)?.resumeIfNeeded()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingInviteIntent(intent)
    }

    override fun onDestroy() {
        aiJob?.cancel()
        uiScope.cancel()
        disconnectP2p(sendBye = true, revertToAi = false)
        soundEffects.release()
        super.onDestroy()
    }

    private fun handleIncomingInviteIntent(incoming: Intent?) {
        val uri = incoming?.data ?: return
        val roomParam = uri.getQueryParameter("room")
        val code = if (!roomParam.isNullOrBlank()) {
            OnlineRelayTransport.extractRoomCode(roomParam)
        } else {
            OnlineRelayTransport.extractRoomCode(uri.toString())
        }
        if (code.length < 4) return

        // Clear intent data so rotation doesn't re-trigger
        incoming.data = null
        joinOnlineRoomDirect(code)
    }

    private fun joinOnlineRoomDirect(roomCode: String) {
        disconnectP2p(sendBye = true, revertToAi = false)
        showMultiplayerDialog(initialOnlineTab = true, autoJoinCode = roomCode)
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

        syncModeToggleUi()
    }

    private fun syncModeToggleUi() {
        suppressModeToggleCallback = true
        val checkedId = when (activeGameMode) {
            GameMode.PASS_AND_PLAY -> R.id.btnModePassPlay
            GameMode.TWO_DEVICE -> R.id.btnModeTwoDevice
            GameMode.VS_AI -> R.id.btnModeAi
        }
        toggleGameMode.check(checkedId)
        suppressModeToggleCallback = false
    }

    private fun setupListeners() {
        foggyBoardView.onEdgeSelected = { move ->
            handleHumanMove(move)
        }

        toggleGameMode.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked || suppressModeToggleCallback) return@addOnButtonCheckedListener
            when (checkedId) {
                R.id.btnModeTwoDevice -> {
                    if (!isP2pConnected) {
                        showMultiplayerDialog()
                    }
                }
                R.id.btnModePassPlay -> {
                    if (isP2pConnected) {
                        confirmLeaveP2pFor(GameMode.PASS_AND_PLAY)
                    } else if (activeGameMode != GameMode.PASS_AND_PLAY) {
                        activeGameMode = GameMode.PASS_AND_PLAY
                        prefs.gameMode = activeGameMode
                        startNewGame()
                    }
                }
                else -> {
                    if (isP2pConnected) {
                        confirmLeaveP2pFor(GameMode.VS_AI)
                    } else if (activeGameMode != GameMode.VS_AI) {
                        activeGameMode = GameMode.VS_AI
                        prefs.gameMode = activeGameMode
                        startNewGame()
                    }
                }
            }
        }

        btnQuickOption.setOnClickListener {
            when (activeGameMode) {
                GameMode.TWO_DEVICE -> {
                    if (isP2pConnected) {
                        confirmLeaveP2pFor(GameMode.VS_AI)
                    } else {
                        showMultiplayerDialog()
                    }
                }
                GameMode.VS_AI -> {
                    prefs.aiDifficulty = when (prefs.aiDifficulty) {
                        AiDifficulty.EASY -> AiDifficulty.MEDIUM
                        AiDifficulty.MEDIUM -> AiDifficulty.HARD
                        AiDifficulty.HARD -> AiDifficulty.EASY
                    }
                    Toast.makeText(this, "AI Difficulty: ${prefs.aiDifficulty.label}", Toast.LENGTH_SHORT).show()
                    startNewGame()
                }
                GameMode.PASS_AND_PLAY -> {
                    prefs.gridSize = when (prefs.gridSize) {
                        4 -> 6
                        6 -> 8
                        else -> 4
                    }
                    Toast.makeText(this, "Board Size: ${prefs.gridSize}×${prefs.gridSize}", Toast.LENGTH_SHORT).show()
                    startNewGame()
                }
            }
        }

        btnNewGame.setOnClickListener {
            if (activeGameMode == GameMode.TWO_DEVICE && isP2pConnected) {
                val seed = System.currentTimeMillis()
                val size = prefs.gridSize
                val bonus = prefs.bonusBoxesEnabled
                activeTransport?.send(
                    NetMessage.StartGame(
                        gridSize = size,
                        bonusEnabled = bonus,
                        bonusSeed = seed,
                        hostName = prefs.player1Name
                    )
                )
                startSyncedP2pGame(size, bonus, seed)
            } else {
                startNewGame()
            }
        }

        btnUndo.setOnClickListener {
            handleUndo()
        }

        btnSettings.setOnClickListener {
            showSettingsDialog()
        }
    }

    private fun confirmLeaveP2pFor(targetMode: GameMode) {
        syncModeToggleUi()
        MaterialAlertDialogBuilder(this)
            .setTitle("Leave 2-Device Match?")
            .setMessage("This will disconnect you from $remotePeerName.")
            .setPositiveButton("Leave") { _, _ ->
                disconnectP2p(sendBye = true, revertToAi = false)
                activeGameMode = targetMode
                prefs.gameMode = targetMode
                syncModeToggleUi()
                startNewGame()
            }
            .setNegativeButton("Stay", null)
            .show()
    }

    private fun applyBoardPlayerStyles() {
        foggyBoardView.setPlayerStyle(
            p1Color = prefs.player1ColorInt,
            p2Color = prefs.player2ColorInt,
            dashedP2 = prefs.distinctLinePatterns
        )
    }

    private fun localPlayerNumber(): Int = if (isP2pHost) 1 else 2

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
        foggyBoardView.p2Badge = if (activeGameMode == GameMode.VS_AI) {
            "AI"
        } else {
            badgeFor(prefs.player2Name, "P2")
        }
        applyBoardPlayerStyles()
        foggyBoardView.inputEnabled = true
        foggyBoardView.refreshBoard()
        updateHud()
    }

    private fun startSyncedP2pGame(gridSize: Int, bonusEnabled: Boolean, bonusSeed: Long) {
        aiJob?.cancel()
        activeGameMode = GameMode.TWO_DEVICE
        syncModeToggleUi()
        engine = FoggyBoxesEngine(
            boxRows = gridSize,
            boxCols = gridSize,
            bonusBoxesEnabled = bonusEnabled,
            bonusSeed = bonusSeed
        )
        foggyBoardView.engine = engine
        val p1Display = if (isP2pHost) prefs.player1Name else remotePeerName
        val p2Display = if (isP2pHost) remotePeerName else prefs.player1Name
        foggyBoardView.p1Badge = badgeFor(p1Display, "P1")
        foggyBoardView.p2Badge = badgeFor(p2Display, "P2")
        applyBoardPlayerStyles()
        foggyBoardView.inputEnabled = (engine.currentPlayer == localPlayerNumber())
        foggyBoardView.refreshBoard()
        updateHud()
    }

    private fun handleHumanMove(move: EdgeMove) {
        if (activeGameMode == GameMode.VS_AI && engine.currentPlayer == 2) return
        if (activeGameMode == GameMode.TWO_DEVICE) {
            if (!isP2pConnected || engine.currentPlayer != localPlayerNumber()) return
        }

        val result = engine.applyMove(move)
        if (!result.valid) return

        if (activeGameMode == GameMode.TWO_DEVICE && isP2pConnected) {
            activeTransport?.send(NetMessage.Move(move))
        }

        triggerFeedback(result.claimedBoxes.isNotEmpty(), result.bonusClaimed)
        foggyBoardView.inputEnabled = when (activeGameMode) {
            GameMode.TWO_DEVICE -> !result.gameOver && engine.currentPlayer == localPlayerNumber()
            GameMode.VS_AI -> !result.gameOver && engine.currentPlayer == 1
            GameMode.PASS_AND_PLAY -> !result.gameOver
        }
        foggyBoardView.refreshBoard()
        updateHud()

        if (result.gameOver) {
            handleGameOver()
        } else if (activeGameMode == GameMode.VS_AI && engine.currentPlayer == 2) {
            scheduleAiTurn()
        }
    }

    private fun handleRemoteMove(move: EdgeMove) {
        if (activeGameMode != GameMode.TWO_DEVICE || !isP2pConnected) return
        val result = engine.applyMove(move)
        if (!result.valid) return

        triggerFeedback(result.claimedBoxes.isNotEmpty(), result.bonusClaimed)
        foggyBoardView.inputEnabled = !result.gameOver && engine.currentPlayer == localPlayerNumber()
        foggyBoardView.refreshBoard()
        updateHud()

        if (result.gameOver) {
            handleGameOver()
        }
    }

    private fun scheduleAiTurn() {
        aiJob?.cancel()
        foggyBoardView.inputEnabled = false
        updateHud()

        aiJob = uiScope.launch {
            while (!engine.isGameOver() && engine.currentPlayer == 2 && activeGameMode == GameMode.VS_AI) {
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
        if (activeGameMode == GameMode.TWO_DEVICE) return
        aiJob?.cancel()
        if (!engine.canUndo()) return

        if (activeGameMode == GameMode.VS_AI) {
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
        val isAi = activeGameMode == GameMode.VS_AI
        val isP2p = activeGameMode == GameMode.TWO_DEVICE

        val p1Label = when {
            isP2p -> if (isP2pHost) "${prefs.player1Name} (You)" else remotePeerName
            isAi -> "You"
            else -> prefs.player1Name
        }
        val p2Label = when {
            isP2p -> if (isP2pHost) remotePeerName else "${prefs.player1Name} (You)"
            isAi -> "Foggy AI (${prefs.aiDifficulty.label})"
            else -> prefs.player2Name
        }

        val p1Color = prefs.player1ColorInt
        val p2Color = prefs.player2ColorInt
        val neutralColor = ContextCompat.getColor(this, R.color.text_primary)

        tvP1Name.text = p1Label
        tvP1Name.setTextColor(p1Color)
        tvP2Name.text = p2Label
        tvP2Name.setTextColor(p2Color)
        tvP1Score.text = engine.player1Score.toString()
        tvP2Score.text = engine.player2Score.toString()

        btnQuickOption.text = when {
            isP2p -> if (isP2pConnected) "Leave" else "Link"
            isAi -> prefs.aiDifficulty.label
            else -> "${prefs.gridSize}×${prefs.gridSize}"
        }
        btnQuickOption.setTextColor(
            if (isP2p && isP2pConnected) {
                ContextCompat.getColor(this, R.color.accent_danger)
            } else {
                ContextCompat.getColor(this, R.color.p1_cyan)
            }
        )

        val undoAllowed = !isP2p && engine.canUndo()
        btnUndo.isEnabled = undoAllowed
        btnUndo.alpha = if (undoAllowed) 1.0f else 0.40f

        if (engine.isGameOver()) {
            tvTurnStatus.text = when {
                engine.player1Score > engine.player2Score -> "$p1Label Wins!"
                engine.player2Score > engine.player1Score -> "$p2Label Wins!"
                else -> "Tie Game!"
            }
            tvTurnStatus.setTextColor(neutralColor)
        } else if (isP2p) {
            val myTurn = engine.currentPlayer == localPlayerNumber()
            tvTurnStatus.text = if (myTurn) "Your Turn" else "${remotePeerName}'s Turn"
            tvTurnStatus.setTextColor(if (engine.currentPlayer == 1) p1Color else p2Color)
        } else if (engine.currentPlayer == 1) {
            tvTurnStatus.text = if (isAi) "Your Turn" else "$p1Label's Turn"
            tvTurnStatus.setTextColor(p1Color)
        } else {
            tvTurnStatus.text = if (isAi) "AI Thinking…" else "Pass → $p2Label"
            tvTurnStatus.setTextColor(p2Color)
        }

        val remaining = engine.remainingBoxes()
        val bonusNote = if (engine.bonusBoxesEnabled) " · ★2x On" else ""
        val extraNote = when {
            isP2p -> {
                val modeTag = if (activeP2pMode == P2pMode.ONLINE_LINK) "Online Match" else "Nearby P2P"
                " · $modeTag"
            }
            isAi -> " · Record ${prefs.aiWins}W-${prefs.aiLosses}L"
            else -> ""
        }
        tvStatsFooter.text = "${engine.boxRows}×${engine.boxCols} Grid · $remaining boxes left$bonusNote$extraNote"
    }

    private fun handleGameOver() {
        foggyBoardView.inputEnabled = false
        soundEffects.playGameOver(prefs.soundEnabled)

        val isAi = activeGameMode == GameMode.VS_AI
        val isP2p = activeGameMode == GameMode.TWO_DEVICE
        val p1Label = when {
            isP2p -> if (isP2pHost) "You" else remotePeerName
            isAi -> "You"
            else -> prefs.player1Name
        }
        val p2Label = when {
            isP2p -> if (isP2pHost) remotePeerName else "You"
            isAi -> "Foggy AI"
            else -> prefs.player2Name
        }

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
            .setPositiveButton("Play Again") { _, _ ->
                if (isP2p && isP2pConnected) {
                    val seed = System.currentTimeMillis()
                    activeTransport?.send(
                        NetMessage.StartGame(prefs.gridSize, prefs.bonusBoxesEnabled, seed, prefs.player1Name)
                    )
                    startSyncedP2pGame(prefs.gridSize, prefs.bonusBoxesEnabled, seed)
                } else {
                    startNewGame()
                }
            }
            .setNegativeButton("Inspect Board", null)
            .show()
    }

    // --- 2-Device Multiplayer Lobby (Local Nearby + 1-Tap Online Link) ---

    private fun showMultiplayerDialog(
        initialOnlineTab: Boolean = false,
        autoJoinCode: String? = null
    ) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_multiplayer, null)

        val toggleTransport = view.findViewById<MaterialButtonToggleGroup>(R.id.toggleMpTransport)
        val panelNearby = view.findViewById<LinearLayout>(R.id.panelNearby)
        val panelOnline = view.findViewById<LinearLayout>(R.id.panelOnline)

        val btnNearbyHost = view.findViewById<MaterialButton>(R.id.btnNearbyHost)
        val btnNearbyJoin = view.findViewById<MaterialButton>(R.id.btnNearbyJoin)
        val tvNearbyStatus = view.findViewById<TextView>(R.id.tvNearbyStatus)
        val llNearbyHosts = view.findViewById<LinearLayout>(R.id.llNearbyHosts)

        val btnOnlineHost = view.findViewById<MaterialButton>(R.id.btnOnlineHost)
        val btnOnlineJoin = view.findViewById<MaterialButton>(R.id.btnOnlineJoin)
        val tvOnlineStatus = view.findViewById<TextView>(R.id.tvOnlineStatus)
        val panelOnlineHost = view.findViewById<LinearLayout>(R.id.panelOnlineHost)
        val tvRoomCodeDisplay = view.findViewById<TextView>(R.id.tvRoomCodeDisplay)
        val btnShareInviteLink = view.findViewById<MaterialButton>(R.id.btnShareInviteLink)
        val btnCopyInviteLink = view.findViewById<MaterialButton>(R.id.btnCopyInviteLink)

        val panelOnlineJoin = view.findViewById<LinearLayout>(R.id.panelOnlineJoin)
        val etRoomCodeInput = view.findViewById<EditText>(R.id.etRoomCodeInput)
        val btnJoinOnlineRoom = view.findViewById<MaterialButton>(R.id.btnJoinOnlineRoom)

        var currentRoomCode = ""
        var currentInviteUrl = ""
        val discoveredHosts = linkedMapOf<String, String>()

        fun refreshNearbyHostList(transport: NearbyTransport) {
            llNearbyHosts.removeAllViews()
            if (discoveredHosts.isEmpty()) return
            for ((endpointId, hostName) in discoveredHosts) {
                val btn = MaterialButton(this).apply {
                    text = "Join $hostName"
                    setOnClickListener {
                        transport.connectToHost(endpointId, prefs.player1Name)
                    }
                }
                llNearbyHosts.addView(btn)
            }
        }

        toggleTransport.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (!isChecked) return@addOnButtonCheckedListener
            val isOnline = checkedId == R.id.btnTabOnline
            panelNearby.visibility = if (isOnline) View.GONE else View.VISIBLE
            panelOnline.visibility = if (isOnline) View.VISIBLE else View.GONE
            activeStatusView = if (isOnline) tvOnlineStatus else tvNearbyStatus
        }

        if (initialOnlineTab) {
            toggleTransport.check(R.id.btnTabOnline)
            panelNearby.visibility = View.GONE
            panelOnline.visibility = View.VISIBLE
            activeStatusView = tvOnlineStatus
        } else {
            activeStatusView = tvNearbyStatus
        }

        btnNearbyHost.setOnClickListener {
            ensureNearbyPermissions {
                disconnectP2p(sendBye = false, revertToAi = false)
                activeStatusView = tvNearbyStatus
                val transport = NearbyTransport(this, createTransportListener(P2pMode.NEARBY_LOCAL))
                activeTransport = transport
                transport.startHosting(prefs.player1Name)
            }
        }

        btnNearbyJoin.setOnClickListener {
            ensureNearbyPermissions {
                disconnectP2p(sendBye = false, revertToAi = false)
                discoveredHosts.clear()
                llNearbyHosts.removeAllViews()
                activeStatusView = tvNearbyStatus
                val transport = NearbyTransport(this, createTransportListener(P2pMode.NEARBY_LOCAL))
                activeTransport = transport
                transport.startDiscovery(
                    onHostFound = { id, name ->
                        discoveredHosts[id] = name
                        tvNearbyStatus.text = "Found ${discoveredHosts.size} nearby host(s). Tap to join:"
                        refreshNearbyHostList(transport)
                    },
                    onHostLost = { id ->
                        discoveredHosts.remove(id)
                        refreshNearbyHostList(transport)
                    }
                )
            }
        }

        btnOnlineHost.setOnClickListener {
            disconnectP2p(sendBye = false, revertToAi = false)
            panelOnlineJoin.visibility = View.GONE
            panelOnlineHost.visibility = View.VISIBLE
            tvRoomCodeDisplay.text = "------"
            activeStatusView = tvOnlineStatus
            val transport = OnlineRelayTransport(createTransportListener(P2pMode.ONLINE_LINK))
            activeTransport = transport
            transport.hostRoom(prefs.player1Name) { code, inviteUrl ->
                currentRoomCode = code
                currentInviteUrl = inviteUrl
                tvRoomCodeDisplay.text = code
            }
        }

        btnShareInviteLink.setOnClickListener {
            if (currentInviteUrl.isNotBlank()) {
                val shareBody = "Play Foggy Boxes with me!\nTap to join: $currentInviteUrl\n(Or enter room code: $currentRoomCode)"
                shareText("Foggy Boxes Match Invite", shareBody)
            }
        }

        btnCopyInviteLink.setOnClickListener {
            if (currentInviteUrl.isNotBlank()) {
                copyText("Foggy Boxes Invite Link", currentInviteUrl)
            }
        }

        btnOnlineJoin.setOnClickListener {
            disconnectP2p(sendBye = false, revertToAi = false)
            panelOnlineHost.visibility = View.GONE
            panelOnlineJoin.visibility = View.VISIBLE
            activeStatusView = tvOnlineStatus
        }

        fun triggerJoinOnline(raw: String) {
            val cleaned = raw.trim()
            if (cleaned.isBlank()) {
                Toast.makeText(this, "Enter a room code or paste an invite link.", Toast.LENGTH_SHORT).show()
                return
            }
            disconnectP2p(sendBye = false, revertToAi = false)
            activeStatusView = tvOnlineStatus
            val transport = OnlineRelayTransport(createTransportListener(P2pMode.ONLINE_LINK))
            activeTransport = transport
            transport.joinRoom(cleaned, prefs.player1Name)
        }

        btnJoinOnlineRoom.setOnClickListener {
            triggerJoinOnline(etRoomCodeInput.text.toString())
        }

        multiplayerDialog?.dismiss()
        multiplayerDialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.multiplayer_title)
            .setView(view)
            .setNegativeButton("Cancel") { _, _ ->
                if (!isP2pConnected) {
                    disconnectP2p(sendBye = false, revertToAi = false)
                    syncModeToggleUi()
                }
            }
            .setOnCancelListener {
                if (!isP2pConnected) {
                    disconnectP2p(sendBye = false, revertToAi = false)
                    syncModeToggleUi()
                }
            }
            .show()

        if (!autoJoinCode.isNullOrBlank()) {
            panelOnlineHost.visibility = View.GONE
            panelOnlineJoin.visibility = View.VISIBLE
            etRoomCodeInput.setText(autoJoinCode)
            triggerJoinOnline(autoJoinCode)
        }
    }

    private fun createTransportListener(mode: P2pMode): P2pTransportListener {
        return object : P2pTransportListener {
            override fun onStatusChanged(status: String) {
                activeStatusView?.text = status
            }

            override fun onConnected(peerName: String, isHost: Boolean) {
                isP2pConnected = true
                isP2pHost = isHost
                remotePeerName = peerName
                activeP2pMode = mode
                activeGameMode = GameMode.TWO_DEVICE
                syncModeToggleUi()
                multiplayerDialog?.dismiss()
                multiplayerDialog = null
                activeStatusView = null

                if (mode == P2pMode.NEARBY_LOCAL) {
                    activeTransport?.send(NetMessage.Hello(prefs.player1Name))
                }
                if (isHost) {
                    val seed = System.currentTimeMillis()
                    val size = prefs.gridSize
                    val bonus = prefs.bonusBoxesEnabled
                    startSyncedP2pGame(size, bonus, seed)
                    uiScope.launch {
                        delay(150L)
                        if (isP2pConnected) {
                            activeTransport?.send(
                                NetMessage.StartGame(
                                    gridSize = size,
                                    bonusEnabled = bonus,
                                    bonusSeed = seed,
                                    hostName = prefs.player1Name
                                )
                            )
                        }
                    }
                } else {
                    startSyncedP2pGame(prefs.gridSize, prefs.bonusBoxesEnabled, System.currentTimeMillis())
                }
                Toast.makeText(
                    this@MainActivity,
                    "Connected to $peerName (${if (isHost) "You go first!" else "Waiting for host…"})",
                    Toast.LENGTH_SHORT
                ).show()
            }

            override fun onMessageReceived(message: NetMessage) {
                when (message) {
                    is NetMessage.Hello -> {
                        remotePeerName = message.playerName
                        val p1Display = if (isP2pHost) prefs.player1Name else remotePeerName
                        val p2Display = if (isP2pHost) remotePeerName else prefs.player1Name
                        foggyBoardView.p1Badge = badgeFor(p1Display, "P1")
                        foggyBoardView.p2Badge = badgeFor(p2Display, "P2")
                        foggyBoardView.refreshBoard()
                        updateHud()
                    }
                    is NetMessage.StartGame -> {
                        remotePeerName = message.hostName
                        startSyncedP2pGame(message.gridSize, message.bonusEnabled, message.bonusSeed)
                    }
                    is NetMessage.Move -> {
                        handleRemoteMove(message.move)
                    }
                    is NetMessage.Bye -> {
                        Toast.makeText(this@MainActivity, "$remotePeerName left the match.", Toast.LENGTH_SHORT).show()
                        disconnectP2p(sendBye = false, revertToAi = true)
                    }
                }
            }

            override fun onDisconnected(reason: String) {
                if (isP2pConnected) {
                    Toast.makeText(this@MainActivity, reason, Toast.LENGTH_SHORT).show()
                    disconnectP2p(sendBye = false, revertToAi = true)
                }
            }

            override fun onError(message: String) {
                activeStatusView?.text = "Error: $message"
                Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun disconnectP2p(sendBye: Boolean, revertToAi: Boolean) {
        if (sendBye && isP2pConnected) {
            activeTransport?.send(NetMessage.Bye)
        }
        activeTransport?.disconnect()
        activeTransport = null
        isP2pConnected = false
        isP2pHost = false
        activeP2pMode = null
        if (revertToAi) {
            activeGameMode = GameMode.VS_AI
            prefs.gameMode = GameMode.VS_AI
            syncModeToggleUi()
            startNewGame()
        }
    }

    private fun ensureNearbyPermissions(onGranted: () -> Unit) {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.NEARBY_WIFI_DEVICES)
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            } else {
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }

        if (needed.isEmpty()) {
            onGranted()
        } else {
            pendingNearbyAction = onGranted
            nearbyPermissionLauncher.launch(needed.toTypedArray())
        }
    }

    private fun copyText(label: String, text: String) {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    private fun shareText(subject: String, text: String) {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(shareIntent, subject))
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

                if (boardSettingsChanged && activeGameMode != GameMode.TWO_DEVICE) {
                    startNewGame()
                } else {
                    if (activeGameMode != GameMode.TWO_DEVICE) {
                        foggyBoardView.p1Badge = badgeFor(prefs.player1Name, "P1")
                        foggyBoardView.p2Badge = if (activeGameMode == GameMode.VS_AI) {
                            "AI"
                        } else {
                            badgeFor(prefs.player2Name, "P2")
                        }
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
                copyText("Foggy Boxes Crash Log", logText)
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

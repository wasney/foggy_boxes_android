package com.wasney.foggyboxes.game

import kotlin.random.Random

enum class GameMode {
    VS_AI,
    PASS_AND_PLAY,
    TWO_DEVICE
}

enum class AiDifficulty(val label: String) {
    EASY("Easy"),
    MEDIUM("Medium"),
    HARD("Hard")
}

enum class EdgeOrientation {
    HORIZONTAL,
    VERTICAL
}

data class EdgeMove(
    val orientation: EdgeOrientation,
    val row: Int,
    val col: Int
)

data class MoveResult(
    val valid: Boolean,
    val move: EdgeMove,
    val player: Int,
    val claimedBoxes: List<Pair<Int, Int>>,
    val pointsEarned: Int,
    val bonusClaimed: Boolean,
    val nextPlayer: Int,
    val gameOver: Boolean
)

class FoggyBoxesEngine(
    val boxRows: Int = 6,
    val boxCols: Int = 6,
    val bonusBoxesEnabled: Boolean = true,
    val bonusSeed: Long = System.currentTimeMillis()
) {
    // 0 = unclaimed, 1 = Player 1, 2 = Player 2 / AI
    val horizontalEdges: Array<IntArray> = Array(boxRows + 1) { IntArray(boxCols) }
    val verticalEdges: Array<IntArray> = Array(boxRows) { IntArray(boxCols + 1) }

    // 0 = still foggy, 1 = Player 1, 2 = Player 2 / AI
    val boxOwners: Array<IntArray> = Array(boxRows) { IntArray(boxCols) }
    val bonusBoxes: Array<BooleanArray> = Array(boxRows) { BooleanArray(boxCols) }

    var currentPlayer: Int = 1
        private set
    var player1Score: Int = 0
        private set
    var player2Score: Int = 0
        private set
    var lastMove: EdgeMove? = null
        private set

    private data class HistoryEntry(
        val move: EdgeMove,
        val previousPlayer: Int,
        val claimedBoxes: List<Pair<Int, Int>>,
        val pointsEarned: Int,
        val previousLastMove: EdgeMove?
    )

    private val history = ArrayDeque<HistoryEntry>()

    init {
        if (bonusBoxesEnabled) {
            seedBonusBoxes(bonusSeed)
        }
    }

    private fun seedBonusBoxes(seed: Long) {
        val total = boxRows * boxCols
        val bonusCount = (total / 7).coerceIn(2, 6)
        val allCoords = mutableListOf<Pair<Int, Int>>()
        for (r in 0 until boxRows) {
            for (c in 0 until boxCols) {
                allCoords.add(r to c)
            }
        }
        allCoords.shuffle(Random(seed))
        for (i in 0 until bonusCount.coerceAtMost(allCoords.size)) {
            val (r, c) = allCoords[i]
            bonusBoxes[r][c] = true
        }
    }

    fun isEdgeClaimed(move: EdgeMove): Boolean {
        return when (move.orientation) {
            EdgeOrientation.HORIZONTAL -> {
                if (move.row !in 0..boxRows || move.col !in 0 until boxCols) true
                else horizontalEdges[move.row][move.col] != 0
            }
            EdgeOrientation.VERTICAL -> {
                if (move.row !in 0 until boxRows || move.col !in 0..boxCols) true
                else verticalEdges[move.row][move.col] != 0
            }
        }
    }

    fun getEdgeOwner(orientation: EdgeOrientation, row: Int, col: Int): Int {
        return when (orientation) {
            EdgeOrientation.HORIZONTAL -> horizontalEdges[row][col]
            EdgeOrientation.VERTICAL -> verticalEdges[row][col]
        }
    }

    fun countSidesOfBox(r: Int, c: Int): Int {
        var sides = 0
        if (horizontalEdges[r][c] != 0) sides++
        if (horizontalEdges[r + 1][c] != 0) sides++
        if (verticalEdges[r][c] != 0) sides++
        if (verticalEdges[r][c + 1] != 0) sides++
        return sides
    }

    fun remainingBoxes(): Int {
        var count = 0
        for (r in 0 until boxRows) {
            for (c in 0 until boxCols) {
                if (boxOwners[r][c] == 0) count++
            }
        }
        return count
    }

    fun isGameOver(): Boolean = remainingBoxes() == 0

    fun canUndo(): Boolean = history.isNotEmpty()

    fun getAvailableMoves(): List<EdgeMove> {
        val moves = mutableListOf<EdgeMove>()
        for (r in 0..boxRows) {
            for (c in 0 until boxCols) {
                if (horizontalEdges[r][c] == 0) {
                    moves.add(EdgeMove(EdgeOrientation.HORIZONTAL, r, c))
                }
            }
        }
        for (r in 0 until boxRows) {
            for (c in 0..boxCols) {
                if (verticalEdges[r][c] == 0) {
                    moves.add(EdgeMove(EdgeOrientation.VERTICAL, r, c))
                }
            }
        }
        return moves
    }

    fun applyMove(move: EdgeMove): MoveResult {
        if (isEdgeClaimed(move) || isGameOver()) {
            return MoveResult(
                valid = false,
                move = move,
                player = currentPlayer,
                claimedBoxes = emptyList(),
                pointsEarned = 0,
                bonusClaimed = false,
                nextPlayer = currentPlayer,
                gameOver = isGameOver()
            )
        }

        val player = currentPlayer
        val prevLastMove = lastMove

        when (move.orientation) {
            EdgeOrientation.HORIZONTAL -> horizontalEdges[move.row][move.col] = player
            EdgeOrientation.VERTICAL -> verticalEdges[move.row][move.col] = player
        }
        lastMove = move

        val adjacentBoxes = getAdjacentBoxes(move)
        val claimed = mutableListOf<Pair<Int, Int>>()
        var points = 0
        var bonusHit = false

        for ((r, c) in adjacentBoxes) {
            if (boxOwners[r][c] == 0 && countSidesOfBox(r, c) == 4) {
                boxOwners[r][c] = player
                claimed.add(r to c)
                if (bonusBoxes[r][c]) {
                    points += 2
                    bonusHit = true
                } else {
                    points += 1
                }
            }
        }

        if (points > 0) {
            if (player == 1) player1Score += points else player2Score += points
        } else {
            currentPlayer = if (player == 1) 2 else 1
        }

        history.addLast(
            HistoryEntry(
                move = move,
                previousPlayer = player,
                claimedBoxes = claimed,
                pointsEarned = points,
                previousLastMove = prevLastMove
            )
        )

        return MoveResult(
            valid = true,
            move = move,
            player = player,
            claimedBoxes = claimed,
            pointsEarned = points,
            bonusClaimed = bonusHit,
            nextPlayer = currentPlayer,
            gameOver = isGameOver()
        )
    }

    fun undoLastMove(): Boolean {
        val entry = history.removeLastOrNull() ?: return false
        when (entry.move.orientation) {
            EdgeOrientation.HORIZONTAL -> horizontalEdges[entry.move.row][entry.move.col] = 0
            EdgeOrientation.VERTICAL -> verticalEdges[entry.move.row][entry.move.col] = 0
        }
        for ((r, c) in entry.claimedBoxes) {
            boxOwners[r][c] = 0
        }
        if (entry.pointsEarned > 0) {
            if (entry.previousPlayer == 1) {
                player1Score = (player1Score - entry.pointsEarned).coerceAtLeast(0)
            } else {
                player2Score = (player2Score - entry.pointsEarned).coerceAtLeast(0)
            }
        }
        currentPlayer = entry.previousPlayer
        lastMove = entry.previousLastMove
        return true
    }

    fun getAdjacentBoxes(move: EdgeMove): List<Pair<Int, Int>> {
        val result = mutableListOf<Pair<Int, Int>>()
        when (move.orientation) {
            EdgeOrientation.HORIZONTAL -> {
                if (move.row > 0) result.add((move.row - 1) to move.col)
                if (move.row < boxRows) result.add(move.row to move.col)
            }
            EdgeOrientation.VERTICAL -> {
                if (move.col > 0) result.add(move.row to (move.col - 1))
                if (move.col < boxCols) result.add(move.row to move.col)
            }
        }
        return result
    }

    fun cloneForSimulation(): FoggyBoxesEngine {
        val copy = FoggyBoxesEngine(boxRows, boxCols, bonusBoxesEnabled = false)
        for (r in 0..boxRows) {
            horizontalEdges[r].copyInto(copy.horizontalEdges[r])
        }
        for (r in 0 until boxRows) {
            verticalEdges[r].copyInto(copy.verticalEdges[r])
            boxOwners[r].copyInto(copy.boxOwners[r])
            bonusBoxes[r].copyInto(copy.bonusBoxes[r])
        }
        copy.currentPlayer = currentPlayer
        copy.player1Score = player1Score
        copy.player2Score = player2Score
        copy.lastMove = lastMove
        return copy
    }
}

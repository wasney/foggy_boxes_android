package com.wasney.foggyboxes.game

import kotlin.random.Random

object FoggyBoxesAi {

    fun chooseMove(engine: FoggyBoxesEngine, difficulty: AiDifficulty): EdgeMove? {
        val available = engine.getAvailableMoves()
        if (available.isEmpty()) return null

        val capturingMoves = available.filter { move ->
            engine.getAdjacentBoxes(move).any { (r, c) -> engine.countSidesOfBox(r, c) == 3 }
        }

        // 1. Easy AI: sometimes misses captures, otherwise plays randomly
        if (difficulty == AiDifficulty.EASY) {
            if (capturingMoves.isNotEmpty() && Random.nextFloat() < 0.65f) {
                return capturingMoves.random()
            }
            return available.random()
        }

        // 2. Medium & Hard AI: take available captures (prefer double-box captures first)
        if (capturingMoves.isNotEmpty()) {
            val doubleCaptures = capturingMoves.filter { move ->
                engine.getAdjacentBoxes(move).count { (r, c) -> engine.countSidesOfBox(r, c) == 3 } == 2
            }
            if (doubleCaptures.isNotEmpty()) {
                return doubleCaptures.random()
            }
            return capturingMoves.random()
        }

        // 3. Safe moves: edges that do NOT give any adjacent box a 3rd side
        val safeMoves = available.filter { move ->
            engine.getAdjacentBoxes(move).none { (r, c) -> engine.countSidesOfBox(r, c) == 2 }
        }

        if (safeMoves.isNotEmpty()) {
            if (difficulty == AiDifficulty.MEDIUM) {
                return safeMoves.random()
            }
            // Hard AI prefers safe edges bordering 0-sided boxes to preserve flexibility
            val scoredSafe = safeMoves.map { move ->
                val maxSides = engine.getAdjacentBoxes(move)
                    .maxOfOrNull { (r, c) -> engine.countSidesOfBox(r, c) } ?: 0
                move to maxSides
            }
            val minSideCount = scoredSafe.minOf { it.second }
            return scoredSafe.filter { it.second == minSideCount }.random().first
        }

        // 4. Forced sacrifice: pick the edge that gives away the smallest chain
        val sacrificePool = if (difficulty == AiDifficulty.MEDIUM) {
            available.shuffled().take(12)
        } else {
            available
        }

        var bestMove = sacrificePool.first()
        var smallestChain = Int.MAX_VALUE

        for (move in sacrificePool) {
            val chainGiven = simulateChainGivenAway(engine, move)
            if (chainGiven < smallestChain) {
                smallestChain = chainGiven
                bestMove = move
            }
        }
        return bestMove
    }

    /**
     * Simulates making [move] and counts how many boxes the opponent can immediately capture
     * in a greedy chain response.
     */
    private fun simulateChainGivenAway(engine: FoggyBoxesEngine, move: EdgeMove): Int {
        val sim = engine.cloneForSimulation()
        sim.applyMove(move)
        var capturedByOpponent = 0

        while (true) {
            val nextCapture = sim.getAvailableMoves().firstOrNull { candidate ->
                sim.getAdjacentBoxes(candidate).any { (r, c) -> sim.countSidesOfBox(r, c) == 3 }
            } ?: break
            val res = sim.applyMove(nextCapture)
            capturedByOpponent += res.claimedBoxes.size
        }
        return capturedByOpponent
    }
}

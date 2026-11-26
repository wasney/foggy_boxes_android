package com.wasney.foggyboxes.game

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.min
import kotlin.random.Random

class FoggyBoardView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var engine: FoggyBoxesEngine = FoggyBoxesEngine()
        set(value) {
            field = value
            boxRevealAlpha = Array(value.boxRows) { FloatArray(value.boxCols) }
            previewEdge = null
            invalidate()
        }

    var inputEnabled: Boolean = true
    var p1Badge: String = "P1"
    var p2Badge: String = "AI"
    var onEdgeSelected: ((EdgeMove) -> Unit)? = null

    private var boardLeft = 0f
    private var boardTop = 0f
    private var cellSize = 0f
    private val frameRect = RectF()
    private val tempRect = RectF()

    private var previewEdge: EdgeMove? = null
    private var dragStartDot: Pair<Int, Int>? = null
    private var boxRevealAlpha: Array<FloatArray> = Array(6) { FloatArray(6) }

    private data class Droplet(
        var xFrac: Float,
        var yFrac: Float,
        var radiusDp: Float,
        var speed: Float,
        var alpha: Int
    )

    private val droplets = List(22) {
        Droplet(
            xFrac = Random.nextFloat(),
            yFrac = Random.nextFloat(),
            radiusDp = Random.nextFloat() * 2.6f + 1.2f,
            speed = Random.nextFloat() * 0.00055f + 0.00018f,
            alpha = Random.nextInt(32, 85)
        )
    }

    private val density = resources.displayMetrics.density

    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frameBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
        color = Color.parseColor("#3B587A")
    }
    private val fogBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(56, 186, 218, 245)
    }
    private val guideEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.2f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(65, 168, 205, 236)
    }
    private val previewEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6.5f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(180, 224, 242, 254)
    }
    private val p1EdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6.5f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#38BDF8")
    }
    private val p2EdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 6.5f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#FB923C")
    }
    private val lastMoveGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 12f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.argb(95, 255, 255, 255)
    }
    private val p1BoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#38BDF8")
    }
    private val p2BoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#FB923C")
    }
    private val bonusBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.4f * density
        color = Color.parseColor("#FACC15")
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.parseColor("#E8F4FF")
    }
    private val dotHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(60, 125, 211, 252)
    }
    private val dropletPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.WHITE
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0B131E")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val bonusTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#FEF08A")
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val animTick = object : Runnable {
        override fun run() {
            for (d in droplets) {
                d.yFrac += d.speed
                if (d.yFrac > 1.03f) {
                    d.yFrac = -0.03f
                    d.xFrac = Random.nextFloat()
                }
            }
            for (r in 0 until engine.boxRows) {
                for (c in 0 until engine.boxCols) {
                    if (engine.boxOwners[r][c] != 0 && boxRevealAlpha[r][c] < 1f) {
                        boxRevealAlpha[r][c] = (boxRevealAlpha[r][c] + 0.14f).coerceAtMost(1f)
                    } else if (engine.boxOwners[r][c] == 0) {
                        boxRevealAlpha[r][c] = 0f
                    }
                }
            }
            invalidate()
            postDelayed(this, 45L)
        }
    }

    fun setPlayerStyle(p1Color: Int, p2Color: Int, dashedP2: Boolean) {
        p1EdgePaint.color = p1Color
        p1BoxPaint.color = p1Color
        p2EdgePaint.color = p2Color
        p2BoxPaint.color = p2Color
        p2EdgePaint.pathEffect = if (dashedP2) {
            DashPathEffect(floatArrayOf(9f * density, 7f * density), 0f)
        } else {
            null
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(animTick)
        post(animTick)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(animTick)
        super.onDetachedFromWindow()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeGeometry(w, h)
        framePaint.shader = LinearGradient(
            frameRect.left,
            frameRect.top,
            frameRect.right,
            frameRect.bottom,
            intArrayOf(
                Color.parseColor("#243A54"),
                Color.parseColor("#1A2D44"),
                Color.parseColor("#2A4461")
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun computeGeometry(w: Int, h: Int) {
        val outerPad = 8f * density
        val innerPad = 24f * density
        val maxSide = min(w - outerPad * 2f, h - outerPad * 2f).coerceAtLeast(100f)
        val frameLeft = (w - maxSide) / 2f
        val frameTop = (h - maxSide) / 2f
        frameRect.set(frameLeft, frameTop, frameLeft + maxSide, frameTop + maxSide)

        val gridSpan = (maxSide - innerPad * 2f).coerceAtLeast(40f)
        val maxDim = maxOf(engine.boxRows, engine.boxCols)
        cellSize = gridSpan / maxDim
        boardLeft = frameLeft + (maxSide - cellSize * engine.boxCols) / 2f
        boardTop = frameTop + (maxSide - cellSize * engine.boxRows) / 2f
    }

    fun refreshBoard() {
        if (width > 0 && height > 0) {
            computeGeometry(width, height)
        }
        if (boxRevealAlpha.size != engine.boxRows || (engine.boxRows > 0 && boxRevealAlpha[0].size != engine.boxCols)) {
            boxRevealAlpha = Array(engine.boxRows) { FloatArray(engine.boxCols) }
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width == 0 || height == 0) return
        if (cellSize <= 0f) computeGeometry(width, height)

        val cornerRadius = 22f * density
        canvas.drawRoundRect(frameRect, cornerRadius, cornerRadius, framePaint)

        for (d in droplets) {
            dropletPaint.alpha = d.alpha
            val dx = frameRect.left + d.xFrac * frameRect.width()
            val dy = frameRect.top + d.yFrac * frameRect.height()
            canvas.drawCircle(dx, dy, d.radiusDp * density, dropletPaint)
        }

        val boxInset = cellSize * 0.10f
        val boxCorner = cellSize * 0.14f
        badgeTextPaint.textSize = (cellSize * 0.30f).coerceIn(11f * density, 24f * density)
        bonusTextPaint.textSize = (cellSize * 0.20f).coerceIn(9f * density, 15f * density)

        for (r in 0 until engine.boxRows) {
            for (c in 0 until engine.boxCols) {
                val left = boardLeft + c * cellSize + boxInset
                val top = boardTop + r * cellSize + boxInset
                val right = boardLeft + (c + 1) * cellSize - boxInset
                val bottom = boardTop + (r + 1) * cellSize - boxInset
                tempRect.set(left, top, right, bottom)

                val owner = engine.boxOwners[r][c]
                if (owner == 0) {
                    canvas.drawRoundRect(tempRect, boxCorner, boxCorner, fogBoxPaint)
                } else {
                    val reveal = boxRevealAlpha[r][c].coerceIn(0.15f, 1f)
                    val paint = if (owner == 1) p1BoxPaint else p2BoxPaint
                    paint.alpha = (reveal * 215).toInt()
                    canvas.drawRoundRect(tempRect, boxCorner, boxCorner, paint)

                    val isBonus = engine.bonusBoxes[r][c]
                    if (isBonus) {
                        canvas.drawRoundRect(tempRect, boxCorner, boxCorner, bonusBorderPaint)
                    }

                    val cx = tempRect.centerX()
                    val cy = tempRect.centerY()
                    val label = if (owner == 1) p1Badge else p2Badge
                    badgeTextPaint.color = contrastingTextColor(paint.color)
                    if (isBonus) {
                        canvas.drawText(label, cx, cy - cellSize * 0.02f, badgeTextPaint)
                        bonusTextPaint.color = if (isLightColor(paint.color)) Color.parseColor("#78350F") else Color.parseColor("#FEF08A")
                        canvas.drawText("★2x", cx, cy + cellSize * 0.24f, bonusTextPaint)
                    } else {
                        val baseline = cy - (badgeTextPaint.descent() + badgeTextPaint.ascent()) / 2f
                        canvas.drawText(label, cx, baseline, badgeTextPaint)
                    }
                }
            }
        }

        for (r in 0..engine.boxRows) {
            val y = boardTop + r * cellSize
            for (c in 0 until engine.boxCols) {
                val x1 = boardLeft + c * cellSize
                val x2 = boardLeft + (c + 1) * cellSize
                val owner = engine.horizontalEdges[r][c]
                val move = EdgeMove(EdgeOrientation.HORIZONTAL, r, c)
                drawEdge(canvas, x1, y, x2, y, owner, move)
            }
        }

        for (r in 0 until engine.boxRows) {
            val y1 = boardTop + r * cellSize
            val y2 = boardTop + (r + 1) * cellSize
            for (c in 0..engine.boxCols) {
                val x = boardLeft + c * cellSize
                val owner = engine.verticalEdges[r][c]
                val move = EdgeMove(EdgeOrientation.VERTICAL, r, c)
                drawEdge(canvas, x, y1, x, y2, owner, move)
            }
        }

        val dotRadius = (cellSize * 0.085f).coerceIn(3.5f * density, 7f * density)
        val haloRadius = dotRadius * 1.75f
        for (r in 0..engine.boxRows) {
            val y = boardTop + r * cellSize
            for (c in 0..engine.boxCols) {
                val x = boardLeft + c * cellSize
                canvas.drawCircle(x, y, haloRadius, dotHaloPaint)
                canvas.drawCircle(x, y, dotRadius, dotPaint)
            }
        }

        canvas.drawRoundRect(frameRect, cornerRadius, cornerRadius, frameBorderPaint)
    }

    private fun isLightColor(color: Int): Boolean {
        val luminance = (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255.0
        return luminance > 0.62
    }

    private fun contrastingTextColor(bgColor: Int): Int {
        return if (isLightColor(bgColor)) Color.parseColor("#0B131E") else Color.parseColor("#FFFFFF")
    }

    private fun drawEdge(
        canvas: Canvas,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        owner: Int,
        move: EdgeMove
    ) {
        if (owner == 0) {
            if (previewEdge == move) {
                canvas.drawLine(x1, y1, x2, y2, previewEdgePaint)
            } else {
                canvas.drawLine(x1, y1, x2, y2, guideEdgePaint)
            }
        } else {
            if (engine.lastMove == move) {
                canvas.drawLine(x1, y1, x2, y2, lastMoveGlowPaint)
            }
            val paint = if (owner == 1) p1EdgePaint else p2EdgePaint
            canvas.drawLine(x1, y1, x2, y2, paint)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!inputEnabled || engine.isGameOver()) return false

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStartDot = findNearestDot(event.x, event.y)
                previewEdge = findNearestAvailableEdge(event.x, event.y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val draggedEdge = resolveDraggedEdge(event.x, event.y)
                previewEdge = draggedEdge ?: findNearestAvailableEdge(event.x, event.y)
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP -> {
                val chosen = resolveDraggedEdge(event.x, event.y)
                    ?: previewEdge
                    ?: findNearestAvailableEdge(event.x, event.y)
                previewEdge = null
                dragStartDot = null
                invalidate()
                if (chosen != null && !engine.isEdgeClaimed(chosen)) {
                    performClick()
                    onEdgeSelected?.invoke(chosen)
                }
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                previewEdge = null
                dragStartDot = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private fun findNearestDot(x: Float, y: Float): Pair<Int, Int>? {
        val threshold = cellSize * 0.38f
        var bestDot: Pair<Int, Int>? = null
        var bestDist = threshold
        for (r in 0..engine.boxRows) {
            val dy = boardTop + r * cellSize
            for (c in 0..engine.boxCols) {
                val dx = boardLeft + c * cellSize
                val dist = hypot(x - dx, y - dy)
                if (dist < bestDist) {
                    bestDist = dist
                    bestDot = r to c
                }
            }
        }
        return bestDot
    }

    private fun resolveDraggedEdge(x: Float, y: Float): EdgeMove? {
        val start = dragStartDot ?: return null
        val end = findNearestDot(x, y) ?: return null
        if (start == end) return null
        val dr = end.first - start.first
        val dc = end.second - start.second
        val candidate = when {
            dr == 0 && abs(dc) == 1 -> EdgeMove(
                EdgeOrientation.HORIZONTAL,
                start.first,
                min(start.second, end.second)
            )
            dc == 0 && abs(dr) == 1 -> EdgeMove(
                EdgeOrientation.VERTICAL,
                min(start.first, end.first),
                start.second
            )
            else -> null
        }
        return candidate?.takeUnless { engine.isEdgeClaimed(it) }
    }

    private fun findNearestAvailableEdge(x: Float, y: Float): EdgeMove? {
        val maxDist = cellSize * 0.42f
        var bestMove: EdgeMove? = null
        var bestDist = maxDist

        for (r in 0..engine.boxRows) {
            val ey = boardTop + r * cellSize
            for (c in 0 until engine.boxCols) {
                if (engine.horizontalEdges[r][c] != 0) continue
                val x1 = boardLeft + c * cellSize
                val x2 = boardLeft + (c + 1) * cellSize
                val dist = distanceToSegment(x, y, x1, ey, x2, ey)
                if (dist < bestDist) {
                    bestDist = dist
                    bestMove = EdgeMove(EdgeOrientation.HORIZONTAL, r, c)
                }
            }
        }

        for (r in 0 until engine.boxRows) {
            val y1 = boardTop + r * cellSize
            val y2 = boardTop + (r + 1) * cellSize
            for (c in 0..engine.boxCols) {
                if (engine.verticalEdges[r][c] != 0) continue
                val ex = boardLeft + c * cellSize
                val dist = distanceToSegment(x, y, ex, y1, ex, y2)
                if (dist < bestDist) {
                    bestDist = dist
                    bestMove = EdgeMove(EdgeOrientation.VERTICAL, r, c)
                }
            }
        }

        return bestMove
    }

    private fun distanceToSegment(
        px: Float,
        py: Float,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float
    ): Float {
        val dx = x2 - x1
        val dy = y2 - y1
        val lenSq = dx * dx + dy * dy
        if (lenSq == 0f) return hypot(px - x1, py - y1)
        val t = (((px - x1) * dx + (py - y1) * dy) / lenSq).coerceIn(0f, 1f)
        val projX = x1 + t * dx
        val projY = y1 + t * dy
        return hypot(px - projX, py - projY)
    }
}

package com.billiard.assist.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import com.billiard.assist.data.FrameAnalysis
import com.billiard.assist.data.SettingsStore
import com.billiard.assist.engine.Ball
import com.billiard.assist.engine.ShotSolution
import com.billiard.assist.engine.TableBounds
import com.billiard.assist.engine.TrajectoryEngine
import com.billiard.assist.engine.Vec2
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

class OverlayView(
    context: Context,
    private val settings: SettingsStore,
    private val onModeChanged: ((editMode: Boolean, stepLabel: String) -> Unit)? = null
) : View(context) {

    private val trajectoryEngine = TrajectoryEngine()

    private var autoMode = true
    private var editMode = false
    /** 0 = выбираем биток, 1 = выбираем цель */
    private var tapStep = 0

    private var tableBounds: TableBounds? = null
    private var cuePos = Vec2(0f, 0f)
    private var targetPos = Vec2(0f, 0f)
    private var cueSnapped = false
    private var targetSnapped = false

    // Актуальный список всех найденных автопоиском шаров (для магнитной привязки)
    private var autoCueBall: Ball? = null
    private var autoTargetBalls: List<Ball> = emptyList()
    private var statusText: String = "Автопоиск..."
    private var fps: Int = 0

    private var ballRadius = 24f
    private var bestShot: ShotSolution? = null
    private var recommendedPowerPercent = 0

    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private val fineMoveSensitivity = 0.45f

    private enum class DragTarget {
        NONE, TOP_LEFT, BOTTOM_RIGHT, TOUCHPAD
    }

    private var dragTarget = DragTarget.NONE

    private val tablePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(160, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(16f, 12f), 0f)
    }

    private val primaryOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 0, 0, 0)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val primaryLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val bounceLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        pathEffect = DashPathEffect(floatArrayOf(20f, 14f), 0f)
    }

    private val ghostBallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val cueBallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val targetHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.YELLOW
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val snapRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E5FF")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
    }

    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val hudBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(215, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 30f
        isFakeBoldText = true
    }

    private val powerBarBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 45, 45, 45)
        style = Paint.Style.FILL
    }

    private val powerBarFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    /**
     * Всегда обновляем координаты найденных шаров, чтобы в ручном режиме
     * работала магнитная привязка к ближайшему кругу.
     */
    fun updateFromAnalysis(analysis: FrameAnalysis) {
        val b = analysis.tableBounds ?: tableBounds
        if (b != null && !editMode) {
            tableBounds = b
        }
        autoCueBall = analysis.cueBall
        autoTargetBalls = analysis.targetBalls
        statusText = analysis.statusText
        fps = analysis.fps

        if (autoMode && !editMode && tableBounds != null) {
            bestShot = analysis.bestShot
            recommendedPowerPercent = computePowerPercent(bestShot, tableBounds!!, analysis.cueBall?.position)
        }
        postInvalidate()
    }

    fun onControlButtonClicked() {
        if (!editMode) {
            autoMode = false
            editMode = true
            tapStep = 0
            cueSnapped = false
            targetSnapped = false
            // Если автопоиск уже нашёл биток — сразу стартуем с него
            autoCueBall?.let {
                cuePos = it.position
                cueSnapped = true
            }
        } else if (tapStep == 0) {
            tapStep = 1
        } else {
            editMode = false
            tapStep = 0
            tableBounds?.let { settings.saveTableBounds(it) }
        }
        dragTarget = DragTarget.NONE
        recalculateManualShot()
        notifyMode()
        invalidate()
    }

    fun enableAutoMode() {
        autoMode = true
        editMode = false
        tapStep = 0
        dragTarget = DragTarget.NONE
        notifyMode()
        invalidate()
    }

    private fun notifyMode() {
        val label = when {
            editMode && tapStep == 0 -> "ДАЛЕЕ: ЦЕЛЬ"
            editMode -> "ГОТОВО"
            autoMode -> "РУЧНОЙ"
            else -> "ЗАДАТЬ УДАР"
        }
        onModeChanged?.invoke(editMode, label)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return

        val saved = settings.loadTableBounds()
        if (saved != null) {
            tableBounds = saved
            ballRadius = saved.ballRadius
        } else {
            val marginX = w * 0.14f
            val marginY = h * 0.18f
            ballRadius = (minOf(w, h) * 0.025f).coerceAtLeast(18f)
            tableBounds = TableBounds(
                left = marginX,
                top = marginY,
                right = w - marginX,
                bottom = h - marginY,
                ballRadius = ballRadius
            )
        }

        val b = tableBounds!!
        cuePos = Vec2(b.left + b.width * 0.35f, b.top + b.height * 0.5f)
        targetPos = Vec2(b.left + b.width * 0.65f, b.top + b.height * 0.5f)
        if (!autoMode) recalculateManualShot()
    }

    private fun recalculateManualShot() {
        val b = tableBounds ?: return
        val cue = Ball(id = 0, position = cuePos, radius = b.ballRadius)
        val target = Ball(id = 1, position = targetPos, radius = b.ballRadius)
        val shot = trajectoryEngine.findBestShot(
            cueBall = cue,
            targetBalls = listOf(target),
            table = b
        )
        bestShot = shot
        recommendedPowerPercent = computePowerPercent(shot, b, cuePos)
    }

    private fun findNearestDetectedBall(point: Vec2, maxRadius: Float): Vec2? {
        var bestPos: Vec2? = null
        var bestDist = maxRadius

        autoCueBall?.let { ball ->
            val d = point.distanceTo(ball.position)
            if (d < bestDist) {
                bestDist = d
                bestPos = ball.position
            }
        }
        for (ball in autoTargetBalls) {
            val d = point.distanceTo(ball.position)
            if (d < bestDist) {
                bestDist = d
                bestPos = ball.position
            }
        }
        return bestPos
    }

    private fun computePowerPercent(shot: ShotSolution?, b: TableBounds, cueOrigin: Vec2?): Int {
        if (shot == null || cueOrigin == null) return 0
        val tableDiag = max(1f, hypot(b.width, b.height))

        val cueDist = cueOrigin.distanceTo(shot.ghostBall)
        val targetDist = shot.targetBall.position.distanceTo(shot.pocket)

        val normCue = cueDist / tableDiag
        val normTarget = targetDist / tableDiag

        val cutCosSafe = shot.cutCos.coerceIn(0.25f, 1.0f)
        val cutFactor = 1.0f / cutCosSafe

        val rawPower = (0.20f + normCue * 0.52f + normTarget * 0.62f * cutFactor)
        return (rawPower * 100f).roundToInt().coerceIn(18, 100)
    }

    private fun powerColor(percent: Int): Int {
        return when {
            percent <= 45 -> Color.parseColor("#39FF14")
            percent <= 72 -> Color.parseColor("#FFFF00")
            else -> Color.parseColor("#FF4444")
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!settings.overlayEnabled) return

        val b = tableBounds ?: return
        val lineWidth = settings.lineWidth
        val mainColor = settings.primaryLineColor

        primaryLinePaint.color = mainColor
        primaryLinePaint.strokeWidth = lineWidth
        primaryOutlinePaint.strokeWidth = lineWidth + 6f
        bounceLinePaint.strokeWidth = (lineWidth * 0.65f).coerceAtLeast(3f)
        ghostBallPaint.color = mainColor

        canvas.drawRect(b.left, b.top, b.right, b.bottom, tablePaint)

        bestShot?.let { shot ->
            for (seg in shot.cuePath) {
                canvas.drawLine(seg.start.x, seg.start.y, seg.end.x, seg.end.y, primaryOutlinePaint)
                canvas.drawLine(seg.start.x, seg.start.y, seg.end.x, seg.end.y, primaryLinePaint)
            }

            shot.targetPath.forEachIndexed { index, seg ->
                if (index == 0) {
                    canvas.drawLine(seg.start.x, seg.start.y, seg.end.x, seg.end.y, primaryOutlinePaint)
                    canvas.drawLine(seg.start.x, seg.start.y, seg.end.x, seg.end.y, primaryLinePaint)
                } else {
                    canvas.drawLine(seg.start.x, seg.start.y, seg.end.x, seg.end.y, bounceLinePaint)
                }
            }

            canvas.drawCircle(shot.ghostBall.x, shot.ghostBall.y, shot.targetBall.radius, ghostBallPaint)
        }

        if (autoMode && !editMode) {
            autoCueBall?.let {
                canvas.drawCircle(it.position.x, it.position.y, b.ballRadius, cueBallPaint)
                drawCrosshair(canvas, it.position.x, it.position.y, b.ballRadius)
            }
            for (t in autoTargetBalls) {
                canvas.drawCircle(t.position.x, t.position.y, b.ballRadius + 2f, targetHighlightPaint)
            }
            drawStatusHud(canvas)
        } else {
            // Биток
            canvas.drawCircle(cuePos.x, cuePos.y, b.ballRadius, cueBallPaint)
            if (cueSnapped) {
                canvas.drawCircle(cuePos.x, cuePos.y, b.ballRadius + 8f, snapRingPaint)
            }
            drawCrosshair(canvas, cuePos.x, cuePos.y, b.ballRadius)

            // Цель
            canvas.drawCircle(targetPos.x, targetPos.y, b.ballRadius + 2f, targetHighlightPaint)
            if (targetSnapped) {
                canvas.drawCircle(targetPos.x, targetPos.y, b.ballRadius + 10f, snapRingPaint)
            }
            drawCrosshair(canvas, targetPos.x, targetPos.y, b.ballRadius)
        }

        if (bestShot != null && recommendedPowerPercent > 0) {
            drawPowerHud(canvas, recommendedPowerPercent)
        }

        if (editMode) {
            drawHandle(canvas, b.left, b.top, Color.CYAN)
            drawHandle(canvas, b.right, b.bottom, Color.CYAN)

            val snapState = if (tapStep == 0) cueSnapped else targetSnapped
            val hint = when {
                tapStep == 0 && snapState -> "1/2: БИТОК ПРИМАГНИЧЕН! Нажми ДАЛЕЕ"
                tapStep == 0 -> "1/2: Тапни РЯДОМ с БИТКОМ (сам притянет)"
                snapState -> "2/2: ЦЕЛЬ ПРИМАГНИЧЕНА! Нажми ГОТОВО"
                else -> "2/2: Тапни РЯДОМ с ЦЕЛЬЮ (сам притянет)"
            }
            val tw = hudTextPaint.measureText(hint)
            val left = (width - tw) * 0.5f - 24f
            val top = 96f
            canvas.drawRoundRect(left, top, left + tw + 48f, top + 54f, 16f, 16f, hudBgPaint)
            canvas.drawText(hint, left + 24f, top + 37f, hudTextPaint)
        }
    }

    private fun drawStatusHud(canvas: Canvas) {
        val text = "$statusText | FPS: $fps"
        val tw = hudTextPaint.measureText(text)
        val left = 24f
        val top = 90f
        canvas.drawRoundRect(left, top, left + tw + 36f, top + 46f, 12f, 12f, hudBgPaint)
        canvas.drawText(text, left + 18f, top + 33f, hudTextPaint)
    }

    private fun drawCrosshair(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val len = radius * 0.55f
        canvas.drawLine(cx - len, cy, cx + len, cy, crosshairPaint)
        canvas.drawLine(cx, cy - len, cx, cy + len, crosshairPaint)
    }

    private fun drawPowerHud(canvas: Canvas, percent: Int) {
        val barColor = powerColor(percent)
        val label = "СИЛА: $percent%"
        val textW = hudTextPaint.measureText(label)

        val left = 24f
        val top = 24f
        val barW = 180f
        val right = left + textW + barW + 64f
        val bottom = top + 56f

        canvas.drawRoundRect(left, top, right, bottom, 16f, 16f, hudBgPaint)
        hudTextPaint.color = barColor
        canvas.drawText(label, left + 20f, top + 39f, hudTextPaint)
        hudTextPaint.color = Color.WHITE

        val barLeft = left + textW + 40f
        val barTop = top + 17f
        val barBottom = bottom - 17f
        canvas.drawRoundRect(barLeft, barTop, barLeft + barW, barBottom, 10f, 10f, powerBarBgPaint)

        val fillW = barW * (percent / 100f).coerceIn(0f, 1f)
        powerBarFillPaint.color = barColor
        canvas.drawRoundRect(barLeft, barTop, barLeft + fillW, barBottom, 10f, 10f, powerBarFillPaint)
    }

    private fun drawHandle(canvas: Canvas, x: Float, y: Float, color: Int) {
        handleFillPaint.color = color
        canvas.drawCircle(x, y, 26f, handleStrokePaint)
        canvas.drawCircle(x, y, 22f, handleFillPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!editMode) return false
        val b = tableBounds ?: return false
        val x = event.x
        val y = event.y
        val cornerHitRadius = 75f
        val snapRadius = b.ballRadius * 4.5f // Радиус магнитной привязки

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = x
                lastTouchY = y
                dragTarget = when {
                    near(x, y, b.left, b.top, cornerHitRadius) -> DragTarget.TOP_LEFT
                    near(x, y, b.right, b.bottom, cornerHitRadius) -> DragTarget.BOTTOM_RIGHT
                    else -> DragTarget.TOUCHPAD
                }

                // Сразу при первом тапе пытаемся примагнититься к ближайшему найденному шару
                if (dragTarget == DragTarget.TOUCHPAD) {
                    val touchPoint = Vec2(x, y)
                    val snapped = findNearestDetectedBall(touchPoint, snapRadius)
                    val clamped = Vec2(
                        x.coerceIn(b.left + b.ballRadius, b.right - b.ballRadius),
                        y.coerceIn(b.top + b.ballRadius, b.bottom - b.ballRadius)
                    )
                    if (tapStep == 0) {
                        cuePos = snapped ?: clamped
                        cueSnapped = snapped != null
                    } else {
                        targetPos = snapped ?: clamped
                        targetSnapped = snapped != null
                    }
                    recalculateManualShot()
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = x - lastTouchX
                val dy = y - lastTouchY
                lastTouchX = x
                lastTouchY = y

                when (dragTarget) {
                    DragTarget.TOP_LEFT -> {
                        val newLeft = x.coerceIn(0f, b.right - 200f)
                        val newTop = y.coerceIn(0f, b.bottom - 200f)
                        tableBounds = b.copy(left = newLeft, top = newTop)
                    }

                    DragTarget.BOTTOM_RIGHT -> {
                        val newRight = x.coerceIn(b.left + 200f, width.toFloat())
                        val newBottom = y.coerceIn(b.top + 200f, height.toFloat())
                        tableBounds = b.copy(right = newRight, bottom = newBottom)
                    }

                    DragTarget.TOUCHPAD -> {
                        // Плавная доводка без магнита, если нужно поправить вручную
                        val moveX = dx * fineMoveSensitivity
                        val moveY = dy * fineMoveSensitivity
                        if (tapStep == 0) {
                            cuePos = Vec2(
                                (cuePos.x + moveX).coerceIn(b.left + b.ballRadius, b.right - b.ballRadius),
                                (cuePos.y + moveY).coerceIn(b.top + b.ballRadius, b.bottom - b.ballRadius)
                            )
                            cueSnapped = false
                        } else {
                            targetPos = Vec2(
                                (targetPos.x + moveX).coerceIn(b.left + b.ballRadius, b.right - b.ballRadius),
                                (targetPos.y + moveY).coerceIn(b.top + b.ballRadius, b.bottom - b.ballRadius)
                            )
                            targetSnapped = false
                        }
                    }

                    DragTarget.NONE -> return false
                }
                recalculateManualShot()
                invalidate()
                return true
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragTarget == DragTarget.TOP_LEFT || dragTarget == DragTarget.BOTTOM_RIGHT) {
                    tableBounds?.let { settings.saveTableBounds(it) }
                }
                dragTarget = DragTarget.NONE
                return true
            }
        }
        return false
    }

    private fun near(x1: Float, y1: Float, x2: Float, y2: Float, radius: Float): Boolean {
        return abs(x1 - x2) <= radius && abs(y1 - y2) <= radius
    }
}

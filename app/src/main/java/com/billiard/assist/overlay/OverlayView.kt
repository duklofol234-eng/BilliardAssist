package com.billiard.assist.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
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

    private var editMode = false
    /** 0 = ждём тап по битку, 1 = ждём тап по цели */
    private var tapStep = 0

    private var tableBounds: TableBounds? = null
    private var cuePos = Vec2(0f, 0f)
    private var targetPos = Vec2(0f, 0f)
    private var ballRadius = 24f
    private var bestShot: ShotSolution? = null
    private var recommendedPowerPercent = 0

    private enum class DragTarget {
        NONE, TOP_LEFT, BOTTOM_RIGHT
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
        strokeWidth = 5f
    }

    private val cueBallPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val targetHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.YELLOW
        style = Paint.Style.STROKE
        strokeWidth = 5f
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
        color = Color.argb(205, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 34f
        isFakeBoldText = true
    }

    private val powerBarBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(220, 45, 45, 45)
        style = Paint.Style.FILL
    }

    private val powerBarFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    fun setEditMode(enabled: Boolean) {
        editMode = enabled
        tapStep = 0
        dragTarget = DragTarget.NONE
        if (!enabled) {
            tableBounds?.let { settings.saveTableBounds(it) }
        }
        notifyMode()
        invalidate()
    }

    fun isEditMode(): Boolean = editMode

    private fun notifyMode() {
        val label = when {
            !editMode -> "ЗАДАТЬ УДАР"
            tapStep == 0 -> "ТАП: БИТОК"
            else -> "ТАП: ЦЕЛЬ"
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
        recalculateShot()
    }

    private fun recalculateShot() {
        val b = tableBounds ?: return
        val cue = Ball(id = 0, position = cuePos, radius = b.ballRadius)
        val target = Ball(id = 1, position = targetPos, radius = b.ballRadius)
        val shot = trajectoryEngine.findBestShot(
            cueBall = cue,
            targetBalls = listOf(target),
            table = b
        )
        bestShot = shot
        recommendedPowerPercent = computePowerPercent(shot, b)
    }

    /**
     * Расчёт рекомендуемой силы удара в процентах (18% .. 100%).
     * Учитывает дистанцию битка до точки удара, дистанцию прицельного шара до лузы
     * и потерю энергии на угле среза.
     */
    private fun computePowerPercent(shot: ShotSolution?, b: TableBounds): Int {
        if (shot == null) return 0
        val tableDiag = max(1f, hypot(b.width, b.height))

        val cueDist = cuePos.distanceTo(shot.ghostBall)
        val targetDist = shot.targetBall.position.distanceTo(shot.pocket)

        val normCue = cueDist / tableDiag
        val normTarget = targetDist / tableDiag

        // При сильном срезе (маленький cutCos) нужно чуть сильнее толкнуть биток
        val cutCosSafe = shot.cutCos.coerceIn(0.25f, 1.0f)
        val cutFactor = 1.0f / cutCosSafe

        val rawPower = (0.20f + normCue * 0.52f + normTarget * 0.62f * cutFactor)
        return (rawPower * 100f).roundToInt().coerceIn(18, 100)
    }

    private fun powerColor(percent: Int): Int {
        return when {
            percent <= 45 -> Color.parseColor("#39FF14") // Зелёный — мягко
            percent <= 72 -> Color.parseColor("#FFFF00") // Жёлтый — средне
            else -> Color.parseColor("#FF4444")          // Красный — сильно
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

        canvas.drawCircle(cuePos.x, cuePos.y, b.ballRadius, cueBallPaint)
        canvas.drawCircle(targetPos.x, targetPos.y, b.ballRadius + 4f, targetHighlightPaint)

        // Плашка с силой удара и полосой (всегда видна, когда удар найден)
        if (bestShot != null && recommendedPowerPercent > 0) {
            drawPowerHud(canvas, recommendedPowerPercent)
        }

        if (editMode) {
            // Углы стола для разовой калибровки
            drawHandle(canvas, b.left, b.top, Color.CYAN)
            drawHandle(canvas, b.right, b.bottom, Color.CYAN)

            val hint = if (tapStep == 0) {
                "1/2: Тапни по БИТКУ (белый)"
            } else {
                "2/2: Тапни по ЦЕЛИ (жёлтый)"
            }
            val tw = hudTextPaint.measureText(hint)
            val left = (width - tw) * 0.5f - 24f
            val top = 96f
            canvas.drawRoundRect(left, top, left + tw + 48f, top + 56f, 16f, 16f, hudBgPaint)
            canvas.drawText(hint, left + 24f, top + 40f, hudTextPaint)
        }
    }

    private fun drawPowerHud(canvas: Canvas, percent: Int) {
        val barColor = powerColor(percent)
        val label = "СИЛА: $percent%"
        val textW = hudTextPaint.measureText(label)

        val left = 24f
        val top = 24f
        val barW = 190f
        val right = left + textW + barW + 64f
        val bottom = top + 58f

        canvas.drawRoundRect(left, top, right, bottom, 16f, 16f, hudBgPaint)
        hudTextPaint.color = barColor
        canvas.drawText(label, left + 20f, top + 41f, hudTextPaint)
        hudTextPaint.color = Color.WHITE

        val barLeft = left + textW + 40f
        val barTop = top + 18f
        val barBottom = bottom - 18f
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

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Если тапнули по голубому углу стола — двигаем угол
                if (near(x, y, b.left, b.top, cornerHitRadius)) {
                    dragTarget = DragTarget.TOP_LEFT
                    return true
                }
                if (near(x, y, b.right, b.bottom, cornerHitRadius)) {
                    dragTarget = DragTarget.BOTTOM_RIGHT
                    return true
                }

                // Быстрая постановка в 2 тапа: сначала биток, потом цель
                val clamped = Vec2(
                    x.coerceIn(b.left + b.ballRadius, b.right - b.ballRadius),
                    y.coerceIn(b.top + b.ballRadius, b.bottom - b.ballRadius)
                )

                if (tapStep == 0) {
                    cuePos = clamped
                    tapStep = 1
                    recalculateShot()
                    notifyMode()
                    invalidate()
                } else {
                    targetPos = clamped
                    tapStep = 0
                    editMode = false
                    recalculateShot()
                    settings.saveTableBounds(b)
                    notifyMode()
                    invalidate()
                }
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                when (dragTarget) {
                    DragTarget.TOP_LEFT -> {
                        val newLeft = x.coerceIn(0f, b.right - 200f)
                        val newTop = y.coerceIn(0f, b.bottom - 200f)
                        tableBounds = b.copy(left = newLeft, top = newTop)
                        recalculateShot()
                        invalidate()
                        return true
                    }

                    DragTarget.BOTTOM_RIGHT -> {
                        val newRight = x.coerceIn(b.left + 200f, width.toFloat())
                        val newBottom = y.coerceIn(b.top + 200f, height.toFloat())
                        tableBounds = b.copy(right = newRight, bottom = newBottom)
                        recalculateShot()
                        invalidate()
                        return true
                    }

                    DragTarget.NONE -> return false
                }
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragTarget != DragTarget.NONE) {
                    tableBounds?.let { settings.saveTableBounds(it) }
                    dragTarget = DragTarget.NONE
                    return true
                }
            }
        }
        return false
    }

    private fun near(x1: Float, y1: Float, x2: Float, y2: Float, radius: Float): Boolean {
        return abs(x1 - x2) <= radius && abs(y1 - y2) <= radius
    }
}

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

class OverlayView(
    context: Context,
    private val settings: SettingsStore
) : View(context) {

    private val trajectoryEngine = TrajectoryEngine()

    private var editMode = false
    private var tableBounds: TableBounds? = null
    private var cuePos = Vec2(0f, 0f)
    private var targetPos = Vec2(0f, 0f)
    private var ballRadius = 24f
    private var bestShot: ShotSolution? = null

    private enum class DragTarget {
        NONE, CUE, TARGET, TOP_LEFT, BOTTOM_RIGHT
    }

    private var dragTarget = DragTarget.NONE

    private val tablePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(180, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 4f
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

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 30f
        isFakeBoldText = true
    }

    private val hintBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(190, 0, 0, 0)
        style = Paint.Style.FILL
    }

    fun setEditMode(enabled: Boolean) {
        editMode = enabled
        dragTarget = DragTarget.NONE
        if (!enabled) {
            tableBounds?.let { settings.saveTableBounds(it) }
        }
        invalidate()
    }

    fun isEditMode(): Boolean = editMode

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
        bestShot = trajectoryEngine.findBestShot(
            cueBall = cue,
            targetBalls = listOf(target),
            table = b
        )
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

        // Рамка стола
        canvas.drawRect(b.left, b.top, b.right, b.bottom, tablePaint)

        // Линии лучшего удара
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

        // Маркер битка и цели
        canvas.drawCircle(cuePos.x, cuePos.y, b.ballRadius, cueBallPaint)
        canvas.drawCircle(targetPos.x, targetPos.y, b.ballRadius + 4f, targetHighlightPaint)

        // В режиме настройки рисуем крупные ручки для перетаскивания пальцем
        if (editMode) {
            drawHandle(canvas, b.left, b.top, Color.CYAN)
            drawHandle(canvas, b.right, b.bottom, Color.CYAN)
            drawHandle(canvas, cuePos.x, cuePos.y, Color.WHITE)
            drawHandle(canvas, targetPos.x, targetPos.y, Color.YELLOW)

            val msg = "Двигай углы стола (голубые), биток (белый) и цель (жёлтый)"
            val tw = labelPaint.measureText(msg)
            val left = (width - tw) * 0.5f - 24f
            val top = 28f
            canvas.drawRoundRect(left, top, left + tw + 48f, top + 56f, 16f, 16f, hintBgPaint)
            canvas.drawText(msg, left + 24f, top + 38f, labelPaint)
        }
    }

    private fun drawHandle(canvas: Canvas, x: Float, y: Float, color: Int) {
        handleFillPaint.color = color
        canvas.drawCircle(x, y, 28f, handleStrokePaint)
        canvas.drawCircle(x, y, 24f, handleFillPaint)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!editMode) return false
        val b = tableBounds ?: return false
        val x = event.x
        val y = event.y
        val hitRadius = 85f

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragTarget = when {
                    near(x, y, cuePos.x, cuePos.y, hitRadius) -> DragTarget.CUE
                    near(x, y, targetPos.x, targetPos.y, hitRadius) -> DragTarget.TARGET
                    near(x, y, b.left, b.top, hitRadius) -> DragTarget.TOP_LEFT
                    near(x, y, b.right, b.bottom, hitRadius) -> DragTarget.BOTTOM_RIGHT
                    else -> DragTarget.NONE
                }
                return dragTarget != DragTarget.NONE
            }

            MotionEvent.ACTION_MOVE -> {
                when (dragTarget) {
                    DragTarget.CUE -> {
                        cuePos = Vec2(
                            x.coerceIn(b.left + b.ballRadius, b.right - b.ballRadius),
                            y.coerceIn(b.top + b.ballRadius, b.bottom - b.ballRadius)
                        )
                    }

                    DragTarget.TARGET -> {
                        targetPos = Vec2(
                            x.coerceIn(b.left + b.ballRadius, b.right - b.ballRadius),
                            y.coerceIn(b.top + b.ballRadius, b.bottom - b.ballRadius)
                        )
                    }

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

                    DragTarget.NONE -> return false
                }
                recalculateShot()
                invalidate()
                return true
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

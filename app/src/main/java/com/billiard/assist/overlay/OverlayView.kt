package com.billiard.assist.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.os.SystemClock
import android.view.View
import com.billiard.assist.capture.ScreenCaptureService
import com.billiard.assist.data.FrameAnalysis
import com.billiard.assist.data.SettingsStore
import com.billiard.assist.engine.Ball
import com.billiard.assist.engine.ShotSolution
import com.billiard.assist.engine.TableBounds
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

class OverlayView(
    context: Context,
    private val settings: SettingsStore,
    private val onModeChanged: ((editMode: Boolean, stepLabel: String) -> Unit)? = null
) : View(context) {

    // Поправка отрисовки под вырез камеры Redmi 12
    private val shiftX = -75f
    private val shiftY = 0f

    private var autoMode = false
    private var tableBounds: TableBounds? = null

    @Volatile
    private var autoCueBall: Ball? = null

    @Volatile
    private var autoTargetBalls: List<Ball> = emptyList()
    private var lastCueSeenAt = 0L
    private var lastTargetsSeenAt = 0L
    private val detectionHoldMs = 1500L

    private var statusText: String = "Пауза — нажми СТАРТ АВТО"
    private var fps: Int = 0
    private var bestShot: ShotSolution? = null
    private var recommendedPowerPercent = 0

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

    private val crosshairPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.RED
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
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

    init {
        ScreenCaptureService.setAutoEnabled(false)
        notifyMode()
    }

    fun updateFromAnalysis(analysis: FrameAnalysis) {
        if (!autoMode) return

        val b = analysis.tableBounds
        if (b != null) {
            tableBounds = b
        }

        val now = SystemClock.uptimeMillis()
        val newCue = analysis.cueBall
        if (newCue != null) {
            autoCueBall = newCue
            lastCueSeenAt = now
        } else if (now - lastCueSeenAt > detectionHoldMs) {
            autoCueBall = null
        }

        val newTargets = analysis.targetBalls
        if (newTargets.isNotEmpty()) {
            autoTargetBalls = newTargets
            lastTargetsSeenAt = now
        } else if (now - lastTargetsSeenAt > detectionHoldMs) {
            autoTargetBalls = emptyList()
        }

        statusText = analysis.statusText
        fps = analysis.fps

        val tb = tableBounds
        if (tb != null) {
            bestShot = analysis.bestShot
            recommendedPowerPercent = computePowerPercent(bestShot, tb, analysis.cueBall?.position)
        }
        postInvalidate()
    }

    fun onControlButtonClicked() {
        autoMode = !autoMode
        ScreenCaptureService.setAutoEnabled(autoMode)
        if (!autoMode) {
            autoCueBall = null
            autoTargetBalls = emptyList()
            bestShot = null
            recommendedPowerPercent = 0
            statusText = "Пауза — нажми СТАРТ АВТО"
            fps = 0
        } else {
            statusText = "Ищу сукно и шары..."
        }
        notifyMode()
        invalidate()
    }

    fun enableAutoMode() {
        if (!autoMode) {
            onControlButtonClicked()
        } else {
            ScreenCaptureService.setAutoEnabled(true)
            statusText = "Пересканирую сукно..."
            invalidate()
        }
    }

    private fun notifyMode() {
        val label = if (autoMode) "СТОП АВТО" else "СТАРТ АВТО"
        onModeChanged?.invoke(false, label)
    }

    private fun computePowerPercent(shot: ShotSolution?, b: TableBounds, cueOrigin: com.billiard.assist.engine.Vec2?): Int {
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

        drawStatusHud(canvas)

        if (!autoMode) return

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
                canvas.drawLine(seg.start.x + shiftX, seg.start.y + shiftY, seg.end.x + shiftX, seg.end.y + shiftY, primaryOutlinePaint)
                canvas.drawLine(seg.start.x + shiftX, seg.start.y + shiftY, seg.end.x + shiftX, seg.end.y + shiftY, primaryLinePaint)
            }

            shot.targetPath.forEachIndexed { index, seg ->
                if (index == 0) {
                    canvas.drawLine(seg.start.x + shiftX, seg.start.y + shiftY, seg.end.x + shiftX, seg.end.y + shiftY, primaryOutlinePaint)
                    canvas.drawLine(seg.start.x + shiftX, seg.start.y + shiftY, seg.end.x + shiftX, seg.end.y + shiftY, primaryLinePaint)
                } else {
                    canvas.drawLine(seg.start.x + shiftX, seg.start.y + shiftY, seg.end.x + shiftX, seg.end.y + shiftY, bounceLinePaint)
                }
            }

            canvas.drawCircle(shot.ghostBall.x + shiftX, shot.ghostBall.y + shiftY, shot.targetBall.radius, ghostBallPaint)
        }

        val cue = autoCueBall
        if (cue != null) {
            canvas.drawCircle(cue.position.x + shiftX, cue.position.y + shiftY, b.ballRadius, cueBallPaint)
            drawCrosshair(canvas, cue.position.x + shiftX, cue.position.y + shiftY, b.ballRadius)
        }
        for (t in autoTargetBalls) {
            canvas.drawCircle(t.position.x + shiftX, t.position.y + shiftY, b.ballRadius + 2f, targetHighlightPaint)
        }

        if (bestShot != null && recommendedPowerPercent > 0) {
            drawPowerHud(canvas, recommendedPowerPercent)
        }
    }

    private fun drawStatusHud(canvas: Canvas) {
        val text = if (autoMode) "$statusText | FPS: $fps" else statusText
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
}

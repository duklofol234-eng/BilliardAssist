package com.billiard.assist.overlay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.os.SystemClock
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
    private val density = context.resources.displayMetrics.density

    private var autoMode = true
    private var editMode = false
    private var tapStep = 0

    private var tableBounds: TableBounds? = null
    private var cuePos = Vec2(0f, 0f)
    private var targetPos = Vec2(0f, 0f)

    // Смещение окна оверлея относительно полного экрана (компенсирует вырез камеры / чёрные полосы)
    private var overlayOffsetX = 0f
    private var overlayOffsetY = 0f
    private val screenLoc = IntArray(2)

    // "Сырые" позиции пальца (без магнита) — нужны, чтобы можно было оторваться от шара.
    private var cueRaw = Vec2(0f, 0f)
    private var targetRaw = Vec2(0f, 0f)
    private var cueSnapped = false
    private var targetSnapped = false

    @Volatile
    private var autoCueBall: Ball? = null

    @Volatile
    private var autoTargetBalls: List<Ball> = emptyList()
    private var lastCueSeenAt = 0L
    private var lastTargetsSeenAt = 0L
    private val detectionHoldMs = 1500L

    private var statusText: String = "Автопоиск..."
    private var fps: Int = 0

    private var ballRadius = 24f
    private var bestShot: ShotSolution? = null
    private var recommendedPowerPercent = 0

    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private val fineMoveSensitivity = 0.45f

    // Состояние визуализации магнита
    private var touching = false
    private var touchPoint = Vec2(0f, 0f)
    private var snapFlashStart = 0L
    private var snapMissUntil = 0L

    private enum class DragTarget {
        NONE, TOP_LEFT, BOTTOM_RIGHT, TOUCHPAD
    }

    private class MagnetResult(val pos: Vec2, val snapped: Boolean)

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

    // Зелёное кольцо подтверждения магнита
    private val snapOkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E676")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val snapPulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E676")
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val snapCheckPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#00E676")
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 6f
    }

    private val candidatePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 0, 229, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        pathEffect = DashPathEffect(floatArrayOf(10f, 8f), 0f)
    }

    private val captureZonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(110, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 2f
        pathEffect = DashPathEffect(floatArrayOf(14f, 10f), 0f)
    }

    private val magnetLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 0, 230, 118)
        style = Paint.Style.STROKE
        strokeWidth = 3f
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

    private fun refreshOverlayOffset() {
        getLocationOnScreen(screenLoc)
        overlayOffsetX = screenLoc[0].toFloat()
        overlayOffsetY = screenLoc[1].toFloat()
    }

    private fun toLocal(p: Vec2): Vec2 = Vec2(p.x - overlayOffsetX, p.y - overlayOffsetY)

    private fun toLocalBall(ball: Ball): Ball = ball.copy(position = toLocal(ball.position))

    fun updateFromAnalysis(analysis: FrameAnalysis) {
        refreshOverlayOffset()

        val b = analysis.tableBounds
        if (b != null && !editMode) {
            tableBounds = b.copy(
                left = b.left - overlayOffsetX,
                top = b.top - overlayOffsetY,
                right = b.right - overlayOffsetX,
                bottom = b.bottom - overlayOffsetY
            )
        }

        // Удерживаем последние найденные шары ~1.5 c, чтобы привязка не пропадала на плохих кадрах.
        val now = SystemClock.uptimeMillis()
        val newCue = analysis.cueBall?.let { toLocalBall(it) }
        if (newCue != null) {
            autoCueBall = newCue
            lastCueSeenAt = now
        } else if (now - lastCueSeenAt > detectionHoldMs) {
            autoCueBall = null
        }

        val newTargets = analysis.targetBalls.map { toLocalBall(it) }
        if (newTargets.isNotEmpty()) {
            autoTargetBalls = newTargets
            lastTargetsSeenAt = now
        } else if (now - lastTargetsSeenAt > detectionHoldMs) {
            autoTargetBalls = emptyList()
        }

        statusText = analysis.statusText
        fps = analysis.fps

        val tb = tableBounds
        if (autoMode && !editMode && tb != null) {
            bestShot = analysis.bestShot
            recommendedPowerPercent = computePowerPercent(bestShot, tb, newCue?.position)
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
            val cue = autoCueBall
            if (cue != null) {
                cuePos = cue.position
                cueRaw = cue.position
                cueSnapped = true
                snapFlashStart = SystemClock.uptimeMillis()
            }
        } else if (tapStep == 0) {
            tapStep = 1
            targetRaw = targetPos
        } else {
            editMode = false
            tapStep = 0
            tableBounds?.let { settings.saveTableBounds(it) }
        }
        dragTarget = DragTarget.NONE
        touching = false
        recalculateManualShot()
        notifyMode()
        invalidate()
    }

    fun enableAutoMode() {
        autoMode = true
        editMode = false
        tapStep = 0
        dragTarget = DragTarget.NONE
        touching = false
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

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        refreshOverlayOffset()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        refreshOverlayOffset()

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
        cueRaw = cuePos
        targetRaw = targetPos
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

    // ------------------------------------------------------------------------------------
    //  Магнитная привязка
    // ------------------------------------------------------------------------------------

    /** Радиус захвата при тапе: не меньше 5 радиусов шара и не меньше ~56dp. */
    private fun snapCaptureRadius(b: TableBounds): Float {
        return max(b.ballRadius * 5f, 56f * density)
    }

    private fun findNearestDetectedBall(
        point: Vec2,
        maxRadius: Float,
        forCue: Boolean,
        ballR: Float
    ): Vec2? {
        var bestPos: Vec2? = null
        var bestScore = maxRadius

        if (forCue) {
            val cue = autoCueBall
            if (cue != null) {
                val d = point.distanceTo(cue.position) * 0.7f
                if (d < bestScore) {
                    bestScore = d
                    bestPos = cue.position
                }
            }
        }

        val targets = autoTargetBalls
        for (ball in targets) {
            if (!forCue && cuePos.distanceTo(ball.position) < ballR * 0.6f) continue
            val d = point.distanceTo(ball.position)
            if (d < bestScore) {
                bestScore = d
                bestPos = ball.position
            }
        }
        return bestPos
    }

    private fun resolveMagnet(
        raw: Vec2,
        wasSnapped: Boolean,
        current: Vec2,
        forCue: Boolean,
        b: TableBounds
    ): MagnetResult {
        if (wasSnapped && raw.distanceTo(current) <= b.ballRadius * 1.3f) {
            return MagnetResult(current, true)
        }
        val ball = findNearestDetectedBall(raw, b.ballRadius * 0.8f, forCue, b.ballRadius)
        return if (ball != null) MagnetResult(ball, true) else MagnetResult(raw, false)
    }

    private fun clampToTable(p: Vec2, b: TableBounds): Vec2 {
        return Vec2(
            p.x.coerceIn(b.left + b.ballRadius, b.right - b.ballRadius),
            p.y.coerceIn(b.top + b.ballRadius, b.bottom - b.ballRadius)
        )
    }

    // ------------------------------------------------------------------------------------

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
            val ox = if (autoMode && !editMode) overlayOffsetX else 0f
            val oy = if (autoMode && !editMode) overlayOffsetY else 0f
            for (seg in shot.cuePath) {
                canvas.drawLine(seg.start.x - ox, seg.start.y - oy, seg.end.x - ox, seg.end.y - oy, primaryOutlinePaint)
                canvas.drawLine(seg.start.x - ox, seg.start.y - oy, seg.end.x - ox, seg.end.y - oy, primaryLinePaint)
            }

            shot.targetPath.forEachIndexed { index, seg ->
                if (index == 0) {
                    canvas.drawLine(seg.start.x - ox, seg.start.y - oy, seg.end.x - ox, seg.end.y - oy, primaryOutlinePaint)
                    canvas.drawLine(seg.start.x - ox, seg.start.y - oy, seg.end.x - ox, seg.end.y - oy, primaryLinePaint)
                } else {
                    canvas.drawLine(seg.start.x - ox, seg.start.y - oy, seg.end.x - ox, seg.end.y - oy, bounceLinePaint)
                }
            }

            canvas.drawCircle(shot.ghostBall.x - ox, shot.ghostBall.y - oy, shot.targetBall.radius, ghostBallPaint)
        }

        if (autoMode && !editMode) {
            val cue = autoCueBall
            if (cue != null) {
                canvas.drawCircle(cue.position.x, cue.position.y, b.ballRadius, cueBallPaint)
                drawCrosshair(canvas, cue.position.x, cue.position.y, b.ballRadius)
            }
            for (t in autoTargetBalls) {
                canvas.drawCircle(t.position.x, t.position.y, b.ballRadius + 2f, targetHighlightPaint)
            }
            drawStatusHud(canvas)
        } else {
            if (editMode) drawDetectedCandidates(canvas, b)

            canvas.drawCircle(cuePos.x, cuePos.y, b.ballRadius, cueBallPaint)
            drawCrosshair(canvas, cuePos.x, cuePos.y, b.ballRadius)

            canvas.drawCircle(targetPos.x, targetPos.y, b.ballRadius + 2f, targetHighlightPaint)
            drawCrosshair(canvas, targetPos.x, targetPos.y, b.ballRadius)

            if (cueSnapped) drawSnapConfirm(canvas, cuePos, b.ballRadius)
            if (targetSnapped) drawSnapConfirm(canvas, targetPos, b.ballRadius + 2f)

            if (editMode && touching && dragTarget == DragTarget.TOUCHPAD) {
                drawTouchGuide(canvas, b)
            }
        }

        if (bestShot != null && recommendedPowerPercent > 0) {
            drawPowerHud(canvas, recommendedPowerPercent)
        }

        if (editMode) {
            drawHandle(canvas, b.left, b.top, Color.CYAN)
            drawHandle(canvas, b.right, b.bottom, Color.CYAN)

            val now = SystemClock.uptimeMillis()
            val snapState = if (tapStep == 0) cueSnapped else targetSnapped
            val hint = when {
                now < snapMissUntil && autoCueBall == null && autoTargetBalls.isEmpty() ->
                    "Шары не найдены автоматически — наведи точку вручную"
                now < snapMissUntil -> "Рядом нет шара — подвинь точку вручную"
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

            if (cueSnapped || targetSnapped || touching || now < snapMissUntil) {
                postInvalidateOnAnimation()
            }
        }
    }

    private fun drawDetectedCandidates(canvas: Canvas, b: TableBounds) {
        val cue = autoCueBall
        if (cue != null) {
            canvas.drawCircle(cue.position.x, cue.position.y, b.ballRadius + 4f, candidatePaint)
        }
        val targets = autoTargetBalls
        for (t in targets) {
            canvas.drawCircle(t.position.x, t.position.y, b.ballRadius + 4f, candidatePaint)
        }
    }

    private fun drawTouchGuide(canvas: Canvas, b: TableBounds) {
        val radius = snapCaptureRadius(b)
        canvas.drawCircle(touchPoint.x, touchPoint.y, radius, captureZonePaint)
        val ball = findNearestDetectedBall(touchPoint, radius, tapStep == 0, b.ballRadius)
        if (ball != null) {
            canvas.drawLine(touchPoint.x, touchPoint.y, ball.x, ball.y, magnetLinePaint)
        }
    }

    private fun drawSnapConfirm(canvas: Canvas, p: Vec2, radius: Float) {
        val now = SystemClock.uptimeMillis()
        val phase = (now % 1000L) / 1000f

        val pulseR = radius + (8f + 14f * phase) * density
        snapPulsePaint.alpha = ((1f - phase) * 200f).toInt().coerceIn(0, 255)
        canvas.drawCircle(p.x, p.y, pulseR, snapPulsePaint)

        canvas.drawCircle(p.x, p.y, radius + 5f * density, snapOkPaint)

        val age = now - snapFlashStart
        if (age in 0L..450L) {
            val t = age / 450f
            snapPulsePaint.alpha = ((1f - t) * 255f).toInt().coerceIn(0, 255)
            canvas.drawCircle(p.x, p.y, radius + (6f + 30f * t) * density, snapPulsePaint)
        }

        val cx = p.x
        val cy = p.y - radius - 16f * density
        canvas.drawLine(cx - 7f * density, cy, cx - 2f * density, cy + 5f * density, snapCheckPaint)
        canvas.drawLine(cx - 2f * density, cy + 5f * density, cx + 8f * density, cy - 6f * density, snapCheckPaint)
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
        val snapRadius = snapCaptureRadius(b)

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = x
                lastTouchY = y
                touchPoint = Vec2(x, y)
                touching = true

                // Угловые маркеры всегда приоритетнее магнита
                dragTarget = when {
                    near(x, y, b.left, b.top, cornerHitRadius) -> DragTarget.TOP_LEFT
                    near(x, y, b.right, b.bottom, cornerHitRadius) -> DragTarget.BOTTOM_RIGHT
                    else -> DragTarget.TOUCHPAD
                }

                if (dragTarget == DragTarget.TOUCHPAD) {
                    val snapped = findNearestDetectedBall(touchPoint, snapRadius, tapStep == 0, b.ballRadius)
                    val clamped = clampToTable(touchPoint, b)
                    val now = SystemClock.uptimeMillis()
                    if (tapStep == 0) {
                        val newPos = snapped ?: clamped
                        cuePos = newPos
                        cueRaw = newPos
                        cueSnapped = snapped != null
                    } else {
                        val newPos = snapped ?: clamped
                        targetPos = newPos
                        targetRaw = newPos
                        targetSnapped = snapped != null
                    }
                    if (snapped != null) {
                        snapFlashStart = now
                        snapMissUntil = 0L
                    } else {
                        snapMissUntil = now + 1800L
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
                touchPoint = Vec2(x, y)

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
                        val moveX = dx * fineMoveSensitivity
                        val moveY = dy * fineMoveSensitivity
                        val now = SystemClock.uptimeMillis()
                        if (tapStep == 0) {
                            val raw = clampToTable(Vec2(cueRaw.x + moveX, cueRaw.y + moveY), b)
                            val res = resolveMagnet(raw, cueSnapped, cuePos, true, b)
                            if (!cueSnapped && res.snapped) snapFlashStart = now
                            cueRaw = if (res.snapped) res.pos else raw
                            cuePos = res.pos
                            cueSnapped = res.snapped
                        } else {
                            val raw = clampToTable(Vec2(targetRaw.x + moveX, targetRaw.y + moveY), b)
                            val res = resolveMagnet(raw, targetSnapped, targetPos, false, b)
                            if (!targetSnapped && res.snapped) snapFlashStart = now
                            targetRaw = if (res.snapped) res.pos else raw
                            targetPos = res.pos
                            targetSnapped = res.snapped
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
                touching = false
                invalidate()
                return true
            }
        }
        return false
    }

    private fun near(x1: Float, y1: Float, x2: Float, y2: Float, radius: Float): Boolean {
        return abs(x1 - x2) <= radius && abs(y1 - y2) <= radius
    }
}

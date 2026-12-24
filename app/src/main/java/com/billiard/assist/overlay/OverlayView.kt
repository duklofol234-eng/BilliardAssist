package com.billiard.assist.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.view.View
import com.billiard.assist.data.FrameAnalysis
import com.billiard.assist.data.SettingsStore

/**
 * Прозрачный слой, рисующий высококонтрастные траектории поверх игры.
 * Не перехватывает касания экрана (клики проходят сквозь него в игру).
 */
class OverlayView(
    context: Context,
    private val settings: SettingsStore
) : View(context) {

    private var analysis: FrameAnalysis = FrameAnalysis()

    private val tablePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(140, 255, 255, 255)
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(16f, 12f), 0f)
    }

    private val primaryOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 0, 0, 0)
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
        color = Color.argb(190, 255, 255, 255)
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
        strokeWidth = 4f
    }

    private val targetHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.YELLOW
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }

    private val hudBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(170, 0, 0, 0)
        style = Paint.Style.FILL
    }

    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 32f
        isFakeBoldText = true
    }

    fun updateAnalysis(newAnalysis: FrameAnalysis) {
        analysis = newAnalysis
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!settings.overlayEnabled) return

        val lineWidth = settings.lineWidth
        val mainColor = settings.primaryLineColor

        primaryLinePaint.color = mainColor
        primaryLinePaint.strokeWidth = lineWidth
        primaryOutlinePaint.strokeWidth = lineWidth + 6f
        bounceLinePaint.strokeWidth = (lineWidth * 0.65f).coerceAtLeast(3f)
        ghostBallPaint.color = mainColor

        // 1. Рамка границ стола (помогает видеть калибровку)
        analysis.tableBounds?.let { bounds ->
            canvas.drawRect(bounds.left, bounds.top, bounds.right, bounds.bottom, tablePaint)
        }

        // 2. Обводка битка
        analysis.cueBall?.let { cue ->
            canvas.drawCircle(cue.position.x, cue.position.y, cue.radius, cueBallPaint)
        }

        // 3. Отрисовка лучшего удара
        analysis.bestShot?.let { shot ->
            // Линия от битка к точке Ghost Ball (с чёрной обводкой для контраста)
            for (seg in shot.cuePath) {
                canvas.drawLine(seg.start.x, seg.start.y, seg.end.x, seg.end.y, primaryOutlinePaint)
                canvas.drawLine(seg.start.x, seg.start.y, seg.end.x, seg.end.y, primaryLinePaint)
            }

            // Основная линия от прицельного шара к лузе + пунктирный отскок
            shot.targetPath.forEachIndexed { index, seg ->
                if (index == 0) {
                    canvas.drawLine(seg.start.x, seg.start.y, seg.end.x, seg.end.y, primaryOutlinePaint)
                    canvas.drawLine(seg.start.x, seg.start.y, seg.end.x, seg.end.y, primaryLinePaint)
                } else {
                    canvas.drawLine(seg.start.x, seg.start.y, seg.end.x, seg.end.y, bounceLinePaint)
                }
            }

            // Точка Ghost Ball и подсветка прицельного шара
            canvas.drawCircle(shot.ghostBall.x, shot.ghostBall.y, shot.targetBall.radius, ghostBallPaint)
            canvas.drawCircle(
                shot.targetBall.position.x,
                shot.targetBall.position.y,
                shot.targetBall.radius + 6f,
                targetHighlightPaint
            )
        }

        // 4. Компактная строка статуса вверху экрана
        val hudText = "${analysis.statusText}  |  FPS: ${analysis.fps}"
        val textWidth = hudTextPaint.measureText(hudText)
        val padH = 24f
        val left = 24f
        val top = 24f
        val right = left + textWidth + padH * 2
        val bottom = top + 56f

        canvas.drawRoundRect(left, top, right, bottom, 16f, 16f, hudBgPaint)
        canvas.drawText(hudText, left + padH, top + 39f, hudTextPaint)
    }
}

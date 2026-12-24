package com.billiard.assist.engine

/**
 * Геометрия игрового поля (прямоугольник стола в координатах экрана).
 */
data class TableBounds(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val ballRadius: Float
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    /**
     * 6 стандартных луз. Для вертикального и горизонтального стола
     * автоматически располагаются 4 угловые и 2 центральные по длинным бортам.
     */
    fun defaultPockets(): List<Vec2> {
        return if (height >= width) {
            val midY = (top + bottom) * 0.5f
            listOf(
                Vec2(left, top),
                Vec2(right, top),
                Vec2(left, midY),
                Vec2(right, midY),
                Vec2(left, bottom),
                Vec2(right, bottom)
            )
        } else {
            val midX = (left + right) * 0.5f
            listOf(
                Vec2(left, top),
                Vec2(midX, top),
                Vec2(right, top),
                Vec2(left, bottom),
                Vec2(midX, bottom),
                Vec2(right, bottom)
            )
        }
    }
}

data class Ball(
    val id: Int,
    val position: Vec2,
    val radius: Float
)

data class LineSegment(
    val start: Vec2,
    val end: Vec2
)

/**
 * Готовый результат расчёта лучшего удара для отрисовки на оверлее.
 */
data class ShotSolution(
    val targetBall: Ball,
    val pocket: Vec2,
    val ghostBall: Vec2,
    /** Линия от центра битка до точки Ghost Ball */
    val cuePath: List<LineSegment>,
    /** Линия от центра прицельного шара в лузу (включая до 2 отскоков) */
    val targetPath: List<LineSegment>,
    /** Косинус угла среза (1.0 = прямой удар, 0.0 = касание 90°) */
    val cutCos: Float,
    /** Итоговая оценка качества удара (выше — лучше) */
    val score: Float
)

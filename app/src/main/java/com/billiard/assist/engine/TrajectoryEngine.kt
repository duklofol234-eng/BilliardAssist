package com.billiard.assist.engine

import kotlin.math.max

/**
 * Основной движок выбора лучшего удара.
 * Не зависит от Android SDK и может вызываться как из сервиса, так и из unit-тестов.
 */
class TrajectoryEngine(
    private val minCutCos: Float = 0.25f, // Отсекаем слишком тонкие срезы (~75° и больше)
    private val maxBounces: Int = 2
) {

    /**
     * Ищет самый надёжный прямой удар среди всех видимых прицельных шаров и луз.
     */
    fun findBestShot(
        cueBall: Ball,
        targetBalls: List<Ball>,
        table: TableBounds,
        pockets: List<Vec2> = table.defaultPockets()
    ): ShotSolution? {
        if (targetBalls.isEmpty() || pockets.isEmpty()) return null

        var bestSolution: ShotSolution? = null

        for (target in targetBalls) {
            val obstaclesForCue = targetBalls.filter { it.id != target.id }

            for (pocket in pockets) {
                val targetToPocketDir = (pocket - target.position).normalized()
                val targetToPocketDist = target.position.distanceTo(pocket)
                if (targetToPocketDist < target.radius) continue

                // 1. Точка Ghost Ball, куда должен прилететь центр битка
                val ghostBall = CollisionMath.computeGhostBall(
                    targetPos = target.position,
                    pocketPos = pocket,
                    cueRadius = cueBall.radius,
                    targetRadius = target.radius
                )

                val cueToGhostDir = (ghostBall - cueBall.position).normalized()
                val cueToGhostDist = cueBall.position.distanceTo(ghostBall)
                if (cueToGhostDist < cueBall.radius * 0.5f) continue

                // 2. Угол среза: 1.0 — идеально прямо, 0.0 — касание по краю
                val cutCos = cueToGhostDir.dot(targetToPocketDir)
                if (cutCos < minCutCos) continue

                // 3. Проверка перекрытия пути битка к Ghost Ball
                val cueBlocked = CollisionMath.isSegmentBlocked(
                    start = cueBall.position,
                    end = ghostBall,
                    obstacles = obstaclesForCue,
                    movingRadius = cueBall.radius
                )
                if (cueBlocked) continue

                // 4. Проверка перекрытия пути прицельного шара к лузе
                val targetBlocked = CollisionMath.isSegmentBlocked(
                    start = target.position,
                    end = pocket,
                    obstacles = obstaclesForCue + cueBall,
                    movingRadius = target.radius
                )
                if (targetBlocked) continue

                // 5. Оценка удара: чем прямее срез и короче расстояния, тем выше балл
                val normCueDist = cueToGhostDist / max(1f, max(table.width, table.height))
                val normTargetDist = targetToPocketDist / max(1f, max(table.width, table.height))
                val score = (cutCos * 100f) - (normCueDist * 20f) - (normTargetDist * 30f)

                if (bestSolution == null || score > bestSolution.score) {
                    val cuePath = listOf(LineSegment(cueBall.position, ghostBall))
                    val targetPath = mutableListOf(LineSegment(target.position, pocket))

                    // Добавляем продолжение отскока битка для наглядности (опционально)
                    val cueTangent = cueToGhostDir - targetToPocketDir * cutCos
                    if (cueTangent.length() > 0.1f && maxBounces > 0) {
                        val bounceTail = CollisionMath.traceBounces(
                            origin = ghostBall,
                            direction = cueTangent,
                            table = table,
                            ballRadius = cueBall.radius,
                            maxBounces = maxBounces - 1,
                            maxTotalLength = max(table.width, table.height) * 0.45f
                        )
                        if (bounceTail.isNotEmpty()) {
                            targetPath.addAll(bounceTail)
                        }
                    }

                    bestSolution = ShotSolution(
                        targetBall = target,
                        pocket = pocket,
                        ghostBall = ghostBall,
                        cuePath = cuePath,
                        targetPath = targetPath,
                        cutCos = cutCos,
                        score = score
                    )
                }
            }
        }

        return bestSolution
    }
}

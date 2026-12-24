package com.billiard.assist.engine

import kotlin.math.abs

object CollisionMath {

    data class WallHit(
        val point: Vec2,
        val normal: Vec2,
        val distance: Float
    )

    /**
     * Вычисляет точку Ghost Ball — положение центра битка в момент удара,
     * чтобы прицельный шар покатился точно в directionToPocket.
     */
    fun computeGhostBall(
        targetPos: Vec2,
        pocketPos: Vec2,
        cueRadius: Float,
        targetRadius: Float
    ): Vec2 {
        val dirToPocket = (pocketPos - targetPos).normalized()
        return targetPos - dirToPocket * (cueRadius + targetRadius)
    }

    /**
     * Проверяет, перекрывает ли какой-либо шар отрезок [start, end].
     * clearance — минимальное безопасное расстояние от центра препятствия до линии
     * (обычно сумма радиусов движущегося шара и шара-препятствия).
     */
    fun isSegmentBlocked(
        start: Vec2,
        end: Vec2,
        obstacles: List<Ball>,
        clearanceMultiplier: Float = 0.98f,
        movingRadius: Float
    ): Boolean {
        val seg = end - start
        val segLen = seg.length()
        if (segLen < Vec2.EPSILON) return false
        val dir = seg / segLen

        for (obs in obstacles) {
            val toObs = obs.position - start
            val proj = toObs.dot(dir)
            // Игнорируем шары позади старта или за концом отрезка
            if (proj <= Vec2.EPSILON || proj >= segLen - Vec2.EPSILON) continue

            val closest = start + dir * proj
            val dist = closest.distanceTo(obs.position)
            val minDist = (movingRadius + obs.radius) * clearanceMultiplier
            if (dist < minDist) {
                return true
            }
        }
        return false
    }

    /**
     * Находит ближайшее столкновение центра шара (движущегося из origin в направлении dir)
     * с одним из 4 бортов стола с учётом радиуса шара.
     */
    fun raycastTableWalls(
        origin: Vec2,
        dir: Vec2,
        table: TableBounds,
        ballRadius: Float
    ): WallHit? {
        val d = dir.normalized()
        if (d.length() < Vec2.EPSILON) return null

        val minX = table.left + ballRadius
        val maxX = table.right - ballRadius
        val minY = table.top + ballRadius
        val maxY = table.bottom - ballRadius

        var bestHit: WallHit? = null

        fun consider(t: Float, normal: Vec2) {
            if (t <= 0.5f) return
            if (bestHit == null || t < bestHit!!.distance) {
                bestHit = WallHit(
                    point = origin + d * t,
                    normal = normal,
                    distance = t
                )
            }
        }

        if (d.x < -Vec2.EPSILON) {
            consider((minX - origin.x) / d.x, Vec2(1f, 0f))
        } else if (d.x > Vec2.EPSILON) {
            consider((maxX - origin.x) / d.x, Vec2(-1f, 0f))
        }

        if (d.y < -Vec2.EPSILON) {
            consider((minY - origin.y) / d.y, Vec2(0f, 1f))
        } else if (d.y > Vec2.EPSILON) {
            consider((maxY - origin.y) / d.y, Vec2(0f, -1f))
        }

        return bestHit
    }

    /**
     * Строит путь шара с отражениями от бортов (до maxBounces отскоков).
     */
    fun traceBounces(
        origin: Vec2,
        direction: Vec2,
        table: TableBounds,
        ballRadius: Float,
        maxBounces: Int = 2,
        maxTotalLength: Float = 2000f
    ): List<LineSegment> {
        val segments = mutableListOf<LineSegment>()
        var currentOrigin = origin
        var currentDir = direction.normalized()
        var remainingLength = maxTotalLength

        if (currentDir.length() < Vec2.EPSILON) return segments

        repeat(maxBounces.coerceAtLeast(0)) {
            if (remainingLength <= 1f) return segments
            val hit = raycastTableWalls(currentOrigin, currentDir, table, ballRadius)
                ?: return segments

            if (hit.distance >= remainingLength) {
                segments.add(
                    LineSegment(
                        start = currentOrigin,
                        end = currentOrigin + currentDir * remainingLength
                    )
                )
                return segments
            }

            segments.add(LineSegment(start = currentOrigin, end = hit.point))
            remainingLength -= hit.distance
            currentOrigin = hit.point
            currentDir = currentDir.reflect(hit.normal).normalized()
        }

        if (remainingLength > 1f) {
            val finalHit = raycastTableWalls(currentOrigin, currentDir, table, ballRadius)
            val endPoint = if (finalHit != null && finalHit.distance < remainingLength) {
                finalHit.point
            } else {
                currentOrigin + currentDir * remainingLength
            }
            if (abs(endPoint.x - currentOrigin.x) > Vec2.EPSILON ||
                abs(endPoint.y - currentOrigin.y) > Vec2.EPSILON
            ) {
                segments.add(LineSegment(start = currentOrigin, end = endPoint))
            }
        }

        return segments
    }
}

package com.billiard.assist.engine

import kotlin.math.hypot

data class Vec2(
    val x: Float,
    val y: Float
) {
    operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)

    operator fun minus(other: Vec2): Vec2 = Vec2(x - other.x, y - other.y)

    operator fun times(scalar: Float): Vec2 = Vec2(x * scalar, y * scalar)

    operator fun div(scalar: Float): Vec2 = Vec2(x / scalar, y / scalar)

    fun dot(other: Vec2): Float = x * other.x + y * other.y

    fun length(): Float = hypot(x, y)

    fun distanceTo(other: Vec2): Float = hypot(x - other.x, y - other.y)

    fun normalized(): Vec2 {
        val len = length()
        return if (len > EPSILON) {
            Vec2(x / len, y / len)
        } else {
            ZERO
        }
    }

    /**
     * Отражение вектора от поверхности с единичной нормалью normal:
     * R = V - 2 * (V · N) * N
     */
    fun reflect(normal: Vec2): Vec2 {
        val n = normal.normalized()
        val k = 2f * this.dot(n)
        return this - n * k
    }

    companion object {
        const val EPSILON = 1e-5f
        val ZERO = Vec2(0f, 0f)
    }
}

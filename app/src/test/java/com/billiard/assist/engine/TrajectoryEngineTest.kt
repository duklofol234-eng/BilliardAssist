package com.billiard.assist.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrajectoryEngineTest {

    private val table = TableBounds(
        left = 0f,
        top = 0f,
        right = 1000f,
        bottom = 2000f,
        ballRadius = 25f
    )

    private val engine = TrajectoryEngine()

    @Test
    fun findsStraightShotIntoCornerPocket() {
        val cue = Ball(id = 0, position = Vec2(500f, 1000f), radius = 25f)
        // Прицельный шар прямо на линии к правой верхней лузе (1000, 0)
        val target = Ball(id = 1, position = Vec2(750f, 500f), radius = 25f)

        val solution = engine.findBestShot(cue, listOf(target), table)
        assertNotNull(solution)
        solution!!

        assertEquals(1, solution.targetBall.id)
        assertEquals(1000f, solution.pocket.x, 1f)
        assertEquals(0f, solution.pocket.y, 1f)
        assertTrue("Ожидался почти прямой удар", solution.cutCos > 0.95f)
    }

    @Test
    fun ignoresBlockedShot() {
        val cue = Ball(id = 0, position = Vec2(100f, 100f), radius = 25f)
        val blocker = Ball(id = 2, position = Vec2(300f, 100f), radius = 25f)
        val target = Ball(id = 1, position = Vec2(500f, 100f), radius = 25f)
        val onlyRightPocket = listOf(Vec2(1000f, 100f))

        val solution = engine.findBestShot(cue, listOf(target, blocker), table, onlyRightPocket)
        assertNotNull(solution)
        // Движок должен выбрать blocker (ближний), так как путь к target перекрыт
        assertEquals(2, solution!!.targetBall.id)
    }

    @Test
    fun returnsNullWhenNoTargetBalls() {
        val cue = Ball(id = 0, position = Vec2(500f, 1000f), radius = 25f)
        val solution = engine.findBestShot(cue, emptyList(), table)
        assertNull(solution)
    }

    @Test
    fun reflectionMathInvertsHorizontalComponentOnVerticalWall() {
        val incoming = Vec2(1f, -1f).normalized()
        val normal = Vec2(-1f, 0f)
        val reflected = incoming.reflect(normal).normalized()

        assertEquals(-incoming.x, reflected.x, 0.001f)
        assertEquals(incoming.y, reflected.y, 0.001f)
    }

    @Test
    fun traceBouncesStopsAtMaxBounces() {
        val segments = CollisionMath.traceBounces(
            origin = Vec2(500f, 1000f),
            direction = Vec2(1f, -0.5f),
            table = table,
            ballRadius = 25f,
            maxBounces = 2,
            maxTotalLength = 5000f
        )
        assertTrue(segments.size >= 2)
    }
}

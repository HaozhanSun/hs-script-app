package club.xiaojiawei.hsscript.utils

import java.awt.Point
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MouseUtilTest {

    @Test
    fun `curved path keeps exact endpoints and deviates from straight line`() {
        val start = Point(100, 200)
        val end = Point(900, 600)

        repeat(8) { seed ->
            val path = MouseUtil.generateCurvedPath(start, end, Random(seed.toLong()))

            assertEquals(start, path.first())
            assertEquals(end, path.last())
            assertTrue(path.size >= 7)

            val hasNonCollinearPoint = path.drop(1).dropLast(1).any { point ->
                val crossProduct = (point.x - start.x).toLong() * (end.y - start.y) -
                    (point.y - start.y).toLong() * (end.x - start.x)
                crossProduct != 0L
            }
            assertTrue(hasNonCollinearPoint, "seed=$seed generated a straight path: $path")
        }
    }

    @Test
    fun `short path still has exact endpoints`() {
        val start = Point(10, 10)
        val end = Point(11, 10)

        val path = MouseUtil.generateCurvedPath(start, end, Random(42))

        assertEquals(listOf(start, end), path)
    }
}

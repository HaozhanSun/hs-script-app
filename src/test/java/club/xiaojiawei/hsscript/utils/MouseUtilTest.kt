package club.xiaojiawei.hsscript.utils

import java.awt.Point
import java.nio.file.Files
import java.nio.file.Path
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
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

    @Test
    fun `writes a visual curved path evidence artifact`() {
        val start = Point(100, 200)
        val end = Point(900, 600)
        val path = MouseUtil.generateCurvedPath(start, end, Random(20260820L))
        val baselineLength = hypot(
            (end.x - start.x).toDouble(),
            (end.y - start.y).toDouble(),
        )
        val maxDeviation = path.drop(1).dropLast(1).maxOf { point ->
            abs(
                (point.x - start.x).toDouble() * (end.y - start.y) -
                    (point.y - start.y).toDouble() * (end.x - start.x),
            ) / baselineLength
        }

        assertEquals(start, path.first())
        assertEquals(end, path.last())
        assertTrue(maxDeviation > 100.0, "trajectory is too close to straight: $maxDeviation px")

        val evidenceDir = Path.of("target", "evidence")
        Files.createDirectories(evidenceDir)
        Files.writeString(
            evidenceDir.resolve("mouse-curved-path.csv"),
            buildString {
                appendLine("index,x,y")
                path.forEachIndexed { index, point -> appendLine("$index,${point.x},${point.y}") }
            },
        )
        val points = path.joinToString(" ") { "${it.x},${it.y}" }
        Files.writeString(
            evidenceDir.resolve("mouse-curved-path.svg"),
            """
            <svg xmlns="http://www.w3.org/2000/svg" width="1000" height="760" viewBox="0 0 1000 760">
              <rect width="1000" height="760" fill="#101827"/>
              <line x1="100" y1="200" x2="900" y2="600" stroke="#65758b" stroke-width="3" stroke-dasharray="10 10"/>
              <polyline points="$points" fill="none" stroke="#38bdf8" stroke-width="8" stroke-linecap="round" stroke-linejoin="round"/>
              <circle cx="100" cy="200" r="14" fill="#22c55e"/>
              <circle cx="900" cy="600" r="14" fill="#f97316"/>
              <text x="40" y="60" fill="white" font-size="28" font-family="Segoe UI">Mouse trajectory evidence</text>
              <text x="40" y="100" fill="#cbd5e1" font-size="22" font-family="Segoe UI">Blue = generated path · dashed = straight baseline</text>
              <text x="40" y="140" fill="#cbd5e1" font-size="22" font-family="Segoe UI">Max perpendicular deviation: ${"%.1f".format(maxDeviation)} px · points: ${path.size}</text>
            </svg>
            """.trimIndent(),
        )
        println("MOUSE_TRAJECTORY_EVIDENCE points=${path.size} maxDeviationPx=${"%.1f".format(maxDeviation)} start=$start end=$end")
    }
}

package club.xiaojiawei.hsscript.utils

import club.xiaojiawei.hsscript.bean.isDiscoverCardThread
import club.xiaojiawei.hsscript.bean.single.WarEx
import club.xiaojiawei.hsscript.config.DRIVER_LOCK
import club.xiaojiawei.hsscript.dll.CSystemDll
import club.xiaojiawei.hsscript.enums.ConfigEnum
import club.xiaojiawei.hsscript.listener.WorkTimeListener
import club.xiaojiawei.hsscript.status.Mode
import club.xiaojiawei.hsscript.status.ScriptStatus
import club.xiaojiawei.hsscriptbase.enums.ModeEnum
import club.xiaojiawei.hsscriptbase.util.RandomUtil
import com.sun.jna.platform.win32.WinDef.HWND
import java.awt.Point
import java.util.Random
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 鼠标工具类
 * @author 肖嘉威
 * @date 2022/11/24 11:18
 */
object MouseUtil {

    var mouseMovePauseStep: Int = ConfigUtil.getInt(ConfigEnum.PAUSE_STEP)

    private val prevPoint = Point(0, 0)

    private fun validatePoint(point: Point?): Boolean =
        point?.let {
            it.x != -1 && it.y != -1
        } == true

    private fun savePos(pos: Point) {
        prevPoint.x = pos.x
        prevPoint.y = pos.y
    }

    /**
     * 计算斜率
     * @return double 斜率
     */
    private fun calcK(
        startX: Int,
        startY: Int,
        endX: Int,
        endY: Int,
    ): Double = (startY - endY).toDouble() / (startX - endX)

    fun leftButtonClick(hwnd: HWND?) {
        leftButtonClick(prevPoint, hwnd)
    }

    fun leftButtonClick(
        pos: Point,
        hwnd: HWND?,
        mouseMode: Int = ConfigExUtil.getMouseControlMode().code,
    ) {
        if (!validateEnv(hwnd)) return
        if (validatePoint(pos)) {
            DRIVER_LOCK.lock()
            try {
                if (!WorkTimeListener.working && !ScriptStatus.testMode) return

                if (prevPoint != pos) {
                    moveMouseAlongCurvedPath(prevPoint, pos, hwnd, mouseMode)
                    SystemUtil.delayShort()
                }
                CSystemDll.INSTANCE.leftClick(pos.x.toLong(), pos.y.toLong(), hwnd, mouseMode)
                savePos(pos)
            } finally {
                DRIVER_LOCK.unlock()
            }
        }
    }

    fun rightButtonClick(hwnd: HWND?) {
        rightButtonClick(prevPoint, hwnd)
    }

    fun rightButtonClick(
        pos: Point,
        hwnd: HWND?,
        mouseMode: Int = ConfigExUtil.getMouseControlMode().code,
    ) {
        if (!validateEnv(hwnd) || Mode.currMode !== ModeEnum.GAMEPLAY) return

        if (validatePoint(pos)) {
            DRIVER_LOCK.lock()
            try {
                if ((!WorkTimeListener.working || Mode.currMode !== ModeEnum.GAMEPLAY) && !ScriptStatus.testMode) return

                if (prevPoint != pos) {
                    moveMouseAlongCurvedPath(prevPoint, pos, hwnd, mouseMode)
                    SystemUtil.delayShort()
                }
                CSystemDll.INSTANCE.rightClick(pos.x.toLong(), pos.y.toLong(), hwnd, mouseMode)
                savePos(pos)
            } finally {
                DRIVER_LOCK.unlock()
            }
        }
    }

    fun moveMouseByHuman(
        endPos: Point,
        hwnd: HWND?,
    ) {
        moveMouseByHuman(null, endPos, hwnd)
    }

    private fun validateEnv(hwnd: HWND?): Boolean {
        if (ScriptStatus.testMode) return true
//        选择卡牌时间只让特定线程执行
        if (WarEx.war.isChooseCardTime && !Thread.currentThread().isDiscoverCardThread()) return false
        hwnd ?: return false
        return ConfigUtil.getBoolean(ConfigEnum.ENABLE_MOUSE) && WorkTimeListener.working
    }

    /**
     * 鼠标移动
     */
    fun moveMouseByHuman(
        startPos: Point?,
        endPos: Point,
        hwnd: HWND?,
        mouseMode: Int = ConfigExUtil.getMouseControlMode().code,
    ) {
        if (!validateEnv(hwnd)) return

        DRIVER_LOCK.lock()
        try {
            if (!WorkTimeListener.working && !ScriptStatus.testMode) return

            val prevPoint = prevPoint
            if (validatePoint(startPos)) {
                startPos!!
                moveMouseByHuman(startPos, hwnd)
                if (validatePoint(endPos)) {
                    SystemUtil.delayShort()
                    if (startPos != endPos) {
                        moveMouseAlongCurvedPath(startPos, endPos, hwnd, mouseMode)
                        savePos(endPos)
                    }
                }
            } else if (validatePoint(prevPoint)) {
                if (prevPoint != endPos) {
                    moveMouseAlongCurvedPath(prevPoint, endPos, hwnd, mouseMode)
                    savePos(endPos)
                }
            }
        } finally {
            DRIVER_LOCK.unlock()
        }
    }

    /**
     * Moves over short native segments that approximate a randomized cubic Bézier curve.
     * Keeping the native call for each segment preserves the existing input-driver behavior,
     * while the explicit first and last points guarantee exact endpoints.
     */
    private fun moveMouseAlongCurvedPath(
        startPos: Point,
        endPos: Point,
        hwnd: HWND?,
        mouseMode: Int,
    ) {
        val path = generateCurvedPath(startPos, endPos)
        var previous = path.first()
        path.drop(1).forEach { target ->
            if (target != previous) {
                CSystemDll.INSTANCE.simulateHumanMoveMouse(
                    previous.x,
                    previous.y,
                    target.x,
                    target.y,
                    hwnd,
                    mouseMovePauseStep,
                    mouseMode,
                )
                previous = target
            }
        }

        // Keep this guard as a hard endpoint guarantee if the path implementation changes.
        if (previous != endPos) {
            CSystemDll.INSTANCE.simulateHumanMoveMouse(
                previous.x,
                previous.y,
                endPos.x,
                endPos.y,
                hwnd,
                mouseMovePauseStep,
                mouseMode,
            )
        }
    }

    /**
     * Creates a smooth, randomized route without changing the requested endpoints.
     * This is kept pure so its geometry can be verified without moving a real cursor.
     */
    internal fun generateCurvedPath(
        startPos: Point,
        endPos: Point,
        random: Random = RandomUtil.RANDOM,
    ): List<Point> {
        val start = Point(startPos)
        val end = Point(endPos)
        val deltaX = (end.x - start.x).toDouble()
        val deltaY = (end.y - start.y).toDouble()
        val distance = hypot(deltaX, deltaY)

        if (distance < 2.0) return listOf(start, end)

        val directionX = deltaX / distance
        val directionY = deltaY / distance
        val perpendicularX = -directionY
        val perpendicularY = directionX
        val bendDirection = if (random.nextBoolean()) 1.0 else -1.0
        val bend = distance * random.nextDouble(0.14, 0.28) * bendDirection
        val secondBend = bend * random.nextDouble(0.60, 1.10)
        val controlOneDistance = distance * random.nextDouble(0.25, 0.40)
        val controlTwoDistance = distance * random.nextDouble(0.60, 0.78)

        val controlOneX = start.x + directionX * controlOneDistance + perpendicularX * bend
        val controlOneY = start.y + directionY * controlOneDistance + perpendicularY * bend
        val controlTwoX = start.x + directionX * controlTwoDistance + perpendicularX * secondBend
        val controlTwoY = start.y + directionY * controlTwoDistance + perpendicularY * secondBend

        val steps = (distance / 32.0).roundToInt().coerceIn(6, 18)
        val wobbleAmplitude = distance * random.nextDouble(0.012, 0.035)
        val wobblePhase = random.nextDouble(0.0, 2.0 * PI)
        val wobbleCycles = random.nextInt(1, 3)
        val path = ArrayList<Point>(steps + 1)
        path += start

        for (index in 1 until steps) {
            val t = index.toDouble() / steps
            val easedT = t * t * (3.0 - 2.0 * t)
            val inverseT = 1.0 - easedT
            val cubicX = inverseT * inverseT * inverseT * start.x +
                3.0 * inverseT * inverseT * easedT * controlOneX +
                3.0 * inverseT * easedT * easedT * controlTwoX +
                easedT * easedT * easedT * end.x
            val cubicY = inverseT * inverseT * inverseT * start.y +
                3.0 * inverseT * inverseT * easedT * controlOneY +
                3.0 * inverseT * easedT * easedT * controlTwoY +
                easedT * easedT * easedT * end.y
            val wobble = sin(PI * t) *
                sin(2.0 * PI * wobbleCycles * t + wobblePhase) * wobbleAmplitude

            path += Point(
                (cubicX + perpendicularX * wobble).roundToInt(),
                (cubicY + perpendicularY * wobble).roundToInt(),
            )
        }

        path += end
        return path
    }
}

package club.xiaojiawei.hsscript.utils

import club.xiaojiawei.hsscript.bean.isDiscoverCardThread
import club.xiaojiawei.hsscript.bean.single.WarEx
import club.xiaojiawei.hsscript.config.DRIVER_LOCK
import club.xiaojiawei.hsscript.dll.CSystemDll
import club.xiaojiawei.hsscript.enums.ConfigEnum
import club.xiaojiawei.hsscript.enums.MouseControlModeEnum
import club.xiaojiawei.hsscript.listener.WorkTimeListener
import club.xiaojiawei.hsscript.status.Mode
import club.xiaojiawei.hsscript.status.ScriptStatus
import club.xiaojiawei.hsscriptbase.config.log
import club.xiaojiawei.hsscriptbase.enums.ModeEnum
import club.xiaojiawei.hsscriptbase.util.RandomUtil
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.platform.win32.User32
import com.sun.jna.platform.win32.WinDef
import java.awt.Robot
import java.awt.MouseInfo
import java.awt.event.InputEvent
import java.awt.Point
import java.util.concurrent.Executors
import java.util.concurrent.CancellationException
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * 鼠标工具类
 * @author 肖嘉威
 * @date 2022/11/24 11:18
 */
object MouseUtil {

    private fun e2eInputEnabled(): Boolean =
        System.getProperty("hs.script.e2e.real-input") == "true" ||
            System.getProperty("hs.script.safe-native") == "true"

    private fun hwndIsValid(hwnd: HWND?): Boolean =
        if (e2eInputEnabled()) hwnd != null else hwnd != null && User32.INSTANCE.IsWindow(hwnd)

    /**
     * AWT Robot crosses into native desktop input.  Creating and using a new
     * Robot for every click made the E2E run vulnerable to a native call that
     * never returned (the last observed process disappearance stopped between
     * CLICK_ATTEMPT and ROBOT_SENT).  Keep one Robot on one dedicated thread,
     * bound the call.  The E2E harness deliberately avoids the native DLL
     * fallback because a native helper failure can terminate the JVM without
     * running any Java shutdown hook.
     */
    private val e2eRobotExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "E2E Robot Input").apply {
            isDaemon = true
            uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { thread, error ->
                log.error(error) { "E2E_INPUT_ROBOT_THREAD_FAILED thread=${thread.name}" }
            }
        }
    }

    private val e2eRobotLock = Any()
    private val e2eRobot: Robot by lazy { Robot() }

    @Volatile
    private var e2eRobotUsable = true

    /**
     * The native EVENT path is useful for the normal injected runtime, but it
     * can report success without delivering input when the E2E run deliberately
     * skips injection. Use Java's real Windows input path for that harness and
     * log the client-to-screen conversion so a failed click is diagnosable.
     */
    private fun clickWithE2ERobot(
        pos: Point,
        hwnd: HWND,
        buttonMask: Int = InputEvent.BUTTON1_DOWN_MASK,
    ): Boolean {
        if (!e2eRobotUsable) {
            log.warn { "E2E_INPUT_ROBOT_DISABLED reason=previous-timeout-or-failure" }
            return false
        }

        val task: Future<Boolean> = e2eRobotExecutor.submit<Boolean> {
            synchronized(e2eRobotLock) {
                log.info { "E2E_INPUT_ROBOT_BEGIN client=(${pos.x},${pos.y}) hwnd=$hwnd" }
                // The E2E game is deliberately kept borderless/full-screen.
                // Avoid JNA User32 calls in the real-input path entirely: a
                // native window call can terminate the JVM without a Java
                // exception or shutdown hook. Normal runs retain the legacy
                // window-relative behavior below.
                val windowRect = WinDef.RECT().apply {
                    left = 0
                    top = 0
                    right = java.awt.Toolkit.getDefaultToolkit().screenSize.width
                    bottom = java.awt.Toolkit.getDefaultToolkit().screenSize.height
                }
                val screenPoint = WinDef.POINT().apply {
                    x = windowRect.left + pos.x
                    y = windowRect.top + pos.y
                }
                log.info {
                    "E2E_INPUT_ROBOT_RECT client=(${pos.x},${pos.y}) screen=(${screenPoint.x},${screenPoint.y}) " +
                        "window=(${windowRect.left},${windowRect.top})-(${windowRect.right},${windowRect.bottom})"
                }
                log.info { "E2E_INPUT_ROBOT_FOREGROUND_SKIPPED hwnd=$hwnd" }
                val sampleCount = moveRobotAlongCurve(e2eRobot, Point(screenPoint.x, screenPoint.y))
                log.info {
                    "E2E_INPUT_ROBOT_MOVED screen=(${screenPoint.x},${screenPoint.y}) samples=$sampleCount"
                }
                e2eRobot.apply {
                    mousePress(buttonMask)
                    log.info { "E2E_INPUT_ROBOT_PRESSED" }
                    delay(RandomUtil.getInteractionDelay(35))
                    mouseRelease(buttonMask)
                }
                log.info {
                    "E2E_INPUT_ROBOT_SENT client=(${pos.x},${pos.y}) screen=(${screenPoint.x},${screenPoint.y}) hwnd=$hwnd"
                }
                true
            }
        }

        return try {
            task.get(2500, TimeUnit.MILLISECONDS)
        } catch (error: TimeoutException) {
            e2eRobotUsable = false
            task.cancel(true)
            log.error {
                "E2E_INPUT_ROBOT_TIMEOUT client=(${pos.x},${pos.y}) hwnd=$hwnd; " +
                    "disabling Robot without native fallback"
            }
            false
        } catch (error: InterruptedException) {
            // A normal Hearthstone phase transition can interrupt the caller
            // while it is waiting for a click whose target is now stale.  Do
            // not poison the process-wide Robot for the next turn: the input
            // worker remains healthy and future clicks must be allowed to use
            // it again.
            Thread.currentThread().interrupt()
            task.cancel(true)
            log.info {
                "E2E_INPUT_ROBOT_INTERRUPTED client=(${pos.x},${pos.y}) hwnd=$hwnd; " +
                    "preserving Robot for the next phase"
            }
            false
        } catch (error: CancellationException) {
            // The caller may cancel a stale click during a phase transition.
            // Cancellation is not evidence that Robot itself failed.
            log.info {
                "E2E_INPUT_ROBOT_CANCELLED client=(${pos.x},${pos.y}) hwnd=$hwnd; " +
                    "preserving Robot for the next phase"
            }
            false
        } catch (error: ExecutionException) {
            e2eRobotUsable = false
            task.cancel(true)
            log.error(error) {
                "E2E_INPUT_ROBOT_FAILED client=(${pos.x},${pos.y}) hwnd=$hwnd; disabling Robot"
            }
            false
        }
    }

    /**
     * The E2E harness deliberately skips DLL injection. In that mode MESSAGE
     * clicks are accepted by the helper but are not consumed by the current
     * Hearthstone UI, so use the real EVENT input path for the harness only.
     */
    private fun effectiveMouseMode(): Int =
        if (System.getProperty("hs.script.e2e.real-input") == "true") {
            MouseControlModeEnum.EVENT.code
        } else {
            ConfigExUtil.getMouseControlMode().code
        }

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
     * Build a smooth, non-linear cursor path.  The two control points create
     * the broad curve and the low-frequency lateral term adds subtle jitter
     * without producing sharp, robotic corners.  Every random choice comes
     * from the shared per-run stream.
     */
    private fun buildSmoothMousePath(start: Point, end: Point): List<Point> {
        if (start == end) return listOf(Point(start.x, start.y))

        val dx = (end.x - start.x).toDouble()
        val dy = (end.y - start.y).toDouble()
        val distance = hypot(dx, dy)
        val normalX = -dy / distance
        val normalY = dx / distance
        val sampleSpacing = RandomUtil.getRandom(8, 14)
        val sampleCount = (distance / sampleSpacing).roundToInt().coerceIn(8, 42)
        val maxJitter = max(3, min(24, (distance * 0.12).roundToInt()))
        val control1Offset = RandomUtil.getRandom(-maxJitter, maxJitter)
        val control2Offset = RandomUtil.getRandom(-maxJitter, maxJitter)
        val control1T = RandomUtil.getRandom(28, 42) / 100.0
        val control2T = RandomUtil.getRandom(58, 76) / 100.0
        val phase1 = RandomUtil.getRandom(0.0, 2.0 * PI)
        val phase2 = RandomUtil.getRandom(0.0, 2.0 * PI)
        val localJitter = maxJitter * 0.35

        val control1 = Point(
            (start.x + dx * control1T + normalX * control1Offset).roundToInt(),
            (start.y + dy * control1T + normalY * control1Offset).roundToInt(),
        )
        val control2 = Point(
            (start.x + dx * control2T + normalX * control2Offset).roundToInt(),
            (start.y + dy * control2T + normalY * control2Offset).roundToInt(),
        )

        val path = ArrayList<Point>(sampleCount + 1)
        for (index in 0..sampleCount) {
            if (index == 0) {
                path.add(Point(start.x, start.y))
                continue
            }
            if (index == sampleCount) {
                path.add(Point(end.x, end.y))
                continue
            }

            val rawT = index.toDouble() / sampleCount
            val t = rawT * rawT * (3.0 - 2.0 * rawT)
            val oneMinusT = 1.0 - t
            val bezierX = oneMinusT * oneMinusT * oneMinusT * start.x +
                3.0 * oneMinusT * oneMinusT * t * control1.x +
                3.0 * oneMinusT * t * t * control2.x +
                t * t * t * end.x
            val bezierY = oneMinusT * oneMinusT * oneMinusT * start.y +
                3.0 * oneMinusT * oneMinusT * t * control1.y +
                3.0 * oneMinusT * t * t * control2.y +
                t * t * t * end.y
            val smoothJitter = sin(PI * rawT) * (
                0.55 * sin(2.0 * PI * rawT + phase1) +
                    0.45 * sin(3.0 * PI * rawT + phase2)
                ) * localJitter
            val point = Point(
                (bezierX + normalX * smoothJitter).roundToInt(),
                (bezierY + normalY * smoothJitter).roundToInt(),
            )
            if (path.last() != point) path.add(point)
        }
        return path
    }

    private fun moveNativeAlongCurve(
        start: Point,
        end: Point,
        hwnd: HWND?,
        mouseMode: Int,
    ) {
        val path = buildSmoothMousePath(start, end)
        var previous = path.first()
        path.drop(1).forEach { point ->
            if (previous == point) return@forEach
            CSystemDll.INSTANCE.simulateHumanMoveMouse(
                previous.x,
                previous.y,
                point.x,
                point.y,
                hwnd,
                mouseMovePauseStep,
                mouseMode,
            )
            SystemUtil.delay(RandomUtil.getMouseStepDelay())
            previous = point
        }
    }

    private fun moveRobotAlongCurve(robot: Robot, target: Point): Int {
        val current = MouseInfo.getPointerInfo()?.location ?: Point(target.x, target.y)
        val path = buildSmoothMousePath(current, target)
        path.drop(1).forEach { point ->
            robot.mouseMove(point.x, point.y)
            SystemUtil.delay(RandomUtil.getMouseStepDelay())
        }
        return path.size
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
        mouseMode: Int = effectiveMouseMode(),
    ) {
        val environmentValid = validateEnv(hwnd)
        if (e2eInputEnabled()) {
            log.info {
                "E2E_INPUT_CLICK_ATTEMPT pos=(${pos.x},${pos.y}) hwnd=$hwnd hwndValid=${hwndIsValid(hwnd)} " +
                    "foreground=skipped-native-check mode=$mouseMode working=${WorkTimeListener.working} " +
                    "mouseEnabled=${ConfigUtil.getBoolean(ConfigEnum.ENABLE_MOUSE)} envValid=$environmentValid"
            }
        }
        if (!environmentValid) {
            if (e2eInputEnabled()) log.warn { "E2E_INPUT_CLICK_SKIPPED envValid=false pos=$pos hwnd=$hwnd" }
            return
        }
        if (validatePoint(pos)) {
            val lockAcquired = if (e2eInputEnabled()) {
                log.info { "E2E_INPUT_LOCK_WAIT pos=(${pos.x},${pos.y})" }
                try {
                    DRIVER_LOCK.tryLock(3000, TimeUnit.MILLISECONDS)
                } catch (error: InterruptedException) {
                    Thread.currentThread().interrupt()
                    log.error(error) { "E2E_INPUT_LOCK_INTERRUPTED pos=(${pos.x},${pos.y})" }
                    false
                }
            } else {
                DRIVER_LOCK.lock()
                true
            }
            if (!lockAcquired) {
                if (e2eInputEnabled()) {
                    log.error { "E2E_INPUT_LOCK_TIMEOUT pos=(${pos.x},${pos.y})" }
                }
                return
            }
            try {
                if (!WorkTimeListener.working && !ScriptStatus.testMode) return

                if (e2eInputEnabled() && hwnd != null && clickWithE2ERobot(pos, hwnd)) {
                    savePos(pos)
                    return
                }

                if (e2eInputEnabled()) {
                    // Never call CSystemDll from the E2E harness.  A failure
                    // in that native path can disappear the whole JVM with no
                    // Java exception, which was the signature under test.
                    if (Thread.currentThread().isInterrupted ||
                        Mode.currMode !== ModeEnum.GAMEPLAY ||
                        !WarEx.war.isMyTurn
                    ) {
                        log.info {
                            "E2E_INPUT_SKIPPED_PHASE_CHANGED pos=(${pos.x},${pos.y}) hwnd=$hwnd"
                        }
                    } else {
                        log.error {
                            "E2E_INPUT_FAILED_NO_NATIVE_FALLBACK pos=(${pos.x},${pos.y}) hwnd=$hwnd"
                        }
                    }
                    return
                }

                if (prevPoint != pos) {
                    moveNativeAlongCurve(prevPoint, pos, hwnd, mouseMode)
                }
                CSystemDll.INSTANCE.leftClick(pos.x.toLong(), pos.y.toLong(), hwnd, mouseMode)
                if (e2eInputEnabled()) {
                    log.info { "E2E_INPUT_NATIVE_SENT pos=(${pos.x},${pos.y}) hwnd=$hwnd mode=$mouseMode" }
                }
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
        mouseMode: Int = effectiveMouseMode(),
    ) {
        if (!validateEnv(hwnd) || Mode.currMode !== ModeEnum.GAMEPLAY) return

        if (validatePoint(pos)) {
            DRIVER_LOCK.lock()
            try {
                if ((!WorkTimeListener.working || Mode.currMode !== ModeEnum.GAMEPLAY) && !ScriptStatus.testMode) return

                if (e2eInputEnabled() && hwnd != null && clickWithE2ERobot(pos, hwnd, InputEvent.BUTTON3_DOWN_MASK)) {
                    savePos(pos)
                    return
                }
                if (e2eInputEnabled()) return

                if (prevPoint != pos) {
                    moveNativeAlongCurve(prevPoint, pos, hwnd, mouseMode)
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
        mouseMode: Int = effectiveMouseMode(),
    ) {
        if (!validateEnv(hwnd)) return

        DRIVER_LOCK.lock()
        try {
            if (!WorkTimeListener.working && !ScriptStatus.testMode) return

            if (validatePoint(startPos)) {
                val requestedStart = startPos!!
                if (prevPoint != requestedStart) {
                    moveNativeAlongCurve(prevPoint, requestedStart, hwnd, mouseMode)
                }
                if (validatePoint(endPos) && requestedStart != endPos) {
                    SystemUtil.delayShort()
                    moveNativeAlongCurve(requestedStart, endPos, hwnd, mouseMode)
                    savePos(endPos)
                }
            } else if (validatePoint(prevPoint) && prevPoint != endPos) {
                moveNativeAlongCurve(prevPoint, endPos, hwnd, mouseMode)
                savePos(endPos)
            }
        } finally {
            DRIVER_LOCK.unlock()
        }
    }
}

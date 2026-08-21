package club.xiaojiawei.hsscript.status

import club.xiaojiawei.hsscript.bean.single.WarEx
import club.xiaojiawei.hsscript.listener.log.PowerLogListener
import club.xiaojiawei.hsscript.listener.WorkTimeListener
import club.xiaojiawei.hsscript.strategy.AbstractPhaseStrategy
import club.xiaojiawei.hsscript.utils.GameUtil
import club.xiaojiawei.hsscriptbase.config.log
import club.xiaojiawei.hsscriptbase.enums.WarPhaseEnum

/**
 * Low-noise process/window heartbeat used to distinguish a hidden JavaFX
 * window from a terminated JVM or an unhandled worker-thread failure.
 */
object LifecycleTrace {
    private const val GAME_OVER_STUCK_TIMEOUT_MS = 30_000L

    @Volatile
    private var mainWindowShowing = false

    @Volatile
    private var running = false

    private var gameOverStuckSince = 0L
    private var gameOverStuckLogPosition = Long.MIN_VALUE
    private var gameOverRecoveryRequested = false

    fun start() {
        if (running) return
        running = true
        Thread {
            var lastState = ""
            while (running) {
                detectStuckGameOver()
                val state = snapshot()
                if (state != lastState) {
                    log.info { "LIFECYCLE_STATE $state" }
                    lastState = state
                } else {
                    log.info { "LIFECYCLE_HEARTBEAT $state" }
                }
                try {
                    Thread.sleep(10_000)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@Thread
                }
            }
        }.apply {
            name = "Lifecycle Monitor"
            isDaemon = true
            start()
        }
        mark("monitor-started")
    }

    fun stop(reason: String) {
        running = false
        mark("monitor-stop reason=$reason")
    }

    fun markMainWindow(showing: Boolean, reason: String) {
        mainWindowShowing = showing
        mark("main-window showing=$showing reason=$reason")
    }

    fun mark(reason: String) {
        log.info { "LIFECYCLE_EVENT pid=${ProcessHandle.current().pid()} reason=$reason" }
    }

    /**
     * Process liveness is not enough: a JavaFX window can remain visible while
     * the phase machine is wedged.  A GAME_OVER state with no active war and
     * an unchanged Power.log cursor for 30 seconds is an actionable anomaly.
     * In E2E mode, schedule the bounded stale-result-page recovery task once.
     */
    private fun detectStuckGameOver() {
        val phase = WarEx.war.currentPhase
        val position = PowerLogListener.logFile?.getPosition() ?: Long.MIN_VALUE
        if (phase != WarPhaseEnum.GAME_OVER || WarEx.inWar || position == Long.MIN_VALUE) {
            gameOverStuckSince = 0L
            gameOverStuckLogPosition = Long.MIN_VALUE
            gameOverRecoveryRequested = false
            return
        }

        val now = System.currentTimeMillis()
        if (gameOverStuckLogPosition != position) {
            gameOverStuckLogPosition = position
            gameOverStuckSince = now
            gameOverRecoveryRequested = false
            return
        }
        if (gameOverStuckSince == 0L) gameOverStuckSince = now

        val stuckFor = now - gameOverStuckSince
        if (stuckFor >= GAME_OVER_STUCK_TIMEOUT_MS && !gameOverRecoveryRequested) {
            gameOverRecoveryRequested = true
            log.warn {
                "LIFECYCLE_ANOMALY phase=GAME_OVER inWar=false " +
                    "powerLogPosition=$position stuckForMs=$stuckFor " +
                    "replaying=${PowerLogListener.replayingExistingLog}"
            }
            if (System.getProperty("hs.script.e2e") == "true") {
                runCatching { GameUtil.dismissStaleGameEndScreen() }
                    .onFailure { error ->
                        log.warn(error) { "LIFECYCLE_ANOMALY stale-result recovery scheduling failed" }
                    }
            }
        }
    }

    private fun snapshot(): String = runCatching {
        val powerLog = PowerLogListener.logFile
        val logState = if (powerLog == null) {
            "logFile=none"
        } else {
            "logFile=${powerLog.path()} logPos=${powerLog.getPosition()} logLen=${powerLog.length()}"
        }
        "pid=${ProcessHandle.current().pid()} " +
            "pause=${PauseStatus.isPause} " +
            "working=${WorkTimeListener.working} " +
            "mainWindowShowing=$mainWindowShowing " +
            "mode=${Mode.currMode?.name ?: "NONE"} " +
            "inWar=${WarEx.inWar} " +
            "warPhase=${WarEx.war.currentPhase.name} " +
            "myTurn=${WarEx.war.isMyTurn} " +
            "phaseDealing=${AbstractPhaseStrategy.dealing} " +
            "replaying=${PowerLogListener.replayingExistingLog} " +
            logState + " " +
            "warCount=${WarEx.warCount}"
    }.getOrElse { "pid=${ProcessHandle.current().pid()} snapshotError=${it.javaClass.simpleName}:${it.message}" }
}

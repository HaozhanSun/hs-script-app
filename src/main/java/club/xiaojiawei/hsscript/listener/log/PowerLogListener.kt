package club.xiaojiawei.hsscript.listener.log

import club.xiaojiawei.hsscript.bean.single.WarEx
import club.xiaojiawei.hsscript.consts.GAME_WAR_LOG_NAME
import club.xiaojiawei.hsscript.core.Core
import club.xiaojiawei.hsscript.listener.WorkTimeListener
import club.xiaojiawei.hsscript.status.PauseStatus
import club.xiaojiawei.hsscript.status.ScriptStatus
import club.xiaojiawei.hsscript.strategy.AbstractPhaseStrategy
import club.xiaojiawei.hsscript.strategy.DeckStrategyActuator
import club.xiaojiawei.hsscript.strategy.phase.ReplaceCardPhaseStrategy
import club.xiaojiawei.hsscript.utils.PowerLogUtil
import club.xiaojiawei.hsscriptbase.config.log
import club.xiaojiawei.hsscriptbase.enums.StepEnum
import club.xiaojiawei.hsscriptbase.enums.WarPhaseEnum
import club.xiaojiawei.hsscriptcardsdk.status.WAR
import java.util.concurrent.TimeUnit

/**
 * 对局日志监听器
 * @author 肖嘉威
 * @date 2023/7/5 20:40
 */
object PowerLogListener :
    AbstractLogListener(GAME_WAR_LOG_NAME, 0, 50L, TimeUnit.MILLISECONDS) {

    private val war = WAR

    /** True while an E2E watchdog restart is rebuilding the live game model. */
    @Volatile
    var replayingExistingLog: Boolean = false

    private const val RESERVE_SIZE_B = 4 * 1024 * 1024

    override fun dealOldLog() {
        WarEx.reset()
        PowerLogUtil.resetPendingTagChanges()

        logFile?.let {
            if (System.getProperty("hs.script.e2e") == "true") {
                // A watchdog restart must reconstruct the current game before
                // consuming new lines; otherwise the phase machine starts at
                // DRAWN_INIT_CARD with no player mapping and never reaches
                // the live turn handler. The actuator guards below make this
                // replay state-only and prevent duplicate UI clicks.
                replayingExistingLog = true
                try {
                    log.info { "E2E恢复：从Power.log开头回放当前对局状态" }
                    it.seek(0)
                    dealNewLog()
                } finally {
                    replayingExistingLog = false
                    if (war.currentPhase == WarPhaseEnum.REPLACE_CARD) {
                        ReplaceCardPhaseStrategy.resumeAfterExistingLogReplay()
                    } else {
                        ReplaceCardPhaseStrategy.discardAfterExistingLogReplay()
                    }
                    DeckStrategyActuator.resumeAfterExistingLogReplay()
                    log.info {
                        "E2E恢复完成：当前阶段=${war.currentPhase.comment}，当前步骤=${war.currentTurnStep}"
                    }
                }
            } else {
                it.seek(it.length())
            }
        }
    }

    override fun dealNewLog() {
        // During an E2E watchdog restart this method is also used to rebuild
        // the in-memory model from the beginning of Power.log.  The normal
        // listener intentionally yields while a phase handler is working, but
        // applying that gate during replay stops at the first historical turn
        // and later replays old GAME_OVER/matchmaking lines as if they were
        // live input.  That creates duplicate queues, false results, and can
        // make the app appear to close or restart by itself.  Replay must read
        // through EOF; the live scheduled listener keeps the normal gate.
        while (!PauseStatus.isPause && WorkTimeListener.working &&
            (replayingExistingLog || !AbstractPhaseStrategy.dealing)
        ) {
            logFile?.let {
                val line = it.readLine()
                if (line == null) {
                    return@dealNewLog
                } else if (PowerLogUtil.isRelevance(line)) {
                    resolveLog(line)
                }
            } ?: return
        }
    }

    private fun resolveLog(line: String) {
        when (war.currentPhase) {
            WarPhaseEnum.FILL_DECK -> {
                WarPhaseEnum.FILL_DECK.phaseStrategy?.deal(line)
            }

            WarPhaseEnum.GAME_OVER -> {
                WarPhaseEnum.GAME_OVER.phaseStrategy?.deal(line)
            }

            else -> war.currentPhase.phaseStrategy?.deal(line)
        }
        if (war.currentTurnStep == StepEnum.FINAL_GAMEOVER) {
            war.currentPhase = WarPhaseEnum.GAME_OVER
        }
    }

    fun checkPowerLogSize(): Boolean {
        val logFile = logFile
        logFile ?: return false

        if (ScriptStatus.maxLogSizeB > 0 && logFile.length() + RESERVE_SIZE_B >= ScriptStatus.maxLogSizeB) {
            log.info { "${GAME_WAR_LOG_NAME}即将达到" + (ScriptStatus.maxLogSizeKB) + "KB，准备重启游戏" }
            Core.restart()
            return false
        }
        return true
    }

}

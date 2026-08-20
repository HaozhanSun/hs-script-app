package club.xiaojiawei.hsscript.strategy

import club.xiaojiawei.hsscript.enums.ConfigEnum
import club.xiaojiawei.hsscript.listener.log.PowerLogListener
import club.xiaojiawei.hsscript.status.DeckStrategyManager
import club.xiaojiawei.hsscript.status.E2ETrace
import club.xiaojiawei.hsscript.status.Mode
import club.xiaojiawei.hsscript.status.PauseStatus
import club.xiaojiawei.hsscript.utils.ConfigUtil
import club.xiaojiawei.hsscript.utils.GameUtil
import club.xiaojiawei.hsscript.utils.SystemUtil
import club.xiaojiawei.hsscript.utils.go
import club.xiaojiawei.hsscriptbase.config.log
import club.xiaojiawei.hsscriptbase.enums.ModeEnum
import club.xiaojiawei.hsscriptbase.enums.StepEnum
import club.xiaojiawei.hsscriptbase.util.RandomUtil
import club.xiaojiawei.hsscriptbase.util.isFalse
import club.xiaojiawei.hsscriptbase.util.isTrue
import club.xiaojiawei.hsscriptcardsdk.bean.Card
import club.xiaojiawei.hsscriptcardsdk.bean.isValid
import club.xiaojiawei.hsscriptcardsdk.bean.safeRun
import club.xiaojiawei.hsscriptcardsdk.data.COIN_CARD_ID
import club.xiaojiawei.hsscriptcardsdk.data.BaseData
import club.xiaojiawei.hsscriptcardsdk.status.WAR
import club.xiaojiawei.hsscriptstrategysdk.TimelineEvent
import club.xiaojiawei.hsscriptbase.enums.WarPhaseEnum

/**
 * 卡牌策略执行器
 * @author 肖嘉威
 * @date 2022/11/29 17:29
 */
object DeckStrategyActuator {

    private val war = WAR

    fun reset() {
        DeckStrategyManager.currentDeckStrategy?.reset()
        checkSurrender()
    }

    fun randEmoji() {
        if (PowerLogListener.replayingExistingLog) return
        if (!canExec()) return

        (RandomUtil.nextBoolean()).isTrue {
            (RandomUtil.nextBoolean()).isTrue {
                GameUtil.sendThankEmoji()
            }.isFalse {
                GameUtil.sendGreetEmoji()
            }
        }
    }

    /**
     * 非本人回合随机做点事情
     */
    fun randomDoSomething() {
        if (PowerLogListener.replayingExistingLog) return
        if (!canExec()) return

        if (RandomUtil.nextBoolean()) {
            log.info { "随机做点事情" }
            SystemUtil.delay(RandomUtil.getRandomAround(2_000, 250))
            val minTime = 5000
            val maxTime = 12000
            while (!PauseStatus.isPause && !war.isMyTurn && !Thread.interrupted() && Mode.currMode === ModeEnum.GAMEPLAY) {
                var toList = war.rival.playArea.cards.toList()
                for (card in toList) {
                    if (RandomUtil.nextBoolean()) {
                        card.action.lClick()
                        log.info { "点击敌方战场卡牌：${card}" }
                    }
                    SystemUtil.delay(minTime, maxTime)
                }
                SystemUtil.delay(minTime, maxTime)
                if (RandomUtil.nextBoolean()) {
                    war.rival.playArea.hero?.action?.lClick()
                    log.info { "点击敌方英雄" }
                }
                SystemUtil.delay(minTime, maxTime)
                if (RandomUtil.nextBoolean()) {
                    war.rival.playArea.power?.action?.lClick()
                    log.info { "点击敌方英雄技能" }
                }
                SystemUtil.delay(minTime, maxTime)
                toList = war.me.playArea.cards.toList()
                for (card in toList) {
                    if (RandomUtil.nextBoolean()) {
                        card.action.lClick()
                        log.info { "点击我方战场卡牌：${card}" }
                    }
                    SystemUtil.delay(minTime, maxTime)
                }
                SystemUtil.delay(minTime, maxTime)
            }
        }
    }

    fun changeCard(): Boolean {
        log.info { "收到自动换牌执行请求" }
        if (!ConfigUtil.getBoolean(ConfigEnum.STRATEGY)) {
            log.warn { "自动换牌请求被跳过：策略执行开关未开启" }
            return false
        }

        // The INPUT event can arrive while the initial hand/player model is
        // still being populated. Wait first, then validate the live state;
        // checking validPlayer() before this delay can make the thread exit
        // before it ever clicks the mulligan UI.
        val distortionEnabled = ConfigUtil.getBoolean(ConfigEnum.DISTORTION)
        val mulliganDelay = RandomUtil.getMulliganDelay(distortionEnabled)
        log.info { "自动换牌等待${mulliganDelay}毫秒（畸变：$distortionEnabled）" }
        SystemUtil.delay(mulliganDelay)
        val canExecute = canExec()
        log.info { "自动换牌延迟结束，当前状态可执行：$canExecute" }
        if (!canExecute) {
            log.warn { "自动换牌请求被跳过：延迟后当前策略不可执行" }
            return false
        }

        if (PauseStatus.isPause) return false
        log.info { "执行换牌策略" }
        war.run {
            log.info { "1号玩家牌库数量：" + player1.deckArea.cards.size }
            log.info { "2号玩家牌库数量：" + player2.deckArea.cards.size }
        }

        val me = war.me
        try {
            val copyHandCards = HashSet(me.handArea.cards)
            copyHandCards.removeIf { it.cardId == COIN_CARD_ID }

            val activeStrategy = DeckStrategyManager.currentDeckStrategy
            activeStrategy?.executeChangeCard(copyHandCards)

            // The public base strategies implement this same rule, but a
            // strategy plugin can accidentally leave an expensive card in
            // the keep set. Keep the normal mulligan contract at the
            // actuator boundary for every normal game: cards costing 3+
            // are always replaced and cards costing 0-2 are always kept.
            // The surrender strategy is intentionally exempt because it
            // does not need a playable opening hand and immediately concedes.
            val isSurrenderStrategy = activeStrategy?.name() == "秒投策略"
            if (!isSurrenderStrategy) {
                val forcedExpensiveCards = copyHandCards.filter { it.cost > 2 }
                if (forcedExpensiveCards.isNotEmpty()) {
                    forcedExpensiveCards.forEach(copyHandCards::remove)
                    log.warn {
                        "换牌规则：正常局强制换掉费用>2的${forcedExpensiveCards.size}张牌，费用<=2保留"
                    }
                }
            }
            log.info {
                val policy = when {
                    isSurrenderStrategy -> "秒投策略不换牌"
                    BaseData.enableChangeWeight -> "按换牌权重"
                    else -> "费用>2换掉、费用<=2保留"
                }
                "换牌规则：策略=${activeStrategy?.name() ?: "无"}，$policy"
            }
            val cardsToReplace = me.handArea.cards.filter { card ->
                card.cardId != COIN_CARD_ID && !copyHandCards.contains(card)
            }
            val cardsToKeep = me.handArea.cards.filter { card ->
                card.cardId != COIN_CARD_ID && copyHandCards.contains(card)
            }
            log.info {
                "换牌选择：换掉=${cardsToReplace.joinToString { mulliganCardLabel(it) }}；" +
                    "保留=${cardsToKeep.joinToString { mulliganCardLabel(it) }}"
            }
            for (i in me.handArea.cards.indices) {
                val card = me.handArea.cards[i]
                if (card.cardId == COIN_CARD_ID) continue
                if (!copyHandCards.contains(card)) {
                    log.info {
                        "换掉起始卡牌：【entityId:${card.entityId}，entityName:${card.entityName}，" +
                            "cardId:${card.cardId}，cost=${card.cost}】"
                    }
                    // Mulligan cards are in the player's fanned hand, not in
                    // the three/four-card discover layout.  The old call to
                    // chooseDiscoverCard() clicked the discover coordinates,
                    // so the log claimed a mulligan while the hand remained
                    // unchanged. Use the hand layout for the current hand
                    // size and record the exact click target.
                    val handSize = me.handArea.cardSize()
                    log.info {
                        "MULLIGAN_ACTION cardId=${card.cardId} cost=${card.cost} " +
                            "index=$i handSize=$handSize target=MY_HAND_CARD"
                    }
                    GameUtil.getMyHandCardRect(i, handSize).lClick()
                    SystemUtil.delayShortMedium()
                }
            }
            log.info {
                "MULLIGAN_DECISION_SUBMITTED replace=${cardsToReplace.size} " +
                    "keep=${cardsToKeep.size} rule=cost>2-replace,cost<=2-keep"
            }
            log.info { "执行换牌策略完毕" }
            checkSurrender()
            return true
        } finally {
            // The game can leave MULLIGAN immediately after the selected
            // cards are submitted. The phase transition cancels this worker,
            // so cleanup clicks must not turn an already completed mulligan
            // into a failed action or prevent the E2E milestone from being
            // recorded.
            try {
                for (i in 0..2) {
                    if (Thread.currentThread().isInterrupted) break
                    GameUtil.CONFIRM_RECT.lClick(false)
                    SystemUtil.delayShort()
                }
                if (!Thread.currentThread().isInterrupted) {
                    GameUtil.CENTER_RECT.lClick(false)
                }
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                log.info { "换牌确认清理在回合切换时被中断，按已完成处理" }
            } catch (t: Throwable) {
                log.warn(t) { "换牌确认清理失败，保留已提交的换牌结果" }
            }
        }
    }

    fun outCard() {
        if (!canExec()) return

        E2ETrace.markOutCardStarted()

        if (PowerLogListener.replayingExistingLog) {
            log.info { "E2E恢复回放：跳过历史出牌与回合收尾点击" }
            return
        }


        if (Mode.currMode !== ModeEnum.GAMEPLAY) {
            log.warn { "没有处于${ModeEnum.GAMEPLAY.comment}，但试图执行出牌方法，如脚本运行不正常请提交issue并附带游戏日志【${PowerLogListener.logFile?.path()}】" }
        }

        val surrenderNumber = ConfigUtil.getInt(ConfigEnum.OVER_TURN_SURRENDER)

        if (surrenderNumber >= 0 && war.me.turn >= surrenderNumber) {
            log.info { "到达投降回合-[${surrenderNumber}]" }
            GameUtil.surrender()
            return
        }

        // 等待动画结束
        SystemUtil.delay(RandomUtil.getTurnStartDelay())
        if (!war.isMyTurn || PauseStatus.isPause) return

        // The E2E runner must verify the complete game-over path without
        // depending on an opponent or an expensive late-game search. This is
        // deliberately opt-in and never affects normal runs.
        if (System.getProperty("hs.script.e2e.surrender-after-out-card") == "true") {
            log.info { "E2E专用：已进入有效我方出牌阶段，执行脚本投降以完成对局闭环" }
            GameUtil.surrender()
            return
        }

        log.info { "执行出牌策略" }

        try {
            war.me.safeRun {
                log.info { "回合开始可用水晶数：" + it.usableResource }
            }
            val strategy = DeckStrategyManager.currentDeckStrategy
            log.info { "开始调用卡组策略：${strategy?.name() ?: "无"}" }
            try {
                strategy?.executeOutCard()
                log.info { "执行出牌策略完毕" }
                checkSurrender()
            } catch (t: Throwable) {
                // A strategy/plugin must not strand the game on our turn.
                // Keep the common cleanup/end-turn path alive and retain the
                // original failure in the script log for diagnosis.
                if (isExpectedTurnExit(t)) {
                    log.info { "回合已在策略执行期间结束，跳过剩余出牌动作" }
                } else {
                    log.error(t) { "执行出牌策略异常，继续执行回合收尾" }
                }
            }
        } finally {
            runCatching {
                GameUtil.cancelAction()
                for (i in 0 until 20) {
                    if (!war.isMyTurn) break
                    if (i > 3) {
                        GameUtil.getThreeDiscoverCardRect(0).lClick()
                        SystemUtil.delayShortMedium()
                    }
                    GameUtil.lClickTurnOver(false)
                    SystemUtil.delayShortMedium()
                }
            }.onFailure {
                if (isExpectedTurnExit(it)) {
                    log.info { "回合收尾随阶段切换中断，按正常结束处理" }
                } else {
                    log.error(it) { "回合收尾操作异常" }
                }
            }
        }
    }

    private fun isExpectedTurnExit(t: Throwable): Boolean =
        t is InterruptedException ||
            t is java.util.concurrent.CancellationException ||
            Thread.currentThread().isInterrupted ||
            !war.isMyTurn ||
            Mode.currMode !== ModeEnum.GAMEPLAY

    fun resumeAfterExistingLogReplay() {
        if (PowerLogListener.replayingExistingLog
            || war.currentPhase !== WarPhaseEnum.GAME_TURN
            || war.currentTurnStep !== StepEnum.MAIN_ACTION
            || war.currentPlayer !== war.me
            || !war.me.isValid()
        ) {
            return
        }

        war.isMyTurn = true
        E2ETrace.markOurTurnSeen()
        log.info { "E2E恢复回放完成：当前仍是我方行动阶段，补执行一次出牌策略" }
        go {
            outCard()
        }
    }

    fun discoverChooseCard(cards: List<Card>) {
        if (!canExec()) return

        if (PowerLogListener.replayingExistingLog) {
            log.info { "E2E恢复回放：跳过历史发现选牌点击" }
            return
        }

        log.info { "执行发现选牌策略" }

        SystemUtil.delayMedium()
        var index = -1
        try {
            index = (DeckStrategyManager.currentDeckStrategy?.executeDiscoverChooseCard(*cards.toTypedArray())
                ?: 0).coerceIn(0, cards.size - 1)
        } catch (e: Exception) {
            log.error(e) { "执行发现选择策略异常" }
        } finally {
            if (index == -1) {
                index = 0
                GameUtil.chooseDiscoverCard(index, cards.size)
            }
        }
        val card = cards[index]
        war.me.let {
            GameUtil.chooseDiscoverCard(index, cards.size)
            SystemUtil.delayShort()
        }
        log.info { "执行发现选牌策略完毕，选择第${index + 1}张，${card}" }

        checkSurrender()
    }

    fun chooseTimeLine(timeLineEvent: TimelineEvent) {
        if (!canExec()) return

        if (PowerLogListener.replayingExistingLog) {
            log.info { "E2E恢复回放：跳过历史时间线点击" }
            return
        }

        log.info { "执行时间线选择" }

        SystemUtil.delayMedium()
        try {
            DeckStrategyManager.currentDeckStrategy?.execChooseTimeLine(timeLineEvent)
        } catch (e: Exception) {
            log.error(e) { "执行时间线选择异常" }
        }

        if (timeLineEvent.isKeepTime()) GameUtil.keepTimeline() else {
            GameUtil.rewindTimeline()
            SystemUtil.delayHuge()
        }

        log.info { "执行时间线选择完毕，选择${timeLineEvent.chooseEventCard}" }

        checkSurrender()
    }

    private fun canExec(): Boolean {
        return ConfigUtil.getBoolean(ConfigEnum.STRATEGY) && validPlayer() && !checkSurrender()
    }

    private fun validPlayer(): Boolean {
        if (!war.rival.isValid() && war.me.isValid()) {
            log.warn { "玩家无效" }
            return false
        }
        return true
    }

    /**
     * Keep the operational mulligan summary on one line. Hearthstone often
     * reports hidden cards as UNKNOWN ENTITY with embedded newlines; logging
     * that raw value makes the UI look like a burst of unrelated errors.
     * The full card/entity details remain in the file log from the per-card
     * diagnostic below.
     */
    private fun mulliganCardLabel(card: Card): String {
        val cardId = card.cardId.ifBlank { "UNKNOWN" }
        val name = card.entityName.replace(Regex("\\s+"), " ").trim()
        val displayName = if (name.isBlank() || name.startsWith("UNKNOWN ENTITY")) {
            cardId
        } else {
            "$name/$cardId"
        }
        return "$displayName(cost=${card.cost})"
    }

    private fun checkSurrender(): Boolean {
        DeckStrategyManager.currentDeckStrategy?.let {
            if (it.needSurrender) {
                go {
                    log.info { "策略请求投降" }
                    GameUtil.surrender()
                }
                it.needSurrender = false
                return true
            }
        }
        return false
    }

}

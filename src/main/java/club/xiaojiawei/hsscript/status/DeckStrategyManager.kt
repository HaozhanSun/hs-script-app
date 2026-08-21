package club.xiaojiawei.hsscript.status

import club.xiaojiawei.hsscript.enums.ConfigEnum
import club.xiaojiawei.hsscript.bean.single.WarEx
import club.xiaojiawei.hsscript.listener.WorkTimeListener
import club.xiaojiawei.hsscript.status.PluginManager.DECK_STRATEGY_PLUGINS
import club.xiaojiawei.hsscript.status.PluginManager.loadDeckProperty
import club.xiaojiawei.hsscript.utils.ConfigUtil
import club.xiaojiawei.hsscript.utils.SystemUtil
import club.xiaojiawei.hsscriptbase.config.log
import club.xiaojiawei.hsscriptbase.enums.RunModeEnum
import club.xiaojiawei.hsscriptpluginsdk.bean.PluginWrapper
import club.xiaojiawei.hsscriptstrategysdk.DeckStrategy
import javafx.beans.property.ObjectProperty
import javafx.beans.property.SimpleObjectProperty
import javafx.beans.value.ObservableValue
import javafx.collections.FXCollections
import javafx.collections.ObservableSet
import java.util.stream.Stream

/**
 * @author 肖嘉威
 * @date 2024/9/7 15:17
 */
object DeckStrategyManager {

    /**
     * 当前卡组策略
     */
    val currentDeckStrategyProperty: ObjectProperty<DeckStrategy?> = SimpleObjectProperty()
    val currentRunModeProperty: ObjectProperty<RunModeEnum?> = SimpleObjectProperty()

    /**
     * The strategy selected by the user remains in currentDeckStrategyProperty.
     * This field is the strategy actually used by the current game when the
     * play-one/surrender-one pattern is enabled.
     */
    private var activeGameStrategy: DeckStrategy? = null
    /** The last real game number for which beginGame selected a strategy. */
    private var lastSelectedGameNumber = -1

    var currentDeckStrategy
        set(value) = currentDeckStrategyProperty.set(value)
        get():DeckStrategy? {
            return activeGameStrategy ?: configuredDeckStrategy()
        }

    var currentRunMode
        set(value) = currentRunModeProperty.set(value)
        get():RunModeEnum? {
            if (ConfigUtil.getBoolean(ConfigEnum.WORK_TIME_RULE_HIGH_PRIORITY)) {
                return WorkTimeListener.closestWorkTimeRule?.runMode
            }
            return currentRunModeProperty.get()
        }

    /**
     * 所有卡组策略
     */
    val deckStrategies: ObservableSet<DeckStrategy> = FXCollections.observableSet()

    /**
     * Select the strategy for a newly created game. The normal strategy is
     * never modified; on alternating games the existing surrender strategy is
     * selected as the active strategy instead.
     */
    @Synchronized
    fun beginGame() {
        val configuredStrategy = configuredDeckStrategy()
        val e2eAlternateDisabled = System.getProperty("hs.script.e2e.disable-alternate") == "true"
        if (e2eAlternateDisabled || !ConfigUtil.getBoolean(ConfigEnum.ALTERNATE_PLAY_SURRENDER)) {
            activeGameStrategy = null
            lastSelectedGameNumber = -1
            if (e2eAlternateDisabled) {
                log.info { "E2E验证：暂时关闭打一投一，仅验证连续正常对局" }
            }
            return
        }

        // CREATE_GAME can be replayed more than once by the log listener and
        // a watchdog can rebuild the current game from existing Power.log
        // lines.  WarEx.warCount is the authoritative number of completed
        // games, so the next live game is always count + 1.
        val gameNumber = WarEx.warCount + 1
        if (lastSelectedGameNumber == gameNumber) return
        lastSelectedGameNumber = gameNumber

        val surrenderStrategy = deckStrategies.firstOrNull { it.name() == "秒投策略" }
        if (surrenderStrategy == null) {
            activeGameStrategy = configuredStrategy
            log.warn { "打一投一已启用，但未找到秒投策略，本局继续使用当前策略" }
            return
        }

        activeGameStrategy = if (gameNumber % 2 == 0) surrenderStrategy else configuredStrategy
        val activeName = activeGameStrategy?.name() ?: "无"
        log.info { "打一投一：第${gameNumber}局使用【$activeName】（已完成局数=${WarEx.warCount}）" }
    }

    /**
     * When the alternating controller is enabled, the normal game must be
     * allowed to run even if an unrelated global win-rate/streak guard is
     * configured.  The surrender game is still driven by 秒投策略 itself.
     * If 秒投策略 is unavailable, return false so the existing safety
     * limits continue to protect the run instead of silently disabling them.
     */
    fun isAlternateNormalGame(): Boolean {
        if (System.getProperty("hs.script.e2e.disable-alternate") == "true") return false
        if (!ConfigUtil.getBoolean(ConfigEnum.ALTERNATE_PLAY_SURRENDER)) return false
        val surrenderStrategy = deckStrategies.firstOrNull { it.name() == "秒投策略" } ?: return false
        return activeGameStrategy != null && activeGameStrategy !== surrenderStrategy
    }

    init {
        currentDeckStrategyProperty.addListener { _: ObservableValue<out DeckStrategy?>?, _: DeckStrategy?, newStrategy: DeckStrategy? ->
            if (newStrategy == null) {
                ConfigUtil.putString(ConfigEnum.DEFAULT_DECK_STRATEGY, "")
            } else if (ConfigUtil.getString(ConfigEnum.DEFAULT_DECK_STRATEGY) != newStrategy.id()
            ) {
                ConfigUtil.putString(ConfigEnum.DEFAULT_DECK_STRATEGY, newStrategy.id())
                val text = "挂机策略改为: ${newStrategy.name()}，模式: ${currentRunMode?.comment}"
                SystemUtil.notice(text)
                log.info { text }
                if (newStrategy.deckCode().isNotBlank()) {
                    log.info { "$" + newStrategy.deckCode() }
                }
            }
        }

        loadDeckProperty().addListener { _: ObservableValue<out Boolean>?, _: Boolean?, t1: Boolean ->
            if (t1) {
                reload()
            }
        }
    }

    private fun load(): List<DeckStrategy> {
        return DECK_STRATEGY_PLUGINS.values.stream()
            .flatMap { list: List<PluginWrapper<DeckStrategy>> -> list.stream() }
            .flatMap { deckPluginWrapper: PluginWrapper<DeckStrategy> ->
                if (!deckPluginWrapper.isListen) {
                    deckPluginWrapper.addEnabledListener { _: ObservableValue<out Boolean?>?, _: Boolean?, _: Boolean? ->
                        reload()
                    }
                }
                if (deckPluginWrapper.isEnabled()) deckPluginWrapper.spiInstance.stream()
                    .filter { deckStrategy: DeckStrategy ->
                        deckStrategy.pluginId = deckPluginWrapper.plugin.id()
                        deckStrategy.name().isNotBlank() && deckStrategy.id()
                            .isNotBlank() && deckStrategy.runModes.isNotEmpty()
                    } else Stream.empty()
            }.toList()
    }

    private fun configuredDeckStrategy(): DeckStrategy? {
        if (ConfigUtil.getBoolean(ConfigEnum.WORK_TIME_RULE_HIGH_PRIORITY)) {
            return WorkTimeListener.closestWorkTimeRule?.strategyId?.let { strategyId ->
                deckStrategies.find { it.id() == strategyId }
            }
        }
        return currentDeckStrategyProperty.get()
    }

    private fun reload() {
        log.info { "刷新策略库" }
        deckStrategies.clear()
        deckStrategies.addAll(load())
    }

}

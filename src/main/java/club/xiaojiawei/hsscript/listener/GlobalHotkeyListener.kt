package club.xiaojiawei.hsscript.listener

import club.xiaojiawei.hsscript.bean.HotKey
import club.xiaojiawei.hsscript.dll.CSystemDll
import club.xiaojiawei.hsscript.enums.ConfigEnum
import club.xiaojiawei.hsscriptbase.config.log
import club.xiaojiawei.hsscript.status.PauseStatus
import club.xiaojiawei.hsscript.utils.ConfigExUtil
import club.xiaojiawei.hsscript.utils.ConfigUtil
import club.xiaojiawei.hsscript.utils.SystemUtil
import club.xiaojiawei.hsscript.utils.runUI
import com.melloware.jintellitype.HotkeyListener
import com.melloware.jintellitype.JIntellitype
import com.melloware.jintellitype.JIntellitypeConstants
import java.awt.event.KeyEvent

/**
 * 热键监听器
 * @author 肖嘉威
 * @date 2022/12/11 11:23
 */
object GlobalHotkeyListener : HotkeyListener {

    private const val HOT_KEY_EXIT = 111

    private const val HOT_KEY_PAUSE = 222

    private const val HOT_KEY_CONSOLE = 333

    /** Fixed, explicit start shortcut. Unlike the configurable toggle, this never toggles by accident. */
    private const val HOT_KEY_START = 444

    /** Fixed, explicit pause shortcut. Unlike the configurable toggle, this never resumes by accident. */
    private const val HOT_KEY_PAUSE_ONLY = 555

    init {
        JIntellitype.getInstance().addHotKeyListener(this)
    }

    fun reload() {
        unregister()
        register()
    }

    private fun register() {
        if (JIntellitype.isJIntellitypeSupported()) {
            ConfigExUtil.getExitHotKey()?.let {
                if (it.keyCode != 0) {
                    JIntellitype.getInstance()
                        .registerHotKey(HOT_KEY_EXIT, it.modifier, it.keyCode)
                    log.info { "退出热键：$it" }
                }
            }
            ConfigExUtil.getPauseHotKey()?.let {
                if (it.keyCode != 0) {
                    JIntellitype.getInstance()
                        .registerHotKey(HOT_KEY_PAUSE, it.modifier, it.keyCode)
                    log.info { "开始/暂停热键：$it" }
                }
            }
            JIntellitype.getInstance().registerHotKey(HOT_KEY_START, 0, KeyEvent.VK_F1)
            JIntellitype.getInstance().registerHotKey(HOT_KEY_PAUSE_ONLY, 0, KeyEvent.VK_F2)
            log.info { "固定热键：F1开始脚本，F2暂停脚本" }
            if (ConfigUtil.getBoolean(ConfigEnum.ENABLE_CONSOLE_HOTKEY)){
                val hotKey = HotKey(JIntellitypeConstants.MOD_ALT, 'A'.code)
                JIntellitype.getInstance()
                    .registerHotKey(HOT_KEY_CONSOLE, hotKey.modifier, hotKey.keyCode)
                log.info { "控制台热键：${hotKey}" }
            }
        } else {
            log.warn { "当前系统不支持设置热键" }
        }
    }

    private fun unregister() {
        if (JIntellitype.isJIntellitypeSupported()) {
            JIntellitype.getInstance().unregisterHotKey(HOT_KEY_PAUSE)
            JIntellitype.getInstance().unregisterHotKey(HOT_KEY_EXIT)
            JIntellitype.getInstance().unregisterHotKey(HOT_KEY_START)
            JIntellitype.getInstance().unregisterHotKey(HOT_KEY_PAUSE_ONLY)
        }
    }

    /**
     * 快捷键组合键按键事件
     * @param i
     */
    override fun onHotKey(i: Int) {
        when (i) {
            HOT_KEY_EXIT -> {
                SystemUtil.notice("捕捉到热键，关闭程序")
                log.info { "捕捉到热键，关闭程序" }
                unregister()
                SystemUtil.shutdownSoft()
            }

            HOT_KEY_PAUSE -> {
                setPauseFromHotkey(!PauseStatus.isPause, "捕捉到开始/暂停热键")
            }

            HOT_KEY_START -> {
                setPauseFromHotkey(false, "捕捉到F1开始热键")
            }

            HOT_KEY_PAUSE_ONLY -> {
                setPauseFromHotkey(true, "捕捉到F2暂停热键")
            }

            HOT_KEY_CONSOLE -> {
                CSystemDll.INSTANCE.developer(true)
            }
        }
    }

    private fun setPauseFromHotkey(shouldPause: Boolean, message: String) {
        log.info { "$message，目标状态：${if (shouldPause) "暂停" else "开始"}" }
        if (PauseStatus.isPause == shouldPause) {
            log.info { "快捷键状态无需改变，脚本已经处于目标状态" }
            return
        }
        // PauseStatus is JavaFX-bound and its listeners update ToggleButtons. The
        // global-hotkey callback arrives on AWT's event thread, so the state change
        // must be marshalled to the JavaFX application thread.
        runUI {
            PauseStatus.isPause = shouldPause
        }
    }

    val launch: Unit by lazy {
        register()
    }

}

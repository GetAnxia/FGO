package com.fgo.auto.engine

import com.fgo.auto.LogBus
import com.fgo.auto.device.ShizukuController
import kotlinx.coroutines.delay

/**
 * MaaFgo-inspired Auto-Navigation & Lost-Screen Self-Recovery Handler (1280x720).
 * Instead of immediately pausing on unknown/unexpected screens (popups, disconnect dialogs,
 * wrong map), attempts graded recovery taps to return to Home / Quest Select and resume.
 */
class NavigationRecoveryHandler(
    private val device: ShizukuController
) {
    // 1280x720 canonical recovery points
    private val backTopLeft = 90 to 44
    private val closeTopRight = 1185 to 50
    private val closeBottomCenter = 640 to 650
    private val reconnectConfirm = 840 to 520
    private val homeMainQuestBanner = 980 to 210

    var recoveryAttempts = 0
        private set

    fun reset() {
        recoveryAttempts = 0
    }

    /**
     * Attempts one graded recovery step. Returns true if a recovery action was taken,
     * or false if max recovery attempts have been exhausted (caller should safe-pause).
     */
    suspend fun tryRecover(maxAttempts: Int = 3): Boolean {
        if (recoveryAttempts >= maxAttempts) return false
        recoveryAttempts++

        when (recoveryAttempts) {
            1 -> {
                LogBus.i("迷路自救 (1/$maxAttempts)：尝试关闭弹窗/确认重连")
                device.tap(reconnectConfirm.first, reconnectConfirm.second, jitterPx = 6)
                delay(400)
                device.tap(closeBottomCenter.first, closeBottomCenter.second, jitterPx = 8)
                delay(600)
            }
            2 -> {
                LogBus.i("迷路自救 (2/$maxAttempts)：尝试点击左上角返回或右上角关闭")
                device.tap(backTopLeft.first, backTopLeft.second, jitterPx = 5)
                delay(450)
                device.tap(closeTopRight.first, closeTopRight.second, jitterPx = 5)
                delay(600)
            }
            else -> {
                LogBus.i("迷路自救 (3/$maxAttempts)：尝试从主界面重新导航进本")
                device.tap(backTopLeft.first, backTopLeft.second, jitterPx = 5)
                delay(500)
                device.tap(homeMainQuestBanner.first, homeMainQuestBanner.second, jitterPx = 10)
                delay(800)
            }
        }
        return true
    }

    /**
     * Toggles the Storm Pod / Bond Teapot (星见茶壶) checkbox on the party confirmation screen
     * before tapping Start Quest (1280x720 canonical position).
     */
    suspend fun toggleBondTeapotBeforeStart() {
        LogBus.i("编队出击：自动勾选星见茶壶（羁绊茶壶）")
        device.tap(1020, 608, jitterPx = 4)
        delay(300)
    }
}

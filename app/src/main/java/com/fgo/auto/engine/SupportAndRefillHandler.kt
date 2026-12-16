package com.fgo.auto.engine

import com.fgo.auto.LogBus
import com.fgo.auto.device.ShizukuController
import com.fgo.auto.vision.TemplateMatcher
import kotlinx.coroutines.delay
import org.opencv.core.Mat

/**
 * Handles AP refill using the cheapest-first fallback chain from fgo_cn_1280x720.json:
 * copper_apple -> bronze_apple -> silver_apple -> gold_apple.
 */
class RefillHandler(
    private val device: ShizukuController,
    private val matcher: TemplateMatcher,
    private val config: FgoConfig
) {
    // 1280x720 coordinates (0.8x of calibrated 1600x900)
    private val okPoint = 839 to 584
    private val closePoint = 640 to 620
    private val goldPoint = 378 to 306
    private val silverPoint = 374 to 456
    private val bronzePoint = 374 to 326
    private val copperPoint = 378 to 474

    var refillsUsed: Int = 0
        private set

    suspend fun handleApRefill(settings: UserSettings): Boolean {
        if (!settings.refillEnabled) {
            LogBus.i("体力不足且未开启自动吃苹果，已暂停")
            return false
        }

        val chain = buildList {
            if (settings.useCopperApple) add(Triple("赤铜苹果", copperPoint, true))
            if (settings.useBronzeApple) add(Triple("青铜苹果", bronzePoint, true))
            if (settings.useSilverApple) add(Triple("白银苹果", silverPoint, false))
            if (settings.useGoldApple) add(Triple("黄金苹果", goldPoint, false))
        }

        if (chain.isEmpty()) {
            LogBus.i("未勾选任何可用苹果，暂停等待人工处理")
            return false
        }

        val confirmRule = config.getRuleByName("refill_confirm_decision")

        for ((name, pt, needScroll) in chain) {
            // Reset list to top first
            device.swipe(640, 220, 640, 560, 260)
            delay(350)

            if (needScroll) {
                device.swipe(640, 540, 640, 210, 300)
                delay(400)
            }

            LogBus.i("尝试使用 $name 回复体力")
            device.tap(pt.first, pt.second, jitterPx = 4)
            delay(650)

            val checkFrame = device.captureNormalized()
            val confirmed = if (checkFrame != null && confirmRule != null) {
                val res = matcher.matchRule(checkFrame, confirmRule)
                checkFrame.release()
                res.matched
            } else {
                checkFrame?.release()
                true
            }

            if (confirmed) {
                device.tap(okPoint.first, okPoint.second, jitterPx = 5)
                refillsUsed++
                LogBus.i("已确认使用 $name（本次累计吃苹果 $refillsUsed 次）")
                delay(1200)
                return true
            } else {
                LogBus.i("$name 不可用或数量为 0，尝试下一个苹果")
            }
        }

        LogBus.i("所有已勾选苹果均已耗尽，关闭弹窗并暂停")
        device.tap(closePoint.first, closePoint.second)
        return false
    }
}

/**
 * Handles Support selection: scrolls through list, refreshes respecting 10s cooldown,
 * and picks the top/matched support servant.
 */
class SupportHandler(
    private val device: ShizukuController
) {
    private val firstSupportPoint = 640 to 270
    private val refreshPoint = 1160 to 88
    private val refreshConfirmPoint = 840 to 560
    private var lastRefreshTimeMs = 0L

    suspend fun handleSupportScreen(frame: Mat) {
        // Pick first available support in recommended list (extendable with servant template matching)
        LogBus.i("助战界面：选择首位助战从者")
        device.tap(firstSupportPoint.first, firstSupportPoint.second, jitterPx = 12)
        delay(1000)
    }

    suspend fun refreshSupportListIfAllowed() {
        val now = System.currentTimeMillis()
        if (now - lastRefreshTimeMs < 10_500L) {
            delay(10_500L - (now - lastRefreshTimeMs))
        }
        LogBus.i("刷新助战列表")
        device.tap(refreshPoint.first, refreshPoint.second, jitterPx = 4)
        delay(500)
        device.tap(refreshConfirmPoint.first, refreshConfirmPoint.second, jitterPx = 5)
        lastRefreshTimeMs = System.currentTimeMillis()
        delay(1200)
    }
}

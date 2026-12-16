package com.fgo.auto.engine

import com.fgo.auto.LogBus
import com.fgo.auto.device.ShizukuController
import com.fgo.auto.vision.TemplateMatcher
import kotlinx.coroutines.delay
import org.opencv.core.Mat

/**
 * Handles AP refill using the cheapest-first fallback chain from fgo_cn_1280x720.json:
 * copper_apple -> bronze_apple -> silver_apple -> gold_apple -> (optional) sq.
 */
class RefillHandler(
    private val device: ShizukuController,
    private val matcher: TemplateMatcher,
    private val config: FgoConfig
) {
    // 1280x720 coordinates (0.8x of calibrated 1600x900)
    private val okPoint = 839 to 584
    private val closePoint = 640 to 620
    private val sqPoint = 376 to 165
    private val goldPoint = 378 to 306
    private val silverPoint = 374 to 456
    private val bronzePoint = 374 to 326
    private val copperPoint = 378 to 474

    var refillsUsed: Int = 0
        private set

    fun reset() {
        refillsUsed = 0
    }

    suspend fun handleApRefill(settings: UserSettings): Boolean {
        if (!settings.refillEnabled) {
            LogBus.i("体力不足且未开启自动吃苹果，已暂停")
            return false
        }
        if (settings.maxRefills > 0 && refillsUsed >= settings.maxRefills) {
            LogBus.i("已达到本次吃苹果上限 ($refillsUsed/${settings.maxRefills})，已暂停")
            device.tap(closePoint.first, closePoint.second)
            return false
        }

        val chain = buildList {
            if (settings.useCopperApple) add(Triple("赤铜苹果", copperPoint, true))
            if (settings.useBronzeApple) add(Triple("青铜苹果", bronzePoint, true))
            if (settings.useSilverApple) add(Triple("白银苹果", silverPoint, false))
            if (settings.useGoldApple) add(Triple("黄金苹果", goldPoint, false))
            if (settings.useSaintQuartz) add(Triple("圣晶石", sqPoint, false))
        }

        if (chain.isEmpty()) {
            LogBus.i("未勾选任何可用体力回复资源，暂停等待人工处理")
            return false
        }

        val confirmRule = config.getRuleByName("refill_confirm_decision")

        for ((name, pt, needScroll) in chain) {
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
                LogBus.i("已确认使用 $name（累计 $refillsUsed/${settings.maxRefills}）")
                delay(1200)
                return true
            } else {
                LogBus.i("$name 不可用或数量为 0，尝试下一个")
            }
        }

        LogBus.i("所有已勾选体力资源均已耗尽，关闭弹窗并暂停")
        device.tap(closePoint.first, closePoint.second)
        return false
    }
}

/**
 * Handles Support selection: optional class tab tap, list scrolling,
 * cooldown-controlled refresh, and friend request decision.
 */
class SupportHandler(
    private val device: ShizukuController
) {
    private val firstSupportPoint = 640 to 270
    private val refreshPoint = 1160 to 88
    private val refreshConfirmPoint = 840 to 560
    private val friendReqRejectPoint = 330 to 616
    private val friendReqAcceptPoint = 950 to 616
    private var lastRefreshTimeMs = 0L

    // 1280x720 support class tab x-positions (y = 148)
    private val classTabMap = mapOf(
        "全(All)" to (100 to 148),
        "剑(Saber)" to (172 to 148),
        "弓(Archer)" to (244 to 148),
        "枪(Lancer)" to (316 to 148),
        "骑(Rider)" to (388 to 148),
        "术(Caster)" to (460 to 148),
        "杀(Assassin)" to (532 to 148),
        "狂(Berserker)" to (604 to 148),
        "Extra" to (676 to 148)
    )

    suspend fun handleSupportScreen(frame: Mat, settings: UserSettings) {
        val tabPt = classTabMap[settings.supportClassFilter]
        if (tabPt != null) {
            LogBus.i("助战界面：切换职阶标签 [${settings.supportClassFilter}]")
            device.tap(tabPt.first, tabPt.second, jitterPx = 3)
            delay(450)
        }
        // Tap top support row center (1280x720 calibrated)
        LogBus.i("助战界面：选择助战从者")
        device.tap(firstSupportPoint.first, firstSupportPoint.second, jitterPx = 6)
        delay(950)
    }

    suspend fun handleFriendRequest(settings: UserSettings) {
        if (settings.autoSendFriendRequest) {
            LogBus.i("好友申请：自动发送好友申请")
            device.tap(friendReqAcceptPoint.first, friendReqAcceptPoint.second, jitterPx = 6)
        } else {
            LogBus.i("好友申请：跳过不申请")
            device.tap(friendReqRejectPoint.first, friendReqRejectPoint.second, jitterPx = 6)
        }
        delay(600)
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

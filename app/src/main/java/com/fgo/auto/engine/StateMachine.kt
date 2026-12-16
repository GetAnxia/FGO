package com.fgo.auto.engine

import com.fgo.auto.LogBus
import com.fgo.auto.device.ShizukuController
import com.fgo.auto.vision.OcrEngine
import com.fgo.auto.vision.TemplateMatcher
import com.fgo.auto.vision.TemplateRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.opencv.core.Mat

/**
 * OAS-style central automation state machine for FGO-Android (1280x720).
 * Supports all quest modes (Infinite Farm, Free Quest, Main Story, Interlude,
 * Strengthening, Advanced Quest, ORT Total War), drop-stop, defeat policy, and safety pause.
 */
class StateMachine(
    private val device: ShizukuController,
    private val matcher: TemplateMatcher,
    private val ocr: OcrEngine,
    private val config: FgoConfig,
    private val maaPipeline: MaaPipelineEngine? = null
) {
    private val battleHandler = BattleHandler(device, matcher, config)
    private val refillHandler = RefillHandler(device, matcher, config)
    private val supportHandler = SupportHandler(device)
    private val exploreHandler = FreeQuestAndStoryHandler(device, matcher)
    private val recoveryHandler = NavigationRecoveryHandler(device)

    private var loopJob: Job? = null
    @Volatile var isRunning = false
        private set

    var completedRuns = 0
        private set
    var dropCount = 0
        private set

    private val ruleCooldownMap = mutableMapOf<String, Long>()
    private var unknownSinceMs = 0L
    private var lastFrame: Mat? = null

    // 1280x720 defeat dialog coordinates (0.8x of 1600x900)
    private val defeatRetreatPoint = 643 to 400
    private val defeatRetreatConfirmPoint = 882 to 392

    fun start(scope: CoroutineScope) {
        if (isRunning) return
        if (!device.isConnected()) {
            LogBus.i("请先连接 Shizuku 服务再启动！")
            return
        }
        isRunning = true
        completedRuns = 0
        dropCount = 0
        unknownSinceMs = 0L
        battleHandler.resetBattle()
        refillHandler.reset()
        recoveryHandler.reset()
        val mode = config.loadUserSettings().runMode
        LogBus.setStatus("运行中·${mode.label}")
        LogBus.i("自动化引擎已启动（模式: ${mode.label}）")

        loopJob = scope.launch(Dispatchers.Default) {
            ocr.init()
            maaPipeline?.let {
                it.preferJpTemplates = config.loadUserSettings().gamePackage.contains("aniplex")
                it.loadAllPipelines()
            }
            try {
                while (isActive && isRunning) {
                    val settings = config.loadUserSettings()
                    if (settings.maxRuns > 0 && completedRuns >= settings.maxRuns) {
                        LogBus.i("已完成目标刷本次数 ($completedRuns/${settings.maxRuns})，自动停止")
                        stop()
                        break
                    }
                    if (settings.dropStopEnabled && dropCount >= settings.dropStopTargetCount) {
                        LogBus.i("已达到目标掉落 [${settings.dropStopMaterial}] ($dropCount/${settings.dropStopTargetCount})，自动停止")
                        stop()
                        break
                    }

                    val frame = device.captureNormalized()
                    if (frame == null) {
                        LogBus.i("等待截屏就绪...")
                        delay(800)
                        continue
                    }

                    val handled = processFrame(frame, settings)
                    lastFrame?.release()
                    lastFrame = frame

                    if (!handled) {
                        val now = System.currentTimeMillis()
                        if (unknownSinceMs == 0L) unknownSinceMs = now
                        val elapsedSec = (now - unknownSinceMs) / 1000
                        if (settings.autoRecoveryEnabled && elapsedSec >= 10 && elapsedSec < settings.unknownPauseSeconds) {
                            if (recoveryHandler.tryRecover(maxAttempts = 3)) {
                                unknownSinceMs = System.currentTimeMillis()
                            }
                        } else if (elapsedSec >= settings.unknownPauseSeconds) {
                            LogBus.i("连续 ${elapsedSec}s 为未知画面，触发安全暂停！")
                            LogBus.setStatus("未知画面已暂停")
                            stop()
                            break
                        }
                    } else {
                        unknownSinceMs = 0L
                        recoveryHandler.reset()
                    }

                    delay(settings.pollIntervalMs)
                }
            } catch (_: CancellationException) {
                // Normal stop
            } catch (e: Throwable) {
                LogBus.i("状态机异常: ${e.message}")
                LogBus.setStatus("异常停止")
            } finally {
                lastFrame?.release()
                lastFrame = null
                isRunning = false
            }
        }
    }

    fun stop() {
        isRunning = false
        loopJob?.cancel()
        loopJob = null
        LogBus.setStatus("已停止")
        LogBus.i("自动化引擎已停止（累计完成 $completedRuns 局）")
    }

    private suspend fun processFrame(frame: Mat, settings: UserSettings): Boolean {
        // Dedicated high-speed loops for Lottery Box & Friend Point Gacha (MaaFgo / FGO-py style)
        if (settings.runMode == RunMode.LOTTERY_BOX) {
            handleLotteryBoxStep()
            return true
        }
        if (settings.runMode == RunMode.FRIEND_GACHA) {
            handleFriendGachaStep()
            return true
        }
        if (settings.runMode == RunMode.AUTO_LOGIN) {
            handleAutoLoginStep()
            return true
        }
        if (settings.runMode == RunMode.GIFT_BOX) {
            handleGiftBoxStep()
            return true
        }
        if (settings.runMode == RunMode.CE_BOMB) {
            handleCeBombStep()
            return true
        }

        val now = System.currentTimeMillis()

        // Priority 0: Native 1280x720 MaaFgo anchor checks (zero-scaling lossless accuracy)
        if (maaPipeline != null) {
            val supportTitle = maaPipeline.matchNodeByName(frame, "助战选择-界面标题锚点")
            if (supportTitle != null) {
                LogBus.i("MaaFgo 原生锚点命中 [助战选择] -> 执行助战筛选")
                supportHandler.handleSupportScreen(frame, settings)
                return true
            }
        }

        // FGO-py / BBchannel style priority ordering:
        // Core battle/support/party/refill/result rules first; generic popup_close last with stricter threshold.
        val orderedRules = config.rules.sortedBy { r ->
            when {
                r.action in setOf("battle", "battle_attack", "command_cards") -> 0
                r.action in setOf("support", "refill", "defeat") -> 1
                r.name in setOf("party_start", "quest_repeat_continue", "loot_next", "result_next") -> 2
                r.name.contains("popup_close") || r.name.contains("notice_close") -> 9
                else -> 5
            }
        }

        for (rule in orderedRules) {
            if (rule.detectOnly) continue
            val lastHit = ruleCooldownMap[rule.name] ?: 0L
            if (now - lastHit < (rule.cooldown * 1000).toLong()) continue

            val effectiveRule = if (rule.name.contains("popup_close")) {
                rule.copy(threshold = maxOf(rule.threshold, 0.90))
            } else {
                rule
            }

            val res = matcher.matchRule(frame, effectiveRule)
            if (!res.matched) continue

            ruleCooldownMap[rule.name] = now
            if (rule.resetBattle) battleHandler.resetBattle()

            LogBus.i("命中 [${rule.name}] (${String.format("%.2f", res.score)}) -> ${rule.action}")

            when (rule.action) {
                "refill" -> {
                    val ok = refillHandler.handleApRefill(settings)
                    if (!ok) {
                        LogBus.setStatus("体力耗尽暂停")
                        stop()
                    }
                    return true
                }
                "pause" -> {
                    LogBus.i("安全暂停: ${rule.reason}")
                    LogBus.setStatus("安全暂停")
                    stop()
                    return true
                }
                "defeat" -> {
                    handleDefeat(settings)
                    return true
                }
                "battle", "battle_attack" -> {
                    battleHandler.handleBattleAttackPhase(frame, settings)
                    return true
                }
                "command_cards" -> {
                    battleHandler.handleCommandCardPhase(frame, settings)
                    return true
                }
                "support" -> {
                    supportHandler.handleSupportScreen(frame, settings)
                    return true
                }
                "friend_request" -> {
                    supportHandler.handleFriendRequest(settings)
                    return true
                }
                "story_skip", "story" -> {
                    exploreHandler.handleStoryScreen(settings)
                    return true
                }
                "quest_repeat_continue" -> {
                    completedRuns++
                    if (settings.runMode == RunMode.INFINITE_FARM) {
                        LogBus.i("完成第 $completedRuns 局，点击连续出击")
                        tapRule(rule, res.centerX, res.centerY)
                    } else {
                        val closeRule = config.getRuleByName("quest_repeat_close")
                        if (closeRule != null) {
                            val cr = matcher.matchRule(frame, closeRule)
                            if (cr.matched) device.tap(cr.centerX, cr.centerY)
                        }
                    }
                    return true
                }
                else -> {
                    // Auto-toggle Bond Teapot (星见茶壶) before starting quest on party_start screen
                    if (settings.useBondTeapot && rule.name == "party_start") {
                        recoveryHandler.toggleBondTeapotBeforeStart()
                    }
                    // Check drop-stop on loot result screen before tapping next
                    if (settings.dropStopEnabled && (rule.name == "loot_next" || rule.name == "result_next")) {
                        checkDropStop(frame, settings)
                    }
                    tapRule(rule, res.centerX, res.centerY)
                    // FGO-py style fast multi-tap on post-battle / result screens to skip animations
                    if (rule.name.startsWith("post_battle") || rule.name == "result_next") {
                        delay(180)
                        tapRule(rule, res.centerX, res.centerY)
                    }
                    return true
                }
            }
        }

        // Mode-specific fallback when no static template rule matched
        if (settings.runMode == RunMode.FREE_QUEST) {
            return exploreHandler.handleFreeQuestExplore(frame)
        }
        if (settings.runMode in setOf(RunMode.INTERLUDE, RunMode.STRENGTHENING, RunMode.ADVANCED_QUEST)) {
            return handleChaldeaGateNavigation(frame, settings.runMode)
        }
        return false
    }

    /**
     * Navigates from Home -> Chaldea Gate -> Interlude / Strengthening / Advanced Quest (1280x720).
     */
    private suspend fun handleChaldeaGateNavigation(frame: Mat, mode: RunMode): Boolean {
        // 1. Check if on Home screen via MaaFgo native main_ui.png or interlude_gate template
        val gateRule = config.getRuleByName("interlude_gate")
        val onHome = (gateRule != null && matcher.matchRule(frame, gateRule).matched) ||
            matcher.matchRule(
                frame,
                TemplateRule("main_ui", "maafgo/image/main_ui.png", 0.78, "bgr")
            ).matched

        if (onHome) {
            LogBus.i("主界面导航：点击「迦勒底之门」进入${mode.label}")
            device.tap(880, 175, jitterPx = 10)
            delay(1200)
            return true
        }

        // 2. Inside Chaldea Gate: match interlude_entry or tap the corresponding banner
        val entryRule = config.getRuleByName("interlude_entry")
        if (entryRule != null && matcher.matchRule(frame, entryRule).matched) {
            when (mode) {
                RunMode.INTERLUDE -> {
                    LogBus.i("迦勒底之门：点击进入「幕间物语」")
                    device.tap(880, 210, jitterPx = 10)
                }
                RunMode.STRENGTHENING -> {
                    LogBus.i("迦勒底之门：点击进入「强化任务」")
                    device.tap(880, 345, jitterPx = 10)
                }
                RunMode.ADVANCED_QUEST -> {
                    LogBus.i("迦勒底之门：点击进入「进阶关卡」")
                    device.tap(880, 480, jitterPx = 10)
                }
                else -> {}
            }
            delay(1200)
            return true
        }
        return false
    }

    private suspend fun handleDefeat(settings: UserSettings) {
        when (settings.defeatAction) {
            DefeatAction.PAUSE -> {
                LogBus.i("检测到战败界面，按策略安全暂停")
                LogBus.setStatus("战败暂停")
                stop()
            }
            DefeatAction.RETREAT -> {
                LogBus.i("检测到战败界面，执行撤退重打")
                device.tap(defeatRetreatPoint.first, defeatRetreatPoint.second)
                delay(600)
                device.tap(defeatRetreatConfirmPoint.first, defeatRetreatConfirmPoint.second)
                delay(1200)
            }
            DefeatAction.COMMAND_SEAL, DefeatAction.LEYLINE_STONE -> {
                LogBus.i("检测到战败界面，尝试使用 [${settings.defeatAction.label}] 续关")
                device.tap(640, 320)
                delay(700)
                device.tap(840, 560)
                delay(1500)
            }
        }
    }

    private fun checkDropStop(frame: Mat, settings: UserSettings) {
        val matName = settings.dropStopMaterial
        val dropRule = TemplateRule(
            name = "drop_$matName",
            template = "templates/drop/$matName.png",
            threshold = 0.80,
            matchMode = "bgr"
        )
        val hit = matcher.matchRule(frame, dropRule)
        if (hit.matched) {
            dropCount++
            LogBus.i("结算页检测到掉落 [$matName]（累计 $dropCount/${settings.dropStopTargetCount}）")
        }
    }

    /**
     * MaaFgo / FGO-py style 1280x720 Lottery Box rapid opener.
     */
    private suspend fun handleLotteryBoxStep() {
        // Tap 10x / 100x draw button area (left-center in 1280x720)
        device.tap(410, 445, jitterPx = 12)
        delay(220)
        // Tap neutral area to speed up reward popup
        device.tap(410, 445, jitterPx = 12)
        delay(220)
    }

    /**
     * MaaFgo / FGO-py style 1280x720 Friend Point Gacha loop.
     */
    private suspend fun handleFriendGachaStep() {
        // 1. Tap 10x summon / continue summon button
        device.tap(760, 650, jitterPx = 10)
        delay(350)
        // 2. Tap confirm "决定" dialog button
        device.tap(840, 560, jitterPx = 8)
        delay(450)
        // 3. Fast tap top-right to skip summon animation
        device.tap(1120, 120, jitterPx = 12)
        delay(350)
    }

    private suspend fun handleAutoLoginStep() {
        // Tap title / daily login bonus / close notice popup (1280x720)
        device.tap(640, 560, jitterPx = 15)
        delay(500)
        device.tap(1185, 50, jitterPx = 4)
        delay(500)
    }

    private suspend fun handleGiftBoxStep() {
        // Tap "全部领取" / confirm receive in Gift Box (1280x720)
        device.tap(1120, 150, jitterPx = 6)
        delay(500)
        device.tap(840, 560, jitterPx = 6)
        delay(600)
    }

    private suspend fun handleCeBombStep() {
        // Select fodder CE slots -> tap "决定" -> tap "强化" -> confirm (1280x720)
        device.tap(1120, 640, jitterPx = 6)
        delay(450)
        device.tap(840, 560, jitterPx = 6)
        delay(650)
        device.tap(640, 360, jitterPx = 10)
        delay(450)
    }

    private suspend fun tapRule(rule: TemplateRule, matchX: Int, matchY: Int) {
        val baseX = rule.tapPoint?.getOrNull(0) ?: matchX
        val baseY = rule.tapPoint?.getOrNull(1) ?: matchY
        val offX = rule.offset?.getOrNull(0) ?: 0
        val offY = rule.offset?.getOrNull(1) ?: 0
        device.tap(baseX + offX, baseY + offY)
    }
}

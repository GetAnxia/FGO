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
 * Orchestrates rule matching, battle/support/refill/free-quest/story handlers,
 * unknown-screen safety pause, and run counting.
 */
class StateMachine(
    private val device: ShizukuController,
    private val matcher: TemplateMatcher,
    private val ocr: OcrEngine,
    private val config: FgoConfig
) {
    private val battleHandler = BattleHandler(device, matcher, config)
    private val refillHandler = RefillHandler(device, matcher, config)
    private val supportHandler = SupportHandler(device)
    private val exploreHandler = FreeQuestAndStoryHandler(device, matcher)

    private var loopJob: Job? = null
    @Volatile var isRunning = false
        private set

    var completedRuns = 0
        private set

    private val ruleCooldownMap = mutableMapOf<String, Long>()
    private var unknownSinceMs = 0L
    private var lastFrame: Mat? = null

    fun start(scope: CoroutineScope) {
        if (isRunning) return
        if (!device.isConnected()) {
            LogBus.i("请先连接 Shizuku 服务再启动！")
            return
        }
        isRunning = true
        completedRuns = 0
        unknownSinceMs = 0L
        battleHandler.resetBattle()
        LogBus.setStatus("运行中")
        LogBus.i("自动化引擎已启动（模式: ${config.loadUserSettings().runMode.label}）")

        loopJob = scope.launch(Dispatchers.Default) {
            ocr.init()
            try {
                while (isActive && isRunning) {
                    val settings = config.loadUserSettings()
                    if (settings.maxRuns > 0 && completedRuns >= settings.maxRuns) {
                        LogBus.i("已完成目标刷本次数 ($completedRuns/${settings.maxRuns})，自动停止")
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
                        if (elapsedSec >= settings.unknownPauseSeconds) {
                            LogBus.i("连续 ${elapsedSec}s 为未知画面，触发安全暂停！")
                            LogBus.setStatus("未知画面已暂停")
                            stop()
                            break
                        }
                    } else {
                        unknownSinceMs = 0L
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
        val now = System.currentTimeMillis()

        for (rule in config.rules) {
            if (rule.detectOnly) continue
            val lastHit = ruleCooldownMap[rule.name] ?: 0L
            if (now - lastHit < (rule.cooldown * 1000).toLong()) continue

            val res = matcher.matchRule(frame, rule)
            if (!res.matched) continue

            ruleCooldownMap[rule.name] = now
            if (rule.resetBattle) battleHandler.resetBattle()

            LogBus.i("命中规则 [${rule.name}] (${String.format("%.2f", res.score)}) -> ${rule.action}")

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
                    LogBus.i("检测到战败/续关界面，安全暂停等待人工处理")
                    LogBus.setStatus("战败暂停")
                    stop()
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
                    supportHandler.handleSupportScreen(frame)
                    return true
                }
                "story_skip", "story" -> {
                    exploreHandler.handleStoryScreen(settings)
                    return true
                }
                "quest_repeat_continue" -> {
                    if (settings.runMode == RunMode.INFINITE_FARM) {
                        completedRuns++
                        LogBus.i("完成第 $completedRuns 局，点击连续出击")
                        tapRule(rule, res.centerX, res.centerY)
                    } else {
                        completedRuns++
                        val closeRule = config.getRuleByName("quest_repeat_close")
                        if (closeRule != null) {
                            val cr = matcher.matchRule(frame, closeRule)
                            if (cr.matched) device.tap(cr.centerX, cr.centerY)
                        }
                    }
                    return true
                }
                else -> {
                    // Default action: tap matched center or configured tap_point + offset
                    tapRule(rule, res.centerX, res.centerY)
                    return true
                }
            }
        }

        // Mode-specific fallback when no static template rule matched
        if (settings.runMode == RunMode.FREE_QUEST) {
            return exploreHandler.handleFreeQuestExplore(frame)
        }
        return false
    }

    private suspend fun tapRule(rule: TemplateRule, matchX: Int, matchY: Int) {
        val baseX = rule.tapPoint?.getOrNull(0) ?: matchX
        val baseY = rule.tapPoint?.getOrNull(1) ?: matchY
        val offX = rule.offset?.getOrNull(0) ?: 0
        val offY = rule.offset?.getOrNull(1) ?: 0
        device.tap(baseX + offX, baseY + offY)
    }
}

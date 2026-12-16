package com.fgo.auto.engine

import com.fgo.auto.LogBus
import com.fgo.auto.device.ShizukuController
import com.fgo.auto.vision.TemplateMatcher
import kotlinx.coroutines.delay
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.imgproc.Imgproc

/**
 * Handles FGO battle turns on 1280x720 normalized coordinates:
 * - Frontline servant skills (3 servants x 3 skills) with target selection & animation skip
 * - Attack button entry
 * - Ready Noble Phantasms (3 slots) + Command Card color classification (Buster/Arts/Quick)
 * - Same-color chain prioritization & safe 3-card execution
 */
class BattleHandler(
    private val device: ShizukuController,
    private val matcher: TemplateMatcher,
    private val config: FgoConfig
) {
    // 1280x720 canonical FGO battle coordinates
    private val attackPoint = 1130 to 600

    // 3 frontline servants x 3 skills (9 skill buttons)
    private val skillPoints = listOf(
        // Servant 1
        68 to 575, 160 to 575, 252 to 575,
        // Servant 2
        384 to 575, 476 to 575, 568 to 575,
        // Servant 3
        702 to 575, 794 to 575, 886 to 575
    )

    // Skill target selection (default to Servant 1 / main DPS)
    private val skillTargetServant1 = 320 to 430
    private val skillConfirmYes = 840 to 440

    // 3 Noble Phantasm card centers
    private val npCardPoints = listOf(
        410 to 205,
        640 to 205,
        870 to 205
    )

    // 5 Command Card centers & color sample ROIs
    private val commandCardPoints = listOf(
        130 to 505,
        385 to 505,
        640 to 505,
        895 to 505,
        1150 to 505
    )

    private var turnCount = 0
    private val skillsUsedThisWave = mutableSetOf<Int>()

    fun resetBattle() {
        turnCount = 0
        skillsUsedThisWave.clear()
    }

    /**
     * Called when battle_attack.png is visible (main battle idle screen).
     */
    suspend fun handleBattleAttackPhase(frame: Mat, settings: UserSettings) {
        turnCount++
        LogBus.i("战斗第 $turnCount 回合：进入行动阶段")

        if (settings.useSkills) {
            for (idx in skillPoints.indices) {
                if (idx in skillsUsedThisWave) continue
                val (sx, sy) = skillPoints[idx]
                // Quick brightness check to skip greyed-out/cooldown skills
                if (!isSkillAvailable(frame, sx, sy)) continue

                device.tap(sx, sy, jitterPx = 3)
                delay(450)

                // Check if target selection or skill confirmation popped up
                val after = device.captureNormalized()
                if (after != null) {
                    val targetRule = config.getRuleByName("choose_target")
                    if (targetRule != null && matcher.matchRule(after, targetRule).matched) {
                        device.tap(skillTargetServant1.first, skillTargetServant1.second)
                        delay(350)
                    } else {
                        // Tap center-right confirm if confirm dialog is enabled in game
                        val detailClose = config.getRuleByName("battle_detail_close")
                        if (detailClose != null && matcher.matchRule(after, detailClose).matched) {
                            device.tap(skillConfirmYes.first, skillConfirmYes.second)
                            delay(350)
                        }
                    }
                    after.release()
                }
                // Accelerate skill animation by tapping neutral area
                device.tap(640, 120, jitterPx = 10)
                skillsUsedThisWave.add(idx)
                delay(700)
            }
        }

        // Tap Attack button to open command cards
        LogBus.i("点击 Attack 进入选卡")
        device.tap(attackPoint.first, attackPoint.second, jitterPx = 6)
        delay(1200)
    }

    /**
     * Called when command_cards.png is visible (card selection screen).
     */
    suspend fun handleCommandCardPhase(frame: Mat, settings: UserSettings) {
        var selected = 0

        // 1. Try ready Noble Phantasms first
        if (settings.useReadyNp) {
            for (i in npCardPoints.indices) {
                if (selected >= 3) break
                val (nx, ny) = npCardPoints[i]
                if (isNpCardReady(frame, nx, ny)) {
                    LogBus.i("释放第 ${i + 1} 号位宝具")
                    device.tap(nx, ny, jitterPx = 6)
                    selected++
                    delay(280)
                }
            }
        }

        // 2. Classify 5 command cards by color (Buster / Arts / Quick)
        val cards = commandCardPoints.mapIndexed { idx, pt ->
            val color = classifyCardColor(frame, pt.first, pt.second)
            CardInfo(idx, pt.first, pt.second, color)
        }

        val ordered = if (settings.preferSameColorChain) {
            val grouped = cards.groupBy { it.color }
            val bestGroup = grouped.maxByOrNull { (c, list) ->
                list.size * 10 + when (c) {
                    CardColor.BUSTER -> 3
                    CardColor.ARTS -> 2
                    CardColor.QUICK -> 1
                    CardColor.UNKNOWN -> 0
                }
            }?.value ?: cards
            bestGroup + cards.filterNot { it in bestGroup }
        } else {
            cards.sortedByDescending {
                when (it.color) {
                    CardColor.BUSTER -> 3
                    CardColor.ARTS -> 2
                    CardColor.QUICK -> 1
                    CardColor.UNKNOWN -> 0
                }
            }
        }

        for (card in ordered) {
            if (selected >= 3) break
            device.tap(card.x, card.y, jitterPx = 8)
            selected++
            delay(260)
        }

        LogBus.i("已选完 3 张指令卡，等待战斗动画")
        delay(2200)
    }

    private fun isSkillAvailable(frame: Mat, cx: Int, cy: Int): Boolean {
        val x1 = (cx - 18).coerceIn(0, frame.cols() - 1)
        val y1 = (cy - 18).coerceIn(0, frame.rows() - 1)
        val x2 = (cx + 18).coerceIn(x1 + 1, frame.cols())
        val y2 = (cy + 18).coerceIn(y1 + 1, frame.rows())
        val sub = Mat(frame, Rect(x1, y1, x2 - x1, y2 - y1))
        val hsv = Mat()
        Imgproc.cvtColor(sub, hsv, Imgproc.COLOR_BGR2HSV)
        val mean = Core.mean(hsv)
        sub.release()
        hsv.release()
        // Available skills are bright & saturated; cooldown skills are dark/desaturated
        return mean.`val`[2] > 95.0 && mean.`val`[1] > 45.0
    }

    private fun isNpCardReady(frame: Mat, cx: Int, cy: Int): Boolean {
        val x1 = (cx - 45).coerceIn(0, frame.cols() - 1)
        val y1 = (cy - 45).coerceIn(0, frame.rows() - 1)
        val x2 = (cx + 45).coerceIn(x1 + 1, frame.cols())
        val y2 = (cy + 45).coerceIn(y1 + 1, frame.rows())
        val sub = Mat(frame, Rect(x1, y1, x2 - x1, y2 - y1))
        val hsv = Mat()
        Imgproc.cvtColor(sub, hsv, Imgproc.COLOR_BGR2HSV)
        val mean = Core.mean(hsv)
        sub.release()
        hsv.release()
        return mean.`val`[2] > 110.0 && mean.`val`[1] > 50.0
    }

    private fun classifyCardColor(frame: Mat, cx: Int, cy: Int): CardColor {
        val x1 = (cx - 45).coerceIn(0, frame.cols() - 1)
        val y1 = (cy + 35).coerceIn(0, frame.rows() - 1)
        val x2 = (cx + 45).coerceIn(x1 + 1, frame.cols())
        val y2 = (cy + 85).coerceIn(y1 + 1, frame.rows())
        val sub = Mat(frame, Rect(x1, y1, x2 - x1, y2 - y1))
        val mean = Core.mean(sub) // BGR
        sub.release()
        val b = mean.`val`[0]
        val g = mean.`val`[1]
        val r = mean.`val`[2]
        return when {
            r > b + 25 && r > g + 20 -> CardColor.BUSTER
            b > r + 25 && b > g + 10 -> CardColor.ARTS
            g > r + 15 && g > b + 10 -> CardColor.QUICK
            else -> CardColor.UNKNOWN
        }
    }

    private enum class CardColor { BUSTER, ARTS, QUICK, UNKNOWN }
    private data class CardInfo(val index: Int, val x: Int, val y: Int, val color: CardColor)
}

package com.fgo.auto.engine

import com.fgo.auto.LogBus
import com.fgo.auto.device.ShizukuController
import com.fgo.auto.vision.TemplateMatcher
import kotlinx.coroutines.delay
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.imgproc.Imgproc

/**
 * Handles FGO battle turns on 1280x720 normalized coordinates:
 * - Supports 3T fixed skill script (e.g. "1: s1,s2,s3,np1 | 2: s4@1,s5,np1 | 3: m1,swap14,np1")
 *   including Servant skills (s1..s9), Master skills (m1..m3), Order Change swap (swapXY), and NP order
 * - Falls back seamlessly to smart auto-battle (available skills + ready NPs + same-color chains)
 */
class BattleHandler(
    private val device: ShizukuController,
    private val matcher: TemplateMatcher,
    private val config: FgoConfig
) {
    // Exact 1280x720 coordinates calibrated from MaaFgo agent/battle/execution/coords.py
    private val attackPoint = 1136 to 601

    // 3 frontline servants x 3 skills (s1..s9)
    private val skillPoints = listOf(
        69 to 573, 162 to 578, 248 to 576,
        394 to 578, 479 to 577, 567 to 583,
        703 to 581, 797 to 574, 883 to 583
    )

    // Skill target servant positions (1..3)
    private val skillTargetPoints = listOf(
        335 to 397,
        633 to 386,
        951 to 388
    )

    // Master Mystic Code button & 3 Master skill buttons (1280x720)
    private val masterMenuPoint = 1191 to 311
    private val masterSkillPoints = listOf(
        903 to 310,
        991 to 315,
        1088 to 316
    )

    // Order Change (换人服) 6 party slot positions + confirm button (1280x720)
    private val swapSlotPoints = listOf(
        140 to 350, 340 to 350, 540 to 350,
        740 to 350, 940 to 350, 1140 to 350
    )
    private val swapConfirmPoint = 640 to 630

    private val skillConfirmYes = 840 to 440
    private val skillCdDialogClose = 1112 to 179

    private val npCardPoints = listOf(
        410 to 138,
        640 to 138,
        875 to 138
    )

    private val commandCardPoints = listOf(
        144 to 578,
        388 to 578,
        646 to 578,
        905 to 578,
        1161 to 578
    )

    private var turnCount = 0
    private val skillsUsedThisWave = mutableSetOf<Int>()
    private val plannedNpsThisTurn = mutableListOf<Int>()

    fun resetBattle() {
        turnCount = 0
        skillsUsedThisWave.clear()
        plannedNpsThisTurn.clear()
    }

    /**
     * Parses "1: s1,s2,np1 | 2: s4@1,np1 | 3: m1,swap14,np1" into turn -> token list.
     */
    private fun parse3tScript(expr: String): Map<Int, List<String>> {
        val result = mutableMapOf<Int, List<String>>()
        expr.split("|", ";", "\n").forEach { segment ->
            val parts = segment.trim().split(":", "：")
            if (parts.size == 2) {
                val turn = parts[0].trim().toIntOrNull()
                if (turn != null && turn > 0) {
                    val tokens = parts[1].split(",", "，", " ")
                        .map { it.trim().lowercase() }
                        .filter { it.isNotEmpty() }
                    if (tokens.isNotEmpty()) result[turn] = tokens
                }
            }
        }
        return result
    }

    suspend fun handleBattleAttackPhase(frame: Mat, settings: UserSettings) {
        turnCount++
        plannedNpsThisTurn.clear()
        LogBus.i("战斗第 $turnCount 回合：进入行动阶段")

        val scriptMap = if (settings.use3tScript) parse3tScript(settings.script3tExpr) else emptyMap()
        val turnTokens = scriptMap[turnCount]

        if (turnTokens != null) {
            LogBus.i("执行第 $turnCount 回合 3T 技能轴: ${turnTokens.joinToString(",")}")
            executeTurnTokens(turnTokens)
        } else if (settings.useSkills) {
            // Smart auto-battle fallback
            for (idx in skillPoints.indices) {
                if (idx in skillsUsedThisWave) continue
                val (sx, sy) = skillPoints[idx]
                if (!isSkillAvailable(frame, sx, sy)) continue
                castServantSkill(idx, targetSlot = 1)
                skillsUsedThisWave.add(idx)
            }
        }

        LogBus.i("点击 Attack 进入选卡")
        device.tap(attackPoint.first, attackPoint.second, jitterPx = 6)
        delay(1200)
    }

    private suspend fun executeTurnTokens(tokens: List<String>) {
        for (tok in tokens) {
            when {
                tok.startsWith("np") -> {
                    val slot = tok.removePrefix("np").toIntOrNull()
                    if (slot != null && slot in 1..3) plannedNpsThisTurn.add(slot)
                }
                tok.startsWith("swap") && tok.length >= 6 -> {
                    val front = tok[4].digitToIntOrNull()
                    val back = tok[5].digitToIntOrNull()
                    if (front != null && back != null && front in 1..3 && back in 4..6) {
                        castOrderChangeSwap(front, back)
                    }
                }
                tok.startsWith("m") -> {
                    val parts = tok.removePrefix("m").split("@")
                    val mIdx = parts[0].toIntOrNull()
                    val target = parts.getOrNull(1)?.toIntOrNull() ?: 1
                    if (mIdx != null && mIdx in 1..3) {
                        castMasterSkill(mIdx - 1, target)
                    }
                }
                tok.startsWith("s") -> {
                    val parts = tok.removePrefix("s").split("@")
                    val sIdx = parts[0].toIntOrNull()
                    val target = parts.getOrNull(1)?.toIntOrNull() ?: 1
                    if (sIdx != null && sIdx in 1..9) {
                        castServantSkill(sIdx - 1, target)
                    }
                }
            }
        }
    }

    private suspend fun castServantSkill(skillIndex0: Int, targetSlot: Int) {
        val (sx, sy) = skillPoints[skillIndex0]
        device.tap(sx, sy, jitterPx = 3)
        delay(450)
        handlePostSkillTargetOrConfirm(targetSlot)
        device.tap(640, 120, jitterPx = 10) // Accelerate skill animation
        delay(650)
    }

    private suspend fun castMasterSkill(masterIndex0: Int, targetSlot: Int) {
        LogBus.i("释放御主技能 ${masterIndex0 + 1}")
        device.tap(masterMenuPoint.first, masterMenuPoint.second, jitterPx = 4)
        delay(400)
        val (mx, my) = masterSkillPoints[masterIndex0]
        device.tap(mx, my, jitterPx = 4)
        delay(450)
        handlePostSkillTargetOrConfirm(targetSlot)
        device.tap(640, 120, jitterPx = 10)
        delay(700)
    }

    private suspend fun castOrderChangeSwap(front1to3: Int, back4to6: Int) {
        LogBus.i("换人服：前排 $front1to3 <-> 后排 $back4to6")
        device.tap(masterMenuPoint.first, masterMenuPoint.second, jitterPx = 4)
        delay(400)
        val (mx, my) = masterSkillPoints[2] // Order Change is always Master Skill 3
        device.tap(mx, my, jitterPx = 4)
        delay(500)
        val p1 = swapSlotPoints[front1to3 - 1]
        val p2 = swapSlotPoints[back4to6 - 1]
        device.tap(p1.first, p1.second, jitterPx = 6)
        delay(350)
        device.tap(p2.first, p2.second, jitterPx = 6)
        delay(350)
        device.tap(swapConfirmPoint.first, swapConfirmPoint.second, jitterPx = 6)
        delay(1800)
    }

    private suspend fun handlePostSkillTargetOrConfirm(targetSlot: Int) {
        val after = device.captureNormalized()
        if (after != null) {
            val targetRule = config.getRuleByName("choose_target")
            if (targetRule != null && matcher.matchRule(after, targetRule).matched) {
                val tp = skillTargetPoints[(targetSlot - 1).coerceIn(0, 2)]
                device.tap(tp.first, tp.second, jitterPx = 6)
                delay(350)
            } else {
                val detailClose = config.getRuleByName("battle_detail_close")
                if (detailClose != null && matcher.matchRule(after, detailClose).matched) {
                    device.tap(skillConfirmYes.first, skillConfirmYes.second)
                    delay(350)
                }
            }
            after.release()
        }
    }

    suspend fun handleCommandCardPhase(frame: Mat, settings: UserSettings) {
        var selected = 0

        // 1. Planned NPs from 3T script first
        for (npSlot in plannedNpsThisTurn) {
            if (selected >= 3) break
            val (nx, ny) = npCardPoints[(npSlot - 1).coerceIn(0, 2)]
            LogBus.i("按 3T 轴释放第 $npSlot 号位宝具")
            device.tap(nx, ny, jitterPx = 6)
            selected++
            delay(280)
        }

        // 2. Otherwise auto-detect ready Noble Phantasms
        if (plannedNpsThisTurn.isEmpty() && settings.useReadyNp) {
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

        // 3. Classify remaining 5 command cards by color
        val cards = commandCardPoints.mapIndexed { idx, pt ->
            CardInfo(idx, pt.first, pt.second, classifyCardColor(frame, pt.first, pt.second))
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
        val mean = Core.mean(sub)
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

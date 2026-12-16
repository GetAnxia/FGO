package com.fgo.auto.engine

import com.fgo.auto.LogBus
import com.fgo.auto.device.ShizukuController
import com.fgo.auto.vision.TemplateMatcher
import kotlinx.coroutines.delay
import org.opencv.core.Mat

/**
 * Handles Free Quest Exploration (green header HSV detection + list/map swiping)
 * and Main Story Progression (story skip + dark choice bar detection + NEXT node tap).
 */
class FreeQuestAndStoryHandler(
    private val device: ShizukuController,
    private val matcher: TemplateMatcher
) {
    // 1280x720 scaled coordinates
    private val storyAdvancePoint = 1184 to 656
    private val freeQuestHeaderRoi = listOf(480, 64, 1272, 624)
    private val freeQuestGreenLower = listOf(35, 60, 45)
    private val freeQuestGreenUpper = listOf(90, 255, 255)
    private val freeQuestCardTap = 896 to 146
    private val freeQuestClosePoint = 92 to 44
    private val storyChoiceCenter = 640 to 280

    suspend fun handleFreeQuestExplore(frame: Mat): Boolean {
        val greenRatio = matcher.hsvRatio(
            frame,
            freeQuestHeaderRoi,
            freeQuestGreenLower,
            freeQuestGreenUpper
        )
        if (greenRatio >= 0.08) {
            LogBus.i("自由关卡探索：检测到绿色自由关卡条目，点击进入")
            device.tap(freeQuestCardTap.first, freeQuestCardTap.second, jitterPx = 8)
            delay(900)
            return true
        }
        // Swipe map/list to search for uncleared free quests
        LogBus.i("自由关卡探索：滑动寻找未清除关卡")
        device.swipe(832, 608, 832, 472, 320)
        delay(700)
        return false
    }

    suspend fun handleStoryScreen(settings: UserSettings) {
        if (settings.storySkip) {
            // Tap top-right SKIP button area (1280x720)
            device.tap(1180, 42, jitterPx = 5)
            delay(450)
            // Tap confirm "是" on skip dialog
            device.tap(840, 560, jitterPx = 5)
            delay(500)
        } else {
            device.tap(storyAdvancePoint.first, storyAdvancePoint.second, jitterPx = 10)
            delay(450)
        }
    }

    suspend fun handleStoryChoice() {
        LogBus.i("主线剧情：点击对话选项")
        device.tap(storyChoiceCenter.first, storyChoiceCenter.second, jitterPx = 12)
        delay(600)
    }

    suspend fun closeAccidentalFreeQuest() {
        LogBus.i("主线模式：关闭误入的自由关卡详情")
        device.tap(freeQuestClosePoint.first, freeQuestClosePoint.second, jitterPx = 4)
        delay(500)
    }
}

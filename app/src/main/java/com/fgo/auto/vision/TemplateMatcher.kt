package com.fgo.auto.vision

import android.content.Context
import com.fgo.auto.LogBus
import org.opencv.core.Core
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.core.Rect
import org.opencv.core.Scalar
import org.opencv.core.Size
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt

data class MatchResult(
    val matched: Boolean,
    val score: Double,
    val centerX: Int,
    val centerY: Int,
    val width: Int,
    val height: Int,
    val ruleName: String = ""
)

data class TemplateRule(
    val name: String,
    val template: String,
    val threshold: Double = 0.85,
    val matchMode: String = "gray",
    val hsvLower: List<Int>? = null,
    val hsvUpper: List<Int>? = null,
    val searchRoi: List<Int>? = null,
    val templateScales: List<Double> = listOf(1.0),
    val action: String = "tap",
    val tapPoint: List<Int>? = null,
    val offset: List<Int>? = null,
    val cooldown: Double = 1.0,
    val detectOnly: Boolean = false,
    val resetBattle: Boolean = false,
    val resetQuest: Boolean = false,
    val reason: String = ""
)

/**
 * OAS-style OpenCV Template Matcher supporting gray, edge (Canny), hsv_mask, and bgr modes,
 * ROI cropping, multi-scale matching, and in-memory template caching.
 */
class TemplateMatcher(private val context: Context) {

    private val templateCache = ConcurrentHashMap<String, Mat>()

    private fun overrideDir(): java.io.File =
        java.io.File(context.getExternalFilesDir(null) ?: context.filesDir, "override")

    private fun loadTemplate(assetRelPath: String): Mat? {
        val normalized = when {
            assetRelPath.startsWith("profiles/") || assetRelPath.startsWith("maafgo/") -> assetRelPath
            else -> "profiles/$assetRelPath"
        }
        templateCache[normalized]?.let { return it }
        return try {
            // 1. Hot-override: check external user folder first (editable via MT Manager without rebuilding APK!)
            val extFile = java.io.File(overrideDir(), normalized)
            val bytes = if (extFile.exists() && extFile.isFile) {
                extFile.readBytes()
            } else {
                context.assets.open(normalized).use { it.readBytes() }
            }
            val mob = MatOfByte(*bytes)
            val mat = Imgcodecs.imdecode(mob, Imgcodecs.IMREAD_COLOR)
            mob.release()
            if (mat.empty()) {
                mat.release()
                null
            } else {
                templateCache[normalized] = mat
                mat
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun matchRule(frameBgr: Mat, rule: TemplateRule): MatchResult {
        val tplBgr = loadTemplate(rule.template)
            ?: return MatchResult(false, 0.0, 0, 0, 0, 0, rule.name)

        // Crop ROI if specified
        val roiRect = rule.searchRoi?.takeIf { it.size == 4 }?.let { r ->
            val x1 = r[0].coerceIn(0, frameBgr.cols() - 1)
            val y1 = r[1].coerceIn(0, frameBgr.rows() - 1)
            val x2 = r[2].coerceIn(x1 + 1, frameBgr.cols())
            val y2 = r[3].coerceIn(y1 + 1, frameBgr.rows())
            Rect(x1, y1, x2 - x1, y2 - y1)
        } ?: Rect(0, 0, frameBgr.cols(), frameBgr.rows())

        val srcSub = Mat(frameBgr, roiRect)
        val srcProc = preprocess(srcSub, rule.matchMode, rule.hsvLower, rule.hsvUpper)
        val tplProcBase = preprocess(tplBgr, rule.matchMode, rule.hsvLower, rule.hsvUpper)

        var bestScore = -1.0
        var bestX = 0
        var bestY = 0
        var bestW = tplProcBase.cols()
        var bestH = tplProcBase.rows()

        // Try scale 1.0 first and early-exit once threshold is met (cuts ~70% CPU load)
        val rawScales = rule.templateScales.ifEmpty { listOf(1.0) }
        val scales = if (1.0 in rawScales) listOf(1.0) + rawScales.filter { it != 1.0 } else rawScales
        for (scale in scales) {
            val tplScaled = if (scale == 1.0) {
                tplProcBase
            } else {
                val sw = (tplProcBase.cols() * scale).roundToInt().coerceAtLeast(4)
                val sh = (tplProcBase.rows() * scale).roundToInt().coerceAtLeast(4)
                val tmp = Mat()
                Imgproc.resize(tplProcBase, tmp, Size(sw.toDouble(), sh.toDouble()), 0.0, 0.0, Imgproc.INTER_AREA)
                tmp
            }

            if (tplScaled.cols() <= srcProc.cols() && tplScaled.rows() <= srcProc.rows()) {
                val res = Mat()
                Imgproc.matchTemplate(srcProc, tplScaled, res, Imgproc.TM_CCOEFF_NORMED)
                val mm = Core.minMaxLoc(res)
                if (mm.maxVal > bestScore) {
                    bestScore = mm.maxVal
                    bestX = roiRect.x + mm.maxLoc.x.toInt() + tplScaled.cols() / 2
                    bestY = roiRect.y + mm.maxLoc.y.toInt() + tplScaled.rows() / 2
                    bestW = tplScaled.cols()
                    bestH = tplScaled.rows()
                }
                res.release()
            }

            if (tplScaled !== tplProcBase) tplScaled.release()
            if (bestScore >= rule.threshold) break
        }

        srcSub.release()
        srcProc.release()
        tplProcBase.release()

        return MatchResult(
            matched = bestScore >= rule.threshold,
            score = bestScore,
            centerX = bestX,
            centerY = bestY,
            width = bestW,
            height = bestH,
            ruleName = rule.name
        )
    }

    private fun preprocess(srcBgr: Mat, mode: String, hsvLower: List<Int>?, hsvUpper: List<Int>?): Mat {
        return when (mode) {
            "bgr" -> srcBgr.clone()
            "edge" -> {
                val gray = Mat()
                val edges = Mat()
                Imgproc.cvtColor(srcBgr, gray, Imgproc.COLOR_BGR2GRAY)
                Imgproc.Canny(gray, edges, 60.0, 160.0)
                gray.release()
                edges
            }
            "hsv_mask" -> {
                val hsv = Mat()
                val mask = Mat()
                Imgproc.cvtColor(srcBgr, hsv, Imgproc.COLOR_BGR2HSV)
                val lo = hsvLower?.takeIf { it.size == 3 } ?: listOf(0, 0, 150)
                val hi = hsvUpper?.takeIf { it.size == 3 } ?: listOf(179, 255, 255)
                Core.inRange(
                    hsv,
                    Scalar(lo[0].toDouble(), lo[1].toDouble(), lo[2].toDouble()),
                    Scalar(hi[0].toDouble(), hi[1].toDouble(), hi[2].toDouble()),
                    mask
                )
                hsv.release()
                mask
            }
            else -> {
                val gray = Mat()
                Imgproc.cvtColor(srcBgr, gray, Imgproc.COLOR_BGR2GRAY)
                gray
            }
        }
    }

    /**
     * Computes mean absolute pixel difference between two frames (for stability / change detection).
     */
    fun frameDifference(a: Mat, b: Mat): Double {
        if (a.size() != b.size() || a.type() != b.type()) return 255.0
        val diff = Mat()
        Core.absdiff(a, b, diff)
        val mean = Core.mean(diff)
        diff.release()
        return (mean.`val`[0] + mean.`val`[1] + mean.`val`[2]) / 3.0
    }

    /**
     * Checks HSV color ratio inside an ROI (e.g., green free quest header bar, dark story choice bar).
     */
    fun hsvRatio(frameBgr: Mat, roi: List<Int>, lower: List<Int>, upper: List<Int>): Double {
        val x1 = roi[0].coerceIn(0, frameBgr.cols() - 1)
        val y1 = roi[1].coerceIn(0, frameBgr.rows() - 1)
        val x2 = roi[2].coerceIn(x1 + 1, frameBgr.cols())
        val y2 = roi[3].coerceIn(y1 + 1, frameBgr.rows())
        val sub = Mat(frameBgr, Rect(x1, y1, x2 - x1, y2 - y1))
        val hsv = Mat()
        val mask = Mat()
        Imgproc.cvtColor(sub, hsv, Imgproc.COLOR_BGR2HSV)
        Core.inRange(
            hsv,
            Scalar(lower[0].toDouble(), lower[1].toDouble(), lower[2].toDouble()),
            Scalar(upper[0].toDouble(), upper[1].toDouble(), upper[2].toDouble()),
            mask
        )
        val ratio = Core.countNonZero(mask).toDouble() / (mask.rows() * mask.cols()).coerceAtLeast(1)
        sub.release()
        hsv.release()
        mask.release()
        return ratio
    }

    fun releaseAll() {
        templateCache.values.forEach { it.release() }
        templateCache.clear()
        LogBus.i("模板缓存已释放")
    }
}

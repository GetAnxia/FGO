package com.fgo.auto.device

import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.roundToInt

/**
 * Normalizes any physical landscape device screen (e.g. 2400x1080, 1920x1080, 1280x720)
 * into a canonical 1280x720 (16:9) coordinate space, handling letterbox/pillarbox bars,
 * and maps 1280x720 tap/swipe coordinates back to physical pixels.
 */
class ScreenNormalizer(
    val baseWidth: Int = 1280,
    val baseHeight: Int = 720
) {
    @Volatile var deviceWidth: Int = baseWidth
        private set
    @Volatile var deviceHeight: Int = baseHeight
        private set
    @Volatile var offsetX: Int = 0
        private set
    @Volatile var offsetY: Int = 0
        private set
    @Volatile var scaleX: Double = 1.0
        private set
    @Volatile var scaleY: Double = 1.0
        private set

    fun normalize(rawBgr: Mat): Mat {
        val w = rawBgr.cols()
        val h = rawBgr.rows()
        deviceWidth = w
        deviceHeight = h

        if (w == baseWidth && h == baseHeight) {
            offsetX = 0
            offsetY = 0
            scaleX = 1.0
            scaleY = 1.0
            return rawBgr.clone()
        }

        val targetRatio = baseWidth.toDouble() / baseHeight.toDouble() // 16:9
        val actualRatio = w.toDouble() / h.toDouble()

        val cropRect: Rect
        if (actualRatio > targetRatio + 0.01) {
            // Ultra-wide screen (e.g. 20:9 / 21:9): center 16:9 game viewport
            val activeW = (h * targetRatio).roundToInt().coerceAtMost(w)
            offsetX = (w - activeW) / 2
            offsetY = 0
            cropRect = Rect(offsetX, 0, activeW, h)
        } else if (actualRatio < targetRatio - 0.01) {
            // Tall/tablet screen (e.g. 4:3 / 16:10): center 16:9 viewport
            val activeH = (w / targetRatio).roundToInt().coerceAtMost(h)
            offsetX = 0
            offsetY = (h - activeH) / 2
            cropRect = Rect(0, offsetY, w, activeH)
        } else {
            offsetX = 0
            offsetY = 0
            cropRect = Rect(0, 0, w, h)
        }

        scaleX = cropRect.width.toDouble() / baseWidth.toDouble()
        scaleY = cropRect.height.toDouble() / baseHeight.toDouble()

        val cropped = Mat(rawBgr, cropRect)
        val resized = Mat()
        Imgproc.resize(
            cropped,
            resized,
            Size(baseWidth.toDouble(), baseHeight.toDouble()),
            0.0,
            0.0,
            Imgproc.INTER_AREA
        )
        cropped.release()
        return resized
    }

    fun toDevicePoint(x1280: Int, y720: Int): Pair<Int, Int> {
        val px = (offsetX + x1280 * scaleX).roundToInt().coerceIn(0, (deviceWidth - 1).coerceAtLeast(0))
        val py = (offsetY + y720 * scaleY).roundToInt().coerceIn(0, (deviceHeight - 1).coerceAtLeast(0))
        return px to py
    }
}

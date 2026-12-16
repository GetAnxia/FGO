package com.fgo.auto.device

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import com.fgo.auto.LogBus
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.imgcodecs.Imgcodecs

/**
 * Shizuku-privileged 1280x720 VirtualDisplay manager using Android's native
 * `overlay_display_devices` (100% compatible with Shizuku UID 2000 without CAPTURE_VIDEO_OUTPUT).
 */
class VirtualDisplayManager(private val context: Context) {

    val width = 1280
    val height = 720
    val dpi = 240

    @Volatile
    var displayId: Int = -1
        private set

    @Volatile
    var latestPreviewBitmap: Bitmap? = null
        private set

    val isActive: Boolean
        get() = displayId > 0

    /**
     * Creates a 1280x720 secondary virtual display via Shizuku privileged shell
     * and resolves its live displayId.
     */
    fun createViaShizuku(shell: IShellService): Int {
        // Check if an overlay display already exists
        findOverlayDisplayId()?.let { existing ->
            displayId = existing
            LogBus.i("复用已有 1280×720 虚拟屏 (displayId=$existing)")
            return existing
        }

        return try {
            shell.execCommand("settings put global overlay_display_devices ${width}x${height}/$dpi")
            // Wait up to 3 seconds for system DisplayManager to register the new virtual display
            var foundId = -1
            for (i in 0 until 15) {
                Thread.sleep(200)
                foundId = findOverlayDisplayId() ?: -1
                if (foundId > 0) break
            }
            if (foundId > 0) {
                displayId = foundId
                LogBus.i("虚拟屏创建成功: 1280×720 (displayId=$foundId)")
            } else {
                LogBus.i("虚拟屏创建超时：未检测到 overlay 显示设备")
            }
            foundId
        } catch (e: Throwable) {
            LogBus.i("创建虚拟屏失败: ${e.message}")
            -1
        }
    }

    private fun findOverlayDisplayId(): Int? {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        val displays = dm.displays
        // Pick non-default display (displayId > 0), preferring Overlay/1280x720
        val secondary = displays.filter { it.displayId > 0 }
        return secondary.lastOrNull()?.displayId
    }

    /**
     * Captures the virtual display via Shizuku `screencap -d <displayId> -p`
     * and updates latestPreviewBitmap for the Screen tab.
     */
    fun captureBgrViaShizuku(shell: IShellService): Mat? {
        if (!isActive) return null
        return try {
            val bytes = shell.screencapDisplayPng(displayId)
            if (bytes == null || bytes.isEmpty()) return null

            // Update preview Bitmap for UI
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { bmp ->
                latestPreviewBitmap = bmp
            }

            val mob = MatOfByte(*bytes)
            val mat = Imgcodecs.imdecode(mob, Imgcodecs.IMREAD_COLOR)
            mob.release()
            if (mat.empty()) {
                mat.release()
                null
            } else {
                mat
            }
        } catch (e: Throwable) {
            LogBus.i("虚拟屏截屏异常: ${e.message}")
            null
        }
    }

    fun releaseViaShizuku(shell: IShellService?) {
        try {
            shell?.execCommand("settings put global overlay_display_devices null")
        } catch (_: Throwable) {
        }
        displayId = -1
        latestPreviewBitmap = null
        LogBus.i("虚拟屏已关闭并释放")
    }
}

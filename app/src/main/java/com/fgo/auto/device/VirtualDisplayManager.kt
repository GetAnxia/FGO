package com.fgo.auto.device

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.fgo.auto.LogBus
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.imgcodecs.Imgcodecs

/**
 * Delegates headless 1280x720 VirtualDisplay creation and ImageReader capture
 * to ShizukuShellService (UID 2000), matching OAS-Android / Anxia-Android.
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

    fun createViaShizuku(shell: IShellService, targetDpi: Int = 240): Int {
        if (isActive) return displayId
        return try {
            val apkPath = context.applicationInfo.sourceDir
            val id = shell.createHeadlessDisplay(apkPath, width, height, targetDpi)
            if (id > 0) {
                displayId = id
                LogBus.i("虚拟屏幕已创建 (1280×720, ${targetDpi} DPI, ID=$id)")
            } else {
                val err = try { shell.lastError } catch (_: Throwable) { "" }
                LogBus.i("无头虚拟屏创建失败: $err")
            }
            id
        } catch (e: Throwable) {
            LogBus.i("创建无头虚拟屏异常: ${e.message}")
            -1
        }
    }

    fun captureBgrViaShizuku(shell: IShellService): Mat? {
        if (!isActive) return null
        return try {
            val bytes = shell.screencapDisplayPng(displayId)
            if (bytes == null || bytes.isEmpty()) return null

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
            LogBus.i("虚拟屏取帧异常: ${e.message}")
            null
        }
    }

    fun releaseViaShizuku(shell: IShellService?) {
        try {
            shell?.releaseHeadlessDisplay()
        } catch (_: Throwable) {
        }
        displayId = -1
        latestPreviewBitmap = null
        LogBus.i("后台虚拟屏已释放")
    }
}

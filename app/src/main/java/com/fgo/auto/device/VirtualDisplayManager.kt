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

    fun updateFromSurfaceCopy(bmp: Bitmap) {
        latestPreviewBitmap = bmp
    }

    fun captureBgrFromPreviewBitmap(): Mat? {
        val bmp = latestPreviewBitmap ?: return null
        if (bmp.isRecycled) return null
        return try {
            val rgba = Mat()
            org.opencv.android.Utils.bitmapToMat(bmp, rgba)
            val bgr = Mat()
            org.opencv.imgproc.Imgproc.cvtColor(rgba, bgr, org.opencv.imgproc.Imgproc.COLOR_RGBA2BGR)
            rgba.release()
            bgr
        } catch (_: Throwable) {
            null
        }
    }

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
            // Read JPEG directly from localhost ShellVdMain socket (bypasses 1MB Binder buffer limit!)
            val bytes = fetchDirectFromDaemon()
            if (bytes == null || bytes.isEmpty()) {
                // When 60 FPS SurfaceView GPU preview is attached, ImageReader is paused;
                // seamlessly use the zero-flicker PixelCopy frame from SurfaceView!
                return captureBgrFromPreviewBitmap()
            }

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

    private fun fetchDirectFromDaemon(): ByteArray? {
        return try {
            java.net.Socket("127.0.0.1", ShellVdMain.PORT).use { sock ->
                sock.soTimeout = 1500
                val dos = java.io.DataOutputStream(sock.getOutputStream())
                val dis = java.io.DataInputStream(sock.getInputStream())
                dos.writeUTF("FRAME")
                dos.flush()
                val len = dis.readInt()
                if (len <= 0) return null
                val buf = ByteArray(len)
                dis.readFully(buf)
                buf
            }
        } catch (_: Throwable) {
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

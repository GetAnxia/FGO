package com.fgo.auto.device

import android.content.Context
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import com.fgo.auto.LogBus
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc

/**
 * Anxia-Android style 1280x720 VirtualDisplay manager.
 * Supports both OpenCV Mat capture (for automation) and Bitmap capture (for live UI preview).
 */
class VirtualDisplayManager(private val context: Context) {

    val width = 1280
    val height = 720
    val dpi = 240

    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    @Volatile
    var latestPreviewBitmap: Bitmap? = null
        private set

    val displayId: Int
        get() = virtualDisplay?.display?.displayId ?: -1

    val isActive: Boolean
        get() = virtualDisplay != null && displayId > 0

    fun create(): Int {
        if (isActive) return displayId
        return try {
            val dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader = reader

            val flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION

            val vd = dm.createVirtualDisplay(
                "FGO_VirtualDisplay",
                width,
                height,
                dpi,
                reader.surface,
                flags
            )
            virtualDisplay = vd
            val id = vd.display.displayId
            LogBus.i("虚拟屏已创建: 1280×720 (displayId=$id)")
            id
        } catch (e: Throwable) {
            LogBus.i("创建虚拟屏失败: ${e.message}")
            release()
            -1
        }
    }

    /**
     * Captures latest frame as a 1280x720 BGR Mat and updates latestPreviewBitmap.
     */
    fun captureBgr(): Mat? {
        val reader = imageReader ?: return null
        val image = try {
            reader.acquireLatestImage()
        } catch (_: Throwable) {
            null
        } ?: return null

        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * width

            val fullW = width + rowPadding / pixelStride
            val bmp = Bitmap.createBitmap(fullW, height, Bitmap.Config.ARGB_8888)
            buffer.rewind()
            bmp.copyPixelsFromBuffer(buffer)
            val croppedBmp = if (rowPadding > 0) {
                Bitmap.createBitmap(bmp, 0, 0, width, height).also { bmp.recycle() }
            } else {
                bmp
            }
            latestPreviewBitmap = croppedBmp

            // Convert buffer to OpenCV BGR Mat
            buffer.rewind()
            val rgbaMat = Mat(height, fullW, CvType.CV_8UC4)
            val bytes = ByteArray(buffer.remaining())
            buffer.get(bytes)
            rgbaMat.put(0, 0, bytes)
            val cropped = if (rowPadding > 0) rgbaMat.submat(0, height, 0, width) else rgbaMat
            val bgr = Mat()
            Imgproc.cvtColor(cropped, bgr, Imgproc.COLOR_RGBA2BGR)
            if (cropped !== rgbaMat) cropped.release()
            rgbaMat.release()
            bgr
        } catch (e: Throwable) {
            LogBus.i("虚拟屏取帧异常: ${e.message}")
            null
        } finally {
            image.close()
        }
    }

    fun release() {
        try {
            virtualDisplay?.release()
        } catch (_: Throwable) {
        }
        try {
            imageReader?.close()
        } catch (_: Throwable) {
        }
        virtualDisplay = null
        imageReader = null
        latestPreviewBitmap = null
        LogBus.i("虚拟屏已释放")
    }
}

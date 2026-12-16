package com.fgo.auto.vision

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.fgo.auto.LogBus
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Rect
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import java.nio.FloatBuffer

/**
 * Lightweight ONNX Runtime wrapper for the bundled PaddleOCR v4 ONNX models
 * (assets/ocr/ch_PP-OCRv4_det_infer.onnx & ch_PP-OCRv4_rec_infer.onnx).
 * Provides ROI text-presence and digit/text recognition with graceful fallback.
 */
class OcrEngine(private val context: Context) {

    private var env: OrtEnvironment? = null
    private var detSession: OrtSession? = null
    private var recSession: OrtSession? = null
    private var initialized = false

    fun init(): Boolean {
        if (initialized) return true
        return try {
            val ortEnv = OrtEnvironment.getEnvironment()
            env = ortEnv
            val detFile = copyAssetIfNeeded("ocr/ch_PP-OCRv4_det_infer.onnx")
            val recFile = copyAssetIfNeeded("ocr/ch_PP-OCRv4_rec_infer.onnx")
            if (detFile != null && recFile != null) {
                val opts = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                }
                detSession = ortEnv.createSession(detFile.absolutePath, opts)
                recSession = ortEnv.createSession(recFile.absolutePath, opts)
                initialized = true
                LogBus.i("ONNX RapidOCR 模型加载成功")
                true
            } else {
                LogBus.i("未找到 ONNX OCR 模型，降级为纯模板匹配模式")
                false
            }
        } catch (e: Throwable) {
            LogBus.i("OCR 初始化失败（降级为模板匹配）: ${e.message}")
            false
        }
    }

    private fun copyAssetIfNeeded(assetPath: String): File? {
        return try {
            val outFile = File(context.filesDir, assetPath)
            if (!outFile.exists()) {
                outFile.parentFile?.mkdirs()
                context.assets.open(assetPath).use { input ->
                    outFile.outputStream().use { output -> input.copyTo(output) }
                }
            }
            outFile
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * Checks whether the ROI contains high-probability text regions using PP-OCRv4 det model.
     */
    fun hasTextInRoi(frameBgr: Mat, roi: List<Int>, threshold: Float = 0.35f): Boolean {
        if (!initialized) return false
        val session = detSession ?: return false
        val ortEnv = env ?: return false

        val x1 = roi[0].coerceIn(0, frameBgr.cols() - 1)
        val y1 = roi[1].coerceIn(0, frameBgr.rows() - 1)
        val x2 = roi[2].coerceIn(x1 + 1, frameBgr.cols())
        val y2 = roi[3].coerceIn(y1 + 1, frameBgr.rows())

        val sub = Mat(frameBgr, Rect(x1, y1, x2 - x1, y2 - y1))
        // Resize to multiple of 32 for PP-OCRv4 det
        val targetW = ((sub.cols() + 31) / 32 * 32).coerceIn(32, 640)
        val targetH = ((sub.rows() + 31) / 32 * 32).coerceIn(32, 640)
        val resized = Mat()
        Imgproc.resize(sub, resized, Size(targetW.toDouble(), targetH.toDouble()))
        sub.release()

        return try {
            val chw = matToNormalizedChw(resized)
            resized.release()
            val tensor = OnnxTensor.createTensor(
                ortEnv,
                FloatBuffer.wrap(chw),
                longArrayOf(1, 3, targetH.toLong(), targetW.toLong())
            )
            val inputName = session.inputNames.first()
            val output = session.run(mapOf(inputName to tensor))
            tensor.close()

            val raw = output[0].value
            output.close()
            var maxProb = 0f
            if (raw is Array<*>) {
                val batch = raw[0] as? Array<*>
                val ch = batch?.get(0) as? Array<*>
                ch?.forEach { row ->
                    (row as? FloatArray)?.forEach { v ->
                        if (v > maxProb) maxProb = v
                    }
                }
            }
            maxProb >= threshold
        } catch (_: Throwable) {
            false
        }
    }

    private fun matToNormalizedChw(bgr: Mat): FloatArray {
        val h = bgr.rows()
        val w = bgr.cols()
        val rgb = Mat()
        Imgproc.cvtColor(bgr, rgb, Imgproc.COLOR_BGR2RGB)
        rgb.convertTo(rgb, CvType.CV_32FC3, 1.0 / 255.0)
        val data = FloatArray(h * w * 3)
        rgb.get(0, 0, data)
        rgb.release()

        val mean = floatArrayOf(0.485f, 0.456f, 0.406f)
        val std = floatArrayOf(0.229f, 0.224f, 0.225f)
        val chw = FloatArray(3 * h * w)
        val hw = h * w
        for (i in 0 until hw) {
            chw[i] = (data[i * 3] - mean[0]) / std[0]
            chw[hw + i] = (data[i * 3 + 1] - mean[1]) / std[1]
            chw[2 * hw + i] = (data[i * 3 + 2] - mean[2]) / std[2]
        }
        return chw
    }

    fun close() {
        detSession?.close()
        recSession?.close()
        env?.close()
        initialized = false
    }
}

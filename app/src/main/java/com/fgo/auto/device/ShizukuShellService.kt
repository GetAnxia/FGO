package com.fgo.auto.device

import java.io.ByteArrayOutputStream
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's privileged shell process (UID 2000).
 * Supports main screen and virtual display screencap/input without CAPTURE_VIDEO_OUTPUT restrictions.
 */
class ShizukuShellService : IShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun screencapPng(): ByteArray = runScreencap("screencap -p")

    override fun screencapDisplayPng(displayId: Int): ByteArray {
        return if (displayId > 0) {
            runScreencap("screencap -d $displayId -p")
        } else {
            runScreencap("screencap -p")
        }
    }

    private fun runScreencap(cmd: String): ByteArray {
        val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        val out = ByteArrayOutputStream(512 * 1024)
        proc.inputStream.use { input ->
            val buf = ByteArray(16384)
            var len: Int
            while (input.read(buf).also { len = it } != -1) {
                out.write(buf, 0, len)
            }
        }
        proc.waitFor()
        return out.toByteArray()
    }

    override fun execCommand(cmd: String): Int {
        val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        return proc.waitFor()
    }

    override fun execCommandOutput(cmd: String): String {
        val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        val text = proc.inputStream.bufferedReader().use { it.readText() }
        proc.waitFor()
        return text
    }
}

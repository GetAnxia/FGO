package com.fgo.auto.device

import java.io.ByteArrayOutputStream
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's privileged shell process (Anxia-Android style).
 * Provides zero-root screencap and touch injection without spawning external ADB daemons.
 */
class ShizukuShellService : IShellService.Stub() {

    override fun destroy() {
        exitProcess(0)
    }

    override fun screencapPng(): ByteArray {
        val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", "screencap -p"))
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

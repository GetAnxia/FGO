package com.fgo.auto.device

import android.os.Process
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import kotlin.system.exitProcess

/**
 * Runs inside Shizuku's privileged process (UID 0 or UID 2000).
 * Spawns ShellVdMain as a true UID 2000 (com.android.shell) app_process daemon so
 * Binder calling uid is strictly 2000 (matching Anxia-Android's spawnShellBridge).
 */
class ShizukuShellService : IShellService.Stub() {

    @Volatile private var lastErrorMsg: String = ""
    @Volatile private var vdDisplayId: Int = -1

    override fun getLastError(): String = lastErrorMsg

    override fun destroy() {
        releaseHeadlessDisplay()
        exitProcess(0)
    }

    override fun createHeadlessDisplay(apkPath: String, width: Int, height: Int, dpi: Int): Int {
        lastErrorMsg = ""
        // Try querying existing daemon first
        queryDaemonId()?.let { (id, _) ->
            if (id > 0) {
                vdDisplayId = id
                return id
            }
        }

        // Spawn standalone UID 2000 app_process daemon with multi-root fallback (su 2000 / su shell / direct)
        val logFile = "/data/local/tmp/fgo_vd.log"
        val appProc = "CLASSPATH=$apkPath app_process / com.fgo.auto.device.ShellVdMain $width $height $dpi >$logFile 2>&1 &"
        val candidates = if (Process.myUid() == 0) {
            listOf(
                "su 2000 -c \"$appProc\"",
                "su shell -c \"$appProc\"",
                "setsid $appProc"
            )
        } else {
            listOf(appProc)
        }

        for (spawnCmd in candidates) {
            try {
                Runtime.getRuntime().exec(arrayOf("sh", "-c", spawnCmd))
            } catch (_: Throwable) {
            }
            for (i in 0 until 15) {
                Thread.sleep(200)
                val res = queryDaemonId()
                if (res != null) {
                    val (id, err) = res
                    if (id > 0) {
                        vdDisplayId = id
                        return id
                    } else if (err.isNotEmpty()) {
                        lastErrorMsg = "ShellVdMain(UID=2000): $err"
                        return -1
                    }
                }
            }
        }
        val dump = execCommandOutput("cat $logFile 2>/dev/null | tail -n 5").trim()
        lastErrorMsg = "等待 UID 2000 虚拟屏守护进程超时${if (dump.isNotEmpty()) ": $dump" else ""}"
        return -1
    }

    private fun queryDaemonId(): Pair<Int, String>? {
        return try {
            Socket("127.0.0.1", ShellVdMain.PORT).use { sock ->
                sock.soTimeout = 1500
                val dos = DataOutputStream(sock.getOutputStream())
                val dis = DataInputStream(sock.getInputStream())
                dos.writeUTF("ID")
                dos.flush()
                val id = dis.readInt()
                val err = dis.readUTF()
                id to err
            }
        } catch (_: Throwable) {
            null
        }
    }

    override fun releaseHeadlessDisplay() {
        try {
            Socket("127.0.0.1", ShellVdMain.PORT).use { sock ->
                sock.soTimeout = 1000
                val dos = DataOutputStream(sock.getOutputStream())
                val dis = DataInputStream(sock.getInputStream())
                dos.writeUTF("QUIT")
                dos.flush()
                dis.readUTF()
            }
        } catch (_: Throwable) {
        }
        vdDisplayId = -1
    }

    override fun launchOnDisplay(packageName: String, displayId: Int): Int {
        if (displayId > 0 && displayId == vdDisplayId) {
            try {
                Socket("127.0.0.1", ShellVdMain.PORT).use { sock ->
                    sock.soTimeout = 5000
                    val dos = DataOutputStream(sock.getOutputStream())
                    val dis = DataInputStream(sock.getInputStream())
                    dos.writeUTF("LAUNCH")
                    dos.writeUTF(packageName)
                    dos.flush()
                    val rc = dis.readInt()
                    if (rc == 0) return 0
                }
            } catch (_: Throwable) {
            }
        }
        val resolved = execCommandOutput("cmd package resolve-activity --brief $packageName")
            .lines()
            .map { it.trim() }
            .lastOrNull { it.contains("/") }

        val target = resolved ?: "$packageName/jp.delightworks.Fgo.player.AndroidPlugin"
        return if (displayId > 0) {
            execCommand("am start --display $displayId -n $target")
        } else {
            execCommand("am start -n $target")
        }
    }

    override fun screencapPng(): ByteArray = runScreencap("screencap -p")

    override fun screencapDisplayPng(displayId: Int): ByteArray {
        if (displayId > 0 && displayId == vdDisplayId) {
            val fromDaemon = fetchDaemonFrame()
            if (fromDaemon != null && fromDaemon.isNotEmpty()) return fromDaemon
        }
        return if (displayId > 0) {
            runScreencap("screencap -d $displayId -p")
        } else {
            runScreencap("screencap -p")
        }
    }

    private fun fetchDaemonFrame(): ByteArray? {
        return try {
            Socket("127.0.0.1", ShellVdMain.PORT).use { sock ->
                sock.soTimeout = 2000
                val dos = DataOutputStream(sock.getOutputStream())
                val dis = DataInputStream(sock.getInputStream())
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

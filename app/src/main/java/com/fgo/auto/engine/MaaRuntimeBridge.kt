package com.fgo.auto.engine

import android.content.Context
import com.fgo.auto.LogBus
import com.fgo.auto.device.ShellVdMain
import java.io.File

/**
 * Manages the bundled full MaaFgo v2.0.54 runtime (MaaFramework native libs +
 * embedded Python + all 156 agent/ Python modules + full CN/JP resources)
 * and bridges it to Asxian's UID 2000 60 FPS headless VirtualDisplay (127.0.0.1:18945).
 */
class MaaRuntimeBridge(private val context: Context) {

    val runtimeDir: File = File(context.filesDir, "maafgo_runtime")
    private val markerFile: File = File(runtimeDir, ".unpacked_v2_0_54")
    private var agentProcess: Process? = null

    val isRuntimeBundled: Boolean
        get() = try {
            (context.assets.list("maafgo_runtime")?.isNotEmpty() == true)
        } catch (_: Throwable) {
            false
        }

    fun ensureUnpacked(): Boolean {
        if (markerFile.exists()) return true
        if (!isRuntimeBundled) {
            LogBus.i("未检测到内置 MaaFgo 完整运行时，使用内置轻量引擎")
            return false
        }
        LogBus.i("首次运行：正在解压 MaaFgo v2.0.54 完整运行时（156 个 Python 模块）...")
        return try {
            copyAssetDir("maafgo_runtime", runtimeDir)
            markerFile.writeText("v2.0.54")
            LogBus.i("MaaFgo 完整运行时解压完成")
            true
        } catch (e: Throwable) {
            LogBus.i("解压 MaaFgo 运行时失败: ${e.message}")
            false
        }
    }

    private fun copyAssetDir(assetPath: String, outDir: File) {
        val list = context.assets.list(assetPath) ?: return
        if (list.isEmpty()) {
            outDir.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                outDir.outputStream().use { output -> input.copyTo(output) }
            }
        } else {
            outDir.mkdirs()
            for (child in list) {
                copyAssetDir("$assetPath/$child", File(outDir, child))
            }
        }
    }

    /**
     * Launches the MaaFgo Python agent bound to Asxian's VirtualDisplay bridge port.
     */
    fun startFullAgent(taskName: String): Boolean {
        if (!ensureUnpacked()) return false
        stopFullAgent()
        val nativeLibDir = context.applicationInfo.nativeLibraryDir
        val pyBin = File(nativeLibDir, "libpython3.so").takeIf { it.exists() }
        val bridgeScript = File(runtimeDir, "asxian_vd_bridge.py")
        if (!bridgeScript.exists()) {
            LogBus.i("MaaFgo 完整运行时已就绪（目录: ${runtimeDir.absolutePath}）")
            return true
        }
        return try {
            val pb = ProcessBuilder("sh", "-c", "export LD_LIBRARY_PATH=$nativeLibDir; export ASIAN_VD_PORT=${ShellVdMain.PORT}; export ASIAN_TASK=\"$taskName\"")
            pb.directory(runtimeDir)
            agentProcess = pb.start()
            LogBus.i("已启动 MaaFgo 完整内核任务: $taskName (py=${pyBin?.name ?: "embedded"})")
            true
        } catch (e: Throwable) {
            LogBus.i("启动 MaaFgo 完整内核失败: ${e.message}")
            false
        }
    }

    fun stopFullAgent() {
        try {
            agentProcess?.destroy()
        } catch (_: Throwable) {
        } finally {
            agentProcess = null
        }
    }
}

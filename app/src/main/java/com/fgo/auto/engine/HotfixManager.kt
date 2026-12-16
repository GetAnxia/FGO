package com.fgo.auto.engine

import android.content.Context
import com.fgo.auto.LogBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

/**
 * OAS-style hotfix manager: downloads hotfix/ (pure CN images, pages.json, fgo_oas/ Python engine)
 * directly from GitHub main branch into external override storage without rebuilding the APK.
 */
class HotfixManager(private val context: Context) {

    companion object {
        const val DEFAULT_ZIP_URL = "https://github.com/GetAnxia/FGO/archive/refs/heads/main.zip"
    }

    val overrideRoot: File
        get() = File(context.getExternalFilesDir(null) ?: context.filesDir, "override")

    val hotfixDir: File
        get() = File(overrideRoot, "hotfix")

    suspend fun pullFromGithub(zipUrl: String = DEFAULT_ZIP_URL): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            LogBus.i("正在从仓库拉取最新热更新包...")
            val conn = (URL(zipUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 30000
                instanceFollowRedirects = true
            }
            if (conn.responseCode !in 200..299) {
                error("HTTP ${conn.responseCode}")
            }

            var extracted = 0
            val templatesOverrideDir = File(overrideRoot, "profiles/templates")
            hotfixDir.mkdirs()
            templatesOverrideDir.mkdirs()

            ZipInputStream(BufferedInputStream(conn.inputStream)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    val name = entry.name
                    val idxHotfix = name.indexOf("/hotfix/")
                    val idxTasks = name.indexOf("/tasks/")
                    if (idxHotfix >= 0 && !entry.isDirectory) {
                        val rel = name.substring(idxHotfix + "/hotfix/".length)
                        if (rel.isNotEmpty() && !rel.contains("..")) {
                            val outFile = File(hotfixDir, rel)
                            outFile.parentFile?.mkdirs()
                            val bytes = zis.readBytes()
                            outFile.writeBytes(bytes)
                            if (rel.startsWith("images/cn/") && rel.endsWith(".png")) {
                                File(templatesOverrideDir, outFile.name).writeBytes(bytes)
                            }
                            extracted++
                        }
                    } else if (idxTasks >= 0 && !entry.isDirectory) {
                        val rel = name.substring(idxTasks + "/tasks/".length)
                        if (rel.isNotEmpty() && !rel.contains("..")) {
                            val outFile = File(File(overrideRoot, "tasks"), rel)
                            outFile.parentFile?.mkdirs()
                            val bytes = zis.readBytes()
                            outFile.writeBytes(bytes)
                            if (rel.endsWith(".png")) {
                                File(templatesOverrideDir, outFile.name).writeBytes(bytes)
                            }
                            extracted++
                        }
                    }
                    zis.closeEntry()
                }
            }
            conn.disconnect()
            LogBus.i("热更新拉取完成：共更新 $extracted 个文件（图库/路由/脚本已热生效）")
            extracted
        }.onFailure { e ->
            LogBus.i("热更新拉取失败: ${e.message}")
        }
    }
}

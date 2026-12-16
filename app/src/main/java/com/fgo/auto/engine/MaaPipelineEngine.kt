package com.fgo.auto.engine

import android.content.Context
import com.fgo.auto.LogBus
import com.fgo.auto.device.ShizukuController
import com.fgo.auto.vision.TemplateMatcher
import com.fgo.auto.vision.TemplateRule
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.delay
import org.opencv.core.Mat

/**
 * Lightweight MaaFramework Pipeline JSON interpreter for xlxyvergil/MaaFgo 1280x720 pipelines.
 * Supports:
 * - recognition: DirectHit, TemplateMatch, ColorMatch
 * - action: Click, Swipe, DoNothing, StopTask
 * - roi: [x, y, w, h] (converted to [x1, y1, x2, y2])
 * - next: ordered list of candidate node names
 * - pre_delay / post_delay
 */
class MaaPipelineEngine(
    private val context: Context,
    private val device: ShizukuController,
    private val matcher: TemplateMatcher
) {
    private val nodes = linkedMapOf<String, JsonObject>()
    private var loaded = false
    @Volatile var preferJpTemplates: Boolean = false

    private fun resolveTemplatePath(tpl: String): String {
        if (preferJpTemplates) {
            val jpPath = "maafgo/jp/image/$tpl"
            try {
                context.assets.open(jpPath).close()
                return jpPath
            } catch (_: Throwable) {
            }
        }
        return "maafgo/image/$tpl"
    }

    fun loadAllPipelines() {
        if (loaded) return
        nodes.clear()
        try {
            val files = context.assets.list("maafgo/pipeline") ?: emptyArray()
            for (file in files) {
                if (!file.endsWith(".json")) continue
                val text = context.assets.open("maafgo/pipeline/$file")
                    .bufferedReader().use { it.readText() }
                val obj = JsonParser.parseString(text).asJsonObject
                for ((k, v) in obj.entrySet()) {
                    if (v.isJsonObject) {
                        nodes[k] = v.asJsonObject
                    }
                }
            }
            // Hot-override: load any user-updated pipeline JSONs from external override folder
            val extPipeDir = java.io.File(
                context.getExternalFilesDir(null) ?: context.filesDir,
                "override/maafgo/pipeline"
            )
            extPipeDir.listFiles()?.filter { it.name.endsWith(".json") }?.forEach { f ->
                try {
                    val obj = JsonParser.parseString(f.readText()).asJsonObject
                    for ((k, v) in obj.entrySet()) {
                        if (v.isJsonObject) nodes[k] = v.asJsonObject
                    }
                } catch (_: Throwable) {
                }
            }
            loaded = true
            LogBus.i("MaaFgo Pipeline 引擎已加载 ${nodes.size} 个状态节点")
        } catch (e: Throwable) {
            LogBus.i("加载 MaaFgo Pipeline 失败: ${e.message}")
        }
    }

    fun hasNode(name: String): Boolean = nodes.containsKey(name)

    /**
     * Evaluates a list of candidate MaaFgo node names against the current 1280x720 frame.
     * Returns the matched node's `next` list if executed, or null if no candidate matched.
     */
    suspend fun stepCandidates(frame: Mat, candidateNames: List<String>): List<String>? {
        if (!loaded) loadAllPipelines()
        for (name in candidateNames) {
            val node = nodes[name] ?: continue
            val hit = evaluateNode(frame, name, node) ?: continue
            executeAction(name, node, hit.first, hit.second)
            return extractStringList(node.get("next"))
        }
        return null
    }

    fun matchNodeByName(frame: Mat, name: String): Pair<Int, Int>? {
        if (!loaded) loadAllPipelines()
        val node = nodes[name] ?: return null
        return evaluateNode(frame, name, node)
    }

    private fun evaluateNode(frame: Mat, name: String, node: JsonObject): Pair<Int, Int>? {
        val recogEl = node.get("recognition")
        if (recogEl != null && recogEl.isJsonObject) {
            return evaluateV2Recognition(frame, name, recogEl.asJsonObject)
        }
        val recog = node.str("recognition") ?: "DirectHit"
        val roiXYWH = node.intList("roi")
        val roiXYXY = roiXYWH?.takeIf { it.size == 4 }?.let { r ->
            listOf(r[0], r[1], r[0] + r[2], r[1] + r[3])
        }

        return when (recog) {
            "DirectHit" -> {
                val cx = roiXYWH?.let { it[0] + it[2] / 2 } ?: 640
                val cy = roiXYWH?.let { it[1] + it[3] / 2 } ?: 360
                cx to cy
            }
            "TemplateMatch" -> {
                val templates = extractStringList(node.get("template"))
                val threshold = node.dbl("threshold", 0.78)
                for (tpl in templates) {
                    val rule = TemplateRule(
                        name = name,
                        template = resolveTemplatePath(tpl),
                        threshold = threshold,
                        matchMode = "bgr",
                        searchRoi = roiXYXY
                    )
                    val res = matcher.matchRule(frame, rule)
                    if (res.matched) return res.centerX to res.centerY
                }
                null
            }
            "ColorMatch" -> {
                val lower = node.intList("lower") ?: return null
                val upper = node.intList("upper") ?: return null
                val roi = roiXYXY ?: listOf(0, 0, 1280, 720)
                val ratio = matcher.hsvRatio(frame, roi, lower, upper)
                if (ratio >= 0.05) {
                    ((roi[0] + roi[2]) / 2) to ((roi[1] + roi[3]) / 2)
                } else null
            }
            else -> null
        }
    }

    private fun evaluateV2Recognition(frame: Mat, name: String, recogObj: JsonObject): Pair<Int, Int>? {
        val type = recogObj.str("type") ?: return null
        val param = recogObj.getAsJsonObject("param") ?: JsonObject()
        return when (type) {
            "Or" -> {
                val arr = param.getAsJsonArray("any_of") ?: return null
                for (el in arr) {
                    if (!el.isJsonObject) continue
                    val subRec = el.asJsonObject.getAsJsonObject("recognition") ?: continue
                    val hit = evaluateV2Recognition(frame, name, subRec)
                    if (hit != null) return hit
                }
                null
            }
            "TemplateMatch" -> {
                val roiXYWH = param.intList("roi")
                val roiXYXY = roiXYWH?.takeIf { it.size == 4 }?.let { r ->
                    listOf(r[0], r[1], r[0] + r[2], r[1] + r[3])
                }
                val templates = extractStringList(param.get("template"))
                val threshold = param.dbl("threshold", 0.78)
                for (tpl in templates) {
                    val rule = TemplateRule(
                        name = name,
                        template = resolveTemplatePath(tpl),
                        threshold = threshold,
                        matchMode = "bgr",
                        searchRoi = roiXYXY
                    )
                    val res = matcher.matchRule(frame, rule)
                    if (res.matched) return res.centerX to res.centerY
                }
                null
            }
            else -> null
        }
    }

    private suspend fun executeAction(name: String, node: JsonObject, matchX: Int, matchY: Int) {
        val preDelay = node.dbl("pre_delay", 100.0).toLong().coerceIn(0, 3000)
        if (preDelay > 0) delay(preDelay)

        val action = node.str("action") ?: "DoNothing"
        LogBus.i("MaaFgo 节点 [$name] -> $action")

        when (action) {
            "Click" -> {
                val target = node.intList("target")
                val tx = when {
                    target != null && target.size == 4 -> target[0] + target[2] / 2
                    target != null && target.size == 2 -> target[0]
                    else -> matchX
                }
                val ty = when {
                    target != null && target.size == 4 -> target[1] + target[3] / 2
                    target != null && target.size == 2 -> target[1]
                    else -> matchY
                }
                device.tap(tx, ty, jitterPx = 5)
            }
            "Swipe" -> {
                val begin = node.intList("begin")
                val end = node.intList("end")
                val dur = node.dbl("duration", 320.0).toInt().coerceIn(100, 1500)
                if (begin != null && begin.size >= 2 && end != null && end.size >= 2) {
                    val x1 = if (begin.size == 4) begin[0] + begin[2] / 2 else begin[0]
                    val y1 = if (begin.size == 4) begin[1] + begin[3] / 2 else begin[1]
                    val x2 = if (end.size == 4) end[0] + end[2] / 2 else end[0]
                    val y2 = if (end.size == 4) end[1] + end[3] / 2 else end[1]
                    device.swipe(x1, y1, x2, y2, dur)
                }
            }
            "DoNothing", "StopTask" -> {
                // No tap
            }
        }

        val postDelay = node.dbl("post_delay", 200.0).toLong().coerceIn(0, 3000)
        if (postDelay > 0) delay(postDelay)
    }

    private fun extractStringList(el: JsonElement?): List<String> {
        if (el == null || el.isJsonNull) return emptyList()
        if (el.isJsonPrimitive) return listOf(el.asString)
        if (el.isJsonArray) return el.asJsonArray.mapNotNull { if (it.isJsonPrimitive) it.asString else null }
        return emptyList()
    }
}

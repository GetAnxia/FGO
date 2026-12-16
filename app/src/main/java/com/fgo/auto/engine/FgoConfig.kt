package com.fgo.auto.engine

import android.content.Context
import android.content.SharedPreferences
import com.fgo.auto.LogBus
import com.fgo.auto.vision.TemplateRule
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

enum class RunMode(val label: String) {
    INFINITE_FARM("周回无限刷"),
    FREE_QUEST("自由关卡首通"),
    MAIN_STORY("主线剧情推进")
}

data class UserSettings(
    val runMode: RunMode = RunMode.INFINITE_FARM,
    val maxRuns: Int = 0, // 0 = unlimited
    val refillEnabled: Boolean = true,
    val useGoldApple: Boolean = true,
    val useSilverApple: Boolean = true,
    val useBronzeApple: Boolean = true,
    val useCopperApple: Boolean = true,
    val useSkills: Boolean = true,
    val useReadyNp: Boolean = true,
    val preferSameColorChain: Boolean = true,
    val storySkip: Boolean = true,
    val unknownPauseSeconds: Int = 25,
    val pollIntervalMs: Long = 350L
)

class FgoConfig(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences("fgo_auto_settings", Context.MODE_PRIVATE)

    var rootJson: JsonObject = JsonObject()
        private set

    var rules: List<TemplateRule> = emptyList()
        private set

    fun loadProfile() {
        try {
            val text = context.assets.open("profiles/fgo_cn_1280x720.json")
                .bufferedReader().use { it.readText() }
            rootJson = JsonParser.parseString(text).asJsonObject
            rules = parseRules(rootJson.getAsJsonArray("rules"))
            LogBus.i("已加载 1280x720 配置，共 ${rules.size} 条识别规则")
        } catch (e: Throwable) {
            LogBus.i("加载配置文件失败: ${e.message}")
        }
    }

    private fun parseRules(arr: JsonArray?): List<TemplateRule> {
        if (arr == null) return emptyList()
        val list = mutableListOf<TemplateRule>()
        for (el in arr) {
            val obj = el.asJsonObject
            val tpl = obj.str("template") ?: continue
            list.add(
                TemplateRule(
                    name = obj.str("name") ?: "",
                    template = tpl,
                    threshold = obj.dbl("threshold", 0.85),
                    matchMode = obj.str("match_mode") ?: "gray",
                    hsvLower = obj.intList("hsv_lower"),
                    hsvUpper = obj.intList("hsv_upper"),
                    searchRoi = obj.intList("search_roi"),
                    templateScales = obj.dblList("template_scales") ?: listOf(1.0),
                    action = obj.str("action") ?: "tap",
                    tapPoint = obj.intList("tap_point"),
                    offset = obj.intList("offset"),
                    cooldown = obj.dbl("cooldown", 1.0),
                    detectOnly = obj.bool("detect_only", false),
                    resetBattle = obj.bool("reset_battle", false),
                    resetQuest = obj.bool("reset_quest", false),
                    reason = obj.str("reason") ?: ""
                )
            )
        }
        return list
    }

    fun getRuleByName(name: String): TemplateRule? = rules.firstOrNull { it.name == name }

    fun loadUserSettings(): UserSettings {
        val modeName = prefs.getString("run_mode", RunMode.INFINITE_FARM.name) ?: RunMode.INFINITE_FARM.name
        val mode = RunMode.entries.firstOrNull { it.name == modeName } ?: RunMode.INFINITE_FARM
        return UserSettings(
            runMode = mode,
            maxRuns = prefs.getInt("max_runs", 0),
            refillEnabled = prefs.getBoolean("refill_enabled", true),
            useGoldApple = prefs.getBoolean("use_gold_apple", true),
            useSilverApple = prefs.getBoolean("use_silver_apple", true),
            useBronzeApple = prefs.getBoolean("use_bronze_apple", true),
            useCopperApple = prefs.getBoolean("use_copper_apple", true),
            useSkills = prefs.getBoolean("use_skills", true),
            useReadyNp = prefs.getBoolean("use_ready_np", true),
            preferSameColorChain = prefs.getBoolean("prefer_same_color_chain", true),
            storySkip = prefs.getBoolean("story_skip", true),
            unknownPauseSeconds = prefs.getInt("unknown_pause_seconds", 25),
            pollIntervalMs = prefs.getLong("poll_interval_ms", 350L)
        )
    }

    fun saveUserSettings(s: UserSettings) {
        prefs.edit()
            .putString("run_mode", s.runMode.name)
            .putInt("max_runs", s.maxRuns)
            .putBoolean("refill_enabled", s.refillEnabled)
            .putBoolean("use_gold_apple", s.useGoldApple)
            .putBoolean("use_silver_apple", s.useSilverApple)
            .putBoolean("use_bronze_apple", s.useBronzeApple)
            .putBoolean("use_copper_apple", s.useCopperApple)
            .putBoolean("use_skills", s.useSkills)
            .putBoolean("use_ready_np", s.useReadyNp)
            .putBoolean("prefer_same_color_chain", s.preferSameColorChain)
            .putBoolean("story_skip", s.storySkip)
            .putInt("unknown_pause_seconds", s.unknownPauseSeconds)
            .putLong("poll_interval_ms", s.pollIntervalMs)
            .apply()
    }
}

fun JsonObject.str(key: String): String? =
    if (has(key) && !get(key).isJsonNull) get(key).asString else null

fun JsonObject.dbl(key: String, def: Double): Double =
    if (has(key) && !get(key).isJsonNull) get(key).asDouble else def

fun JsonObject.bool(key: String, def: Boolean): Boolean =
    if (has(key) && !get(key).isJsonNull) get(key).asBoolean else def

fun JsonObject.intList(key: String): List<Int>? {
    if (!has(key) || !get(key).isJsonArray) return null
    return getAsJsonArray(key).map { it.asInt }
}

fun JsonObject.dblList(key: String): List<Double>? {
    if (!has(key) || !get(key).isJsonArray) return null
    return getAsJsonArray(key).map { it.asDouble }
}

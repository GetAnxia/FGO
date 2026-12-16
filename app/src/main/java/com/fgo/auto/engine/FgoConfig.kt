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
    MAIN_STORY("主线剧情推进"),
    INTERLUDE("幕间物语"),
    STRENGTHENING("强化关卡"),
    ADVANCED_QUEST("进阶关卡"),
    ORT_TOTAL_WAR("ORT 总体战")
}

enum class DefeatAction(val label: String) {
    PAUSE("安全暂停"),
    RETREAT("撤退重打"),
    COMMAND_SEAL("令咒续关"),
    LEYLINE_STONE("灵脉石续关")
}

data class UserSettings(
    // 运行模式与次数
    val runMode: RunMode = RunMode.INFINITE_FARM,
    val maxRuns: Int = 0, // 0 = 无限
    val freeQuestStartChapter: String = "冬木",
    val ortPhaseTwo: Boolean = false,

    // 体力补充（苹果细分）
    val refillEnabled: Boolean = true,
    val useCopperApple: Boolean = true,
    val useBronzeApple: Boolean = true,
    val useSilverApple: Boolean = true,
    val useGoldApple: Boolean = true,
    val useSaintQuartz: Boolean = false,
    val maxRefills: Int = 20,

    // 助战策略
    val supportClassFilter: String = "任意",
    val supportScrollList: Boolean = true,
    val supportRefreshList: Boolean = true,
    val supportMaxRefreshes: Int = 3,
    val autoSendFriendRequest: Boolean = false,

    // 战斗策略
    val useSkills: Boolean = true,
    val reuseSkillsAfterCooldown: Boolean = true,
    val useReadyNp: Boolean = true,
    val useMultipleReadyNps: Boolean = true,
    val preferSameColorChain: Boolean = true,
    val preferHighCritCards: Boolean = true,
    val defeatAction: DefeatAction = DefeatAction.PAUSE,

    // 剧情与掉落停止
    val storySkip: Boolean = true,
    val dropStopEnabled: Boolean = false,
    val dropStopMaterial: String = "凶骨",
    val dropStopTargetCount: Int = 10,

    // 引擎与安全
    val gamePackage: String = "com.bilibili.fatego",
    val useVirtualDisplay: Boolean = true,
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

    val gamePackages = listOf(
        "B服 (com.bilibili.fatego)" to "com.bilibili.fatego",
        "日服 (com.aniplex.fategrandorder)" to "com.aniplex.fategrandorder",
        "美服 (com.aniplex.fategrandorder.en)" to "com.aniplex.fategrandorder.en",
        "繁中服 (com.xiaomeng.fategrandorder)" to "com.xiaomeng.fategrandorder",
        "繁中MyCard (com.komoe.fgomycard)" to "com.komoe.fgomycard"
    )

    val dropMaterials = listOf(
        "凶骨", "英雄之证", "虚影之尘", "龙之牙", "世界树之种",
        "八连双晶", "凤凰羽毛", "无间齿轮", "禁断书页", "混沌之爪",
        "蛮神心脏", "真理之卵", "煌星碎片", "悠久果实", "鬼炎鬼灯"
    )

    val supportClasses = listOf(
        "任意", "全(All)", "剑(Saber)", "弓(Archer)", "枪(Lancer)",
        "骑(Rider)", "术(Caster)", "杀(Assassin)", "狂(Berserker)", "Extra"
    )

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
        val defeatName = prefs.getString("defeat_action", DefeatAction.PAUSE.name) ?: DefeatAction.PAUSE.name
        val defeat = DefeatAction.entries.firstOrNull { it.name == defeatName } ?: DefeatAction.PAUSE

        return UserSettings(
            runMode = mode,
            maxRuns = prefs.getInt("max_runs", 0),
            freeQuestStartChapter = prefs.getString("fq_chapter", "冬木") ?: "冬木",
            ortPhaseTwo = prefs.getBoolean("ort_phase_two", false),
            refillEnabled = prefs.getBoolean("refill_enabled", true),
            useCopperApple = prefs.getBoolean("use_copper_apple", true),
            useBronzeApple = prefs.getBoolean("use_bronze_apple", true),
            useSilverApple = prefs.getBoolean("use_silver_apple", true),
            useGoldApple = prefs.getBoolean("use_gold_apple", true),
            useSaintQuartz = prefs.getBoolean("use_sq", false),
            maxRefills = prefs.getInt("max_refills", 20),
            supportClassFilter = prefs.getString("support_class", "任意") ?: "任意",
            supportScrollList = prefs.getBoolean("support_scroll", true),
            supportRefreshList = prefs.getBoolean("support_refresh", true),
            supportMaxRefreshes = prefs.getInt("support_max_refreshes", 3),
            autoSendFriendRequest = prefs.getBoolean("auto_friend_req", false),
            useSkills = prefs.getBoolean("use_skills", true),
            reuseSkillsAfterCooldown = prefs.getBoolean("reuse_skills", true),
            useReadyNp = prefs.getBoolean("use_ready_np", true),
            useMultipleReadyNps = prefs.getBoolean("use_multi_np", true),
            preferSameColorChain = prefs.getBoolean("prefer_same_color_chain", true),
            preferHighCritCards = prefs.getBoolean("prefer_high_crit", true),
            defeatAction = defeat,
            storySkip = prefs.getBoolean("story_skip", true),
            dropStopEnabled = prefs.getBoolean("drop_stop_enabled", false),
            dropStopMaterial = prefs.getString("drop_stop_material", "凶骨") ?: "凶骨",
            dropStopTargetCount = prefs.getInt("drop_stop_count", 10),
            gamePackage = prefs.getString("game_package", "com.bilibili.fatego") ?: "com.bilibili.fatego",
            useVirtualDisplay = prefs.getBoolean("use_virtual_display", true),
            unknownPauseSeconds = prefs.getInt("unknown_pause_seconds", 25),
            pollIntervalMs = prefs.getLong("poll_interval_ms", 350L)
        )
    }

    fun saveUserSettings(s: UserSettings) {
        prefs.edit()
            .putString("run_mode", s.runMode.name)
            .putInt("max_runs", s.maxRuns)
            .putString("fq_chapter", s.freeQuestStartChapter)
            .putBoolean("ort_phase_two", s.ortPhaseTwo)
            .putBoolean("refill_enabled", s.refillEnabled)
            .putBoolean("use_copper_apple", s.useCopperApple)
            .putBoolean("use_bronze_apple", s.useBronzeApple)
            .putBoolean("use_silver_apple", s.useSilverApple)
            .putBoolean("use_gold_apple", s.useGoldApple)
            .putBoolean("use_sq", s.useSaintQuartz)
            .putInt("max_refills", s.maxRefills)
            .putString("support_class", s.supportClassFilter)
            .putBoolean("support_scroll", s.supportScrollList)
            .putBoolean("support_refresh", s.supportRefreshList)
            .putInt("support_max_refreshes", s.supportMaxRefreshes)
            .putBoolean("auto_friend_req", s.autoSendFriendRequest)
            .putBoolean("use_skills", s.useSkills)
            .putBoolean("reuse_skills", s.reuseSkillsAfterCooldown)
            .putBoolean("use_ready_np", s.useReadyNp)
            .putBoolean("use_multi_np", s.useMultipleReadyNps)
            .putBoolean("prefer_same_color_chain", s.preferSameColorChain)
            .putBoolean("prefer_high_crit", s.preferHighCritCards)
            .putString("defeat_action", s.defeatAction.name)
            .putBoolean("story_skip", s.storySkip)
            .putBoolean("drop_stop_enabled", s.dropStopEnabled)
            .putString("drop_stop_material", s.dropStopMaterial)
            .putInt("drop_stop_count", s.dropStopTargetCount)
            .putString("game_package", s.gamePackage)
            .putBoolean("use_virtual_display", s.useVirtualDisplay)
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

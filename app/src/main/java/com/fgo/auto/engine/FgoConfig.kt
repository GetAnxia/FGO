package com.fgo.auto.engine

import android.content.Context
import android.content.SharedPreferences
import com.fgo.auto.LogBus
import com.fgo.auto.vision.TemplateRule
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

enum class RunMode(val label: String, val desc: String) {
    INFINITE_FARM("无限刷模式", "打完一局后自动再次开始循环"),
    FREE_QUEST("自由关卡专清", "按起点章节探索并清除未完成自由关卡"),
    MAIN_STORY("主线剧情推进", "自动推进主线关卡与跳过剧情"),
    INTERLUDE("幕间物语专清", "只进入未完成幕间物语，自动跳过自由关卡"),
    STRENGTHENING("强化关卡专清", "跳过未解锁项，检查底部后回扫上方"),
    ADVANCED_QUEST("进阶关卡专清", "跳过已获取奖励，当前页无目标时下滑查找"),
    ORT_TOTAL_WAR("ORT 总体战", "独立单骑模式（支持一阶段/二阶段飞碟形态）"),
    LOTTERY_BOX("无限池自动抽箱", "自动连点十连/百连抽箱并重置奖池"),
    FRIEND_GACHA("友情池自动连抽", "自动友情召唤、跳过动画并连续召唤"),
    AUTO_LOGIN("自动登录领奖励", "自动点击标题、跳过登录奖励与公告弹窗"),
    GIFT_BOX("自动整理礼物盒", "自动打开并领取礼物盒中的道具与种火"),
    CE_BOMB("自动搓礼装丸子", "自动选择低星礼装进行强化合成丸子")
}

enum class DefeatAction(val label: String) {
    PAUSE("安全暂停"),
    RETREAT("撤退重打"),
    COMMAND_SEAL("令咒续关"),
    LEYLINE_STONE("灵脉石续关")
}

data class UserSettings(
    // 设备与虚拟屏
    val gamePackage: String = "com.bilibili.fatego",
    val useVirtualDisplay: Boolean = true,
    val displayDpi: Int = 240,

    // 模式与循环
    val runMode: RunMode = RunMode.INFINITE_FARM,
    val maxRuns: Int = 0,
    val stopAfterVictory: Boolean = false,
    val repeatQuestContinue: Boolean = true,
    val freeQuestStartChapter: String = "冬木",
    val freeQuestNonTargetRetreat: Boolean = true,
    val questCategory: String = "当前画面关卡",
    val questDifficulty: String = "默认/最高级",
    val questKeyword: String = "",
    val ortLocalOptimal: Boolean = false,
    val ortPhaseTwo: Boolean = false,

    // 体力与四种苹果独立额度（填 0 表示不使用）
    val refillEnabled: Boolean = true,
    val goldAppleQuota: Int = 20,
    val silverAppleQuota: Int = 20,
    val bronzeAppleQuota: Int = 20,
    val copperAppleQuota: Int = 20,
    val useSaintQuartz: Boolean = false,

    // 助战策略
    val supportClassFilter: String = "任意",
    val supportRefreshList: Boolean = true,
    val autoSendFriendRequest: Boolean = false,

    // 战斗与战败
    val useSkills: Boolean = true,
    val useReadyNp: Boolean = true,
    val preferSameColorChain: Boolean = true,
    val use3tScript: Boolean = false,
    val script3tExpr: String = "1: s1,s2,s3,np1 | 2: s4@1,s5,np1 | 3: m1,swap14,np1",
    val useBondTeapot: Boolean = false,
    val autoRecoveryEnabled: Boolean = true,
    val defeatAction: DefeatAction = DefeatAction.PAUSE,
    val storySkip: Boolean = true,

    // 结算掉落/羁绊停止（支持多素材：凶骨=30,英雄之证=20）
    val dropStopEnabled: Boolean = false,
    val dropStopMode: String = "cumulative", // cumulative / any_hit
    val dropTargetsExpr: String = "凶骨=30,英雄之证=20",

    // 识别与冷却参数
    val startClickCooldownSec: Int = 6,
    val templateThreshold: Double = 0.85,
    val unknownPauseSeconds: Int = 25,
    val pollIntervalMs: Long = 350L
) {
    val useCopperApple: Boolean get() = copperAppleQuota > 0
    val useBronzeApple: Boolean get() = bronzeAppleQuota > 0
    val useSilverApple: Boolean get() = silverAppleQuota > 0
    val useGoldApple: Boolean get() = goldAppleQuota > 0
    val maxRefills: Int get() = goldAppleQuota + silverAppleQuota + bronzeAppleQuota + copperAppleQuota
    val dropStopMaterial: String get() = parseDropTargets().keys.firstOrNull() ?: "凶骨"
    val dropStopTargetCount: Int get() = parseDropTargets().values.firstOrNull() ?: 10

    fun parseDropTargets(): Map<String, Int> {
        val map = linkedMapOf<String, Int>()
        dropTargetsExpr.split(",", "，").forEach { part ->
            val kv = part.trim().split("=")
            if (kv.size == 2) {
                val k = kv[0].trim()
                val v = kv[1].trim().toIntOrNull()
                if (k.isNotEmpty() && v != null && v > 0) map[k] = v
            }
        }
        return map
    }
}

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

    val questCategories = listOf(
        "当前画面关卡",
        "活动周回本",
        "自由关卡 (Free Quest)",
        "种火收集 (狗粮本)",
        "宝物库 (QP 本)",
        "修练场 (职业素材)",
        "奏章 / Ordeal Call"
    )

    val questDifficulties = listOf(
        "默认/最高级",
        "90++ / 变则极级",
        "90+ / 极级",
        "超级",
        "上级",
        "中级",
        "初级"
    )

    val chapters = listOf(
        "冬木", "奥尔良", "七丘之城", "俄刻阿诺斯", "伦敦", "合众为一",
        "卡美洛", "巴比伦尼亚", "新宿", "雅戈泰", "下总国", "塞勒姆",
        "2.1 永久冻土帝国", "2.2 无间冰焰世纪", "2.3 人智统合真国", "2.4 创世灭亡轮回",
        "2.5 亚特兰蒂斯", "2.5.2 奥林波斯", "2.6 妖精圆桌领域", "2.7 黄金树海纪行",
        "奏章 I 虚数罗针内界", "奏章 II 不可逆废弃孔", "奏章 III 新灵长后继战"
    )

    val supportClasses = listOf(
        "任意", "全(All)", "剑(Saber)", "弓(Archer)", "枪(Lancer)",
        "骑(Rider)", "术(Caster)", "杀(Assassin)", "狂(Berserker)", "Extra"
    )

    fun loadProfile() {
        try {
            val extDir = java.io.File(context.getExternalFilesDir(null) ?: context.filesDir, "override")
            java.io.File(extDir, "profiles/templates").mkdirs()
            java.io.File(extDir, "maafgo/image").mkdirs()
            java.io.File(extDir, "maafgo/pipeline").mkdirs()

            val extCfg = java.io.File(extDir, "profiles/fgo_cn_1280x720.json")
            val text = if (extCfg.exists() && extCfg.isFile) {
                LogBus.i("使用外部热更新配置: ${extCfg.absolutePath}")
                extCfg.readText()
            } else {
                context.assets.open("profiles/fgo_cn_1280x720.json")
                    .bufferedReader().use { it.readText() }
            }
            rootJson = JsonParser.parseString(text).asJsonObject
            rules = parseRules(rootJson.getAsJsonArray("rules"))
            LogBus.i("已加载 1280x720 配置，共 ${rules.size} 条规则（热更新目录: ${extDir.absolutePath}）")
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
            gamePackage = prefs.getString("game_package", "com.bilibili.fatego") ?: "com.bilibili.fatego",
            useVirtualDisplay = prefs.getBoolean("use_virtual_display", true),
            displayDpi = prefs.getInt("display_dpi", 240),
            runMode = mode,
            maxRuns = prefs.getInt("max_runs", 0),
            stopAfterVictory = prefs.getBoolean("stop_after_victory", false),
            repeatQuestContinue = prefs.getBoolean("repeat_continue", true),
            freeQuestStartChapter = prefs.getString("fq_chapter", "冬木") ?: "冬木",
            freeQuestNonTargetRetreat = prefs.getBoolean("fq_non_target_retreat", true),
            questCategory = prefs.getString("quest_category", "当前画面关卡") ?: "当前画面关卡",
            questDifficulty = prefs.getString("quest_difficulty", "默认/最高级") ?: "默认/最高级",
            questKeyword = prefs.getString("quest_keyword", "") ?: "",
            ortLocalOptimal = prefs.getBoolean("ort_local_opt", false),
            ortPhaseTwo = prefs.getBoolean("ort_phase_two", false),
            refillEnabled = prefs.getBoolean("refill_enabled", true),
            goldAppleQuota = prefs.getInt("gold_quota", 20),
            silverAppleQuota = prefs.getInt("silver_quota", 20),
            bronzeAppleQuota = prefs.getInt("bronze_quota", 20),
            copperAppleQuota = prefs.getInt("copper_quota", 20),
            useSaintQuartz = prefs.getBoolean("use_sq", false),
            supportClassFilter = prefs.getString("support_class", "任意") ?: "任意",
            supportRefreshList = prefs.getBoolean("support_refresh", true),
            autoSendFriendRequest = prefs.getBoolean("auto_friend_req", false),
            useSkills = prefs.getBoolean("use_skills", true),
            useReadyNp = prefs.getBoolean("use_ready_np", true),
            preferSameColorChain = prefs.getBoolean("prefer_same_color_chain", true),
            use3tScript = prefs.getBoolean("use_3t_script", false),
            script3tExpr = prefs.getString("script_3t_expr", "1: s1,s2,s3,np1 | 2: s4@1,s5,np1 | 3: m1,swap14,np1")
                ?: "1: s1,s2,s3,np1 | 2: s4@1,s5,np1 | 3: m1,swap14,np1",
            useBondTeapot = prefs.getBoolean("use_bond_teapot", false),
            autoRecoveryEnabled = prefs.getBoolean("auto_recovery", true),
            defeatAction = defeat,
            storySkip = prefs.getBoolean("story_skip", true),
            dropStopEnabled = prefs.getBoolean("drop_stop_enabled", false),
            dropStopMode = prefs.getString("drop_stop_mode", "cumulative") ?: "cumulative",
            dropTargetsExpr = prefs.getString("drop_targets_expr", "凶骨=30,英雄之证=20") ?: "凶骨=30,英雄之证=20",
            startClickCooldownSec = prefs.getInt("start_cooldown_sec", 6),
            templateThreshold = prefs.getFloat("template_threshold", 0.85f).toDouble(),
            unknownPauseSeconds = prefs.getInt("unknown_pause_seconds", 25),
            pollIntervalMs = prefs.getLong("poll_interval_ms", 350L)
        )
    }

    fun saveUserSettings(s: UserSettings) {
        prefs.edit()
            .putString("game_package", s.gamePackage)
            .putBoolean("use_virtual_display", s.useVirtualDisplay)
            .putInt("display_dpi", s.displayDpi)
            .putString("run_mode", s.runMode.name)
            .putInt("max_runs", s.maxRuns)
            .putBoolean("stop_after_victory", s.stopAfterVictory)
            .putBoolean("repeat_continue", s.repeatQuestContinue)
            .putString("fq_chapter", s.freeQuestStartChapter)
            .putBoolean("fq_non_target_retreat", s.freeQuestNonTargetRetreat)
            .putString("quest_category", s.questCategory)
            .putString("quest_difficulty", s.questDifficulty)
            .putString("quest_keyword", s.questKeyword)
            .putBoolean("ort_local_opt", s.ortLocalOptimal)
            .putBoolean("ort_phase_two", s.ortPhaseTwo)
            .putBoolean("refill_enabled", s.refillEnabled)
            .putInt("gold_quota", s.goldAppleQuota)
            .putInt("silver_quota", s.silverAppleQuota)
            .putInt("bronze_quota", s.bronzeAppleQuota)
            .putInt("copper_quota", s.copperAppleQuota)
            .putBoolean("use_sq", s.useSaintQuartz)
            .putString("support_class", s.supportClassFilter)
            .putBoolean("support_refresh", s.supportRefreshList)
            .putBoolean("auto_friend_req", s.autoSendFriendRequest)
            .putBoolean("use_skills", s.useSkills)
            .putBoolean("use_ready_np", s.useReadyNp)
            .putBoolean("prefer_same_color_chain", s.preferSameColorChain)
            .putBoolean("use_3t_script", s.use3tScript)
            .putString("script_3t_expr", s.script3tExpr)
            .putBoolean("use_bond_teapot", s.useBondTeapot)
            .putBoolean("auto_recovery", s.autoRecoveryEnabled)
            .putString("defeat_action", s.defeatAction.name)
            .putBoolean("story_skip", s.storySkip)
            .putBoolean("drop_stop_enabled", s.dropStopEnabled)
            .putString("drop_stop_mode", s.dropStopMode)
            .putString("drop_targets_expr", s.dropTargetsExpr)
            .putInt("start_cooldown_sec", s.startClickCooldownSec)
            .putFloat("template_threshold", s.templateThreshold.toFloat())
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

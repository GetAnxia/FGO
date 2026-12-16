package com.fgo.auto.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.fgo.auto.LogBus
import com.fgo.auto.R
import com.fgo.auto.databinding.ActivityMainBinding
import com.fgo.auto.engine.DefeatAction
import com.fgo.auto.engine.EngineRuntime
import com.fgo.auto.engine.RunMode
import com.fgo.auto.engine.UserSettings
import com.google.android.material.card.MaterialCardView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private var overlayRunning = false

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            LogBus.i("Shizuku 授权成功")
            EngineRuntime.device.bind()
        } else {
            LogBus.i("Shizuku 授权被拒绝")
        }
        refreshStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        EngineRuntime.ensureInit(this)
        Shizuku.addRequestPermissionResultListener(shizukuPermListener)
        if (EngineRuntime.device.isShizukuAvailable() && EngineRuntime.device.hasPermission()) {
            EngineRuntime.device.bind()
        }

        setupBottomNav()
        buildHomeTaskCards()
        setupSpinners()
        loadUiFromSettings()
        setupListeners()
        observeLogsAndPreview()
        refreshStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
    }

    private fun setupBottomNav() {
        binding.bottomNav.setOnItemSelectedListener { item ->
            binding.tabHome.visibility = if (item.itemId == R.id.nav_home) View.VISIBLE else View.GONE
            binding.tabScreen.visibility = if (item.itemId == R.id.nav_screen) View.VISIBLE else View.GONE
            binding.tabSettings.visibility = if (item.itemId == R.id.nav_settings) View.VISIBLE else View.GONE
            binding.tvTopTitle.text = when (item.itemId) {
                R.id.nav_screen -> "FGO Auto / 画面"
                R.id.nav_settings -> "FGO Auto / 设置"
                else -> "FGO Auto / 主页"
            }
            true
        }
    }

    private fun buildHomeTaskCards() {
        binding.llTaskList.removeAllViews()
        val dp = resources.displayMetrics.density
        for (mode in RunMode.entries) {
            val card = MaterialCardView(this).apply {
                radius = 16 * dp
                cardElevation = 1 * dp
                setCardBackgroundColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (12 * dp).toInt())
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvTitle = TextView(this).apply {
                text = mode.label
                textSize = 15f
                setTextColor(Color.parseColor("#1C1B1F"))
            }
            val tvDesc = TextView(this).apply {
                text = mode.desc
                textSize = 12f
                setTextColor(Color.parseColor("#49454F"))
            }
            textCol.addView(tvTitle)
            textCol.addView(tvDesc)

            val btnRun = Button(this).apply {
                text = "启动"
                setOnClickListener {
                    if (EngineRuntime.stateMachine.isRunning) {
                        EngineRuntime.stop()
                        Toast.makeText(this@MainActivity, "已停止任务", Toast.LENGTH_SHORT).show()
                    } else {
                        saveSettingsFromUi(silent = true)
                        EngineRuntime.startWithMode(mode)
                        Toast.makeText(this@MainActivity, "已启动：${mode.label}", Toast.LENGTH_SHORT).show()
                    }
                    refreshStatus()
                }
            }

            row.addView(textCol)
            row.addView(btnRun)
            card.addView(row)
            binding.llTaskList.addView(card)
        }
    }

    private fun setupSpinners() {
        val cfg = EngineRuntime.config
        binding.spGamePackage.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, cfg.gamePackages.map { it.first }
        )
        binding.spChapter.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, cfg.chapters
        )
        binding.spSupportClass.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, cfg.supportClasses
        )
        binding.spDefeatAction.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, DefeatAction.entries.map { it.label }
        )
    }

    private fun loadUiFromSettings() {
        val cfg = EngineRuntime.config
        val s = cfg.loadUserSettings()
        binding.cbUseVirtualDisplay.isChecked = s.useVirtualDisplay
        val pkgIdx = cfg.gamePackages.indexOfFirst { it.second == s.gamePackage }
        if (pkgIdx >= 0) {
            binding.spGamePackage.setSelection(pkgIdx)
            binding.etCustomPackage.setText("")
        } else {
            binding.etCustomPackage.setText(s.gamePackage)
        }
        binding.spChapter.setSelection(cfg.chapters.indexOf(s.freeQuestStartChapter).coerceAtLeast(0))
        binding.cbFqNonTargetRetreat.isChecked = s.freeQuestNonTargetRetreat
        binding.cbOrtPhaseTwo.isChecked = s.ortPhaseTwo
        binding.cbRepeatContinue.isChecked = s.repeatQuestContinue
        binding.cbRefill.isChecked = s.refillEnabled
        binding.etGoldQuota.setText(s.goldAppleQuota.toString())
        binding.etSilverQuota.setText(s.silverAppleQuota.toString())
        binding.etBronzeQuota.setText(s.bronzeAppleQuota.toString())
        binding.etCopperQuota.setText(s.copperAppleQuota.toString())
        binding.etStartCooldown.setText(s.startClickCooldownSec.toString())
        binding.etThreshold.setText(s.templateThreshold.toString())

        binding.spSupportClass.setSelection(cfg.supportClasses.indexOf(s.supportClassFilter).coerceAtLeast(0))
        binding.cbUseSkills.isChecked = s.useSkills
        binding.cbUseNp.isChecked = s.useReadyNp
        binding.cbSameColor.isChecked = s.preferSameColorChain
        binding.cbStorySkip.isChecked = s.storySkip
        binding.spDefeatAction.setSelection(DefeatAction.entries.indexOf(s.defeatAction).coerceAtLeast(0))
        binding.cbDropStop.isChecked = s.dropStopEnabled
        binding.etDropTargets.setText(s.dropTargetsExpr)
    }

    private fun saveSettingsFromUi(silent: Boolean = false) {
        val cfg = EngineRuntime.config
        val cur = cfg.loadUserSettings()
        val customPkg = binding.etCustomPackage.text.toString().trim()
        val selectedPkg = if (customPkg.isNotEmpty()) customPkg else {
            cfg.gamePackages.getOrElse(binding.spGamePackage.selectedItemPosition) { "" to "com.bilibili.fatego" }.second
        }
        cfg.saveUserSettings(
            cur.copy(
                gamePackage = selectedPkg,
                useVirtualDisplay = binding.cbUseVirtualDisplay.isChecked,
                freeQuestStartChapter = cfg.chapters.getOrElse(binding.spChapter.selectedItemPosition) { "冬木" },
                freeQuestNonTargetRetreat = binding.cbFqNonTargetRetreat.isChecked,
                ortPhaseTwo = binding.cbOrtPhaseTwo.isChecked,
                repeatQuestContinue = binding.cbRepeatContinue.isChecked,
                refillEnabled = binding.cbRefill.isChecked,
                goldAppleQuota = binding.etGoldQuota.text.toString().toIntOrNull() ?: 20,
                silverAppleQuota = binding.etSilverQuota.text.toString().toIntOrNull() ?: 20,
                bronzeAppleQuota = binding.etBronzeQuota.text.toString().toIntOrNull() ?: 20,
                copperAppleQuota = binding.etCopperQuota.text.toString().toIntOrNull() ?: 20,
                startClickCooldownSec = binding.etStartCooldown.text.toString().toIntOrNull() ?: 6,
                templateThreshold = binding.etThreshold.text.toString().toDoubleOrNull() ?: 0.85,
                supportClassFilter = cfg.supportClasses.getOrElse(binding.spSupportClass.selectedItemPosition) { "任意" },
                useSkills = binding.cbUseSkills.isChecked,
                useReadyNp = binding.cbUseNp.isChecked,
                preferSameColorChain = binding.cbSameColor.isChecked,
                storySkip = binding.cbStorySkip.isChecked,
                defeatAction = DefeatAction.entries.getOrElse(binding.spDefeatAction.selectedItemPosition) { DefeatAction.PAUSE },
                dropStopEnabled = binding.cbDropStop.isChecked,
                dropTargetsExpr = binding.etDropTargets.text.toString().trim()
            )
        )
        if (!silent) Toast.makeText(this, "全部配置已保存", Toast.LENGTH_SHORT).show()
    }

    private fun setupListeners() {
        val prepareVdAction = View.OnClickListener {
            saveSettingsFromUi(silent = true)
            val s = EngineRuntime.config.loadUserSettings()
            EngineRuntime.device.useVirtualDisplay = true
            if (!EngineRuntime.device.isConnected()) EngineRuntime.device.bind()
            lifecycleScope.launch(Dispatchers.Default) {
                val ok = EngineRuntime.device.launchFgoInVirtualDisplay(s.gamePackage)
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@MainActivity,
                        if (ok) "已在 1280×720 虚拟屏启动游戏" else "虚拟屏启动失败，请查看下方实时日志",
                        Toast.LENGTH_SHORT
                    ).show()
                    refreshStatus()
                }
            }
        }
        binding.btnPrepareVdHome.setOnClickListener(prepareVdAction)
        binding.btnPrepareVdScreen.setOnClickListener(prepareVdAction)

        binding.btnRefreshFrame.setOnClickListener {
            lifecycleScope.launch(Dispatchers.Default) {
                EngineRuntime.device.captureNormalized()?.release()
            }
        }

        // Manual touch & swipe control on live virtual display preview (Anxia-Android LivePreview parity)
        var downX = 0f
        var downY = 0f
        binding.ivVirtualPreview.setOnTouchListener { v, event ->
            if (!binding.swManualControl.isChecked || v.width <= 0 || v.height <= 0) {
                return@setOnTouchListener false
            }
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.x
                    downY = event.y
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val x1 = (downX / v.width * 1280f).toInt().coerceIn(0, 1279)
                    val y1 = (downY / v.height * 720f).toInt().coerceIn(0, 719)
                    val x2 = (event.x / v.width * 1280f).toInt().coerceIn(0, 1279)
                    val y2 = (event.y / v.height * 720f).toInt().coerceIn(0, 719)
                    val dist = kotlin.math.hypot((x2 - x1).toDouble(), (y2 - y1).toDouble())
                    lifecycleScope.launch(Dispatchers.Default) {
                        if (dist > 25.0) {
                            EngineRuntime.device.swipe(x1, y1, x2, y2, 280)
                        } else {
                            EngineRuntime.device.tap(x2, y2, jitterPx = 0)
                        }
                    }
                    true
                }
                else -> true
            }
        }

        binding.btnAuthShizuku.setOnClickListener {
            if (!EngineRuntime.device.isShizukuAvailable()) {
                Toast.makeText(this, "请先打开 Shizuku 应用并激活服务", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (!EngineRuntime.device.hasPermission()) {
                EngineRuntime.device.requestPermission(1001)
            } else {
                EngineRuntime.device.bind()
                Toast.makeText(this, "Shizuku 已连接", Toast.LENGTH_SHORT).show()
            }
            refreshStatus()
        }

        binding.btnSaveSettings.setOnClickListener { saveSettingsFromUi() }
        binding.btnClearLogs.setOnClickListener { LogBus.clear() }

        binding.btnToggleOverlay.setOnClickListener {
            if (overlayRunning) {
                stopService(Intent(this, FloatingControlService::class.java))
                overlayRunning = false
                binding.btnToggleOverlay.text = "开启悬浮球"
            } else {
                if (!Settings.canDrawOverlays(this)) {
                    startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
                    Toast.makeText(this, "请授予悬浮窗权限", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val svcIntent = Intent(this, FloatingControlService::class.java)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(svcIntent) else startService(svcIntent)
                overlayRunning = true
                binding.btnToggleOverlay.text = "关闭悬浮球"
            }
        }
    }

    private fun observeLogsAndPreview() {
        lifecycleScope.launch {
            LogBus.logs.collect { lines ->
                binding.tvLogs.text = lines.takeLast(16).joinToString("\n")
            }
        }
        lifecycleScope.launch {
            LogBus.status.collect { st ->
                binding.tvTopStatus.text = st
                refreshStatus()
            }
        }
        // Live 16:9 VirtualDisplay preview loop (1.5 fps when on Screen tab)
        lifecycleScope.launch {
            while (isActive) {
                if (binding.tabScreen.visibility == View.VISIBLE && EngineRuntime.device.virtualDisplay.isActive) {
                    withContext(Dispatchers.Default) {
                        EngineRuntime.device.captureNormalized()?.release()
                    }
                    val bmp = EngineRuntime.device.virtualDisplay.latestPreviewBitmap
                    if (bmp != null && !bmp.isRecycled) {
                        binding.ivVirtualPreview.setImageBitmap(bmp)
                        binding.tvPreviewHint.visibility = View.GONE
                    }
                }
                delay(650)
            }
        }
    }

    private fun refreshStatus() {
        val dev = EngineRuntime.device
        val sm = EngineRuntime.stateMachine
        val activeMode = EngineRuntime.config.loadUserSettings().runMode
        binding.tvStatsSummary.text = "已完成 ${sm.completedRuns} 局 · 掉落 ${sm.dropCount} 件"
        binding.tvShizukuBadge.text = when {
            !dev.isShizukuAvailable() -> "Shizuku 状态: 未运行（请先启动 Shizuku）"
            !dev.hasPermission() -> "Shizuku 状态: 已运行，未授权（请到设置中授权）"
            else -> "Shizuku 状态: 已连接 · 免 Root 就绪"
        }
        binding.tvScreenState.text = if (dev.virtualDisplay.isActive) {
            "运行屏幕：1280×720 虚拟屏 (ID=${dev.virtualDisplay.displayId})"
        } else {
            "运行屏幕：未创建"
        }
        // Sync home task card buttons with live running state
        for (i in 0 until binding.llTaskList.childCount) {
            val card = binding.llTaskList.getChildAt(i) as? MaterialCardView ?: continue
            val row = card.getChildAt(0) as? LinearLayout ?: continue
            val btn = row.getChildAt(1) as? Button ?: continue
            val mode = RunMode.entries.getOrNull(i) ?: continue
            btn.text = if (sm.isRunning && activeMode == mode) "停止" else "启动"
        }
    }
}

package com.fgo.auto.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.fgo.auto.LogBus
import com.fgo.auto.R
import com.fgo.auto.databinding.ActivityMainBinding
import com.fgo.auto.device.BridgeAttachProvider
import com.fgo.auto.engine.DefeatAction
import com.fgo.auto.engine.EngineRuntime
import com.fgo.auto.engine.RunMode
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import kotlin.math.hypot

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
            val onScreen = item.itemId == R.id.nav_screen
            binding.tabHome.visibility = if (item.itemId == R.id.nav_home) View.VISIBLE else View.GONE
            binding.tabScreen.visibility = if (onScreen) View.VISIBLE else View.GONE
            binding.tabSettings.visibility = if (item.itemId == R.id.nav_settings) View.VISIBLE else View.GONE
            binding.tvTopTitle.text = when (item.itemId) {
                R.id.nav_screen -> "Asxian / 画面"
                R.id.nav_settings -> "Asxian / 设置"
                else -> "Asxian / 主页"
            }
            if (onScreen) {
                attachGpuSurfaceIfReady()
            } else {
                try { BridgeAttachProvider.vdBridge?.clearPreviewSurface() } catch (_: Throwable) {}
            }
            true
        }
    }

    private fun attachGpuSurfaceIfReady() {
        val bridge = BridgeAttachProvider.vdBridge
        if (bridge != null && EngineRuntime.device.virtualDisplay.isActive) {
            binding.svVirtualPreview.visibility = View.VISIBLE
            binding.ivVirtualPreview.visibility = View.GONE
            binding.tvPreviewHint.visibility = View.GONE
            val holder = binding.svVirtualPreview.holder
            if (holder.surface != null && holder.surface.isValid) {
                try { bridge.setPreviewSurface(holder.surface) } catch (_: Throwable) {}
            }
        }
    }

    private fun buildHomeTaskCards() {
        binding.llTaskList.removeAllViews()
        val dp = resources.displayMetrics.density
        val surfaceContainer = MaterialColors.getColor(
            this, com.google.android.material.R.attr.colorSurfaceContainer, 0
        )
        val onSurface = MaterialColors.getColor(
            this, com.google.android.material.R.attr.colorOnSurface, 0
        )
        val onSurfaceVariant = MaterialColors.getColor(
            this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0
        )

        for (mode in RunMode.entries) {
            val card = MaterialCardView(this).apply {
                radius = 16 * dp
                cardElevation = 0f
                strokeWidth = 0
                setCardBackgroundColor(surfaceContainer)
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
                setTextColor(onSurface)
            }
            val tvDesc = TextView(this).apply {
                text = mode.desc
                textSize = 12f
                setTextColor(onSurfaceVariant)
            }
            textCol.addView(tvTitle)
            textCol.addView(tvDesc)

            val btnRun = MaterialButton(this).apply {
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

    /**
     * 1:1 Anxia-Android "设备与游戏" BottomSheetDialog.
     */
    private fun showDeviceGameSheet() {
        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.sheet_device_game, null)
        dialog.setContentView(view)

        val tvShizuku = view.findViewById<TextView>(R.id.tvSheetShizuku)
        val rbVirtual = view.findViewById<RadioButton>(R.id.rbSheetVirtual)
        val rbForeground = view.findViewById<RadioButton>(R.id.rbSheetForeground)
        val btnDpi240 = view.findViewById<MaterialButton>(R.id.btnDpi240)
        val btnDpi160 = view.findViewById<MaterialButton>(R.id.btnDpi160)
        val etPkg = view.findViewById<TextInputEditText>(R.id.etSheetPackage)
        val btnSaveOpen = view.findViewById<MaterialButton>(R.id.btnSheetSaveAndOpen)
        val btnSaveOnly = view.findViewById<MaterialButton>(R.id.btnSheetSaveOnly)
        val btnRelease = view.findViewById<MaterialButton>(R.id.btnSheetRelease)

        val s = EngineRuntime.config.loadUserSettings()
        var selectedDpi = s.displayDpi

        tvShizuku.text = if (EngineRuntime.device.isConnected()) "● 已连接" else "○ 未连接"
        rbVirtual.isChecked = s.useVirtualDisplay
        rbForeground.isChecked = !s.useVirtualDisplay
        etPkg.setText(s.gamePackage)

        fun updateDpiButtons() {
            btnDpi240.alpha = if (selectedDpi == 240) 1.0f else 0.55f
            btnDpi160.alpha = if (selectedDpi == 160) 1.0f else 0.55f
        }
        updateDpiButtons()
        btnDpi240.setOnClickListener { selectedDpi = 240; updateDpiButtons() }
        btnDpi160.setOnClickListener { selectedDpi = 160; updateDpiButtons() }

        fun saveSheet(): Pair<String, Boolean> {
            val pkg = etPkg.text?.toString()?.trim().takeUnless { it.isNullOrEmpty() } ?: "com.bilibili.fatego"
            val useVd = rbVirtual.isChecked
            val cur = EngineRuntime.config.loadUserSettings()
            EngineRuntime.config.saveUserSettings(
                cur.copy(gamePackage = pkg, useVirtualDisplay = useVd, displayDpi = selectedDpi)
            )
            EngineRuntime.device.useVirtualDisplay = useVd
            return pkg to useVd
        }

        btnSaveOpen.setOnClickListener {
            val (pkg, useVd) = saveSheet()
            dialog.dismiss()
            if (useVd) {
                binding.tvPreviewHint.text = "等待虚拟屏新画面..."
                if (!EngineRuntime.device.isConnected()) EngineRuntime.device.bind()
                lifecycleScope.launch(Dispatchers.Default) {
                    val ok = EngineRuntime.device.launchFgoInVirtualDisplay(pkg, selectedDpi)
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@MainActivity,
                            if (ok) "虚拟屏幕已创建" else "虚拟屏创建失败，请查看实时日志",
                            Toast.LENGTH_SHORT
                        ).show()
                        refreshStatus()
                    }
                }
            } else {
                Toast.makeText(this, "已切换为前台兼容模式", Toast.LENGTH_SHORT).show()
                refreshStatus()
            }
        }

        btnSaveOnly.setOnClickListener {
            saveSheet()
            Toast.makeText(this, "配置已保存", Toast.LENGTH_SHORT).show()
            dialog.dismiss()
        }

        btnRelease.setOnClickListener {
            val pkg = EngineRuntime.config.loadUserSettings().gamePackage
            lifecycleScope.launch(Dispatchers.Default) {
                EngineRuntime.stateMachine.stop()
                EngineRuntime.device.releaseVirtualDisplay(pkg)
                withContext(Dispatchers.Main) {
                    binding.svVirtualPreview.visibility = View.GONE
                    binding.ivVirtualPreview.visibility = View.VISIBLE
                    binding.ivVirtualPreview.setImageDrawable(null)
                    binding.tvPreviewHint.visibility = View.VISIBLE
                    binding.tvPreviewHint.text = "请先在设备与游戏中准备后台虚拟屏"
                    Toast.makeText(this@MainActivity, "已关闭游戏并释放运行屏幕", Toast.LENGTH_SHORT).show()
                    refreshStatus()
                }
            }
            dialog.dismiss()
        }

        dialog.show()
    }

    private fun setupSpinners() {
        val cfg = EngineRuntime.config
        binding.spQuestCategory.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, cfg.questCategories
        )
        binding.spQuestDifficulty.adapter = ArrayAdapter(
            this, android.R.layout.simple_spinner_dropdown_item, cfg.questDifficulties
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
        binding.spQuestCategory.setSelection(cfg.questCategories.indexOf(s.questCategory).coerceAtLeast(0))
        binding.spQuestDifficulty.setSelection(cfg.questDifficulties.indexOf(s.questDifficulty).coerceAtLeast(0))
        binding.etQuestKeyword.setText(s.questKeyword)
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
        binding.cbAutoRecovery.isChecked = s.autoRecoveryEnabled
        binding.cbBondTeapot.isChecked = s.useBondTeapot
        binding.cbUse3tScript.isChecked = s.use3tScript
        binding.et3tScript.setText(s.script3tExpr)
        binding.spDefeatAction.setSelection(DefeatAction.entries.indexOf(s.defeatAction).coerceAtLeast(0))
        binding.cbDropStop.isChecked = s.dropStopEnabled
        binding.etDropTargets.setText(s.dropTargetsExpr)
    }

    private fun saveSettingsFromUi(silent: Boolean = false) {
        val cfg = EngineRuntime.config
        val cur = cfg.loadUserSettings()
        cfg.saveUserSettings(
            cur.copy(
                questCategory = cfg.questCategories.getOrElse(binding.spQuestCategory.selectedItemPosition) { "当前画面关卡" },
                questDifficulty = cfg.questDifficulties.getOrElse(binding.spQuestDifficulty.selectedItemPosition) { "默认/最高级" },
                questKeyword = binding.etQuestKeyword.text.toString().trim(),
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
                autoRecoveryEnabled = binding.cbAutoRecovery.isChecked,
                useBondTeapot = binding.cbBondTeapot.isChecked,
                use3tScript = binding.cbUse3tScript.isChecked,
                script3tExpr = binding.et3tScript.text.toString().trim(),
                defeatAction = DefeatAction.entries.getOrElse(binding.spDefeatAction.selectedItemPosition) { DefeatAction.PAUSE },
                dropStopEnabled = binding.cbDropStop.isChecked,
                dropTargetsExpr = binding.etDropTargets.text.toString().trim()
            )
        )
        if (!silent) Toast.makeText(this, "全部配置已保存", Toast.LENGTH_SHORT).show()
    }

    private fun setupListeners() {
        binding.btnDeviceGameHome.setOnClickListener { showDeviceGameSheet() }
        binding.btnDeviceGameSettings.setOnClickListener { showDeviceGameSheet() }

        // Screen tab left button: "设备与游戏" when idle, "释放虚拟屏" when active (Anxia-Android parity)
        binding.btnDeviceOrRelease.setOnClickListener {
            if (EngineRuntime.device.virtualDisplay.isActive) {
                val pkg = EngineRuntime.config.loadUserSettings().gamePackage
                lifecycleScope.launch(Dispatchers.Default) {
                    EngineRuntime.stateMachine.stop()
                    EngineRuntime.device.releaseVirtualDisplay(pkg)
                    withContext(Dispatchers.Main) {
                        binding.svVirtualPreview.visibility = View.GONE
                        binding.ivVirtualPreview.visibility = View.VISIBLE
                        binding.ivVirtualPreview.setImageDrawable(null)
                        binding.tvPreviewHint.visibility = View.VISIBLE
                        binding.tvPreviewHint.text = "请先在设备与游戏中准备后台虚拟屏"
                        refreshStatus()
                    }
                }
            } else {
                showDeviceGameSheet()
            }
        }

        binding.btnRefreshFrame.setOnClickListener {
            lifecycleScope.launch(Dispatchers.Default) {
                EngineRuntime.device.captureNormalized()?.release()
            }
        }

        // Lock preview card strictly to exact 16:9 aspect ratio AND set SurfaceView buffer to exact 1280x720
        // Eliminates right/bottom black bars so both PixelCopy OpenCV matching and manual touch have 0px drift!
        binding.svVirtualPreview.holder.setFixedSize(1280, 720)
        binding.cardPreviewContainer.post {
            val w = binding.cardPreviewContainer.width
            if (w > 0) {
                val exactH = (w * 9f / 16f).toInt()
                if (binding.cardPreviewContainer.layoutParams.height != exactH) {
                    binding.cardPreviewContainer.layoutParams.height = exactH
                    binding.cardPreviewContainer.requestLayout()
                }
            }
        }

        binding.svVirtualPreview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                if (binding.tabScreen.visibility == View.VISIBLE) {
                    try { BridgeAttachProvider.vdBridge?.setPreviewSurface(holder.surface) } catch (_: Throwable) {}
                }
            }
            override fun surfaceChanged(holder: SurfaceHolder, f: Int, w: Int, h: Int) {}
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                try { BridgeAttachProvider.vdBridge?.clearPreviewSurface() } catch (_: Throwable) {}
            }
        })

        // Real-time 60 FPS GPU SurfaceView touch passthrough (DOWN / MOVE / UP)
        binding.svVirtualPreview.setOnTouchListener { v, event ->
            if (!binding.swManualControl.isChecked || v.width <= 0 || v.height <= 0) {
                return@setOnTouchListener false
            }
            val bridge = BridgeAttachProvider.vdBridge ?: return@setOnTouchListener false
            val x1280 = (event.x / v.width * 1280f).coerceIn(0f, 1279f)
            val y720 = (event.y / v.height * 720f).coerceIn(0f, 719f)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    lifecycleScope.launch(Dispatchers.Default) {
                        try { bridge.injectTouch(event.actionMasked, x1280, y720) } catch (_: Throwable) {}
                    }
                    true
                }
                else -> false
            }
        }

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
                    val dist = hypot((x2 - x1).toDouble(), (y2 - y1).toDouble())
                    lifecycleScope.launch(Dispatchers.Default) {
                        if (dist > 25.0) EngineRuntime.device.swipe(x1, y1, x2, y2, 280)
                        else EngineRuntime.device.tap(x2, y2, jitterPx = 0)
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

        binding.btnPullHotfix.setOnClickListener {
            binding.btnPullHotfix.isEnabled = false
            binding.btnPullHotfix.text = "正在拉取最新热更新..."
            lifecycleScope.launch {
                val res = com.fgo.auto.engine.HotfixManager(this@MainActivity).pullFromGithub()
                binding.btnPullHotfix.isEnabled = true
                binding.btnPullHotfix.text = "从仓库拉取最新图库与脚本 (热更新)"
                if (res.isSuccess) {
                    Toast.makeText(this@MainActivity, "热更新完成（${res.getOrNull()} 个文件）", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@MainActivity, "热更新失败: ${res.exceptionOrNull()?.message}", Toast.LENGTH_LONG).show()
                }
            }
        }

        binding.btnCopyLogs.setOnClickListener {
            val allLogs = LogBus.logs.value.joinToString("\n")
            val cm = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Asxian Logs", allLogs))
            Toast.makeText(this, "已复制全部实时日志", Toast.LENGTH_SHORT).show()
        }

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
                binding.tvLogs.text = lines.joinToString("\n")
                binding.svLogs.post {
                    binding.svLogs.fullScroll(View.FOCUS_DOWN)
                }
            }
        }
        lifecycleScope.launch {
            LogBus.status.collect { st ->
                binding.tvTopStatus.text = st
                refreshStatus()
            }
        }
        lifecycleScope.launch {
            while (isActive) {
                if (binding.tabScreen.visibility == View.VISIBLE && EngineRuntime.device.virtualDisplay.isActive) {
                    if (BridgeAttachProvider.vdBridge != null) {
                        attachGpuSurfaceIfReady()
                        // Feed a zero-flicker PixelCopy frame to OpenCV while 60 FPS SurfaceView is active
                        val sv = binding.svVirtualPreview
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                            sv.visibility == View.VISIBLE && sv.holder.surface?.isValid == true &&
                            sv.width > 0 && sv.height > 0
                        ) {
                            try {
                                val bmp = android.graphics.Bitmap.createBitmap(1280, 720, android.graphics.Bitmap.Config.ARGB_8888)
                                android.view.PixelCopy.request(
                                    sv,
                                    bmp,
                                    { result ->
                                        if (result == android.view.PixelCopy.SUCCESS) {
                                            EngineRuntime.device.virtualDisplay.updateFromSurfaceCopy(bmp)
                                        } else {
                                            bmp.recycle()
                                        }
                                    },
                                    android.os.Handler(android.os.Looper.getMainLooper())
                                )
                            } catch (_: Throwable) {
                            }
                        }
                    } else {
                        withContext(Dispatchers.Default) {
                            EngineRuntime.device.captureNormalized()?.release()
                        }
                        val bmp = EngineRuntime.device.virtualDisplay.latestPreviewBitmap
                        if (bmp != null && !bmp.isRecycled) {
                            binding.ivVirtualPreview.setImageBitmap(bmp)
                            binding.tvPreviewHint.visibility = View.GONE
                        }
                    }
                }
                delay(450)
            }
        }
    }

    private fun refreshStatus() {
        val dev = EngineRuntime.device
        val sm = EngineRuntime.stateMachine
        val activeMode = EngineRuntime.config.loadUserSettings().runMode
        val vdActive = dev.virtualDisplay.isActive

        binding.tvStatsSummary.text = "已完成 ${sm.completedRuns} 局 · 掉落 ${sm.dropCount} 件"
        binding.tvShizukuBadge.text = when {
            !dev.isShizukuAvailable() -> "Shizuku 状态: 未运行（请先启动 Shizuku）"
            !dev.hasPermission() -> "Shizuku 状态: 已运行，未授权（请到设置中授权）"
            else -> "Shizuku 状态: 已连接 · Root 降权 Shell 就绪"
        }
        binding.tvScreenState.text = if (vdActive) {
            "运行屏幕：1280×720 虚拟屏 (ID=${dev.virtualDisplay.displayId})"
        } else {
            "运行屏幕：未创建"
        }
        binding.btnDeviceOrRelease.text = if (vdActive) "释放虚拟屏" else "设备与游戏"
        binding.tvScreenReadyBadge.text = if (vdActive) "已就绪" else "未创建"

        for (i in 0 until binding.llTaskList.childCount) {
            val card = binding.llTaskList.getChildAt(i) as? MaterialCardView ?: continue
            val row = card.getChildAt(0) as? LinearLayout ?: continue
            val btn = row.getChildAt(1) as? Button ?: continue
            val mode = RunMode.entries.getOrNull(i) ?: continue
            btn.text = if (sm.isRunning && activeMode == mode) "停止" else "启动"
        }
    }
}

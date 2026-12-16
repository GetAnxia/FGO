package com.fgo.auto.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.fgo.auto.LogBus
import com.fgo.auto.databinding.ActivityMainBinding
import com.fgo.auto.engine.DefeatAction
import com.fgo.auto.engine.FgoConfig
import com.fgo.auto.engine.RunMode
import com.fgo.auto.engine.UserSettings
import kotlinx.coroutines.launch
import rikka.shizuku.Shizuku

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var config: FgoConfig

    private val shizukuPermListener = Shizuku.OnRequestPermissionResultListener { _, grantResult ->
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            LogBus.i("Shizuku 授权成功")
        } else {
            LogBus.i("Shizuku 授权被拒绝")
        }
        refreshShizukuStatus()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        config = FgoConfig(this)
        Shizuku.addRequestPermissionResultListener(shizukuPermListener)

        setupSpinners()
        loadUiFromSettings()
        setupListeners()
        observeLogs()
        refreshShizukuStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
    }

    private fun setupSpinners() {
        binding.spGamePackage.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            config.gamePackages.map { it.first }
        )
        binding.spRunMode.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            RunMode.entries.map { it.label }
        )
        binding.spSupportClass.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            config.supportClasses
        )
        binding.spDefeatAction.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            DefeatAction.entries.map { it.label }
        )
        binding.spDropMaterial.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            config.dropMaterials
        )
    }

    private fun loadUiFromSettings() {
        val s = config.loadUserSettings()
        binding.spRunMode.setSelection(RunMode.entries.indexOf(s.runMode).coerceAtLeast(0))
        binding.etMaxRuns.setText(s.maxRuns.toString())
        binding.cbStorySkip.isChecked = s.storySkip

        binding.spSupportClass.setSelection(config.supportClasses.indexOf(s.supportClassFilter).coerceAtLeast(0))
        binding.cbSupportRefresh.isChecked = s.supportRefreshList
        binding.cbAutoFriendReq.isChecked = s.autoSendFriendRequest

        binding.cbRefill.isChecked = s.refillEnabled
        binding.cbCopperApple.isChecked = s.useCopperApple
        binding.cbBronzeApple.isChecked = s.useBronzeApple
        binding.cbSilverApple.isChecked = s.useSilverApple
        binding.cbGoldApple.isChecked = s.useGoldApple
        binding.cbSaintQuartz.isChecked = s.useSaintQuartz
        binding.etMaxRefills.setText(s.maxRefills.toString())

        binding.cbUseSkills.isChecked = s.useSkills
        binding.cbUseNp.isChecked = s.useReadyNp
        binding.cbSameColor.isChecked = s.preferSameColorChain
        binding.spDefeatAction.setSelection(DefeatAction.entries.indexOf(s.defeatAction).coerceAtLeast(0))

        binding.cbDropStop.isChecked = s.dropStopEnabled
        binding.spDropMaterial.setSelection(config.dropMaterials.indexOf(s.dropStopMaterial).coerceAtLeast(0))
        binding.etDropCount.setText(s.dropStopTargetCount.toString())

        val pkgIdx = config.gamePackages.indexOfFirst { it.second == s.gamePackage }
        if (pkgIdx >= 0) {
            binding.spGamePackage.setSelection(pkgIdx)
            binding.etCustomPackage.setText("")
        } else {
            binding.spGamePackage.setSelection(0)
            binding.etCustomPackage.setText(s.gamePackage)
        }
        binding.cbUseVirtualDisplay.isChecked = s.useVirtualDisplay
        binding.etUnknownPause.setText(s.unknownPauseSeconds.toString())
        binding.etPollMs.setText(s.pollIntervalMs.toString())
    }

    private fun saveSettingsFromUi() {
        val mode = RunMode.entries.getOrElse(binding.spRunMode.selectedItemPosition) { RunMode.INFINITE_FARM }
        val defeat = DefeatAction.entries.getOrElse(binding.spDefeatAction.selectedItemPosition) { DefeatAction.PAUSE }
        val supportClass = config.supportClasses.getOrElse(binding.spSupportClass.selectedItemPosition) { "任意" }
        val dropMat = config.dropMaterials.getOrElse(binding.spDropMaterial.selectedItemPosition) { "凶骨" }

        val customPkg = binding.etCustomPackage.text.toString().trim()
        val selectedPkg = if (customPkg.isNotEmpty()) {
            customPkg
        } else {
            config.gamePackages.getOrElse(binding.spGamePackage.selectedItemPosition) {
                "" to "com.bilibili.fatego"
            }.second
        }

        config.saveUserSettings(
            UserSettings(
                gamePackage = selectedPkg,
                runMode = mode,
                maxRuns = binding.etMaxRuns.text.toString().toIntOrNull() ?: 0,
                storySkip = binding.cbStorySkip.isChecked,
                supportClassFilter = supportClass,
                supportRefreshList = binding.cbSupportRefresh.isChecked,
                autoSendFriendRequest = binding.cbAutoFriendReq.isChecked,
                refillEnabled = binding.cbRefill.isChecked,
                useCopperApple = binding.cbCopperApple.isChecked,
                useBronzeApple = binding.cbBronzeApple.isChecked,
                useSilverApple = binding.cbSilverApple.isChecked,
                useGoldApple = binding.cbGoldApple.isChecked,
                useSaintQuartz = binding.cbSaintQuartz.isChecked,
                maxRefills = binding.etMaxRefills.text.toString().toIntOrNull() ?: 20,
                useSkills = binding.cbUseSkills.isChecked,
                useReadyNp = binding.cbUseNp.isChecked,
                preferSameColorChain = binding.cbSameColor.isChecked,
                defeatAction = defeat,
                dropStopEnabled = binding.cbDropStop.isChecked,
                dropStopMaterial = dropMat,
                dropStopTargetCount = binding.etDropCount.text.toString().toIntOrNull() ?: 10,
                useVirtualDisplay = binding.cbUseVirtualDisplay.isChecked,
                unknownPauseSeconds = (binding.etUnknownPause.text.toString().toIntOrNull() ?: 25).coerceAtLeast(5),
                pollIntervalMs = (binding.etPollMs.text.toString().toLongOrNull() ?: 350L).coerceAtLeast(100L)
            )
        )
        LogBus.i("配置已保存（模式: ${mode.label}）")
        Toast.makeText(this, "全部配置已保存", Toast.LENGTH_SHORT).show()
    }

    private fun setupListeners() {
        binding.btnAuthShizuku.setOnClickListener {
            if (!isShizukuRunning()) {
                Toast.makeText(this, "请先启动 Shizuku 应用并激活服务", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(1001)
            } else {
                Toast.makeText(this, "Shizuku 已授权", Toast.LENGTH_SHORT).show()
            }
            refreshShizukuStatus()
        }

        binding.btnSaveSettings.setOnClickListener {
            saveSettingsFromUi()
        }

        binding.btnClearLogs.setOnClickListener {
            LogBus.clear()
        }

        binding.btnStartOverlay.setOnClickListener {
            saveSettingsFromUi()
            if (!Settings.canDrawOverlays(this)) {
                val intent = Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")
                )
                startActivity(intent)
                Toast.makeText(this, "请授予悬浮窗权限后再点击启动", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val svcIntent = Intent(this, FloatingControlService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(svcIntent)
            } else {
                startService(svcIntent)
            }
            Toast.makeText(this, "悬浮窗已启动，请切换到 FGO", Toast.LENGTH_SHORT).show()
        }
    }

    private fun observeLogs() {
        lifecycleScope.launch {
            LogBus.logs.collect { lines ->
                binding.tvLogs.text = lines.takeLast(14).joinToString("\n")
            }
        }
    }

    private fun isShizukuRunning(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    private fun refreshShizukuStatus() {
        val running = isShizukuRunning()
        val granted = running && try {
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }
        binding.tvShizukuStatus.text = when {
            !running -> "Shizuku 状态: 未运行（请先打开 Shizuku）"
            !granted -> "Shizuku 状态: 已运行，未授权"
            else -> "Shizuku 状态: 已就绪（免 Root 权限已授予）"
        }
    }
}

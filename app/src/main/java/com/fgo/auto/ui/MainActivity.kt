package com.fgo.auto.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.fgo.auto.LogBus
import com.fgo.auto.databinding.ActivityMainBinding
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

        loadUiFromSettings()
        setupListeners()
        observeLogs()
        refreshShizukuStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(shizukuPermListener)
    }

    private fun loadUiFromSettings() {
        val s = config.loadUserSettings()
        when (s.runMode) {
            RunMode.INFINITE_FARM -> binding.rbInfiniteFarm.isChecked = true
            RunMode.FREE_QUEST -> binding.rbFreeQuest.isChecked = true
            RunMode.MAIN_STORY -> binding.rbMainStory.isChecked = true
        }
        binding.cbUseSkills.isChecked = s.useSkills
        binding.cbUseNp.isChecked = s.useReadyNp
        binding.cbSameColor.isChecked = s.preferSameColorChain
        binding.cbRefill.isChecked = s.refillEnabled
        binding.cbStorySkip.isChecked = s.storySkip
    }

    private fun saveSettingsFromUi() {
        val mode = when {
            binding.rbFreeQuest.isChecked -> RunMode.FREE_QUEST
            binding.rbMainStory.isChecked -> RunMode.MAIN_STORY
            else -> RunMode.INFINITE_FARM
        }
        config.saveUserSettings(
            UserSettings(
                runMode = mode,
                refillEnabled = binding.cbRefill.isChecked,
                useSkills = binding.cbUseSkills.isChecked,
                useReadyNp = binding.cbUseNp.isChecked,
                preferSameColorChain = binding.cbSameColor.isChecked,
                storySkip = binding.cbStorySkip.isChecked
            )
        )
        LogBus.i("配置已保存（模式: ${mode.label}）")
        Toast.makeText(this, "配置已保存", Toast.LENGTH_SHORT).show()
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

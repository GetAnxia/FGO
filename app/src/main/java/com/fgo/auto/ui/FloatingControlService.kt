package com.fgo.auto.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.fgo.auto.LogBus
import com.fgo.auto.device.ShizukuController
import com.fgo.auto.engine.FgoConfig
import com.fgo.auto.engine.StateMachine
import com.fgo.auto.vision.OcrEngine
import com.fgo.auto.vision.TemplateMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Foreground service hosting the draggable floating control bar over FGO.
 * Owns ShizukuController, TemplateMatcher, OcrEngine, and StateMachine.
 */
class FloatingControlService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: LinearLayout
    private lateinit var btnToggle: Button
    private lateinit var tvStatus: TextView

    private lateinit var device: ShizukuController
    private lateinit var matcher: TemplateMatcher
    private lateinit var ocr: OcrEngine
    private lateinit var config: FgoConfig
    private lateinit var stateMachine: StateMachine

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(101, createNotification())

        config = FgoConfig(this).apply { loadProfile() }
        device = ShizukuController(this).apply { bind() }
        matcher = TemplateMatcher(this)
        ocr = OcrEngine(this)
        stateMachine = StateMachine(device, matcher, ocr, config)

        createOverlay()
        observeStatus()
    }

    override fun onDestroy() {
        super.onDestroy()
        stateMachine.stop()
        device.unbind()
        matcher.releaseAll()
        ocr.close()
        scope.cancel()
        if (::overlayView.isInitialized) {
            windowManager.removeView(overlayView)
        }
    }

    private fun createNotification(): Notification {
        val channelId = "fgo_auto_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                channelId,
                "FGO Auto 悬浮控制",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("FGO Auto 运行中")
            .setContentText("点击游戏内悬浮窗可随时开始或暂停")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
    }

    private fun createOverlay() {
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager

        overlayView = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.parseColor("#CC1E1E1E"))
            setPadding(16, 10, 16, 10)
            gravity = Gravity.CENTER_VERTICAL
        }

        tvStatus = TextView(this).apply {
            text = "就绪"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(0, 0, 14, 0)
        }

        btnToggle = Button(this).apply {
            text = "开始"
            textSize = 12f
            setOnClickListener {
                if (stateMachine.isRunning) {
                    stateMachine.stop()
                    text = "开始"
                } else {
                    val s = config.loadUserSettings()
                    device.useVirtualDisplay = s.useVirtualDisplay
                    if (s.useVirtualDisplay && !device.virtualDisplay.isActive) {
                        device.launchFgoInVirtualDisplay(s.gamePackage)
                    }
                    stateMachine.start(scope)
                    if (stateMachine.isRunning) text = "停止"
                }
            }
        }

        val btnClose = Button(this).apply {
            text = "×"
            textSize = 12f
            setOnClickListener { stopSelf() }
        }

        overlayView.addView(tvStatus)
        overlayView.addView(btnToggle)
        overlayView.addView(btnClose)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 120
        }

        // Allow dragging the floating bar
        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        overlayView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x
                    initY = params.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - touchX).toInt()
                    params.y = initY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(overlayView, params)
                    true
                }
                else -> false
            }
        }

        windowManager.addView(overlayView, params)
    }

    private fun observeStatus() {
        scope.launch {
            LogBus.status.collect { st ->
                tvStatus.text = st
                btnToggle.text = if (stateMachine.isRunning) "停止" else "开始"
            }
        }
    }
}

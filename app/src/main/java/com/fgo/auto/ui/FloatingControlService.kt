package com.fgo.auto.ui

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.app.NotificationCompat
import com.fgo.auto.LogBus
import com.fgo.auto.engine.EngineRuntime
import com.fgo.auto.engine.RunMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

/**
 * 1:1 Anxia-Android style floating overlay:
 * - Collapsed: draggable circular floating ball
 * - Expanded: dark rounded 3-Tab panel (任务切换 / 画面实时预览 / 实时日志) + big bottom Start/Stop button
 */
class FloatingControlService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private lateinit var ballView: TextView
    private lateinit var ballParams: WindowManager.LayoutParams

    private var panelView: LinearLayout? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var isExpanded = false

    private var activeTab = 0 // 0=任务, 1=画面, 2=日志
    private var selectedMode: RunMode = RunMode.INFINITE_FARM

    // Panel dynamic views
    private var tvHeaderTitle: TextView? = null
    private var tvHeaderSub: TextView? = null
    private var ivPanelPreview: ImageView? = null
    private var tvPanelPreviewHint: TextView? = null
    private var tvPanelLogs: TextView? = null
    private var btnAction: TextView? = null
    private var tabTaskContainer: ScrollView? = null
    private var tabScreenContainer: FrameLayout? = null
    private var tabLogContainer: ScrollView? = null
    private var taskListLayout: LinearLayout? = null
    private val tabButtons = mutableListOf<TextView>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(101, createNotification())
        EngineRuntime.ensureInit(this)
        selectedMode = EngineRuntime.config.loadUserSettings().runMode
        if (!EngineRuntime.device.isConnected()) {
            EngineRuntime.device.bind()
        }
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        createFloatingBall()
        observeState()
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
        try { windowManager.removeView(ballView) } catch (_: Throwable) {}
        panelView?.let { try { windowManager.removeView(it) } catch (_: Throwable) {} }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun roundedBg(colorHex: String, radiusDp: Int, strokeHex: String? = null): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(colorHex))
            cornerRadius = dp(radiusDp).toFloat()
            if (strokeHex != null) setStroke(dp(1), Color.parseColor(strokeHex))
        }
    }

    private fun overlayType(): Int = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
    else
        @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE

    private fun createNotification(): Notification {
        val channelId = "fgo_auto_channel"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(channelId, "FGO Auto 悬浮球", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
        return NotificationCompat.Builder(this, channelId)
            .setContentTitle("FGO Auto 悬浮球运行中")
            .setContentText("点击悬浮球可切换任务、查看画面与日志")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .build()
    }

    private fun createFloatingBall() {
        val size = dp(52)
        ballView = TextView(this).apply {
            text = "FGO"
            setTextColor(Color.WHITE)
            textSize = 12f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E66750A4"))
                setStroke(dp(2), Color.parseColor("#D0BCFF"))
            }
        }

        ballParams = WindowManager.LayoutParams(
            size,
            size,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - size - dp(8)
            y = resources.displayMetrics.heightPixels / 2
        }

        var initX = 0
        var initY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false

        ballView.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = ballParams.x
                    initY = ballParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    moved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - touchX).toInt()
                    val dy = (event.rawY - touchY).toInt()
                    if (abs(dx) > 8 || abs(dy) > 8) moved = true
                    ballParams.x = initX + dx
                    ballParams.y = initY + dy
                    windowManager.updateViewLayout(ballView, ballParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) togglePanel()
                    true
                }
                else -> false
            }
        }

        windowManager.addView(ballView, ballParams)
    }

    private fun togglePanel() {
        if (isExpanded) {
            panelView?.let { try { windowManager.removeView(it) } catch (_: Throwable) {} }
            panelView = null
            isExpanded = false
            ballView.visibility = View.VISIBLE
        } else {
            ballView.visibility = View.GONE
            showPanel()
            isExpanded = true
        }
    }

    private fun showPanel() {
        val dm = resources.displayMetrics
        val isLandscape = dm.widthPixels > dm.heightPixels
        val panelW = if (isLandscape) {
            minOf((dm.widthPixels * 0.52f).toInt(), dp(360))
        } else {
            minOf((dm.widthPixels * 0.86f).toInt(), dp(360))
        }
        val contentH = if (isLandscape) {
            (dm.heightPixels * 0.36f).toInt().coerceIn(dp(105), dp(155))
        } else {
            dp(210)
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg("#F0242129", 20, "#3D3846")
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }

        // Header row
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        tvHeaderTitle = TextView(this).apply {
            text = "${selectedMode.label}  [虚拟屏]"
            setTextColor(Color.WHITE)
            textSize = 14f
        }
        tvHeaderSub = TextView(this).apply {
            text = "● 已连接 · 就绪"
            setTextColor(Color.parseColor("#C4B7E8"))
            textSize = 11f
        }
        titleCol.addView(tvHeaderTitle)
        titleCol.addView(tvHeaderSub)

        val btnHome = TextView(this).apply {
            text = "⌂"
            setTextColor(Color.WHITE)
            textSize = 18f
            setPadding(dp(10), dp(4), dp(10), dp(4))
            setOnClickListener {
                togglePanel()
                val i = Intent(this@FloatingControlService, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                startActivity(i)
            }
        }
        val btnClose = TextView(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            textSize = 16f
            setPadding(dp(10), dp(4), dp(6), dp(4))
            setOnClickListener { togglePanel() }
        }
        header.addView(titleCol)
        header.addView(btnHome)
        header.addView(btnClose)
        root.addView(header)

        // 3-Tab bar (配置 / 画面 / 日志)
        val tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = roundedBg("#2E2A35", 12)
            setPadding(dp(4), dp(4), dp(4), dp(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        tabButtons.clear()
        listOf("配置", "画面", "日志").forEachIndexed { idx, label ->
            val tb = TextView(this).apply {
                text = label
                gravity = Gravity.CENTER
                textSize = 12f
                setPadding(0, dp(7), 0, dp(7))
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                setOnClickListener { selectTab(idx) }
            }
            tabButtons.add(tb)
            tabBar.addView(tb)
        }
        root.addView(tabBar)

        // Content area (adaptive height for portrait & landscape)
        val contentHost = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                contentH
            ).apply { topMargin = dp(8) }
            background = roundedBg("#1A181F", 14)
        }

        // Tab 0: Task mode switcher
        taskListLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        tabTaskContainer = ScrollView(this).apply { addView(taskListLayout) }

        // Tab 1: Live preview
        tabScreenContainer = FrameLayout(this).apply { visibility = View.GONE }
        ivPanelPreview = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
            var downX = 0f
            var downY = 0f
            setOnTouchListener { v, event ->
                if (!EngineRuntime.device.virtualDisplay.isActive || v.width <= 0 || v.height <= 0) {
                    return@setOnTouchListener false
                }
                // Compute actual 16:9 drawn rect inside fitCenter ImageView
                val vw = v.width.toFloat()
                val vh = v.height.toFloat()
                val targetRatio = 1280f / 720f
                val drawW: Float
                val drawH: Float
                val offX: Float
                val offY: Float
                if (vw / vh > targetRatio) {
                    drawH = vh
                    drawW = vh * targetRatio
                    offX = (vw - drawW) / 2f
                    offY = 0f
                } else {
                    drawW = vw
                    drawH = vw / targetRatio
                    offX = 0f
                    offY = (vh - drawH) / 2f
                }
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        downY = event.y
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        val x1 = ((downX - offX) / drawW * 1280f).toInt().coerceIn(0, 1279)
                        val y1 = ((downY - offY) / drawH * 720f).toInt().coerceIn(0, 719)
                        val x2 = ((event.x - offX) / drawW * 1280f).toInt().coerceIn(0, 1279)
                        val y2 = ((event.y - offY) / drawH * 720f).toInt().coerceIn(0, 719)
                        val dist = kotlin.math.hypot((x2 - x1).toDouble(), (y2 - y1).toDouble())
                        scope.launch(Dispatchers.Default) {
                            if (dist > 25.0) EngineRuntime.device.swipe(x1, y1, x2, y2, 280)
                            else EngineRuntime.device.tap(x2, y2, jitterPx = 0)
                        }
                        true
                    }
                    else -> true
                }
            }
        }
        tvPanelPreviewHint = TextView(this).apply {
            text = "尚未创建后台虚拟屏"
            setTextColor(Color.parseColor("#A5A0B0"))
            textSize = 12f
            gravity = Gravity.CENTER
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        }
        tabScreenContainer?.addView(ivPanelPreview)
        tabScreenContainer?.addView(tvPanelPreviewHint)

        // Tab 2: Live logs
        tvPanelLogs = TextView(this).apply {
            setTextColor(Color.parseColor("#E6E1E5"))
            textSize = 10.5f
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        tabLogContainer = ScrollView(this).apply {
            visibility = View.GONE
            addView(tvPanelLogs)
        }

        contentHost.addView(tabTaskContainer)
        contentHost.addView(tabScreenContainer)
        contentHost.addView(tabLogContainer)
        root.addView(contentHost)

        // Bottom big primary button (启动 · 模式 / 停止 · 模式)
        btnAction = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 14f
            setTextColor(Color.parseColor("#2B1A4A"))
            background = roundedBg("#D0BCFF", 14)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(46)
            ).apply { topMargin = dp(12) }
            setOnClickListener {
                if (EngineRuntime.stateMachine.isRunning) {
                    EngineRuntime.stop()
                } else {
                    EngineRuntime.startWithMode(selectedMode)
                }
                refreshPanelUi()
            }
        }
        root.addView(btnAction)

        panelView = root
        panelParams = WindowManager.LayoutParams(
            panelW,
            WindowManager.LayoutParams.WRAP_CONTENT,
            overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
        }

        windowManager.addView(root, panelParams)
        rebuildTaskRows()
        selectTab(activeTab)
        refreshPanelUi()
    }

    private fun rebuildTaskRows() {
        val list = taskListLayout ?: return
        list.removeAllViews()
        for (mode in RunMode.entries) {
            val isSel = mode == selectedMode
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = if (isSel) roundedBg("#3A2F52", 12, "#9A82DB") else roundedBg("#23202A", 12)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(6) }
                setOnClickListener {
                    selectedMode = mode
                    val cur = EngineRuntime.config.loadUserSettings()
                    EngineRuntime.config.saveUserSettings(cur.copy(runMode = mode))
                    rebuildTaskRows()
                    refreshPanelUi()
                }
            }
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            col.addView(TextView(this).apply {
                text = mode.label
                setTextColor(Color.WHITE)
                textSize = 13f
            })
            col.addView(TextView(this).apply {
                text = mode.desc
                setTextColor(Color.parseColor("#A5A0B0"))
                textSize = 10.5f
            })
            row.addView(col)
            row.addView(TextView(this).apply {
                text = if (isSel) "✓" else ">"
                setTextColor(if (isSel) Color.parseColor("#D0BCFF") else Color.parseColor("#888394"))
                textSize = 14f
            })
            list.addView(row)
        }
    }

    private fun selectTab(idx: Int) {
        activeTab = idx
        tabButtons.forEachIndexed { i, tb ->
            val sel = i == idx
            tb.background = if (sel) roundedBg("#433C52", 10) else null
            tb.setTextColor(if (sel) Color.parseColor("#D0BCFF") else Color.parseColor("#A5A0B0"))
        }
        tabTaskContainer?.visibility = if (idx == 0) View.VISIBLE else View.GONE
        tabScreenContainer?.visibility = if (idx == 1) View.VISIBLE else View.GONE
        tabLogContainer?.visibility = if (idx == 2) View.VISIBLE else View.GONE
    }

    private fun refreshPanelUi() {
        val running = EngineRuntime.stateMachine.isRunning
        val vdActive = EngineRuntime.device.virtualDisplay.isActive
        tvHeaderTitle?.text = "${selectedMode.label}  ${if (vdActive) "[虚拟屏]" else "[主屏]"}"
        tvHeaderSub?.text = "● ${if (EngineRuntime.device.isConnected()) "已连接" else "未连接"} · ${LogBus.status.value}"
        btnAction?.text = if (running) "⏻  停止 · ${selectedMode.label}" else "⏻  启动 · ${selectedMode.label}"
    }

    private fun observeState() {
        scope.launch {
            LogBus.logs.collect { lines ->
                tvPanelLogs?.text = lines.takeLast(14).joinToString("\n")
            }
        }
        scope.launch {
            LogBus.status.collect {
                refreshPanelUi()
            }
        }
        scope.launch {
            while (isActive) {
                if (isExpanded && activeTab == 1 && EngineRuntime.device.virtualDisplay.isActive) {
                    withContext(Dispatchers.Default) {
                        EngineRuntime.device.captureNormalized()?.release()
                    }
                    val bmp = EngineRuntime.device.virtualDisplay.latestPreviewBitmap
                    if (bmp != null && !bmp.isRecycled) {
                        ivPanelPreview?.setImageBitmap(bmp)
                        tvPanelPreviewHint?.visibility = View.GONE
                    }
                }
                delay(700)
            }
        }
    }
}

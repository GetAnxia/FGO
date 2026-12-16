package com.fgo.auto.device

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.fgo.auto.LogBus
import kotlinx.coroutines.delay
import org.opencv.core.Mat
import org.opencv.core.MatOfByte
import org.opencv.imgcodecs.Imgcodecs
import rikka.shizuku.Shizuku
import kotlin.random.Random

/**
 * Device Abstraction Layer backed by Shizuku UserService.
 * Supports high-speed screencap, anti-detection jittered tap/swipe, and foreground check.
 */
class ShizukuController(private val context: Context) {

    val normalizer = ScreenNormalizer(1280, 720)

    @Volatile
    private var shellService: IShellService? = null

    private val userServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(context.packageName, ShizukuShellService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("shizuku_shell")
            .debuggable(false)
            .version(1)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (binder != null && binder.pingBinder()) {
                shellService = IShellService.Stub.asInterface(binder)
                LogBus.i("Shizuku ShellService 已连接")
            }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            shellService = null
            LogBus.i("Shizuku ShellService 已断开")
        }
    }

    fun isShizukuAvailable(): Boolean = try {
        Shizuku.pingBinder()
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun requestPermission(requestCode: Int = 1001) {
        if (isShizukuAvailable() && !hasPermission()) {
            Shizuku.requestPermission(requestCode)
        }
    }

    fun bind() {
        if (!isShizukuAvailable() || !hasPermission()) {
            LogBus.i("Shizuku 未就绪或未授权，无法绑定服务")
            return
        }
        try {
            Shizuku.bindUserService(userServiceArgs, connection)
        } catch (e: Throwable) {
            LogBus.i("绑定 Shizuku 服务失败: ${e.message}")
        }
    }

    fun unbind() {
        try {
            Shizuku.unbindUserService(userServiceArgs, connection, true)
        } catch (_: Throwable) {
        } finally {
            shellService = null
        }
    }

    fun isConnected(): Boolean = shellService != null

    /**
     * Captures screen via Shizuku and returns a normalized 1280x720 BGR Mat.
     * Caller MUST call Mat.release() when done.
     */
    fun captureNormalized(): Mat? {
        val svc = shellService ?: return null
        return try {
            val bytes = svc.screencapPng()
            if (bytes == null || bytes.isEmpty()) return null
            val mob = MatOfByte(*bytes)
            val raw = Imgcodecs.imdecode(mob, Imgcodecs.IMREAD_COLOR)
            mob.release()
            if (raw.empty()) {
                raw.release()
                return null
            }
            val norm = normalizer.normalize(raw)
            raw.release()
            norm
        } catch (e: Throwable) {
            LogBus.i("截屏失败: ${e.message}")
            null
        }
    }

    /**
     * Humanized tap in 1280x720 coordinates with small random jitter (anti-detection).
     */
    suspend fun tap(x1280: Int, y720: Int, jitterPx: Int = 5) {
        val svc = shellService ?: return
        val jx = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val jy = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val (px, py) = normalizer.toDevicePoint(x1280 + jx, y720 + jy)
        try {
            svc.execCommand("input tap $px $py")
        } catch (e: Throwable) {
            LogBus.i("点击失败($x1280,$y720): ${e.message}")
        }
        delay(Random.nextLong(60, 120))
    }

    /**
     * Humanized swipe in 1280x720 coordinates.
     */
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 320) {
        val svc = shellService ?: return
        val (px1, py1) = normalizer.toDevicePoint(x1, y1)
        val (px2, py2) = normalizer.toDevicePoint(x2, y2)
        val dur = durationMs + Random.nextInt(-25, 35)
        try {
            svc.execCommand("input swipe $px1 $py1 $px2 $py2 ${dur.coerceAtLeast(80)}")
        } catch (e: Throwable) {
            LogBus.i("滑动失败: ${e.message}")
        }
        delay(Random.nextLong(120, 220))
    }

    fun getForegroundPackage(): String {
        val svc = shellService ?: return ""
        return try {
            val out = svc.execCommandOutput("dumpsys window | grep -E 'mCurrentFocus|mFocusedApp'")
            out
        } catch (_: Throwable) {
            ""
        }
    }

    fun launchPackage(pkg: String = "com.bilibili.fatego") {
        val svc = shellService ?: return
        try {
            svc.execCommand("monkey -p $pkg -c android.intent.category.LAUNCHER 1")
        } catch (_: Throwable) {
        }
    }
}

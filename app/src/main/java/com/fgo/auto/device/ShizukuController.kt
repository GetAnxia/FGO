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
 * Device Abstraction Layer backed by Shizuku UserService + Anxia-Android style 1280x720 VirtualDisplay.
 * Supports:
 * - VirtualDisplay background mode: native 1280x720 ImageReader capture + `input -d <displayId>`
 * - Main screen foreground mode: `screencap -p` + ScreenNormalizer + `input tap/swipe`
 */
class ShizukuController(private val context: Context) {

    val normalizer = ScreenNormalizer(1280, 720)
    val virtualDisplay = VirtualDisplayManager(context)

    @Volatile
    var useVirtualDisplay: Boolean = true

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
        virtualDisplay.release()
        try {
            Shizuku.unbindUserService(userServiceArgs, connection, true)
        } catch (_: Throwable) {
        } finally {
            shellService = null
        }
    }

    fun isConnected(): Boolean = shellService != null

    /**
     * Ensures 1280x720 VirtualDisplay is created and launches FGO inside it.
     */
    fun launchFgoInVirtualDisplay(pkg: String = "com.bilibili.fatego"): Boolean {
        val svc = shellService ?: run {
            LogBus.i("Shizuku 未连接，无法在虚拟屏启动 FGO")
            return false
        }
        val did = virtualDisplay.create()
        if (did <= 0) return false

        return try {
            // Resolve launcher activity or launch directly onto virtual displayId
            val cmd = "am start --display $did -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -p $pkg"
            val rc = svc.execCommand(cmd)
            if (rc != 0) {
                // Fallback: force launch known FGO CN main activity
                svc.execCommand("am start --display $did -n $pkg/jp.delightworks.Fgo.player.AndroidPlugin")
            }
            LogBus.i("已在 1280×720 虚拟屏 (displayId=$did) 启动 FGO，支持后台挂机")
            true
        } catch (e: Throwable) {
            LogBus.i("虚拟屏启动 FGO 失败: ${e.message}")
            false
        }
    }

    /**
     * Captures a 1280x720 BGR Mat.
     * In VirtualDisplay mode: uses zero-copy ImageReader directly (native 1280x720).
     * In main screen mode: uses Shizuku screencap + ScreenNormalizer.
     */
    fun captureNormalized(): Mat? {
        if (useVirtualDisplay && virtualDisplay.isActive) {
            val vdFrame = virtualDisplay.captureBgr()
            if (vdFrame != null) return vdFrame
        }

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
     * Humanized tap in 1280x720 coordinates with small random jitter.
     * Automatically targets VirtualDisplay (-d <displayId>) when active.
     */
    suspend fun tap(x1280: Int, y720: Int, jitterPx: Int = 5) {
        val svc = shellService ?: return
        val jx = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val jy = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val tx = (x1280 + jx).coerceIn(0, 1279)
        val ty = (y720 + jy).coerceIn(0, 719)

        val cmd = if (useVirtualDisplay && virtualDisplay.isActive) {
            "input -d ${virtualDisplay.displayId} tap $tx $ty"
        } else {
            val (px, py) = normalizer.toDevicePoint(tx, ty)
            "input tap $px $py"
        }

        try {
            svc.execCommand(cmd)
        } catch (e: Throwable) {
            LogBus.i("点击失败($x1280,$y720): ${e.message}")
        }
        delay(Random.nextLong(60, 120))
    }

    /**
     * Humanized swipe in 1280x720 coordinates.
     * Automatically targets VirtualDisplay (-d <displayId>) when active.
     */
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 320) {
        val svc = shellService ?: return
        val dur = (durationMs + Random.nextInt(-25, 35)).coerceAtLeast(80)

        val cmd = if (useVirtualDisplay && virtualDisplay.isActive) {
            "input -d ${virtualDisplay.displayId} swipe $x1 $y1 $x2 $y2 $dur"
        } else {
            val (px1, py1) = normalizer.toDevicePoint(x1, y1)
            val (px2, py2) = normalizer.toDevicePoint(x2, y2)
            "input swipe $px1 $py1 $px2 $py2 $dur"
        }

        try {
            svc.execCommand(cmd)
        } catch (e: Throwable) {
            LogBus.i("滑动失败: ${e.message}")
        }
        delay(Random.nextLong(120, 220))
    }
}

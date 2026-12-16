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
 * Device Abstraction Layer backed by Shizuku UserService + 1280x720 Overlay VirtualDisplay.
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
            .version(11)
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
        virtualDisplay.releaseViaShizuku(shellService)
        try {
            Shizuku.unbindUserService(userServiceArgs, connection, true)
        } catch (_: Throwable) {
        } finally {
            shellService = null
        }
    }

    fun releaseVirtualDisplay(gamePackage: String? = null) {
        if (!gamePackage.isNullOrBlank()) {
            try {
                shellService?.execCommand("am force-stop $gamePackage")
                LogBus.i("已关闭后台游戏进程: $gamePackage")
            } catch (_: Throwable) {
            }
        }
        virtualDisplay.releaseViaShizuku(shellService)
    }

    fun isConnected(): Boolean = shellService != null

    /**
     * Ensures 1280x720 VirtualDisplay is created via Shizuku and launches FGO inside it.
     */
    fun launchFgoInVirtualDisplay(pkg: String = "com.bilibili.fatego", dpi: Int = 240): Boolean {
        val svc = shellService ?: run {
            LogBus.i("Shizuku 服务尚未连接，请先授权 Shizuku")
            return false
        }
        val did = virtualDisplay.createViaShizuku(svc, dpi)
        if (did <= 0) return false

        return try {
            val rc = svc.launchOnDisplay(pkg, did)
            if (rc == 0) {
                LogBus.i("已在 1280×720 无头虚拟屏 (displayId=$did) 成功拉起 $pkg")
                true
            } else {
                LogBus.i("拉起 $pkg 返回码 $rc，请检查该包名是否已安装")
                false
            }
        } catch (e: Throwable) {
            LogBus.i("虚拟屏启动游戏失败: ${e.message}")
            false
        }
    }

    /**
     * Captures a 1280x720 BGR Mat (from VirtualDisplay if active, otherwise main screen).
     */
    fun captureNormalized(): Mat? {
        val svc = shellService ?: return null
        if (useVirtualDisplay && virtualDisplay.isActive) {
            val vdFrame = virtualDisplay.captureBgrViaShizuku(svc) ?: return null
            if (vdFrame.cols() == 1280 && vdFrame.rows() == 720) return vdFrame
            val norm = normalizer.normalize(vdFrame)
            vdFrame.release()
            return norm
        }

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

    suspend fun tap(x1280: Int, y720: Int, jitterPx: Int = 2) {
        val jx = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val jy = if (jitterPx > 0) Random.nextInt(-jitterPx, jitterPx + 1) else 0
        val tx = (x1280 + jx).coerceIn(0, 1279)
        val ty = (y720 + jy).coerceIn(0, 719)

        if (useVirtualDisplay && virtualDisplay.isActive) {
            if (sendDaemonTap(tx.toFloat(), ty.toFloat())) {
                delay(Random.nextLong(50, 100))
                return
            }
        }

        val svc = shellService ?: return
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

    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Int = 320) {
        val dur = (durationMs + Random.nextInt(-25, 35)).coerceAtLeast(80)

        if (useVirtualDisplay && virtualDisplay.isActive) {
            if (sendDaemonSwipe(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), dur)) {
                delay(Random.nextLong(100, 180))
                return
            }
        }

        val svc = shellService ?: return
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

    private fun sendDaemonTap(x: Float, y: Float): Boolean {
        return try {
            java.net.Socket("127.0.0.1", ShellVdMain.PORT).use { sock ->
                sock.soTimeout = 1500
                val dos = java.io.DataOutputStream(sock.getOutputStream())
                val dis = java.io.DataInputStream(sock.getInputStream())
                dos.writeUTF("TAP")
                dos.writeFloat(x)
                dos.writeFloat(y)
                dos.flush()
                dis.readInt() == 0
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun sendDaemonSwipe(x1: Float, y1: Float, x2: Float, y2: Float, dur: Int): Boolean {
        return try {
            java.net.Socket("127.0.0.1", ShellVdMain.PORT).use { sock ->
                sock.soTimeout = 2500
                val dos = java.io.DataOutputStream(sock.getOutputStream())
                val dis = java.io.DataInputStream(sock.getInputStream())
                dos.writeUTF("SWIPE")
                dos.writeFloat(x1)
                dos.writeFloat(y1)
                dos.writeFloat(x2)
                dos.writeFloat(y2)
                dos.writeInt(dur)
                dos.flush()
                dis.readInt() == 0
            }
        } catch (_: Throwable) {
            false
        }
    }
}

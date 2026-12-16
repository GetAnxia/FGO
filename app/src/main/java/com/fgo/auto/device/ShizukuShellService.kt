package com.fgo.auto.device

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.media.ImageReader
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import kotlin.system.exitProcess

/**
 * Minimal shell ContextWrapper returning "com.android.shell" (adapted from OAS-Android ShellContext.java)
 * so VirtualDeviceManager / DisplayManager accept calls from Shizuku UID 2000.
 */
private class ShellContext : ContextWrapper(null) {
    override fun getPackageName(): String = "com.android.shell"
    override fun getOpPackageName(): String = "com.android.shell"
    override fun getAttributionTag(): String? = null
    override fun getAttributionSource(): AttributionSource {
        return if (Build.VERSION.SDK_INT >= 31) {
            AttributionSource.Builder(Process.myUid())
                .setPackageName("com.android.shell")
                .build()
        } else {
            super.getAttributionSource()
        }
    }
}

/**
 * Runs inside Shizuku's privileged shell process (UID 2000).
 */
class ShizukuShellService : IShellService.Stub() {

    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var virtualDevice: Any? = null
    private var vdDisplayId: Int = -1
    private var vdWidth = 1280
    private var vdHeight = 720
    @Volatile private var lastErrorMsg: String = ""

    override fun getLastError(): String = lastErrorMsg

    override fun destroy() {
        releaseHeadlessDisplay()
        exitProcess(0)
    }

    @SuppressLint("WrongConstant", "PrivateApi")
    override fun createHeadlessDisplay(width: Int, height: Int, dpi: Int): Int {
        lastErrorMsg = ""
        if (vdDisplayId > 0 && virtualDisplay != null) {
            return vdDisplayId
        }
        vdWidth = width
        vdHeight = height

        try {
            val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            imageReader = reader

            if (Build.VERSION.SDK_INT >= 34) {
                // Root-started Shizuku runs as UID 0; drop real/effective/saved UID & GID to Shell (2000)
                if (android.system.Os.geteuid() == 0) {
                    try {
                        android.system.Os.setregid(2000, 2000)
                        android.system.Os.setreuid(2000, 2000)
                    } catch (_: Throwable) {
                        try {
                            android.system.Os.setgid(2000)
                            android.system.Os.setuid(2000)
                        } catch (_: Throwable) {
                        }
                    }
                }
                try {
                    val id = createViaVirtualDeviceManager(reader.surface, width, height, dpi)
                    if (id > 0) {
                        vdDisplayId = id
                        return id
                    }
                } catch (e: Throwable) {
                    val cause = e.cause ?: e
                    lastErrorMsg = "VDM失败(UID=${android.system.Os.geteuid()}): ${cause.javaClass.simpleName}: ${cause.message}"
                }
            } else {
                lastErrorMsg = "SDK=${Build.VERSION.SDK_INT}, UID=${android.system.Os.geteuid()}"
            }
        } catch (e: Throwable) {
            lastErrorMsg = "初始化失败: ${e.javaClass.simpleName}: ${e.message}"
        }
        releaseHeadlessDisplay()
        return -1
    }

    @SuppressLint("WrongConstant", "PrivateApi")
    private fun createViaVirtualDeviceManager(surface: Surface, width: Int, height: Int, dpi: Int): Int {
        val pkg = "com.android.shell"
        val mac = "02:46:47:4F:41:01"
        val profile = "android.app.role.COMPANION_DEVICE_APP_STREAMING"

        val smClass = Class.forName("android.os.ServiceManager")
        val getService = smClass.getMethod("getService", String::class.java)

        val cdmBinder = getService.invoke(null, "companiondevice") as? IBinder
            ?: throw IllegalStateException("companiondevice service null")
        val cdmStub = Class.forName("android.companion.ICompanionDeviceManager\$Stub")
        val cdm = cdmStub.getMethod("asInterface", IBinder::class.java).invoke(null, cdmBinder)

        fun findAssoc(): Any? {
            val list = cdm.javaClass.getMethod("getAssociations", String::class.java, Int::class.javaPrimitiveType)
                .invoke(cdm, pkg, 0) as? List<*> ?: return null
            return list.firstOrNull { item ->
                val addr = item?.javaClass?.getMethod("getDeviceMacAddress")?.invoke(item)?.toString()
                addr != null && addr.equals(mac, ignoreCase = true)
            }
        }

        var assoc = findAssoc()
        if (assoc == null) {
            val cmd = if (Build.VERSION.SDK_INT >= 35) {
                "cmd companiondevice associate 0 $pkg $mac $profile false"
            } else {
                "cmd companiondevice associate 0 $pkg $mac"
            }
            execCommand(cmd)
            val deadline = SystemClock.elapsedRealtime() + 8000
            while (assoc == null && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(120)
                assoc = findAssoc()
            }
        }
        if (assoc == null) throw IllegalStateException("Companion association timed out")
        val assocId = (assoc.javaClass.getMethod("getId").invoke(assoc) as Number).toInt()

        val vdmBinder = getService.invoke(null, Context.VIRTUAL_DEVICE_SERVICE) as? IBinder
            ?: throw IllegalStateException("virtualdevice service null")
        val vdmIface = Class.forName("android.companion.virtual.IVirtualDeviceManager")
        val vdmStub = Class.forName("android.companion.virtual.IVirtualDeviceManager\$Stub")
        val vdmSvc = vdmStub.getMethod("asInterface", IBinder::class.java).invoke(null, vdmBinder)

        val vdmClass = Class.forName("android.companion.virtual.VirtualDeviceManager")
        val ctor = vdmClass.getDeclaredConstructor(vdmIface, Context::class.java).apply { isAccessible = true }
        val vdm = ctor.newInstance(vdmSvc, ShellContext())

        val paramsClass = Class.forName("android.companion.virtual.VirtualDeviceParams")
        val builderClass = Class.forName("android.companion.virtual.VirtualDeviceParams\$Builder")
        val deviceClass = Class.forName("android.companion.virtual.VirtualDeviceManager\$VirtualDevice")

        val builder = builderClass.getConstructor().newInstance()
        try {
            builderClass.getMethod("setLockState", Int::class.javaPrimitiveType).invoke(builder, 1)
        } catch (_: Throwable) {
        }
        val builtParams = builderClass.getMethod("build").invoke(builder)

        val vdev = vdmClass.getMethod("createVirtualDevice", Int::class.javaPrimitiveType, paramsClass)
            .invoke(vdm, assocId, builtParams)
        virtualDevice = vdev

        val flags = (1 shl 6) or (1 shl 8) or (1 shl 13)
        val vdConfig = VirtualDisplayConfig.Builder("FGO_720P", width, height, dpi)
            .setSurface(surface)
            .setFlags(flags)
            .build()

        val vd = deviceClass.getMethod(
            "createVirtualDisplay",
            VirtualDisplayConfig::class.java,
            Executor::class.java,
            VirtualDisplay.Callback::class.java
        ).invoke(vdev, vdConfig, null, null) as VirtualDisplay

        virtualDisplay = vd
        return vd.display.displayId
    }

    override fun releaseHeadlessDisplay() {
        try { virtualDisplay?.release() } catch (_: Throwable) {}
        try { virtualDevice?.javaClass?.getMethod("close")?.invoke(virtualDevice) } catch (_: Throwable) {}
        try { imageReader?.close() } catch (_: Throwable) {}
        virtualDisplay = null
        virtualDevice = null
        imageReader = null
        vdDisplayId = -1
    }

    override fun launchOnDisplay(packageName: String, displayId: Int): Int {
        val resolved = execCommandOutput("cmd package resolve-activity --brief $packageName")
            .lines()
            .map { it.trim() }
            .lastOrNull { it.contains("/") }

        val target = resolved ?: "$packageName/jp.delightworks.Fgo.player.AndroidPlugin"
        return if (displayId > 0) {
            execCommand("am start --display $displayId -n $target --activity-brought-to-front")
        } else {
            execCommand("am start -n $target")
        }
    }

    override fun screencapPng(): ByteArray = runScreencap("screencap -p")

    override fun screencapDisplayPng(displayId: Int): ByteArray {
        if (displayId > 0 && displayId == vdDisplayId && imageReader != null) {
            val fromReader = readImageReaderPng()
            if (fromReader != null && fromReader.isNotEmpty()) return fromReader
        }
        return if (displayId > 0) {
            runScreencap("screencap -d $displayId -p")
        } else {
            runScreencap("screencap -p")
        }
    }

    private fun readImageReaderPng(): ByteArray? {
        val reader = imageReader ?: return null
        val image = try { reader.acquireLatestImage() } catch (_: Throwable) { null } ?: return null
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * vdWidth
            val fullW = vdWidth + rowPadding / pixelStride

            val bmp = Bitmap.createBitmap(fullW, vdHeight, Bitmap.Config.ARGB_8888)
            buffer.rewind()
            bmp.copyPixelsFromBuffer(buffer)
            val finalBmp = if (rowPadding > 0) {
                Bitmap.createBitmap(bmp, 0, 0, vdWidth, vdHeight).also { bmp.recycle() }
            } else {
                bmp
            }
            val out = ByteArrayOutputStream(128 * 1024)
            finalBmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
            finalBmp.recycle()
            out.toByteArray()
        } catch (_: Throwable) {
            null
        } finally {
            image.close()
        }
    }

    private fun runScreencap(cmd: String): ByteArray {
        val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        val out = ByteArrayOutputStream(512 * 1024)
        proc.inputStream.use { input ->
            val buf = ByteArray(16384)
            var len: Int
            while (input.read(buf).also { len = it } != -1) {
                out.write(buf, 0, len)
            }
        }
        proc.waitFor()
        return out.toByteArray()
    }

    override fun execCommand(cmd: String): Int {
        val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        return proc.waitFor()
    }

    override fun execCommandOutput(cmd: String): String {
        val proc = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        val text = proc.inputStream.bufferedReader().use { it.readText() }
        proc.waitFor()
        return text
    }
}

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
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executor

private class TrueShellContext : ContextWrapper(null) {
    override fun getApplicationContext(): Context = this
    override fun getPackageName(): String = "com.android.shell"
    override fun getOpPackageName(): String = "com.android.shell"
    override fun getAttributionTag(): String? = null
    override fun getMainExecutor(): Executor = Executor { it.run() }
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
 * Standalone UID 2000 (com.android.shell) app_process daemon (Anxia-Android spawnShellBridge pattern).
 * Because this process is spawned under UID 2000 BEFORE opening /dev/binder,
 * Android's Binder driver always reports calling uid == 2000.
 */
object ShellVdMain {
    const val PORT = 18945

    private var imageReader: ImageReader? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var virtualDevice: Any? = null
    private var vdWidth = 1280
    private var vdHeight = 720
    private var vdDisplayId = -1
    private var errorMsg = ""
    private var touchDownTime = 0L

    private val vdBridgeStub = object : IVdBridge.Stub() {
        override fun getDisplayId(): Int = vdDisplayId

        override fun setPreviewSurface(surface: Surface?) {
            if (surface != null && surface.isValid) {
                try {
                    virtualDisplay?.setSurface(surface)
                } catch (_: Throwable) {
                }
            }
        }

        override fun clearPreviewSurface() {
            try {
                imageReader?.surface?.let { virtualDisplay?.setSurface(it) }
            } catch (_: Throwable) {
            }
        }

        override fun injectTouch(action: Int, x: Float, y: Float) {
            val now = SystemClock.uptimeMillis()
            if (action == android.view.MotionEvent.ACTION_DOWN) {
                touchDownTime = now
            }
            injectMotion(action, touchDownTime, now, x, y)
        }
    }

    @JvmStatic
    fun main(args: Array<String>) {
        if (Looper.getMainLooper() == null) {
            Looper.prepareMainLooper()
        }
        vdWidth = args.getOrNull(0)?.toIntOrNull() ?: 1280
        vdHeight = args.getOrNull(1)?.toIntOrNull() ?: 720
        val dpi = args.getOrNull(2)?.toIntOrNull() ?: 240

        try {
            val reader = ImageReader.newInstance(vdWidth, vdHeight, PixelFormat.RGBA_8888, 4)
            imageReader = reader
            vdDisplayId = createViaVdm(reader.surface, vdWidth, vdHeight, dpi)
            if (vdDisplayId > 0) {
                attachBridgeToApp()
            }
        } catch (e: Throwable) {
            val c = e.cause ?: e
            errorMsg = "${c.javaClass.simpleName}: ${c.message}"
        }

        // Start localhost IPC server for ShizukuShellService
        try {
            val server = ServerSocket().apply {
                reuseAddress = true
                bind(java.net.InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT), 4)
            }
            while (true) {
                val sock = server.accept()
                try {
                    val dis = DataInputStream(sock.getInputStream())
                    val dos = DataOutputStream(sock.getOutputStream())
                    when (dis.readUTF()) {
                        "ID" -> {
                            dos.writeInt(vdDisplayId)
                            dos.writeUTF(errorMsg)
                            dos.flush()
                        }
                        "FRAME" -> {
                            val bytes = readLatestJpeg() ?: ByteArray(0)
                            dos.writeInt(bytes.size)
                            if (bytes.isNotEmpty()) dos.write(bytes)
                            dos.flush()
                        }
                        "LAUNCH" -> {
                            val pkg = dis.readUTF()
                            val rc = launchAndMoveToVirtualDisplay(pkg)
                            dos.writeInt(rc)
                            dos.flush()
                        }
                        "TAP" -> {
                            val x = dis.readFloat()
                            val y = dis.readFloat()
                            injectTap(x, y)
                            dos.writeInt(0)
                            dos.flush()
                        }
                        "SWIPE" -> {
                            val x1 = dis.readFloat()
                            val y1 = dis.readFloat()
                            val x2 = dis.readFloat()
                            val y2 = dis.readFloat()
                            val dur = dis.readInt()
                            injectSwipe(x1, y1, x2, y2, dur)
                            dos.writeInt(0)
                            dos.flush()
                        }
                        "QUIT" -> {
                            dos.writeUTF("OK")
                            dos.flush()
                            sock.close()
                            break
                        }
                    }
                } catch (_: Throwable) {
                } finally {
                    try { sock.close() } catch (_: Throwable) {}
                }
            }
            server.close()
        } catch (_: Throwable) {
        } finally {
            cleanup()
        }
    }

    @SuppressLint("WrongConstant", "PrivateApi")
    private fun createViaVdm(surface: Surface, width: Int, height: Int, dpi: Int): Int {
        val pkg = "com.android.shell"
        val mac = "02:46:47:4F:41:01"
        val profile = "android.app.role.COMPANION_DEVICE_APP_STREAMING"

        val smClass = Class.forName("android.os.ServiceManager")
        val getService = smClass.getMethod("getService", String::class.java)

        val cdmBinder = getService.invoke(null, "companiondevice") as? IBinder
            ?: throw IllegalStateException("companiondevice null")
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
                arrayOf("cmd", "companiondevice", "associate", "0", pkg, mac, profile, "false")
            } else {
                arrayOf("cmd", "companiondevice", "associate", "0", pkg, mac)
            }
            Runtime.getRuntime().exec(cmd).waitFor()
            val deadline = SystemClock.elapsedRealtime() + 8000
            while (assoc == null && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(120)
                assoc = findAssoc()
            }
        }
        if (assoc == null) throw IllegalStateException("Companion association timed out")
        val assocId = (assoc.javaClass.getMethod("getId").invoke(assoc) as Number).toInt()

        val vdmBinder = getService.invoke(null, Context.VIRTUAL_DEVICE_SERVICE) as? IBinder
            ?: throw IllegalStateException("virtualdevice null")
        val vdmIface = Class.forName("android.companion.virtual.IVirtualDeviceManager")
        val vdmStub = Class.forName("android.companion.virtual.IVirtualDeviceManager\$Stub")
        val vdmSvc = vdmStub.getMethod("asInterface", IBinder::class.java).invoke(null, vdmBinder)

        val vdmClass = Class.forName("android.companion.virtual.VirtualDeviceManager")
        val ctor = vdmClass.getDeclaredConstructor(vdmIface, Context::class.java).apply { isAccessible = true }
        val vdm = ctor.newInstance(vdmSvc, TrueShellContext())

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

        val baseFlags = (1 shl 6) or (1 shl 8) or (1 shl 13)
        val trustedFlags = baseFlags or (1 shl 10) or (1 shl 14) or (1 shl 16)
        val flagTiers = listOf(trustedFlags, baseFlags)

        var lastErr: Throwable? = null
        for (flags in flagTiers) {
            try {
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
            } catch (e: Throwable) {
                lastErr = e
            }
        }
        throw lastErr ?: IllegalStateException("createVirtualDisplay failed")
    }

    private fun readLatestJpeg(): ByteArray? {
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
            } else bmp
            val out = ByteArrayOutputStream(64 * 1024)
            finalBmp.compress(Bitmap.CompressFormat.JPEG, 65, out)
            finalBmp.recycle()
            out.toByteArray()
        } catch (_: Throwable) {
            null
        } finally {
            image.close()
        }
    }

    @SuppressLint("PrivateApi")
    private fun launchAndMoveToVirtualDisplay(packageName: String): Int {
        if (vdDisplayId <= 0) return -1
        return try {
            // 1. Resolve real launcher component
            val p = Runtime.getRuntime().exec(arrayOf("sh", "-c", "cmd package resolve-activity --brief $packageName"))
            val out = p.inputStream.bufferedReader().use { it.readText() }
            p.waitFor()
            val target = out.lines().map { it.trim() }.lastOrNull { it.contains("/") }
                ?: "$packageName/jp.delightworks.Fgo.player.AndroidPlugin"

            // 2. Launch onto virtual display (and allow fallback to primary then move)
            Runtime.getRuntime().exec(arrayOf("sh", "-c", "am start --display $vdDisplayId -n $target")).waitFor()
            SystemClock.sleep(500)

            // 3. Find task id via IActivityTaskManager and force moveRootTaskToDisplay (OAS-Android TaskController)
            val smClass = Class.forName("android.os.ServiceManager")
            val binder = smClass.getMethod("getService", String::class.java).invoke(null, "activity_task") as IBinder
            val atm = Class.forName("android.app.IActivityTaskManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, binder)

            val taskId = findTaskId(atm, packageName)
            if (taskId > 0) {
                try {
                    atm.javaClass.getMethod("moveRootTaskToDisplay", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                        .invoke(atm, taskId, vdDisplayId)
                } catch (_: NoSuchMethodException) {
                    atm.javaClass.getMethod("moveStackToDisplay", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                        .invoke(atm, taskId, vdDisplayId)
                }
                try {
                    atm.javaClass.getMethod("setFocusedTask", Int::class.javaPrimitiveType).invoke(atm, taskId)
                } catch (_: Throwable) {
                }
            }
            0
        } catch (_: Throwable) {
            -1
        }
    }

    private fun findTaskId(atm: Any, packageName: String): Int {
        return try {
            val tasks = try {
                atm.javaClass.getMethod("getTasks", Int::class.javaPrimitiveType).invoke(atm, 50) as? List<*>
            } catch (_: Throwable) {
                atm.javaClass.getMethod(
                    "getTasks",
                    Int::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType
                ).invoke(atm, 50, false, false) as? List<*>
            } ?: return -1

            for (t in tasks) {
                if (t == null) continue
                val top = t.javaClass.getField("topActivity").get(t) as? android.content.ComponentName
                val base = t.javaClass.getField("baseActivity").get(t) as? android.content.ComponentName
                if (top?.packageName == packageName || base?.packageName == packageName) {
                    return t.javaClass.getField("taskId").getInt(t)
                }
            }
            -1
        } catch (_: Throwable) {
            -1
        }
    }

    @SuppressLint("PrivateApi")
    private fun injectMotion(action: Int, downTime: Long, eventTime: Long, x: Float, y: Float) {
        try {
            val ev = android.view.MotionEvent.obtain(
                downTime, eventTime, action, x, y, 0
            )
            ev.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            // Bind MotionEvent strictly to our VirtualDisplay ID (Android 10+ hidden API)
            try {
                ev.javaClass.getMethod("setDisplayId", Int::class.javaPrimitiveType)
                    .invoke(ev, vdDisplayId)
            } catch (_: Throwable) {
            }
            val imClass = try {
                Class.forName("android.hardware.input.InputManagerGlobal")
            } catch (_: Throwable) {
                Class.forName("android.hardware.input.InputManager")
            }
            val im = imClass.getMethod("getInstance").invoke(null)
            im.javaClass.getMethod(
                "injectInputEvent",
                android.view.InputEvent::class.java,
                Int::class.javaPrimitiveType
            ).invoke(im, ev, 0)
            ev.recycle()
        } catch (_: Throwable) {
        }
    }

    private fun injectTap(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        injectMotion(android.view.MotionEvent.ACTION_DOWN, now, now, x, y)
        SystemClock.sleep(45)
        injectMotion(android.view.MotionEvent.ACTION_UP, now, SystemClock.uptimeMillis(), x, y)
    }

    private fun injectSwipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Int) {
        val steps = (durationMs / 16).coerceIn(6, 30)
        val downTime = SystemClock.uptimeMillis()
        injectMotion(android.view.MotionEvent.ACTION_DOWN, downTime, downTime, x1, y1)
        for (i in 1..steps) {
            SystemClock.sleep((durationMs / steps).toLong().coerceAtLeast(8))
            val t = i.toFloat() / steps
            val cx = x1 + (x2 - x1) * t
            val cy = y1 + (y2 - y1) * t
            injectMotion(android.view.MotionEvent.ACTION_MOVE, downTime, SystemClock.uptimeMillis(), cx, cy)
        }
        injectMotion(android.view.MotionEvent.ACTION_UP, downTime, SystemClock.uptimeMillis(), x2, y2)
    }

    @SuppressLint("PrivateApi")
    private fun attachBridgeToApp() {
        try {
            val smClass = Class.forName("android.os.ServiceManager")
            val amBinder = smClass.getMethod("getService", String::class.java).invoke(null, "activity") as IBinder
            val am = Class.forName("android.app.IActivityManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, amBinder)
            val token = android.os.Binder()
            val holder = am.javaClass.getMethod(
                "getContentProviderExternal",
                String::class.java,
                Int::class.javaPrimitiveType,
                IBinder::class.java,
                String::class.java
            ).invoke(am, "com.fgo.auto.bridge", 0, token, "fgo_bridge") ?: return
            val provider = holder.javaClass.getField("provider").get(holder) ?: return
            val extras = android.os.Bundle().apply { putBinder("bridge", vdBridgeStub) }
            val attrSource = TrueShellContext().attributionSource
            try {
                provider.javaClass.getMethod(
                    "call",
                    android.content.AttributionSource::class.java,
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    android.os.Bundle::class.java
                ).invoke(provider, attrSource, "com.fgo.auto.bridge", "attach", null, extras)
            } catch (_: NoSuchMethodException) {
                provider.javaClass.getMethod(
                    "call",
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    String::class.java,
                    android.os.Bundle::class.java
                ).invoke(provider, "com.android.shell", "com.fgo.auto.bridge", "attach", null, extras)
            }
        } catch (_: Throwable) {
        }
    }

    private fun cleanup() {
        try { virtualDisplay?.release() } catch (_: Throwable) {}
        try { virtualDevice?.javaClass?.getMethod("close")?.invoke(virtualDevice) } catch (_: Throwable) {}
        try { imageReader?.close() } catch (_: Throwable) {}
    }
}

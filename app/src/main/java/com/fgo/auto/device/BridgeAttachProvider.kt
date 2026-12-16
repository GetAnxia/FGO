package com.fgo.auto.device

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.fgo.auto.LogBus

/**
 * 1:1 OAS-Android BridgeAttachProvider pattern:
 * Receives the IVdBridge Binder from the UID 2000 ShellVdMain daemon so the App
 * can pass a GPU SurfaceView Surface directly to VirtualDisplay.setSurface() (60 FPS zero-copy).
 */
class BridgeAttachProvider : ContentProvider() {

    companion object {
        @Volatile
        var vdBridge: IVdBridge? = null
            private set
    }

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        if (method == "attach" && extras != null) {
            val binder = extras.getBinder("bridge")
            if (binder != null && binder.pingBinder()) {
                vdBridge = IVdBridge.Stub.asInterface(binder)
                LogBus.i("GPU 零拷贝预览通道 (IVdBridge) 已连接")
            }
        }
        return Bundle()
    }

    override fun query(u: Uri, p: Array<out String>?, s: String?, sa: Array<out String>?, so: String?): Cursor? = null
    override fun getType(u: Uri): String? = null
    override fun insert(u: Uri, v: ContentValues?): Uri? = null
    override fun delete(u: Uri, s: String?, sa: Array<out String>?): Int = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, sa: Array<out String>?): Int = 0
}

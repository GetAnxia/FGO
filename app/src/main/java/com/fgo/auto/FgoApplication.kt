package com.fgo.auto

import android.app.Application
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.opencv.android.OpenCVLoader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class FgoApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        val ok = OpenCVLoader.initLocal()
        LogBus.i("OpenCV 初始化: ${if (ok) "成功" else "失败"}")
    }
}

object LogBus {
    private const val MAX_LINES = 200
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val buffer = ArrayDeque<String>(MAX_LINES + 1)

    private val _logs = MutableStateFlow<List<String>>(emptyList())
    val logs: StateFlow<List<String>> = _logs

    private val _status = MutableStateFlow("就绪")
    val status: StateFlow<String> = _status

    @Synchronized
    fun i(msg: String) {
        val line = "[${fmt.format(Date())}] $msg"
        if (buffer.size >= MAX_LINES) buffer.removeFirst()
        buffer.addLast(line)
        _logs.value = buffer.toList()
    }

    fun setStatus(s: String) {
        _status.value = s
    }

    @Synchronized
    fun clear() {
        buffer.clear()
        _logs.value = emptyList()
    }
}

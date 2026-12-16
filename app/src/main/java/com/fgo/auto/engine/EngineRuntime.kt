package com.fgo.auto.engine

import android.content.Context
import com.fgo.auto.device.ShizukuController
import com.fgo.auto.vision.OcrEngine
import com.fgo.auto.vision.TemplateMatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Shared runtime singleton (Anxia-Android style) so Home, Screen Preview, Settings,
 * and FloatingControlService all share the same VirtualDisplay, ShizukuController, and StateMachine.
 */
object EngineRuntime {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @Volatile var initialized = false
        private set

    lateinit var config: FgoConfig
        private set
    lateinit var device: ShizukuController
        private set
    lateinit var matcher: TemplateMatcher
        private set
    lateinit var ocr: OcrEngine
        private set
    lateinit var maaPipeline: MaaPipelineEngine
        private set
    lateinit var maaRuntime: MaaRuntimeBridge
        private set
    lateinit var stateMachine: StateMachine
        private set

    @Synchronized
    fun ensureInit(context: Context) {
        if (initialized) return
        val appCtx = context.applicationContext
        config = FgoConfig(appCtx).apply { loadProfile() }
        device = ShizukuController(appCtx)
        matcher = TemplateMatcher(appCtx)
        ocr = OcrEngine(appCtx)
        maaPipeline = MaaPipelineEngine(appCtx, device, matcher).apply { loadAllPipelines() }
        maaRuntime = MaaRuntimeBridge(appCtx)
        stateMachine = StateMachine(device, matcher, ocr, config, maaPipeline)
        initialized = true
    }

    fun startWithMode(mode: RunMode) {
        val current = config.loadUserSettings()
        config.saveUserSettings(current.copy(runMode = mode))
        device.useVirtualDisplay = current.useVirtualDisplay
        if (!device.isConnected()) device.bind()
        if (current.useVirtualDisplay && !device.virtualDisplay.isActive) {
            device.launchFgoInVirtualDisplay(current.gamePackage)
        }
        stateMachine.start(scope)
    }

    fun stop() {
        stateMachine.stop()
    }
}

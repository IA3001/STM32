package com.miningtruck.experiment.hmi

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.camera.view.PreviewView
import androidx.lifecycle.LifecycleOwner
import com.miningtruck.experiment.hmi.vision.AndroidAssetLoader
import com.miningtruck.experiment.hmi.vision.CameraFacing
import com.miningtruck.experiment.hmi.vision.CameraFrameSource
import com.miningtruck.experiment.hmi.vision.CameraXFrameBinder
import com.miningtruck.experiment.hmi.vision.FrameOutcome
import com.miningtruck.experiment.hmi.vision.FrameSource
import com.miningtruck.experiment.hmi.vision.LocalAlarmAlert
import com.miningtruck.experiment.hmi.vision.ModelLoadState
import com.miningtruck.experiment.hmi.vision.OnnxYoloSession
import com.miningtruck.experiment.hmi.vision.OverlayBox
import com.miningtruck.experiment.hmi.vision.RawImage
import com.miningtruck.experiment.hmi.vision.SampleFrameSource
import com.miningtruck.experiment.hmi.vision.SamplePlayback
import com.miningtruck.experiment.hmi.vision.SceneMode
import com.miningtruck.experiment.hmi.vision.SourceSelection
import com.miningtruck.experiment.hmi.vision.UnifiedModelProfile
import com.miningtruck.experiment.hmi.vision.UnifiedModelRegistry
import com.miningtruck.experiment.hmi.vision.VirtualDualFrameSource
import com.miningtruck.experiment.hmi.vision.VirtualLane
import com.miningtruck.experiment.hmi.vision.VisionFrame
import com.miningtruck.experiment.hmi.vision.VisionPipeline
import com.miningtruck.experiment.hmi.vision.VisionScenario
import com.miningtruck.experiment.hmi.vision.VisionSourceKind
import com.miningtruck.experiment.hmi.vision.VisionSourceState
import com.miningtruck.experiment.hmi.vision.toBitmap
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 驾驶视觉页的 Android 编排层：管理 2×2 画面源（现实相机 / 孪生双路 / 测试图回放）、单引擎 ONNX 会话、
 * 后台推理循环、声光提示、预览位图与告警横幅状态，并把满足防抖冷却的 HIGH/CRITICAL 事件经
 * [VehicleCloudViewModel.submitDetectionEvent] 上报孪生服务。
 *
 * 画面源选择与识别配置分离：切换模式或摄像头朝向不会重置当前场景、模型开关、车辆和任务上下文；
 * 所选来源无帧时只显示具体来源状态，不静默回退到其他来源。
 */
internal class VisionController(
    application: Context,
    private val cloud: VehicleCloudViewModel,
    private val scope: CoroutineScope,
) {
    private val appContext: Context = application.applicationContext
    private val assetLoader = AndroidAssetLoader(appContext)
    private val alarm = LocalAlarmAlert(appContext)
    private val playback = SamplePlayback()
    private val sampleSource = SampleFrameSource(playback) { sample -> assetLoader.sampleImage(sample.assetPath) }
    private val virtualSource = VirtualDualFrameSource()
    private var cameraSource: CameraFrameSource? = null
    private var cameraPreview: Pair<LifecycleOwner, PreviewView>? = null
    private var running = false
    private var sampleIndex = 0
    private val worker = Executors.newSingleThreadExecutor()
    private val workerDispatcher = worker.asCoroutineDispatcher()
    private var previewKey: String? = null
    private var previewFromTwin = false

    // Model sessions and frame selection are confined to the inference worker.
    private val pipeline = VisionPipeline(
        sessionFactory = { asset -> OnnxYoloSession.fromModelBytes(assetLoader.modelBytes(asset)) },
        clock = System::currentTimeMillis,
    )
    private var workerScenario: VisionScenario? = null
    private var workerConfiguration: Int? = null
    private val renderedScenarios = mutableSetOf<VisionScenario>()
    private var loopJob: Job? = null
    private var cameraBinder: CameraXFrameBinder? = null

    var state by mutableStateOf(VisionSourceState())
        private set
    val scenario: VisionScenario get() = state.scenario
    val enabledScenarios: Set<VisionScenario> get() = state.enabledScenarios
    val sourceKind: String get() = state.sourceKind.wire
    val selection: SourceSelection get() = state.selection
    val usingSample: Boolean get() = state.usingSample
    val currentSourceLabel: String get() = state.currentSourceLabel

    var cameraPermissionGranted by mutableStateOf(false)
        private set
    var review by mutableStateOf<String?>(null)
        private set

    var loading by mutableStateOf(false)
        private set
    var modelLoadState by mutableStateOf(ModelLoadState.IDLE)
        private set
    var modelError by mutableStateOf<String?>(null)
        private set
    val modelProfile: UnifiedModelProfile get() = selectedModelProfile
    var selectedModelProfile by mutableStateOf(UnifiedModelRegistry.production)
        private set
    var sourceStatus by mutableStateOf<String?>(null)
        private set
    var statusText by mutableStateOf<String?>(null)
        private set
    var overlays by mutableStateOf<List<OverlayBox>>(emptyList())
        private set
    var preview by mutableStateOf<Bitmap?>(null)
        private set
    var severity by mutableStateOf<String?>(null)
        private set
    var banner by mutableStateOf<String?>(null)
        private set
    var frameWidth by mutableStateOf(0)
        private set
    var frameHeight by mutableStateOf(0)
        private set
    var fps by mutableStateOf(0f)
        private set
    /** 当前样本帧号（仅样本回放），供界面「下一张样本」后显示。 */
    var frameId by mutableStateOf<String?>(null)
        private set

    fun toggleCapability(capability: VisionScenario) {
        state = state.toggleCapability(capability)
        cloud.selectScenario(scenario.name)
        restartLoop()
    }

    fun toggleModelProfile() {
        selectedModelProfile = if (selectedModelProfile.id == UnifiedModelRegistry.production.id) {
            UnifiedModelRegistry.teamTwo
        } else {
            UnifiedModelRegistry.production
        }
        restartLoop()
    }

    /** 兼容旧入口：改为只启用指定能力。 */
    fun selectScenario(next: VisionScenario) {
        if (state.enabledScenarios == setOf(next)) return
        state = state.selectScenario(next)
        sampleIndex = 0
        cloud.selectScenario(next.name)
        restartLoop()
    }

    fun selectMode(mode: SceneMode) {
        if (!usingSample && selection.mode == mode) return
        state = state.selectMode(mode)
        onSourceChanged()
    }

    fun selectFacing(facing: CameraFacing) {
        if (!usingSample && selection.facing == facing) return
        state = state.selectFacing(facing)
        onSourceChanged()
    }

    fun selectCell(mode: SceneMode, facing: CameraFacing) {
        if (!usingSample && selection == SourceSelection(mode, facing)) return
        state = state.selectCell(mode, facing)
        onSourceChanged()
    }

    fun selectSample() {
        if (usingSample) return
        state = state.selectSample()
        sampleIndex = 0
        onSourceChanged()
    }

    fun updateCameraPermission(granted: Boolean) {
        if (cameraPermissionGranted == granted) {
            if (granted && sourceKind == FRAME_SOURCE_CAMERA) startCameraStream()
            return
        }
        cameraPermissionGranted = granted
        if (sourceKind == FRAME_SOURCE_CAMERA) {
            if (granted) startCameraStream()
            restartLoop()
        }
    }

    /** 供孪生演示链路（#12）或测试注入当前车道帧；帧自动标记 `frame_source=twin`。 */
    fun submitTwinFrame(lane: VirtualLane, image: RawImage, frameId: String? = null) {
        virtualSource.submitFrame(lane, VisionFrame(image, VisionSourceKind.TWIN.wire, frameId))
    }

    fun nextSample() {
        if (!usingSample) return
        sampleIndex++
        restartLoop()
    }

    fun attachCamera(owner: LifecycleOwner, previewView: PreviewView) {
        stopCameraStream()
        cameraPreview = owner to previewView
        startCameraStream()
        restartLoop()
    }

    fun detachCamera(previewView: PreviewView) {
        if (cameraPreview?.second !== previewView) return
        cameraPreview = null
        stopCameraStream()
        if (sourceKind == FRAME_SOURCE_CAMERA) restartLoop()
    }

    private fun onSourceChanged() {
        stopCameraStream()
        startCameraStream()
        restartLoop()
    }

    private fun startCameraStream() {
        val (owner, view) = cameraPreview ?: return
        if (!running || sourceKind != FRAME_SOURCE_CAMERA || cameraBinder != null) return
        if (!cameraPermissionGranted) return
        val facing = selection.facing
        val source = CameraFrameSource(facing.wire)
        cameraSource = source
        cameraBinder = CameraXFrameBinder(appContext, owner, view, source, facing) { message ->
            if (cameraSource === source) {
                stopCameraStream()
                restartLoop()
                sourceStatus = "$currentSourceLabel：$message"
            }
        }.also { it.start() }
    }

    private fun stopCameraStream() {
        cameraSource?.close()
        cameraSource = null
        cameraBinder?.stop()
        cameraBinder = null
    }

    fun start() {
        if (running) return
        running = true
        cloud.selectScenario(scenario.name)
        startCameraStream()
        restartLoop()
    }

    fun stopLoop() {
        running = false
        stopCameraStream()
        restartLoop()
    }

    private fun clearFrame() {
        overlays = emptyList()
        severity = null
        banner = null
        alarm.stopVoice()
        review = null
        previewKey = null
        previewFromTwin = false
        preview = null
        frameId = null
        frameWidth = 0
        frameHeight = 0
        fps = 0f
        cloud.showVisionAlert(null)
    }

    private fun waitingStatus(): String? = when (state.sourceKind) {
        VisionSourceKind.SAMPLE -> null
        VisionSourceKind.CAMERA -> state.sourceProblem(cameraPermissionGranted)
        VisionSourceKind.TWIN -> state.sourceProblem(true)
    }

    private fun sourceFor(kind: VisionSourceKind): FrameSource? = when (kind) {
        VisionSourceKind.CAMERA -> if (cameraPermissionGranted) cameraSource else null
        VisionSourceKind.TWIN -> virtualSource
        VisionSourceKind.SAMPLE -> sampleSource
    }

    private fun isSourceStreaming(source: FrameSource, lane: VirtualLane, epoch: Long): Boolean = when (source) {
        is CameraFrameSource -> source.isStreaming(epoch)
        is VirtualDualFrameSource -> source.isStreaming(lane, epoch)
        else -> true
    }

    private fun restartLoop() {
        loopJob?.cancel()
        loopJob = null
        cloud.selectFrameSource(null)
        cloud.clearVisionReportStatus()
        clearFrame()
        statusText = null
        modelError = null
        loading = false
        if (!running) {
            sourceStatus = null
            return
        }
        val kind = state.sourceKind
        val lane = state.selection.virtualLane
        if (kind == VisionSourceKind.SAMPLE) {
            cloud.selectVisionSource(null, null)
        } else {
            cloud.selectVisionSource(state.selection.mode.wire, state.selection.facing.wire)
        }
        if (kind == VisionSourceKind.TWIN) {
            virtualSource.selectLane(lane)
            virtualSource.reset()
        }
        sourceStatus = waitingStatus()
        val activeScenario = scenario
        val activeCapabilities = enabledScenarios
        loading = kind == VisionSourceKind.SAMPLE && activeScenario !in renderedScenarios
        modelLoadState = if (activeCapabilities.isEmpty()) ModelLoadState.READY else ModelLoadState.LOADING
        val activeSampleIndex = sampleIndex
        loopJob = scope.launch {
            var selectedSource: FrameSource? = null
            try {
                withContext(workerDispatcher) {
                    if (workerScenario != activeScenario) {
                        pipeline.selectScenario(activeScenario)
                        workerScenario = activeScenario
                    }
                    pipeline.selectScenarios(activeCapabilities)
                    pipeline.selectModelProfile(selectedModelProfile)
                    pipeline.selectSource(null)
                    pipeline.resetConfirmation()
                    if (kind == VisionSourceKind.SAMPLE) sampleSource.selectIndex(activeSampleIndex)
                    if (activeCapabilities.isNotEmpty()) {
                        pipeline.preloadModels()
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                loading = false
                modelLoadState = ModelLoadState.ERROR
                modelError = when (error) {
                    is com.miningtruck.experiment.hmi.vision.ModelLoadException -> error.message
                    else -> "${modelProfile.displayName} 加载失败：${error.message ?: error.javaClass.simpleName}"
                }
                statusText = modelError
                return@launch
            }
            loading = false
            modelLoadState = if (activeCapabilities.isEmpty()) ModelLoadState.READY else ModelLoadState.READY
            var windowStart = System.currentTimeMillis()
            var framesInWindow = 0
            var reportedEpoch: Long? = null
            var reportedSource: String? = null
            while (true) {
                val source = sourceFor(kind)
                if (source !== selectedSource) {
                    withContext(workerDispatcher) {
                        pipeline.selectSource(source)
                    }
                    selectedSource = source
                }
                if (source == null) {
                    sourceStatus = waitingStatus()
                    delay(if (kind == VisionSourceKind.SAMPLE) SAMPLE_INTERVAL_MS else CAMERA_POLL_MS)
                    continue
                }
                val requestGeneration = cloud.configurationGeneration
                val truckId = cloud.truckId
                val outcome = try {
                    withContext(workerDispatcher) {
                        if (workerConfiguration != requestGeneration) {
                            workerConfiguration = requestGeneration
                            pipeline.resetConfirmation()
                        }
                        pipeline.processNext(truckId)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Log.w(TAG, "视觉处理失败", error)
                    loading = false
                    modelLoadState = ModelLoadState.ERROR
                    modelError = when (error) {
                        is com.miningtruck.experiment.hmi.vision.ModelLoadException -> error.message
                        else -> "${modelProfile.displayName} 推理失败：${error.message ?: error.javaClass.simpleName}"
                    }
                    statusText = modelError
                    null
                }
                if (outcome != null && isSourceStreaming(source, lane, outcome.streamEpoch)) {
                    if (reportedEpoch != outcome.streamEpoch || reportedSource != outcome.frameSource) {
                        if (reportedEpoch != null) cloud.clearVisionReportStatus()
                        reportedEpoch = outcome.streamEpoch
                        reportedSource = outcome.frameSource
                        val epoch = outcome.streamEpoch
                        val freshness: (() -> Boolean)? = when (source) {
                            is CameraFrameSource, is VirtualDualFrameSource -> {
                                { isSourceStreaming(source, lane, epoch) }
                            }
                            else -> null
                        }
                        cloud.selectFrameSource(outcome.frameSource, freshness)
                    }
                    sourceStatus = null
                    statusText = null
                    modelLoadState = if (activeCapabilities.isEmpty()) ModelLoadState.READY else ModelLoadState.READY
                    modelError = null
                    loading = false
                    renderedScenarios += activeScenario
                    framesInWindow++
                    val now = System.currentTimeMillis()
                    if (now - windowStart >= 1_000L) {
                        fps = framesInWindow * 1000f / (now - windowStart)
                        framesInWindow = 0
                        windowStart = now
                    }
                    applyOutcome(outcome, requestGeneration)
                } else if (reportedEpoch != null && !isSourceStreaming(source, lane, reportedEpoch)) {
                    reportedEpoch = null
                    reportedSource = null
                    cloud.selectFrameSource(null)
                    cloud.clearVisionReportStatus()
                    clearFrame()
                    sourceStatus = state.disconnectedMessage
                }
                delay(if (kind == VisionSourceKind.SAMPLE) SAMPLE_INTERVAL_MS else CAMERA_POLL_MS)
            }
        }
    }

    private fun applyOutcome(outcome: FrameOutcome, requestGeneration: Int) {
        overlays = outcome.overlays
        frameId = outcome.frameId
        frameWidth = outcome.image.width
        frameHeight = outcome.image.height
        val key = outcome.frameKey
        when {
            key != null && key.startsWith("samples/") -> {
                if (previewKey != key) {
                    previewFromTwin = false
                    preview = decodeAssetBitmap(key)
                    previewKey = key
                }
            }
            outcome.frameSource == VisionSourceKind.TWIN.wire -> {
                val next = outcome.image.toBitmap()
                val previous = preview
                preview = next
                previewKey = key
                if (previewFromTwin && previous != null && previous !== next) {
                    // 孪生帧每帧刷新，回收上一张显示位图，避免长时间演示累积内存。
                    runCatching { previous.recycle() }
                }
                previewFromTwin = true
            }
            else -> {
                if (previewFromTwin) {
                    runCatching { preview?.recycle() }
                    preview = null
                }
                previewKey = null
                previewFromTwin = false
            }
        }
        review = outcome.review
        if (outcome.emittedEvent == null) alarm.speak(outcome.ttcVoice)
        val finding = outcome.finding
        if (finding != null) {
            severity = finding.severity
            val text = outcome.bannerText
            banner = text
            cloud.showVisionAlert(text)
        } else {
            severity = null
            banner = null
            cloud.showVisionAlert(null)
        }
        val events = if (outcome.emittedEvents.isNotEmpty()) outcome.emittedEvents else {
            listOfNotNull(outcome.emittedEvent)
        }
        events.forEach { event ->
            alarm.alert(outcome.alarmLevel)
            alarm.speak(when (event.label) {
                "head" -> "f_helmet_no"
                "Closed Eye" -> "f_eye_l1"
                "Phone" -> "f_phone"
                "Seatbelt" -> "f_belt"
                "Cigarette" -> "f_smoke"
                "pedestrian" -> "f_adas_ped"
                "animal" -> "f_adas_animal"
                "pothole" -> "f_adas_pothole"
                else -> outcome.ttcVoice ?: "f_adas_road"
            })
            cloud.submitDetectionEvent(event, requestGeneration)
        }
    }

    private fun decodeAssetBitmap(assetPath: String): Bitmap? = runCatching {
        appContext.assets.open(assetPath).use { BitmapFactory.decodeStream(it) }
    }.getOrNull()

    fun release() {
        stopLoop()
        cameraPreview = null
        worker.execute { pipeline.close() }
        workerDispatcher.close()
        alarm.close()
    }

    companion object {
        const val FRAME_SOURCE_SAMPLE = "sample"
        const val FRAME_SOURCE_CAMERA = "camera"
        const val FRAME_SOURCE_TWIN = "twin"
        private const val SAMPLE_INTERVAL_MS = 700L
        private const val CAMERA_POLL_MS = 120L
        private const val TAG = "VisionController"
    }
}

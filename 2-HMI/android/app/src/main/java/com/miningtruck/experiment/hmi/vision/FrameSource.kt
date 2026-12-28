package com.miningtruck.experiment.hmi.vision

/** 一帧画面：原始图像、来源类型（`camera` / `sample` / `twin`）与帧号。 */
internal data class VisionFrame(
    val image: RawImage,
    val frameSource: String,
    val frameId: String?,
    /** 帧的来源键（样本为 asset 路径，相机为 `camera`，孪生为 `twin/<lane>`），供界面查找预览位图。 */
    val sourceKey: String? = null,
    val streamEpoch: Long = 0,
    /** 心跳与事件上报的 `scene_mode`；测试图回放为 null。 */
    val sceneMode: String? = null,
    /** 心跳与事件上报的 `camera_facing`；测试图回放为 null。 */
    val cameraFacing: String? = null,
)

/** 画面来源抽象：实时摄像头、测试样本回放、双路虚拟帧都实现同一取帧接口。 */
internal interface FrameSource {
    /** 选定当前场景（切换场景后重置回放位置）。 */
    fun selectScenario(scenario: VisionScenario)

    /** 取下一帧；暂无帧时返回 null。 */
    fun pollFrame(): VisionFrame?
}

/** 一条内置测试样本：Asset 相对 `samples/` 的路径与所属场景。 */
internal data class SampleAsset(val scenario: VisionScenario, val fileName: String) {
    val assetPath: String get() = "samples/$fileName"
}

/**
 * 内置测试样本回放选帧器（纯 JVM）：按场景轮播样本，切换场景时回到第一张。
 * 帧号格式 `sample-<scenario>-<sampleIndex+1>-<frameSequence>`，用于算子幂等键与排查。
 */
internal class SamplePlayback(private val samplesByScenario: Map<VisionScenario, List<String>> = DEFAULT_SAMPLES) {
    var currentScenario: VisionScenario? = null
        private set
    private var index = 0
    private var sequence = 0

    fun selectScenario(scenario: VisionScenario) {
        currentScenario = scenario
        index = 0
    }

    fun current(): SampleAsset? {
        val scenario = currentScenario ?: return null
        val list = samplesByScenario[scenario].orEmpty()
        if (list.isEmpty()) return null
        return SampleAsset(scenario, list[index % list.size])
    }

    /** 切到下一张样本（换场景后仍停留在原序号之外时回到 0）。 */
    fun selectIndex(next: Int) {
        index = next
    }

    fun advance() {
        val scenario = currentScenario ?: return
        val size = samplesByScenario[scenario].orEmpty().size
        if (size > 0) index = (index + 1) % size
    }

    /** 取当前样本并分配递增帧序号；无样本返回 null。 */
    fun nextFrame(): Pair<SampleAsset, String>? {
        val sample = current() ?: return null
        val frameId = "sample-${sample.scenario.name.lowercase()}-${index + 1}-$sequence"
        sequence++
        return sample to frameId
    }

    companion object {
        val DEFAULT_SAMPLES: Map<VisionScenario, List<String>> = mapOf(
            VisionScenario.HELMET to listOf(
                "synthetic_helmet_bare_head.jpg",
                "synthetic_helmet_worn.jpg",
                "07-helmet.png", "10-worker.png", "09-empty.png", "08-head.png", "11-worker.png",
            ),
            VisionScenario.ADAS to listOf(
                "synthetic_adas_pedestrian.jpg",
                "01-pedestrian.png", "02-bicycle.png", "12-motorcycle-far.png", "03-motorcycle.png",
                "04-vehicle.png", "05-roadblock.png", "06-pothole.png", "09-empty.png", "13-animal.png",
            ),
            VisionScenario.DMS to listOf(
                "synthetic_dms_closed_eye.jpg",
                "synthetic_dms_cigarette.jpg",
                "synthetic_dms_phone.jpg",
            ),
        )
    }
}

/**
 * 内置样本回放帧源。
 * @param loader 把样本解码为 [RawImage]，无 Android 依赖，便于 JVM 测试注入。
 */
internal class SampleFrameSource(
    private val playback: SamplePlayback = SamplePlayback(),
    private val loader: (SampleAsset) -> RawImage?,
) : FrameSource {
    override fun selectScenario(scenario: VisionScenario) {
        playback.selectScenario(scenario)
    }

    /** 手动切到下一张样本（界面「下一张」按钮）。 */
    fun nextSample() {
        playback.advance()
    }

    fun selectIndex(index: Int) = playback.selectIndex(index)

    override fun pollFrame(): VisionFrame? {
        val (sample, frameId) = playback.nextFrame() ?: return null
        val image = loader(sample) ?: return null
        return VisionFrame(
            image = image,
            frameSource = "sample",
            frameId = frameId,
            sourceKey = sample.assetPath,
        )
    }
}

/** CameraX 实时取流帧源：ImageAnalysis 回调把帧送入，分析线程按最新帧取用。 */
internal class CameraFrameSource(
    private val cameraFacing: String? = null,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 },
) : FrameSource {
    private var latest: VisionFrame? = null
    private var lastFrameAt: Long? = null
    private var sequence = 0L
    private var epoch = 0L
    private var closed = false

    override fun selectScenario(scenario: VisionScenario) = Unit

    @Synchronized
    fun isStreaming(streamEpoch: Long? = null): Boolean =
        !closed && (streamEpoch == null || streamEpoch == epoch) &&
            lastFrameAt?.let { elapsedMs() - it < FRAME_TIMEOUT_MS } == true

    /** Atomically replace the pending frame. A stream that resumes past the timeout gets a new epoch. */
    @Synchronized
    fun submit(image: RawImage, timestampMs: Long? = null) {
        if (closed) return
        if (!isStreaming()) epoch++
        lastFrameAt = elapsedMs()
        sequence++
        val suffix = timestampMs?.let { "-$it" } ?: "-$sequence"
        latest = VisionFrame(
            image = image,
            frameSource = "camera",
            frameId = "camera-$suffix",
            sourceKey = "camera",
            streamEpoch = epoch,
            sceneMode = "reality",
            cameraFacing = cameraFacing,
        )
    }

    @Synchronized
    fun discardPending() {
        latest = null
    }

    @Synchronized
    fun close() {
        closed = true
        latest = null
    }

    @Synchronized
    override fun pollFrame(): VisionFrame? {
        val frame = latest?.takeIf { isStreaming(it.streamEpoch) }
        latest = null
        return frame
    }

    companion object {
        private const val FRAME_TIMEOUT_MS = 1_000L
    }
}

internal enum class VirtualLane(val label: String) {
    ROAD("前方道路"),
    CAB("驾驶舱"),
}

/** 孪生双路画面与摄像头朝向的固定映射：前摄用驾驶舱 CAB，后摄用前方道路 ROAD。 */
internal val VirtualLane.cameraFacing: CameraFacing
    get() = when (this) {
        VirtualLane.CAB -> CameraFacing.FRONT
        VirtualLane.ROAD -> CameraFacing.REAR
    }

/**
 * 双路虚拟帧扩展接口（大屏仿真前视 + 驾驶舱）：
 * 推入车道标记的帧，只消费当前选择的车道，不跨车道回退；超过超时未收到帧视为断开。
 */
internal class VirtualDualFrameSource(
    private val frameTimeoutMs: Long = 2_000L,
    private val elapsedMs: () -> Long = { System.nanoTime() / 1_000_000 },
) : FrameSource {
    private var currentLane: VirtualLane = VirtualLane.ROAD
    private val queues = mutableMapOf<VirtualLane, ArrayDeque<VisionFrame>>()
    private val epochs = mutableMapOf<VirtualLane, Long>()
    private val lastFrameAt = mutableMapOf<VirtualLane, Long>()

    override fun selectScenario(scenario: VisionScenario) = Unit

    /** 切换车道时清空旧队列与流状态，避免消费上一次选择的残留帧。 */
    @Synchronized
    fun selectLane(lane: VirtualLane) {
        if (currentLane == lane) return
        currentLane = lane
        reset()
    }

    @Synchronized
    fun submitFrame(lane: VirtualLane, frame: VisionFrame) {
        val now = elapsedMs()
        val previous = lastFrameAt[lane]
        val epoch = when {
            previous == null -> (epochs[lane] ?: 0L) + 1L
            now - previous >= frameTimeoutMs -> {
                queues[lane]?.clear()
                (epochs[lane] ?: 0L) + 1L
            }
            else -> epochs[lane] ?: 1L
        }
        epochs[lane] = epoch
        lastFrameAt[lane] = now
        val queue = queues.getOrPut(lane) { ArrayDeque() }
        if (queue.size >= MAX_BUFFERED_FRAMES) queue.removeFirst()
        queue.addLast(
            frame.copy(
                frameSource = "twin",
                sourceKey = "twin/${lane.name.lowercase()}",
                streamEpoch = epoch,
                sceneMode = "twin",
                cameraFacing = lane.cameraFacing.wire,
            ),
        )
    }

    @Synchronized
    fun isStreaming(lane: VirtualLane = currentLane, streamEpoch: Long? = null): Boolean {
        val last = lastFrameAt[lane] ?: return false
        if (elapsedMs() - last >= frameTimeoutMs) return false
        return streamEpoch == null || epochs[lane] == streamEpoch
    }

    @Synchronized
    fun reset() {
        queues.clear()
        epochs.clear()
        lastFrameAt.clear()
    }

    @Synchronized
    override fun pollFrame(): VisionFrame? {
        val queue = queues[currentLane] ?: return null
        val frame = queue.removeFirstOrNull() ?: return null
        return frame.takeIf { isStreaming(currentLane, it.streamEpoch) }
    }

    private companion object {
        const val MAX_BUFFERED_FRAMES = 8
    }
}

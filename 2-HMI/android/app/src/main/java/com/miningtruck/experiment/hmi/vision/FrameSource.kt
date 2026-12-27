package com.miningtruck.experiment.hmi.vision

/** 一帧画面：原始图像、来源类型（`camera` / `sample`）与帧号。 */
internal data class VisionFrame(
    val image: RawImage,
    val frameSource: String,
    val frameId: String?,
    /** 帧的来源键（样本为 asset 路径，相机为 `camera`），供界面查找预览位图。 */
    val sourceKey: String? = null,
    val streamEpoch: Long = 0,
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
        latest = VisionFrame(image, "camera", "camera-$suffix", "camera", epoch)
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

internal enum class VirtualLane { ROAD, CAB }

/**
 * 双路虚拟帧扩展接口（大屏仿真前视 + 驾驶舱）：
 * 推入车道标记的帧，当前会话优先消费 `ROAD` 帧。
 */
internal class VirtualDualFrameSource : FrameSource {
    private var currentLane: VirtualLane = VirtualLane.ROAD
    private val queues = mutableMapOf<VirtualLane, ArrayDeque<VisionFrame>>()

    override fun selectScenario(scenario: VisionScenario) = Unit

    fun selectLane(lane: VirtualLane) {
        currentLane = lane
    }

    fun submitFrame(lane: VirtualLane, frame: VisionFrame) {
        queues.getOrPut(lane) { ArrayDeque() }.addLast(frame)
    }

    override fun pollFrame(): VisionFrame? {
        val preferred = queues[currentLane]?.removeFirstOrNull()
        if (preferred != null) return preferred
        val other = VirtualLane.entries.first { it != currentLane }
        return queues[other]?.removeFirstOrNull()
    }
}

package com.miningtruck.experiment.hmi.vision

import com.miningtruck.experiment.hmi.DebounceInfo
import com.miningtruck.experiment.hmi.DetectionEvent
import com.miningtruck.experiment.hmi.VehicleConfig
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

internal data class OverlayBox(
    val label: String,
    val confidence: Float,
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val highlighted: Boolean,
)

internal data class FrameOutcome(
    val scenario: VisionScenario,
    val frameSource: String,
    val frameId: String?,
    val frameKey: String?,
    val sceneMode: String?,
    val cameraFacing: String?,
    val streamEpoch: Long,
    val image: RawImage,
    val detections: List<Detection>,
    val overlays: List<OverlayBox>,
    val finding: RiskFinding?,
    val severity: String?,
    val bannerText: String?,
    val emittedEvent: DetectionEvent?,
    val alarmLevel: Int,
    val suppressedCount: Int,
    val review: String?,
    val ttcVoice: String?,
    val emittedEvents: List<DetectionEvent> = emptyList(),
)

private data class ScenarioFrameResult(
    val scenario: VisionScenario,
    val detections: List<Detection>,
    val finding: RiskFinding?,
    val review: String?,
    val ttcVoice: String?,
)

/** 模型会话初始化失败时保留具体资产，供车机界面显示可操作的错误原因。 */
internal class ModelLoadException(
    val asset: String,
    cause: Throwable,
) : IllegalStateException("初始化 ONNX 会话失败 [$asset]：${cause.message ?: cause.javaClass.simpleName}", cause)

/** 多能力视觉流水线：每个启用能力独立使用统一 baseline 模型、场景规则与防抖状态。 */
internal class VisionPipeline(
    private val sessionFactory: (modelAsset: String) -> YoloSession,
    private val clock: () -> Long,
) : AutoCloseable {
    private val sessions = mutableMapOf<String, YoloSession>()
    private val engines = mutableMapOf<String, YoloOnnxEngine>()
    private var scenario: VisionScenario? = null
    private var enabledScenarios: Set<VisionScenario> = emptySet()
    private var modelProfile: UnifiedModelProfile = UnifiedModelRegistry.production
    private var source: FrameSource? = null
    private val debouncers = mutableMapOf<VisionScenario, VisionDebouncer>()
    private val lastLabels = mutableMapOf<VisionScenario, String?>()
    private val roads = mutableMapOf<VisionScenario, ExteriorAlerts>()
    private val ttcs = mutableMapOf<VisionScenario, ExteriorTtc>()
    private val hatFrames = mutableMapOf<VisionScenario, Int>()
    private val hatEvidence = mutableMapOf<VisionScenario, String>()
    private var lastStream: Triple<String, String?, Long>? = null
    fun selectScenarios(next: Set<VisionScenario>) {
        enabledScenarios = next.toSet()
        scenario = enabledScenarios.firstOrNull()
        resetConfirmation()
    }

    fun selectModelProfile(next: UnifiedModelProfile) {
        if (modelProfile.id == next.id) return
        modelProfile = next
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
        engines.clear()
        resetConfirmation()
    }

    fun selectScenario(next: VisionScenario) {
        selectScenarios(setOf(next))
        source?.selectScenario(next)
    }

    private fun session(name: String): YoloSession = sessions.getOrPut(name) {
        runCatching { sessionFactory(name) }
            .getOrElse { error -> throw ModelLoadException(name, error) }
    }

    /**
     * 在进入帧循环前创建当前能力和模型组需要的所有 ONNX 会话。
     * 这样来源暂时没有首帧时，界面仍能区分“模型已就绪”和“相机/孪生画面等待中”。
     */
    fun preloadModels(): List<String> {
        val assets = enabledScenarios
            .sortedBy { it.ordinal }
            .flatMap { modelProfile.modelsFor(it).map(ModelSpec::asset) }
            .distinct()
        assets.forEach { session(it) }
        return assets
    }

    fun resetConfirmation() {
        debouncers.clear()
        lastLabels.clear()
        roads.clear()
        ttcs.clear()
        hatFrames.clear()
        hatEvidence.clear()
        lastStream = null
    }

    fun selectSource(next: FrameSource?) {
        if (source === next) return
        resetConfirmation()
        source = next
        scenario?.let { next?.selectScenario(it) }
    }

    fun processNext(truckId: String = VehicleConfig.DEFAULT_TRUCK_ID): FrameOutcome? {
        val frame = source?.pollFrame() ?: return null
        val stream = Triple(frame.frameSource, frame.cameraFacing, frame.streamEpoch)
        if (lastStream != stream) {
            resetConfirmation()
            lastStream = stream
        }
        val active = enabledScenarios.sortedBy { it.ordinal }
        if (active.isEmpty()) return emptyOutcome(frame)

        val now = clock()
        val results = active.map { evaluateScenario(it, frame, now) }
        val events = mutableListOf<DetectionEvent>()
        var suppressedCount = 0
        for (result in results) {
            val debouncer = debouncers.getOrPut(result.scenario) {
                VisionDebouncer(result.scenario.confirmFrames, result.scenario.cooldownMs)
            }
            val label = result.finding?.detection?.label
            if (lastLabels[result.scenario] != label) debouncer.interruptStreak()
            lastLabels[result.scenario] = label
            val emission = debouncer.onFrame(result.finding != null, now)
            suppressedCount = maxOf(suppressedCount, debouncer.suppressedCount)
            if (emission != null) {
                suppressedCount = maxOf(suppressedCount, emission.suppressedCount)
            }
            if (emission != null && result.finding != null) {
                events += buildEvent(truckId, result.scenario, result.finding, frame, emission)
            }
        }

        val finding = results.mapNotNull { it.finding }.maxWithOrNull(
            compareBy<RiskFinding> { if (it.severity == VisionScenario.SEVERITY_CRITICAL) 2 else 1 }
                .thenBy { it.confidence ?: 0f },
        )
        val highlighted = finding?.detection
        val overlays = results.flatMap { it.detections }.map { detection ->
            OverlayBox(
                label = detection.label,
                confidence = detection.confidence,
                x1 = detection.x1,
                y1 = detection.y1,
                x2 = detection.x2,
                y2 = detection.y2,
                highlighted = highlighted != null && highlighted.classId == detection.classId &&
                    highlighted.label == detection.label && highlighted.x1 == detection.x1 &&
                    highlighted.y1 == detection.y1 && highlighted.x2 == detection.x2 && highlighted.y2 == detection.y2,
            )
        }
        val primary = finding?.scenario ?: active.first()
        val review = results.mapNotNull { it.review }.takeIf { it.isNotEmpty() }?.joinToString(" · ")
        val ttcVoice = results.firstNotNullOfOrNull { it.ttcVoice }
        val severity = finding?.severity
        return FrameOutcome(
            scenario = primary,
            frameSource = frame.frameSource,
            frameId = frame.frameId,
            frameKey = frame.sourceKey,
            sceneMode = frame.sceneMode,
            cameraFacing = frame.cameraFacing,
            streamEpoch = frame.streamEpoch,
            image = frame.image,
            detections = results.flatMap { it.detections },
            overlays = overlays,
            finding = finding,
            severity = severity,
            bannerText = finding?.let { bannerFor(primary, it) },
            emittedEvent = events.firstOrNull(),
            alarmLevel = when (severity) {
                VisionScenario.SEVERITY_CRITICAL -> 2
                VisionScenario.SEVERITY_HIGH -> 1
                else -> 0
            },
            suppressedCount = suppressedCount,
            review = review,
            ttcVoice = ttcVoice,
            emittedEvents = events,
        )
    }

    private fun emptyOutcome(frame: VisionFrame): FrameOutcome = FrameOutcome(
        scenario = scenario ?: VisionScenario.ADAS,
        frameSource = frame.frameSource,
        frameId = frame.frameId,
        frameKey = frame.sourceKey,
        sceneMode = frame.sceneMode,
        cameraFacing = frame.cameraFacing,
        streamEpoch = frame.streamEpoch,
        image = frame.image,
        detections = emptyList(),
        overlays = emptyList(),
        finding = null,
        severity = null,
        bannerText = null,
        emittedEvent = null,
        alarmLevel = 0,
        suppressedCount = 0,
        review = null,
        ttcVoice = null,
        emittedEvents = emptyList(),
    )

    private fun evaluateScenario(current: VisionScenario, frame: VisionFrame, now: Long): ScenarioFrameResult {
        val modelDetections = modelProfile.modelsFor(current).flatMap { spec ->
            val engine = engines.getOrPut(spec.asset) {
                YoloOnnxEngine(spec.labels, 320, current.confThreshold, current.iouThreshold)
            }
            engine.detect(frame.image, session(spec.asset))
        }
        val detections = YoloOnnxEngine.nms(
            modelDetections.map { detection ->
                val semanticId = current.labels.indexOf(detection.label)
                detection.copy(classId = if (semanticId >= 0) semanticId else 1_000_000 + detection.label.hashCode())
            },
            current.iouThreshold,
        )
        val width = frame.image.width
        val height = frame.image.height
        var review: String? = null
        var ttcVoice: String? = null
        var visible = detections
        val finding = when (current) {
            VisionScenario.HELMET -> {
                val frames = hatFrames.getOrDefault(current, 0)
                val evidence = hatEvidence.getOrDefault(current, "")
                val fixed = frame.frameSource == "sample" && frame.sourceKey == "samples/07-helmet.png"
                val verdict = ExteriorHelmet.decide(fixed, width, height, detections.map { it.box() })
                hatFrames[current] = if (evidence == verdict) frames + 1 else 1
                hatEvidence[current] = verdict
                review = when {
                    hatFrames.getValue(current) < current.confirmFrames -> "安检 · 等待连续帧"
                    verdict == ExteriorHelmet.WORN -> "已佩戴 · 待复核"
                    verdict == ExteriorHelmet.SUSPECTED_NO_HELMET -> "疑似未佩戴 · 请复核"
                    else -> "无法判断 · 请单人完整入镜"
                }
                current.evaluate(detections, width, height).firstOrNull()
                    ?.takeIf { verdict == ExteriorHelmet.SUSPECTED_NO_HELMET }
            }
            VisionScenario.ADAS -> {
                val boxes = detections.map { it.box() }
                val ttc = ttcs.getOrPut(current) { ExteriorTtc() }
                val previous = ttc.level()
                val level = ttc.update(now, width, height, boxes)
                if (level > previous) ttcVoice = "f_ttc_l$level"
                val hints = mutableListOf<String>()
                if (level > 0 && ttc.seconds().isFinite()) {
                    hints += String.format(Locale.US, "前车 TTC %.1f s · L%d", ttc.seconds(), level)
                }
                review = hints.takeIf { it.isNotEmpty() }?.joinToString(" · ")
                current.evaluate(detections, width, height).firstOrNull()
            }
            VisionScenario.DMS -> current.evaluate(detections, width, height).firstOrNull()
        }
        return ScenarioFrameResult(current, visible, finding, review, ttcVoice)
    }

    private fun Detection.box() = ExteriorAlerts.Box(label, x1, y1, x2, y2, confidence)

    private fun buildEvent(
        truckId: String,
        scenario: VisionScenario,
        finding: RiskFinding,
        frame: VisionFrame,
        emission: DebounceEmission,
    ): DetectionEvent = DetectionEvent(
        eventId = UUID.randomUUID().toString(),
        truckId = truckId,
        scenario = scenario.name,
        eventType = finding.eventType,
        severity = finding.severity,
        label = finding.detection.label,
        confidence = finding.confidence?.toDouble(),
        distanceM = finding.distanceM?.toDouble(),
        bbox = finding.bbox,
        frameSource = frame.frameSource,
        frameId = frame.frameId,
        sceneMode = frame.sceneMode,
        cameraFacing = frame.cameraFacing,
        occurredAt = TIME_FORMATTER.format(Instant.ofEpochMilli(emission.occurredAtMs)),
        debounce = DebounceInfo(
            confirmFrames = emission.confirmFrames,
            cooldownMs = emission.cooldownMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
            suppressedCount = emission.suppressedCount,
        ),
    )

    override fun close() {
        sessions.values.forEach { runCatching { it.close() } }
        sessions.clear()
        engines.clear()
    }

    companion object {
        private val TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
            .withZone(ZoneOffset.UTC)
        private val ADAS_CN = mapOf(
            "pedestrian" to "行人", "motorcycle" to "摩托车", "bicycle" to "自行车", "pothole" to "坑洞",
            "vehicle" to "车辆", "animal" to "动物", "speed_breaker" to "减速带", "left_hand_curve" to "左弯道",
            "right_hand_curve" to "右弯道", "bridge_ahead" to "桥梁", "name_board" to "店招",
        )

        fun bannerFor(scenario: VisionScenario, finding: RiskFinding): String {
            val critical = finding.severity == VisionScenario.SEVERITY_CRITICAL
            return when (scenario) {
                VisionScenario.HELMET -> "疑似未戴安全帽 · 请立即复核"
                VisionScenario.ADAS -> {
                    val cn = ADAS_CN[finding.detection.label] ?: finding.detection.label
                    val advice = if (critical) "危险，请立即减速避让" else "注意，请减速避让"
                    finding.distanceM?.let { String.format(Locale.US, "%s 约 %.1fm，%s", cn, it, advice) }
                        ?: "$cn · $advice"
                }
                VisionScenario.DMS -> when (finding.detection.label) {
                    "Phone" -> "检测到使用手机 · 危险，请立即纠正"
                    "Closed Eye" -> "检测到闭眼 · 注意，请勿疲劳驾驶"
                    "Cigarette" -> "检测到抽烟 · 注意，请勿吸烟"
                    "Seatbelt" -> "未检测到安全带 · 注意，请系好安全带"
                    else -> "驾驶员状态异常 · 请注意"
                }
            }
        }
    }
}

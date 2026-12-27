package com.miningtruck.experiment.hmi.vision

import com.miningtruck.experiment.hmi.DebounceInfo
import com.miningtruck.experiment.hmi.DetectionEvent
import com.miningtruck.experiment.hmi.VehicleConfig
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID

/** 画面上叠加的一个检测框（原始帧像素坐标，供 Compose 按比例绘制）。 */
internal data class OverlayBox(
    val label: String,
    val confidence: Float,
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val highlighted: Boolean,
)

/** 一帧处理结果：检测框、风险结论、告警横幅、待提交的事件。 */
internal data class FrameOutcome(
    val scenario: VisionScenario,
    val frameSource: String,
    val frameId: String?,
    val frameKey: String?,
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
)

/**
 * 单引擎多模型视觉流水线：帧源 → 对应场景的 YOLO 模型 → 风险判定 → 防抖确认 → 告警与事件构造。
 *
 * 纯逻辑与协程编排，不依赖 Android 运行时；模型会话由 [sessionFactory] 创建（原生实现见 OnnxYoloSession，
 * JVM 测试可注入合成输出张量）。
 */
internal class VisionPipeline(
    private val sessionFactory: (modelAsset: String) -> YoloSession,
    private val clock: () -> Long,
) : AutoCloseable {
    private val sessions = mutableMapOf<String, YoloSession>()
    private val engines = mutableMapOf<VisionScenario, YoloOnnxEngine>()
    private var scenario: VisionScenario? = null
    private var source: FrameSource? = null
    private var debouncer: VisionDebouncer? = null
    private var lastStream: Pair<String, Long>? = null

    fun resetConfirmation() {
        lastStream = null
        debouncer = null
    }

    fun selectScenario(next: VisionScenario) {
        scenario = next
        resetConfirmation()
        source?.selectScenario(next)
    }

    fun selectSource(next: FrameSource?) {
        if (source === next) return
        resetConfirmation()
        source = next
        scenario?.let { next?.selectScenario(it) }
    }

    /** 取下一帧并完成推理、判定与防抖；没有可用帧时返回 null。 */
    fun processNext(truckId: String = VehicleConfig.DEFAULT_TRUCK_ID): FrameOutcome? {
        val current = scenario ?: return null
        val frame = source?.pollFrame() ?: return null
        val stream = frame.frameSource to frame.streamEpoch
        if (lastStream != stream) {
            resetConfirmation()
            lastStream = stream
        }
        val engine = engines.getOrPut(current) {
            YoloOnnxEngine(
                labels = current.labels,
                inputSize = 320,
                confThreshold = current.confThreshold,
                iouThreshold = current.iouThreshold,
            )
        }
        val session = sessions.getOrPut(current.modelAsset) { sessionFactory(current.modelAsset) }
        val detections = engine.detect(frame.image, session)
        val findings = current.evaluate(detections, frame.image.width, frame.image.height)
        val finding = findings.firstOrNull()
        val activeDebouncer = debouncer ?: VisionDebouncer(current.confirmFrames, current.cooldownMs)
            .also { debouncer = it }
        val emission = activeDebouncer.onFrame(hit = finding != null, nowMs = clock())

        val emittedEvent = if (emission != null && finding != null) {
            buildEvent(truckId, current, finding, frame, emission)
        } else {
            null
        }

        val severity = finding?.severity
        val highlighted = finding?.detection
        val overlays = detections.map { detection ->
            OverlayBox(
                label = detection.label,
                confidence = detection.confidence,
                x1 = detection.x1,
                y1 = detection.y1,
                x2 = detection.x2,
                y2 = detection.y2,
                highlighted = highlighted != null && highlighted.classId == detection.classId &&
                    highlighted.label == detection.label &&
                    highlighted.x1 == detection.x1 && highlighted.y1 == detection.y1 &&
                    highlighted.x2 == detection.x2 && highlighted.y2 == detection.y2,
            )
        }
        return FrameOutcome(
            scenario = current,
            frameSource = frame.frameSource,
            frameId = frame.frameId,
            frameKey = frame.sourceKey,
            streamEpoch = frame.streamEpoch,
            image = frame.image,
            detections = detections,
            overlays = overlays,
            finding = finding,
            severity = severity,
            bannerText = finding?.let { bannerFor(current, it) },
            emittedEvent = emittedEvent,
            alarmLevel = when (severity) {
                VisionScenario.SEVERITY_CRITICAL -> 2
                VisionScenario.SEVERITY_HIGH -> 1
                else -> 0
            },
            suppressedCount = activeDebouncer.suppressedCount,
        )
    }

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
            "pedestrian" to "行人",
            "pothole" to "坑洞",
            "vehicle" to "车辆",
            "animal" to "动物",
            "speed_breaker" to "减速带",
            "left_hand_curve" to "左弯道",
            "right_hand_curve" to "右弯道",
            "bridge_ahead" to "桥梁",
            "name_board" to "店招",
        )

        fun bannerFor(scenario: VisionScenario, finding: RiskFinding): String {
            val critical = finding.severity == VisionScenario.SEVERITY_CRITICAL
            return when (scenario) {
                VisionScenario.HELMET -> "未戴安全帽 · 危险，请立即处理"
                VisionScenario.ADAS -> {
                    val cn = ADAS_CN[finding.detection.label] ?: finding.detection.label
                    val advice = if (critical) "危险，请立即减速避让" else "注意，请减速避让"
                    val distance = finding.distanceM
                    if (distance != null) {
                        String.format(Locale.US, "%s 约 %.1fm，%s", cn, distance, advice)
                    } else {
                        "$cn · $advice"
                    }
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

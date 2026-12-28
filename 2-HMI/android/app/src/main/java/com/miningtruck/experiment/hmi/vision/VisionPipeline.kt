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
    private var lastStream: Triple<String, String?, Long>? = null

    private var yolo11 = false
    private val road = ExteriorAlerts()
    private val ttc = ExteriorTtc()
    private val users = YoloOnnxEngine(ExteriorAlerts.labels("road_user11").toList())
    private val hazards = YoloOnnxEngine(ExteriorAlerts.labels("road_hazard11").toList())

    fun useYolo11(enabled: Boolean) {
        if (yolo11 == enabled) return
        yolo11 = enabled
        resetConfirmation()
    }

    private fun session(name: String) = sessions.getOrPut(name) { sessionFactory(name) }

    private var lastShape: Pair<Int, Int>? = null
    private var lastTime: Long? = null
    private var lastLabel: String? = null
    private var hatEvidence = ""
    private var hatFrames = 0

    fun resetConfirmation() {
        hatFrames = 0
        road.reset()
        ttc.reset()
        lastTime = null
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
        val stream = Triple(frame.frameSource, frame.cameraFacing, frame.streamEpoch)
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
        val dual = yolo11 && current == VisionScenario.ADAS
        val detections = when {
            dual -> users.detect(frame.image, session("road_user11.onnx"))
            !yolo11 -> engine.detect(frame.image, session(current.modelAsset))
            current == VisionScenario.HELMET -> engine.detect(frame.image, session("helmet11.onnx"))
            else -> engine.detect(frame.image, session("fatigue_yolo11_baseline_best.onnx"))
        }
        val extra = if (dual) hazards.detect(frame.image, session("road_hazard11.onnx")) else emptyList()
        val now = clock()
        val width = frame.image.width
        val height = frame.image.height
        val shape = width to height
        if (lastShape != shape || lastTime?.let { now - it !in 0L..1000L } == true) {
            hatFrames = 0
            road.reset()
            ttc.reset()
            debouncer?.interruptStreak()
        }
        lastTime = now
        lastShape = shape
        var review: String? = null
        var ttcVoice: String? = null
        var visible = detections
        if (current == VisionScenario.ADAS) {
            val boxes = detections.map { it.box() }
            val previous = ttc.level()
            val level = ttc.update(now, width, height, boxes)
            if (level > previous) ttcVoice = "f_ttc_l$level"
            val hints = mutableListOf<String>()
            if (level > 0 && ttc.seconds().isFinite()) {
                hints += String.format(Locale.US, "前车 TTC %.1f s · L%d", ttc.seconds(), level)
            }
            if (dual) {
                val hazardsByBox = extra.associateBy { it.box() }
                val distinct = ExteriorAlerts.distinctHazards(boxes, hazardsByBox.keys.toList(), width, height)
                visible = detections.filter { it.box().valid(width, height) } + distinct.mapNotNull(hazardsByBox::get)
                road.update(now, width, height, boxes, distinct)
                hints += road.active().map { "${it.title} L${it.level}" }
            }
            review = hints.takeIf { it.isNotEmpty() }?.joinToString(" · ")
        }
        val finding = if (current == VisionScenario.HELMET) {
            // 共用同一批三帧证据，避免把组内三帧确认与车机防抖串成五帧。
            val fixed = frame.frameSource == "sample" && frame.sourceKey == "samples/07-helmet.png"
            val verdict = ExteriorHelmet.decide(fixed, width, height, detections.map { it.box() })
            hatFrames = if (hatEvidence == verdict) hatFrames + 1 else 1
            hatEvidence = verdict
            review = when {
                hatFrames < current.confirmFrames -> "安检 · 等待连续帧"
                verdict == ExteriorHelmet.WORN -> "已佩戴 · 待复核"
                verdict == ExteriorHelmet.SUSPECTED_NO_HELMET -> "疑似未佩戴 · 请复核"
                else -> "无法判断 · 请单人完整入镜"
            }
            current.evaluate(detections, width, height).firstOrNull()
                ?.takeIf { verdict == ExteriorHelmet.SUSPECTED_NO_HELMET }
        } else if (dual) {
            // 车外组将路障、车辆和坑洞限定为本地提示。两轮车按画面位置分级。
            val candidates = visible.filter {
                when (it.label) {
                    "pedestrian", "animal" -> it.box().distanceM(width, height).isFinite()
                    "motorcycle", "bicycle" -> true
                    else -> false
                }
            }
            current.evaluate(candidates, width, height).firstOrNull()
        } else current.evaluate(detections, width, height).firstOrNull()
        val activeDebouncer = debouncer ?: VisionDebouncer(current.confirmFrames, current.cooldownMs)
            .also { debouncer = it }
        val label = finding?.detection?.label
        if (lastLabel != label) activeDebouncer.interruptStreak()
        lastLabel = label
        val emission = activeDebouncer.onFrame(hit = finding != null, nowMs = now)

        val emittedEvent = if (emission != null && finding != null) {
            buildEvent(truckId, current, finding, frame, emission)
        } else {
            null
        }

        val severity = finding?.severity
        val highlighted = finding?.detection
        val overlays = visible.map { detection ->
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
            sceneMode = frame.sceneMode,
            cameraFacing = frame.cameraFacing,
            streamEpoch = frame.streamEpoch,
            image = frame.image,
            detections = visible,
            ttcVoice = ttcVoice,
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
            review = review,
            suppressedCount = activeDebouncer.suppressedCount,
        )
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
            "pedestrian" to "行人",
            "motorcycle" to "摩托车",
            "bicycle" to "自行车",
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
                VisionScenario.HELMET -> "疑似未戴安全帽 · 请立即复核"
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

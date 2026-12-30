package com.miningtruck.experiment.hmi.vision

/** 一条经场景规则判定后需要上报/提示的风险结论。 */
internal data class RiskFinding(
    val scenario: VisionScenario,
    val eventType: String,
    val severity: String,
    val detection: Detection,
    val confidence: Float?,
    val distanceM: Float?,
    val bbox: List<Double>?,
)

/** 场景模型与判定参数表。 */
internal enum class VisionScenario(
    val modelAsset: String,
    val labels: List<String>,
    val confThreshold: Float,
    val iouThreshold: Float,
    val confirmFrames: Int,
    val cooldownMs: Long,
) {
    HELMET(
        modelAsset = "helmet3_trained.onnx",
        labels = listOf("helmet", "head", "person"),
        confThreshold = 0.30f,
        iouThreshold = 0.45f,
        confirmFrames = 3,
        cooldownMs = 3_000L,
    ) {
        override fun evaluate(
            detections: List<Detection>,
            imageWidth: Int,
            imageHeight: Int,
        ): List<RiskFinding> {
            val helmets = detections.filter { it.label == "helmet" }
            val bareHeads = detections.filter { it.label == "head" && !isCoveredByHelmet(it, helmets) }
            val best = bareHeads.maxByOrNull { it.confidence } ?: return emptyList()
            return listOf(
                RiskFinding(
                    scenario = this,
                    eventType = EVENT_NO_HELMET,
                    severity = SEVERITY_CRITICAL,
                    detection = best,
                    confidence = best.confidence,
                    distanceM = null,
                    bbox = normalizeBox(best, imageWidth, imageHeight),
                ),
            )
        }
    },

    ADAS(
        modelAsset = "adas9.onnx",
        labels = listOf(
            "pedestrian", "pothole", "vehicle", "animal",
            "speed_breaker", "left_hand_curve", "right_hand_curve", "bridge_ahead", "name_board",
        ),
        confThreshold = 0.30f,
        iouThreshold = 0.45f,
        confirmFrames = 5,
        cooldownMs = 5_000L,
    ) {
        override fun evaluate(
            detections: List<Detection>,
            imageWidth: Int,
            imageHeight: Int,
        ): List<RiskFinding> {
            var best: RiskFinding? = null
            for (detection in detections) {
                val risk = riskLevelOf(detection, imageHeight)
                if (risk <= 0) continue
                val distance = estimateDistance(detection.label, imageWidth, detection.height)
                val severity: String? = if (distance != null) {
                    when {
                        distance >= D_L1 -> null
                        distance < D_L3 -> SEVERITY_CRITICAL
                        distance < D_L2 -> SEVERITY_HIGH
                        // 10..20 m：仅框底落在画面下三分之一（近处）时提示
                        detection.y2 > imageHeight * 2f / 3f -> SEVERITY_HIGH
                        else -> null
                    }
                } else {
                    when {
                        risk >= 3 -> SEVERITY_CRITICAL
                        risk == 2 -> SEVERITY_HIGH
                        else -> null
                    }
                }
                if (severity == null) continue
                val finding = RiskFinding(
                    scenario = this,
                    eventType = EVENT_ADAS_COLLISION_RISK,
                    severity = severity,
                    detection = detection,
                    confidence = detection.confidence,
                    distanceM = distance,
                    bbox = normalizeBox(detection, imageWidth, imageHeight),
                )
                if (isBetterFinding(finding, best)) best = finding
            }
            return if (best == null) emptyList() else listOf(best)
        }
    },

    DMS(
        modelAsset = "dms6_best.onnx",
        labels = listOf("Open Eye", "Closed Eye", "Cigarette", "Phone", "Seatbelt"),
        confThreshold = 0.35f,
        iouThreshold = 0.45f,
        confirmFrames = 5,
        cooldownMs = 4_000L,
    ) {
        override fun evaluate(
            detections: List<Detection>,
            imageWidth: Int,
            imageHeight: Int,
        ): List<RiskFinding> {
            val phone = detections.filter { it.label == "Phone" }.maxByOrNull { it.confidence }
            val closedEye = detections.filter { it.label == "Closed Eye" }.maxByOrNull { it.confidence }
            val cigarette = detections.filter { it.label == "Cigarette" }.maxByOrNull { it.confidence }
            val hasEye = detections.any { it.label == "Open Eye" || it.label == "Closed Eye" }
            val hasSeatbelt = detections.any { it.label == "Seatbelt" }

            val finding: RiskFinding = when {
                phone != null -> dmsFinding(phone, SEVERITY_CRITICAL, imageWidth, imageHeight)
                closedEye != null -> dmsFinding(closedEye, SEVERITY_HIGH, imageWidth, imageHeight)
                cigarette != null -> dmsFinding(cigarette, SEVERITY_HIGH, imageWidth, imageHeight)
                hasEye && !hasSeatbelt -> RiskFinding(
                    scenario = this,
                    eventType = EVENT_DMS_DRIVER_ALERT,
                    severity = SEVERITY_HIGH,
                    detection = Detection(
                        classId = 4,
                        label = "Seatbelt",
                        confidence = 0f,
                        x1 = 0f,
                        y1 = 0f,
                        x2 = 0f,
                        y2 = 0f,
                    ),
                    confidence = null,
                    distanceM = null,
                    bbox = null,
                )
                else -> return emptyList()
            }
            return listOf(finding)
        }
    };

    abstract fun evaluate(detections: List<Detection>, imageWidth: Int, imageHeight: Int): List<RiskFinding>

    companion object {
        const val EVENT_ADAS_COLLISION_RISK = "ADAS_COLLISION_RISK"
        const val EVENT_DMS_DRIVER_ALERT = "DMS_DRIVER_ALERT"
        const val EVENT_NO_HELMET = "NO_HELMET"
        const val SEVERITY_HIGH = "HIGH"
        const val SEVERITY_CRITICAL = "CRITICAL"

        /** head 与 helmet 的 IoU 超过该阈值视为同一顶帽子，抑制“未戴”计数（旧 AdasMonitor.IOU_DEDUP）。 */
        const val IOU_DEDUP = 0.4f

        /** ADAS 九类风险基数：3 危险 / 2 注意 / 1 提示 / 0 无。 */
        private val ADAS_RISK = intArrayOf(3, 2, 2, 3, 1, 1, 1, 1, 0)

        /** 单目测距先验高度（米）。 */
        private val CLASS_HEIGHT_M = mapOf("pedestrian" to 1.65f, "vehicle" to 1.5f, "animal" to 0.6f)
        const val F_RATIO = 0.8f
        /** 框高小于 0.04 × 图宽 的目标不参与框高法测距（旧 AdasMonitor.nearestPersonOrAnimal 内联 0.04f）。 */
        const val MIN_BOX_HEIGHT_RATIO = 0.04f
        const val D_L3 = 5f
        const val D_L2 = 10f
        const val D_L1 = 20f

        /** 框高法粗略单目测距：d = 0.8 × 图宽 × H / 框高；未知类别或过小框返回 null。 */
        fun estimateDistance(label: String, imageWidth: Int, boxHeight: Float): Float? {
            val realHeight = CLASS_HEIGHT_M[label] ?: return null
            if (boxHeight <= 0f || boxHeight < MIN_BOX_HEIGHT_RATIO * imageWidth) return null
            return F_RATIO * imageWidth * realHeight / boxHeight
        }

        fun normalizeBox(detection: Detection, imageWidth: Int, imageHeight: Int): List<Double>? {
            if (imageWidth <= 0 || imageHeight <= 0) return null
            return listOf(
                (detection.x1 / imageWidth).coerceIn(0f, 1f).toDouble(),
                (detection.y1 / imageHeight).coerceIn(0f, 1f).toDouble(),
                (detection.x2 / imageWidth).coerceIn(0f, 1f).toDouble(),
                (detection.y2 / imageHeight).coerceIn(0f, 1f).toDouble(),
            )
        }

        private fun isCoveredByHelmet(head: Detection, helmets: List<Detection>): Boolean =
            helmets.any { YoloOnnxEngine.iou(head, it) > IOU_DEDUP }

        private fun riskLevelOf(detection: Detection, imageHeight: Int): Int {
            if (detection.label == "motorcycle" || detection.label == "bicycle") {
                return if (detection.y2 > imageHeight * 2f / 3f) 3 else 2
            }
            if (detection.label == "roadblock") return 3
            val idx = ADAS_CLASS_INDEX[detection.label] ?: return 0
            var risk = ADAS_RISK[idx]
            if (detection.y2 > imageHeight * 2f / 3f && risk <= 2) risk++
            return risk.coerceAtMost(3)
        }

        private val ADAS_CLASS_INDEX = mapOf(
            "pedestrian" to 0, "pothole" to 1, "vehicle" to 2, "animal" to 3,
            "speed_breaker" to 4, "left_hand_curve" to 5, "right_hand_curve" to 6,
            "bridge_ahead" to 7, "name_board" to 8,
        )

        private fun isBetterFinding(candidate: RiskFinding, current: RiskFinding?): Boolean {
            if (current == null) return true
            val candidateRank = severityRank(candidate.severity)
            val currentRank = severityRank(current.severity)
            if (candidateRank != currentRank) return candidateRank > currentRank
            val candidateDistance = candidate.distanceM ?: Float.MAX_VALUE
            val currentDistance = current.distanceM ?: Float.MAX_VALUE
            if (candidateDistance != currentDistance) return candidateDistance < currentDistance
            return candidate.detection.confidence > current.detection.confidence
        }

        private fun severityRank(severity: String): Int = when (severity) {
            SEVERITY_CRITICAL -> 2
            SEVERITY_HIGH -> 1
            else -> 0
        }
    }
}

private fun VisionScenario.dmsFinding(
    detection: Detection,
    severity: String,
    imageWidth: Int,
    imageHeight: Int,
): RiskFinding = RiskFinding(
    scenario = this,
    eventType = VisionScenario.EVENT_DMS_DRIVER_ALERT,
    severity = severity,
    detection = detection,
    confidence = detection.confidence,
    distanceM = null,
    bbox = VisionScenario.normalizeBox(detection, imageWidth, imageHeight),
)

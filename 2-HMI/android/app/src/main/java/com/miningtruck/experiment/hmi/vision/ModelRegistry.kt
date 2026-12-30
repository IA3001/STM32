package com.miningtruck.experiment.hmi.vision

/**
 * 唯一的生产视觉模型契约。
 *
 * 当前 baseline 权重都走同一套 320×320、RGB/CHW、/255、[1,4+C,N] ONNX
 * 适配器。YOLO11 双模型路径不再由 UI 暴露，待权重完成同一格式迁移后再单独评审。
 */
internal data class UnifiedModelProfile(
    val id: String,
    val displayName: String,
    val version: String,
    val format: String,
    val inputShape: String,
    val outputShape: String,
    val preprocessing: String,
    val assets: Map<VisionScenario, String>,
    val scenarioModels: Map<VisionScenario, List<ModelSpec>> = assets.mapValues { (scenario, asset) ->
        listOf(ModelSpec(asset, scenario.labels))
    },
) {
    fun assetFor(scenario: VisionScenario): String = assets.getValue(scenario)
    fun modelsFor(scenario: VisionScenario): List<ModelSpec> = scenarioModels.getValue(scenario)
}

internal data class ModelSpec(val asset: String, val labels: List<String>)

internal object UnifiedModelRegistry {
    val production = UnifiedModelProfile(
        id = "yolov8-compatible-baseline",
        displayName = "YOLOv8-compatible baseline",
        version = "baseline-v0.2",
        format = "ONNX",
        inputShape = "[1,3,320,320]",
        outputShape = "[1,4+C,N]",
        preprocessing = "RGB→CHW, /255, 320×320 letterbox, pad=114, class-wise NMS",
        assets = mapOf(
            VisionScenario.HELMET to "helmet3_trained.onnx",
            VisionScenario.ADAS to "adas9.onnx",
            VisionScenario.DMS to "dms6_best.onnx",
        ),
    )

    val teamTwo = UnifiedModelProfile(
        id = "team-two-yolo11",
        displayName = "第二组 YOLO11 模型",
        version = "team-two-v1",
        format = "ONNX",
        inputShape = "[1,3,320,320]",
        outputShape = "[1,4+C,N]",
        preprocessing = "RGB→CHW, /255, 320×320 letterbox, pad=114, class-wise NMS",
        assets = mapOf(
            VisionScenario.HELMET to "helmet11.onnx",
            VisionScenario.ADAS to "road_user11.onnx",
            VisionScenario.DMS to "fatigue_yolo11_baseline_best.onnx",
        ),
        scenarioModels = mapOf(
            VisionScenario.HELMET to listOf(ModelSpec("helmet11.onnx", listOf("helmet", "head", "person"))),
            VisionScenario.ADAS to listOf(
                ModelSpec("road_user11.onnx", listOf("pedestrian", "bicycle", "motorcycle", "vehicle", "animal")),
                ModelSpec("road_hazard11.onnx", listOf("roadblock", "pothole")),
            ),
            VisionScenario.DMS to listOf(
                ModelSpec("fatigue_yolo11_baseline_best.onnx", listOf("Open Eye", "Closed Eye", "Cigarette", "Phone", "Seatbelt")),
            ),
        ),
    )

    fun validateScenarioAssets(): List<String> = VisionScenario.entries.filter {
        production.assets[it] != it.modelAsset
    }.map { "${it.name}: registry=${production.assets[it]} scenario=${it.modelAsset}" }
}

enum class ModelLoadState {
    IDLE,
    LOADING,
    READY,
    ERROR,
}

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
) {
    fun assetFor(scenario: VisionScenario): String = assets.getValue(scenario)
}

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

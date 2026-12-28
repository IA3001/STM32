package com.miningtruck.experiment.hmi.vision

/** 现实/孪生两个画面模式，wire 值用于心跳与检测事件上报。 */
internal enum class SceneMode(val wire: String, val label: String) {
    REALITY("reality", "现实"),
    TWIN("twin", "孪生"),
}

/** 前摄/后摄朝向，与场景选择解耦；wire 值用于心跳与检测事件上报。 */
internal enum class CameraFacing(val wire: String) {
    FRONT("front"),
    REAR("rear");

    val label: String get() = when (this) {
        FRONT -> "前摄"
        REAR -> "后摄"
    }

    /** 现实画面使用平板相机，前摄/后摄直接对应 CameraX 朝向。 */
    val realityDescription: String get() = "$label（平板相机）"
}

/** 实际取帧来源，wire 值对应契约里的 `frame_source`。 */
internal enum class VisionSourceKind(val wire: String) {
    CAMERA("camera"),
    SAMPLE("sample"),
    TWIN("twin"),
}

/** 2×2 画面源选择：模式与摄像头朝向是两个独立维度。 */
internal data class SourceSelection(
    val mode: SceneMode = SceneMode.REALITY,
    val facing: CameraFacing = CameraFacing.REAR,
) {
    val sourceKind: VisionSourceKind
        get() = when (mode) {
            SceneMode.REALITY -> VisionSourceKind.CAMERA
            SceneMode.TWIN -> VisionSourceKind.TWIN
        }

    /** 孪生画面的镜头：前摄对应驾驶舱 CAB，后摄对应前方道路 ROAD。 */
    val virtualLane: VirtualLane
        get() = when (facing) {
            CameraFacing.FRONT -> VirtualLane.CAB
            CameraFacing.REAR -> VirtualLane.ROAD
        }

    val modeLabel: String get() = when (mode) {
        SceneMode.REALITY -> "现实"
        SceneMode.TWIN -> "孪生"
    }

    val twinDescription: String get() = "${facing.label}（${virtualLane.label}）"
}

/** 识别配置：能力集合与兼容旧测试的 legacy YOLO 开关相互独立。 */
internal data class RecognitionSettings(
    val scenario: VisionScenario = VisionScenario.ADAS,
    val enabled: Set<VisionScenario> = setOf(VisionScenario.ADAS),
) {
    fun selectScenario(next: VisionScenario): RecognitionSettings = copy(scenario = next, enabled = setOf(next))

    fun toggleCapability(capability: VisionScenario): RecognitionSettings {
        val next = if (capability in enabled) enabled - capability else enabled + capability
        return copy(enabled = next)
    }
}

/**
 * 驾驶视觉页的纯状态模型：2×2 画面源、显式测试图回放入口与识别配置。
 * 只描述选择状态，不持有 Android 运行时，便于 JVM 测试覆盖四种组合与热切换。
 */
internal data class VisionSourceState(
    val selection: SourceSelection = SourceSelection(),
    val usingSample: Boolean = false,
    val recognition: RecognitionSettings = RecognitionSettings(),
) {
    val sourceKind: VisionSourceKind
        get() = if (usingSample) VisionSourceKind.SAMPLE else selection.sourceKind

    val scenario: VisionScenario get() = recognition.scenario
    val enabledScenarios: Set<VisionScenario> get() = recognition.enabled

    /** 只能通过组合进入现实或孪生；测试图回放是独立的显式入口。 */
    fun selectMode(mode: SceneMode): VisionSourceState =
        copy(selection = selection.copy(mode = mode), usingSample = false)

    fun selectFacing(facing: CameraFacing): VisionSourceState =
        copy(selection = selection.copy(facing = facing), usingSample = false)

    fun selectCell(mode: SceneMode, facing: CameraFacing): VisionSourceState =
        copy(selection = SourceSelection(mode, facing), usingSample = false)

    fun selectSample(): VisionSourceState = copy(usingSample = true)

    fun selectScenario(next: VisionScenario): VisionSourceState =
        copy(recognition = recognition.selectScenario(next))

    fun toggleCapability(capability: VisionScenario): VisionSourceState =
        copy(recognition = recognition.toggleCapability(capability))


    /** 页面上持续显示的当前画面来源标识。 */
    val currentSourceLabel: String
        get() = when (sourceKind) {
            VisionSourceKind.SAMPLE -> "测试图回放（离线验证）"
            VisionSourceKind.CAMERA -> "现实画面 · ${selection.facing.realityDescription}"
            VisionSourceKind.TWIN -> "孪生画面 · ${selection.twinDescription}"
        }

    /** 所选来源暂不可用时的具体原因；测试图回放不产生来源问题。 */
    fun sourceProblem(cameraPermissionGranted: Boolean): String? = when (sourceKind) {
        VisionSourceKind.SAMPLE -> null
        VisionSourceKind.CAMERA ->
            "现实画面 · ${selection.facing.realityDescription}：" +
                if (cameraPermissionGranted) "等待相机画面" else "未授予相机权限"
        VisionSourceKind.TWIN ->
            "孪生画面 · ${selection.twinDescription}：等待孪生服务推送帧"
    }

    /** 取流中断后的具体来源提示。 */
    val disconnectedMessage: String
        get() = when (sourceKind) {
            VisionSourceKind.SAMPLE -> "测试图回放：等待画面"
            VisionSourceKind.CAMERA ->
                "现实画面 · ${selection.facing.realityDescription}：已断开，超过 1 秒无相机画面"
            VisionSourceKind.TWIN ->
                "孪生画面 · ${selection.twinDescription}：已断开，超过 2 秒无孪生帧"
        }
}

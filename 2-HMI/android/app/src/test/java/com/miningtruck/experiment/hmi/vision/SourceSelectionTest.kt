package com.miningtruck.experiment.hmi.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceSelectionTest {
    @Test
    fun `2×2 四种组合映射正确的来源与孪生车道`() {
        val expected = mapOf(
            (SceneMode.REALITY to CameraFacing.FRONT) to
                Triple(VisionSourceKind.CAMERA, VirtualLane.CAB, "现实画面 · 前摄（平板相机）"),
            (SceneMode.REALITY to CameraFacing.REAR) to
                Triple(VisionSourceKind.CAMERA, VirtualLane.ROAD, "现实画面 · 后摄（平板相机）"),
            (SceneMode.TWIN to CameraFacing.FRONT) to
                Triple(VisionSourceKind.TWIN, VirtualLane.CAB, "孪生画面 · 前摄（驾驶舱）"),
            (SceneMode.TWIN to CameraFacing.REAR) to
                Triple(VisionSourceKind.TWIN, VirtualLane.ROAD, "孪生画面 · 后摄（前方道路）"),
        )
        for ((key, value) in expected) {
            val state = VisionSourceState(SourceSelection(key.first, key.second))
            assertEquals(value.first, state.sourceKind)
            assertEquals(value.second, state.selection.virtualLane)
            assertEquals(value.third, state.currentSourceLabel)
        }
        assertEquals(4, expected.size)
    }

    @Test
    fun `切换模式或朝向保留识别配置 车辆任务与告警属于云状态不参与重建`() {
        var state = VisionSourceState()
        state = state.selectScenario(VisionScenario.HELMET)
        state = state.toggleCapability(VisionScenario.DMS)
        val recognition = state.recognition
        assertEquals(setOf(VisionScenario.HELMET, VisionScenario.DMS), recognition.enabled)

        state = state.selectCell(SceneMode.TWIN, CameraFacing.FRONT)
        assertEquals(recognition, state.recognition)
        assertEquals(VisionSourceKind.TWIN, state.sourceKind)
        assertEquals(VirtualLane.CAB, state.selection.virtualLane)
        assertEquals(recognition, state.recognition)

        state = state.selectCell(SceneMode.TWIN, CameraFacing.REAR)
        assertEquals(recognition, state.recognition)
        assertEquals(VirtualLane.ROAD, state.selection.virtualLane)

        state = state.selectCell(SceneMode.REALITY, CameraFacing.FRONT)
        assertEquals(recognition, state.recognition)
        assertEquals(VisionSourceKind.CAMERA, state.sourceKind)
        state = state.selectFacing(CameraFacing.REAR)
        assertEquals(recognition, state.recognition)
        assertEquals(CameraFacing.REAR, state.selection.facing)
    }

    @Test
    fun `测试图回放是显式入口 不静默回退且不改变2×2选择记忆`() {
        var state = VisionSourceState(SourceSelection(SceneMode.TWIN, CameraFacing.FRONT))
        state = state
            .selectScenario(VisionScenario.DMS)
            .selectSample()
        assertEquals(VisionSourceKind.SAMPLE, state.sourceKind)
        assertEquals("测试图回放（离线验证）", state.currentSourceLabel)
        assertNull(state.sourceProblem(cameraPermissionGranted = false))

        // 恢复 2×2 组合时回到进入测试图回放前记住的模式与朝向，识别配置保持不变。
        state = state.selectMode(SceneMode.TWIN)
        assertEquals(VisionSourceKind.TWIN, state.sourceKind)
        assertEquals(CameraFacing.FRONT, state.selection.facing)
        assertEquals(VisionScenario.DMS, state.scenario)
    }

    @Test
    fun `无可用画面时给出具体来源原因和断开提示`() {
        val realityRear = VisionSourceState(SourceSelection(SceneMode.REALITY, CameraFacing.REAR))
        assertEquals(
            "现实画面 · 后摄（平板相机）：未授予相机权限",
            realityRear.sourceProblem(cameraPermissionGranted = false),
        )
        assertEquals(
            "现实画面 · 后摄（平板相机）：等待相机画面",
            realityRear.sourceProblem(cameraPermissionGranted = true),
        )
        assertEquals(
            "现实画面 · 后摄（平板相机）：已断开，超过 1 秒无相机画面",
            realityRear.disconnectedMessage,
        )

        val twinFront = VisionSourceState(SourceSelection(SceneMode.TWIN, CameraFacing.FRONT))
        assertEquals(
            "孪生画面 · 前摄（驾驶舱）：等待孪生服务推送帧",
            twinFront.sourceProblem(cameraPermissionGranted = true),
        )
        assertEquals(
            "孪生画面 · 前摄（驾驶舱）：已断开，超过 2 秒无孪生帧",
            twinFront.disconnectedMessage,
        )
    }

    @Test
    fun `心跳和事件 wire 值与契约枚举一致`() {
        assertEquals("reality", SceneMode.REALITY.wire)
        assertEquals("twin", SceneMode.TWIN.wire)
        assertEquals("front", CameraFacing.FRONT.wire)
        assertEquals("rear", CameraFacing.REAR.wire)
        assertEquals("camera", VisionSourceKind.CAMERA.wire)
        assertEquals("sample", VisionSourceKind.SAMPLE.wire)
        assertEquals("twin", VisionSourceKind.TWIN.wire)
    }
    @Test
    fun `三项检测能力可独立开关且可同时启用`() {
        var state = VisionSourceState()
        assertEquals(setOf(VisionScenario.ADAS), state.enabledScenarios)
        state = state.toggleCapability(VisionScenario.DMS)
        state = state.toggleCapability(VisionScenario.HELMET)
        assertEquals(setOf(VisionScenario.ADAS, VisionScenario.DMS, VisionScenario.HELMET), state.enabledScenarios)
        state = state.toggleCapability(VisionScenario.DMS)
        assertEquals(setOf(VisionScenario.ADAS, VisionScenario.HELMET), state.enabledScenarios)
        assertEquals(SourceSelection(), state.selection)
    }

}

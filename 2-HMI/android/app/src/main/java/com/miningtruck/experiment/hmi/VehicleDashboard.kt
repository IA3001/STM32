package com.miningtruck.experiment.hmi

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Paint
import android.graphics.Typeface
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.miningtruck.experiment.hmi.vision.CameraFacing
import com.miningtruck.experiment.hmi.vision.ModelLoadState
import com.miningtruck.experiment.hmi.vision.OverlayLabelRect
import com.miningtruck.experiment.hmi.vision.formatOverlayLabel
import com.miningtruck.experiment.hmi.vision.placeOverlayLabel
import com.miningtruck.experiment.hmi.vision.projectOverlayBox
import com.miningtruck.experiment.hmi.vision.SceneMode
import androidx.compose.foundation.layout.RowScope
import com.miningtruck.experiment.hmi.vision.VisionScenario
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

internal val DashboardColors = darkColorScheme(
    primary = Color(0xFF8BDDDC),
    onPrimary = Color(0xFF092E31),
    primaryContainer = Color(0xFF23474B),
    onPrimaryContainer = Color(0xFFB0F0ED),
    background = Color(0xFF10191F),
    onBackground = Color(0xFFF0F5F7),
    surface = Color(0xFF19262E),
    onSurface = Color(0xFFF0F5F7),
    onSurfaceVariant = Color(0xFFB3C2C9),
    outlineVariant = Color(0xFF384951),
)

private enum class DashboardPage(@get:StringRes val label: Int, @get:StringRes val title: Int) {
    Vision(R.string.menu_vision, R.string.vision_title),
    Status(R.string.menu_status, R.string.status_title),
    Controls(R.string.menu_controls, R.string.controls_title),
    Settings(R.string.menu_settings, R.string.settings_title),
}

@Composable
internal fun VehicleDashboard(cloud: VehicleCloudViewModel) {
    var page by rememberSaveable { mutableStateOf(DashboardPage.Status) }
    val resolver = LocalContext.current.contentResolver
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) cloud.importConfiguration(resolver, uri)
    }
    val importConfiguration = { picker.launch("*/*") }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val vision = remember { VisionController(context, cloud, scope) }
    DisposableEffect(Unit) {
        onDispose { vision.release() }
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(page, lifecycleOwner) {
        val observer = LifecycleEventObserver { _, _ ->
            if (page == DashboardPage.Vision && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                vision.start()
            } else {
                vision.stopLoop()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (page == DashboardPage.Vision) vision.stopLoop()
        }
    }

    Scaffold { insets ->
        BoxWithConstraints(Modifier.fillMaxSize().padding(insets)) {
            if (maxWidth >= 640.dp) {
                Row(Modifier.fillMaxSize()) {
                    Surface(
                        modifier = Modifier.width(160.dp).fillMaxHeight(),
                        color = MaterialTheme.colorScheme.surface,
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp).selectableGroup(),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.dashboard_name),
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                style = MaterialTheme.typography.titleMedium,
                            )
                            DashboardPage.entries.forEach { item ->
                                MenuItem(item, page, { page = item }, Modifier.fillMaxWidth())
                            }
                        }
                    }
                    DashboardContent(page, cloud, vision, importConfiguration, Modifier.weight(1f))
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    DashboardContent(page, cloud, vision, importConfiguration, Modifier.weight(1f))
                    Surface(color = MaterialTheme.colorScheme.surface) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(8.dp).selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DashboardPage.entries.forEach { item ->
                                MenuItem(item, page, { page = item }, Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuItem(
    item: DashboardPage,
    currentPage: DashboardPage,
    onSelect: () -> Unit,
    modifier: Modifier,
) {
    val active = item == currentPage
    val colors = MaterialTheme.colorScheme
    Surface(
        selected = active,
        onClick = onSelect,
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = if (active) colors.primaryContainer else colors.surface,
        contentColor = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
    ) {
        Box(
            modifier = Modifier.heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 6.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(stringResource(item.label), style = MaterialTheme.typography.titleMedium)
        }
    }
}

@Composable
private fun DashboardContent(
    page: DashboardPage,
    cloud: VehicleCloudViewModel,
    vision: VisionController,
    onImport: () -> Unit,
    modifier: Modifier,
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        key(page) {
            if (page == DashboardPage.Vision) {
                VisionDashboardContent(cloud, vision)
            } else {
                Column(
                    modifier = Modifier
                        .widthIn(max = 960.dp)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    Text(
                        text = stringResource(page.title),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    cloud.currentTask?.let { task -> TaskBanner(task.taskId, task.status) }
                    when (page) {
                        DashboardPage.Status -> StatusPanel(cloud)
                        DashboardPage.Controls -> ControlsPanel(cloud)
                        DashboardPage.Settings -> SettingsPanel(cloud, onImport)
                        DashboardPage.Vision -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun VisionDashboardContent(cloud: VehicleCloudViewModel, vision: VisionController) {
    Column(
        modifier = Modifier
            .widthIn(max = 1200.dp)
            .fillMaxSize()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.vision_title),
                modifier = Modifier.semantics { heading() }.weight(1f),
                style = MaterialTheme.typography.headlineSmall,
            )
            cloud.currentTask?.let { task ->
                Text(
                    text = "${task.taskId} · ${task.status}",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        VisionPanel(cloud, vision, Modifier.weight(1f))
    }
}

@Composable
private fun TaskBanner(taskId: String, status: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.primaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.task_title),
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = "$taskId · $status",
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
}

@Composable
private fun VisionPanel(
    cloud: VehicleCloudViewModel,
    vision: VisionController,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        vision.updateCameraPermission(granted)
    }
    fun ensureCameraPermission() {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            vision.updateCameraPermission(true)
        } else {
            vision.updateCameraPermission(false)
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }
    DisposableEffect(Unit) {
        vision.updateCameraPermission(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
        onDispose { }
    }

    val idleText = stringResource(R.string.vision_no_alert)
    val bannerText = cloud.visionAlert ?: when {
        vision.scenario == VisionScenario.HELMET -> "装卸安检 · 请核实佩戴状态"
        vision.review != null -> "道路风险 · 请留意下方提示"
        else -> idleText
    }
    val bannerColor = when (vision.severity) {
        "CRITICAL" -> Color(0xFF5A1F1F)
        "HIGH" -> Color(0xFF5A421F)
        else -> MaterialTheme.colorScheme.primaryContainer
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val railWidth = if (maxWidth >= 900.dp) 300.dp else 236.dp
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            VisionStage(
                vision = vision,
                lifecycleOwner = lifecycleOwner,
                modifier = Modifier.weight(1f).fillMaxHeight(),
            )
            VisionControlRail(
                cloud = cloud,
                vision = vision,
                bannerText = bannerText,
                bannerColor = bannerColor,
                onSelectCell = { mode, facing ->
                    vision.selectCell(mode, facing)
                    if (mode == SceneMode.REALITY) ensureCameraPermission()
                },
                onSelectMode = { mode ->
                    vision.selectMode(mode)
                    if (mode == SceneMode.REALITY) ensureCameraPermission()
                },
                onSelectFacing = { facing ->
                    vision.selectFacing(facing)
                    if (vision.selection.mode == SceneMode.REALITY) ensureCameraPermission()
                },
                onSample = vision::selectSample,
                onNextSample = vision::nextSample,
                modifier = Modifier.width(railWidth).fillMaxHeight(),
            )
        }
    }
}

@Composable
private fun VisionStage(
    vision: VisionController,
    lifecycleOwner: LifecycleOwner,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = Color.Black,
    ) {
        Box(
            modifier = Modifier.fillMaxSize().padding(6.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (vision.sourceKind == VisionController.FRAME_SOURCE_CAMERA) {
                CameraPreview(
                    vision = vision,
                    lifecycleOwner = lifecycleOwner,
                    fitToBounds = true,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                VisionCanvas(vision = vision, fitToBounds = true, modifier = Modifier.fillMaxSize())
            }
            Surface(
                modifier = Modifier.align(Alignment.TopStart).padding(6.dp),
                shape = MaterialTheme.shapes.small,
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.78f),
            ) {
                Text(
                    text = vision.currentSourceLabel,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
            if (vision.loading) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                ) {
                    Text(
                        text = stringResource(R.string.vision_loading),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        color = MaterialTheme.colorScheme.onSurface,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
private fun VisionControlRail(
    cloud: VehicleCloudViewModel,
    vision: VisionController,
    bannerText: String,
    bannerColor: Color,
    onSelectCell: (SceneMode, CameraFacing) -> Unit,
    onSelectMode: (SceneMode) -> Unit,
    onSelectFacing: (CameraFacing) -> Unit,
    onSample: () -> Unit,
    onNextSample: () -> Unit,
    modifier: Modifier,
) {
    Column(
        modifier = modifier.verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        CompactPanel(color = bannerColor) {
            Text(
                text = bannerText,
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleSmall,
            )
            vision.review?.let { Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall) }
            cloud.visionReportStatus?.let { report ->
                Text(report, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
        CompactPanel {
            Text("画面来源（现实/孪生 × 前摄/后摄）", color = MaterialTheme.colorScheme.onSurfaceVariant)
            // 顶层两个独立维度：模式与前摄/后摄朝向可分别切换。
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SourceDimensionButton("现实", vision.selection.mode == SceneMode.REALITY && !vision.usingSample) {
                    onSelectMode(SceneMode.REALITY)
                }
                SourceDimensionButton("孪生", vision.selection.mode == SceneMode.TWIN && !vision.usingSample) {
                    onSelectMode(SceneMode.TWIN)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                SourceDimensionButton("前摄", vision.selection.facing == CameraFacing.FRONT && !vision.usingSample) {
                    onSelectFacing(CameraFacing.FRONT)
                }
                SourceDimensionButton("后摄", vision.selection.facing == CameraFacing.REAR && !vision.usingSample) {
                    onSelectFacing(CameraFacing.REAR)
                }
            }
            // 2×2 快捷组合：直接进入任意一种现实/孪生 × 前摄/后摄。
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf(
                    SceneMode.REALITY to CameraFacing.FRONT,
                    SceneMode.REALITY to CameraFacing.REAR,
                    SceneMode.TWIN to CameraFacing.FRONT,
                    SceneMode.TWIN to CameraFacing.REAR,
                ).forEach { (mode, facing) ->
                    val active = !vision.usingSample &&
                        vision.selection.mode == mode && vision.selection.facing == facing
                    SourceCellButton(
                        label = "${mode.label}·${facing.label}",
                        active = active,
                        modifier = Modifier.weight(1f),
                    ) { onSelectCell(mode, facing) }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ModeButton("测试图回放（离线）", vision.usingSample, onSample)
                if (vision.usingSample) {
                    OutlinedButton(onClick = onNextSample) {
                        Text(stringResource(R.string.vision_next_sample))
                    }
                }
            }
            Text(
                text = "当前：${vision.currentSourceLabel}",
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodySmall,
            )
            vision.sourceStatus?.let { status ->
                Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
        CompactPanel {
            Text("检测能力（可同时启用）", color = MaterialTheme.colorScheme.onSurfaceVariant)
            CapabilitySwitch("ADAS 矿道", VisionScenario.ADAS in vision.enabledScenarios) {
                vision.toggleCapability(VisionScenario.ADAS)
            }
            CapabilitySwitch("DMS 驾驶", VisionScenario.DMS in vision.enabledScenarios) {
                vision.toggleCapability(VisionScenario.DMS)
            }
            CapabilitySwitch("HELMET 安全帽", VisionScenario.HELMET in vision.enabledScenarios) {
                vision.toggleCapability(VisionScenario.HELMET)
            }
            Text(
                text = "检测能力可同时启用；切换不会改变画面源、车辆或任务",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        CompactPanel {
            Text("统一模型状态", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = "${vision.modelProfile.displayName} · ${vision.modelProfile.version}",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "${vision.modelProfile.format} · ${vision.modelProfile.inputShape} → ${vision.modelProfile.outputShape}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            val modelState = when (vision.modelLoadState) {
                ModelLoadState.IDLE -> "未开始"
                ModelLoadState.LOADING -> "加载中"
                ModelLoadState.READY -> "就绪"
                ModelLoadState.ERROR -> "错误"
            }
            Text("状态：$modelState", color = if (vision.modelLoadState == ModelLoadState.ERROR) Color(0xFFFF8779) else MaterialTheme.colorScheme.primary)
            vision.modelError?.let { Text(it, color = Color(0xFFFF8779), style = MaterialTheme.typography.bodySmall) }
        }
        CompactPanel {
            Text(
                text = stringResource(R.string.vision_overlay_hint),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            vision.statusText?.let { status ->
                Text(status, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            if (vision.frameId != null) {
                Text(
                    text = "frame: ${vision.frameId} · ${vision.frameWidth}×${vision.frameHeight} · ${"%.1f".format(vision.fps)} fps",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun CompactPanel(
    color: Color = MaterialTheme.colorScheme.surface,
    content: @Composable () -> Unit,
) {
    Surface(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium, color = color) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun CameraPreview(
    vision: VisionController,
    lifecycleOwner: LifecycleOwner,
    fitToBounds: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val ratio = if (vision.frameWidth > 0 && vision.frameHeight > 0) {
        vision.frameWidth.toFloat() / vision.frameHeight.toFloat()
    } else {
        4f / 3f
    }
    BoxWithConstraints(
        modifier = if (fitToBounds) modifier else modifier.fillMaxWidth().aspectRatio(ratio),
        contentAlignment = Alignment.Center,
    ) {
        val boundsRatio = if (maxHeight > 0.dp) maxWidth / maxHeight else ratio
        val contentModifier = if (boundsRatio > ratio) {
            Modifier.fillMaxHeight().aspectRatio(ratio)
        } else {
            Modifier.fillMaxWidth().aspectRatio(ratio)
        }
        Box(contentModifier) {
            AndroidView(
                factory = { ctx ->
                    PreviewView(ctx).also { previewView ->
                        previewView.scaleType = PreviewView.ScaleType.FIT_CENTER
                        vision.attachCamera(lifecycleOwner, previewView)
                    }
                },
                onRelease = vision::detachCamera,
                modifier = Modifier.fillMaxSize(),
            )
            DetectionOverlayCanvas(vision, Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun DetectionOverlayCanvas(vision: VisionController, modifier: Modifier) {
    val density = LocalDensity.current
    val textSize = with(density) { 12.dp.toPx() }
    val padding = with(density) { 4.dp.toPx() }
    val corner = with(density) { 3.dp.toPx() }
    Canvas(modifier) {
        if (vision.frameWidth <= 0 || vision.frameHeight <= 0) return@Canvas
        val mirrorX = vision.sourceKind == VisionController.FRAME_SOURCE_CAMERA &&
            vision.selection.facing == CameraFacing.FRONT
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.White.toArgb()
            this.textSize = textSize
            typeface = Typeface.DEFAULT_BOLD
        }
        val fontMetrics = paint.fontMetrics
        val labelHeight = fontMetrics.descent - fontMetrics.ascent + padding * 2f
        val placed = mutableListOf<OverlayLabelRect>()
        vision.overlays.forEach { box ->
            val projected = projectOverlayBox(
                box = box,
                frameWidth = vision.frameWidth,
                frameHeight = vision.frameHeight,
                canvasWidth = size.width,
                canvasHeight = size.height,
                mirrorX = mirrorX,
            )
            val strokeColor = if (box.highlighted) Color(0xFFFF5252) else Color(0xFF8BDDDC)
            drawRect(
                color = strokeColor,
                topLeft = Offset(projected.left, projected.top),
                size = Size(maxOf(1f, projected.width), maxOf(1f, projected.height)),
                style = Stroke(width = if (box.highlighted) 3f else 2f),
            )
            val text = formatOverlayLabel(box.label, box.confidence)
            val textWidth = paint.measureText(text) + padding * 2f
            val labelRect = placeOverlayLabel(
                box = projected,
                labelWidth = textWidth,
                labelHeight = labelHeight,
                canvasWidth = size.width,
                canvasHeight = size.height,
                placed = placed,
                gap = padding,
            )
            placed += labelRect
            drawRoundRect(
                color = if (box.highlighted) Color(0xCC7A1F1F) else Color(0xCC123B3D),
                topLeft = Offset(labelRect.left, labelRect.top),
                size = Size(labelRect.width, labelRect.height),
                cornerRadius = CornerRadius(corner, corner),
            )
            drawIntoCanvas { canvas ->
                paint.color = Color.White.toArgb()
                canvas.nativeCanvas.drawText(
                    text,
                    labelRect.left + padding,
                    labelRect.top + padding - fontMetrics.ascent,
                    paint,
                )
            }
        }
    }
}

@Composable
private fun VisionCanvas(
    vision: VisionController,
    fitToBounds: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val preview = vision.preview
    val width = vision.frameWidth
    val height = vision.frameHeight
    if (preview == null) {
        Text(
            text = vision.sourceStatus ?: vision.state.disconnectedMessage,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    if (width <= 0 || height <= 0) return
    val ratio = width.toFloat() / height.toFloat()
    BoxWithConstraints(
        modifier = if (fitToBounds) modifier else modifier.fillMaxWidth().aspectRatio(ratio),
        contentAlignment = Alignment.Center,
    ) {
        val boundsRatio = if (maxHeight > 0.dp) maxWidth / maxHeight else ratio
        val contentModifier = if (boundsRatio > ratio) {
            Modifier.fillMaxHeight().aspectRatio(ratio)
        } else {
            Modifier.fillMaxWidth().aspectRatio(ratio)
        }
        Box(contentModifier) {
            Image(
                bitmap = preview.asImageBitmap(),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Fit,
            )
            DetectionOverlayCanvas(vision, Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun RowScope.SourceDimensionButton(label: String, active: Boolean, onSelect: () -> Unit) {
    if (active) {
        Button(onClick = onSelect, modifier = Modifier.weight(1f)) { Text(label) }
    } else {
        OutlinedButton(onClick = onSelect, modifier = Modifier.weight(1f)) { Text(label) }
    }
}

@Composable
private fun SourceCellButton(label: String, active: Boolean, modifier: Modifier, onSelect: () -> Unit) {
    Surface(
        selected = active,
        onClick = onSelect,
        modifier = modifier,
        shape = MaterialTheme.shapes.small,
        color = if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.background,
        contentColor = if (active) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Text(
            text = label,
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 2.dp),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun CapabilitySwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium)
        androidx.compose.material3.Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ModeButton(@StringRes label: Int, active: Boolean, onSelect: () -> Unit) {
    ModeButton(stringResource(label), active, onSelect)
}

@Composable
private fun ModeButton(label: String, active: Boolean, onSelect: () -> Unit) {
    if (active) {
        Button(onClick = onSelect) { Text(label) }
    } else {
        OutlinedButton(onClick = onSelect) { Text(label) }
    }
}

@Composable
private fun Cockpit(cloud: VehicleCloudViewModel, reading: VehicleTelemetry, temperature: String, humidity: String) {
    val stages = listOf("TO_LOAD", "LOADING", "HAULING", "DUMPING", "COMPLETED")
    val stage = cloud.currentTask?.status
    val held = reading.safetyHold || stage == "SAFETY_HOLD"
    val accent = if (held) Color(0xFFFF8779) else MaterialTheme.colorScheme.primary
    Panel {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (cloud.cloudMode) cloudStatus(cloud) else "离线样例", color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(when {
                held -> "安全联锁 · 等待复位"
                stage == null -> "暂无调度任务"
                else -> cloud.currentTask?.taskId.orEmpty()
            }, color = accent)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            listOf("前往装料", "装料", "运输", "卸料", "完成").forEachIndexed { index, name ->
                val active = !held && stages.indexOf(stage) == index
                Surface(Modifier.weight(1f), shape = MaterialTheme.shapes.small,
                    color = if (active) accent else MaterialTheme.colorScheme.background) {
                    Text(name, Modifier.padding(vertical = 9.dp), textAlign = TextAlign.Center,
                        color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val dial = @Composable {
                Box(Modifier.width(172.dp).aspectRatio(1.25f), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.fillMaxSize()) {
                        val stroke = Stroke(10.dp.toPx(), cap = androidx.compose.ui.graphics.StrokeCap.Round)
                        val d = size.minDimension - stroke.width
                        val start = Offset((size.width - d) / 2, stroke.width / 2)
                        drawArc(Color(0xFF344853), 145f, 250f, false, start, Size(d, d), style = stroke)
                        if (reading.speedPct != 0) drawArc(accent, 145f, 2.5f * kotlin.math.abs(reading.speedPct),
                            false, start, Size(d, d), style = stroke)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("${reading.speedPct}%", style = MaterialTheme.typography.headlineLarge, color = accent)
                        Text("速度百分比", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
            val metrics = @Composable {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricCard("温度", temperature, Modifier.weight(1f))
                        MetricCard("湿度", humidity, Modifier.weight(1f))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricCard("光照", "${reading.lightPct}%", Modifier.weight(1f))
                        MetricCard("风扇", "${reading.fanPct}%", Modifier.weight(1f))
                    }
                }
            }
            if (maxWidth >= 510.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    dial()
                    Box(Modifier.weight(1f)) { metrics() }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) { dial(); metrics() }
            }
        }
        HorizontalDivider()
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(if (reading.motorArmed) "动力已解锁" else "动力已锁定")
            Text(if (reading.ambientOn) "氛围灯 · 开" else "氛围灯 · 关", color = accent)
        }
        cloud.lampFeedback?.let { InfoLine("灯态回读", it) }
    }
}

@Composable
private fun StatusPanel(cloud: VehicleCloudViewModel) {
    val reading = cloud.telemetry
    if (reading != null) {
        val temperature = reading.tempC?.let {
            stringResource(R.string.temperature_value, it)
        } ?: stringResource(R.string.temperature_waiting)
        val humidity = reading.humiPct?.let {
            stringResource(R.string.humidity_value, it)
        } ?: stringResource(R.string.humidity_waiting)
        Cockpit(cloud, reading, temperature, humidity)
        Panel {
            InfoLine(stringResource(R.string.actuator_mode), reading.actuatorMode.name)
            HorizontalDivider()
            InfoLine(
                stringResource(R.string.safety_hold),
                stringResource(if (reading.safetyHold) R.string.value_yes else R.string.value_no),
            )
            HorizontalDivider()
            InfoLine(stringResource(R.string.lamp_mask), reading.lampMask.toString())
            HorizontalDivider()
            InfoLine(stringResource(R.string.device_id), reading.deviceId)
            HorizontalDivider()
            InfoLine(
                stringResource(R.string.sampled_at),
                reading.sampledAt ?: "—",
            )
        }
    }
    TaskPanel(cloud)
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = if (cloud.cloudMode) cloudStatus(cloud) else stringResource(R.string.sample_source),
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (cloud.cloudMode) {
            Button(onClick = cloud::refresh, enabled = !cloud.busy) {
                Text(stringResource(R.string.cloud_refresh))
            }
        } else {
            Button(onClick = cloud::nextSample) {
                Text(stringResource(R.string.next_sample))
            }
        }
    }
}

@Composable
private fun TaskPanel(cloud: VehicleCloudViewModel) {
    val task = cloud.currentTask
    Panel {
        Text(
            text = stringResource(R.string.task_title),
            style = MaterialTheme.typography.titleMedium,
        )
        if (task == null) {
            Text(
                text = stringResource(R.string.task_none),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            InfoLine(stringResource(R.string.task_id_label), task.taskId)
            HorizontalDivider()
            InfoLine(stringResource(R.string.task_type_label), task.taskType)
            HorizontalDivider()
            InfoLine(stringResource(R.string.task_status_label), task.status)
            task.history.lastOrNull()?.let { entry ->
                HorizontalDivider()
                InfoLine(stringResource(R.string.task_event_label), "${entry.event} · ${entry.at}")
            }
            HorizontalDivider()
            InfoLine(stringResource(R.string.task_updated_label), task.updatedAt)
        }
    }
}

@Composable
private fun MetricCard(label: String, value: String, modifier: Modifier) {
    Surface(modifier = modifier, shape = MaterialTheme.shapes.large) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                text = value,
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.headlineMedium,
            )
        }
    }
}

@Composable
private fun ControlsPanel(cloud: VehicleCloudViewModel) {
    val enabled = cloud.canCommand
    Panel {
        val statusLine = commandStatus(cloud)
        InfoLine(stringResource(R.string.command_status_label), statusLine)
        InfoLine(stringResource(R.string.command_readback_label), stringResource(cloud.commandReadbackStatus))
        cloud.commandLabelRes?.let { label ->
            HorizontalDivider()
            InfoLine(stringResource(R.string.last_command_label), stringResource(label))
        }
    }
    Panel {
        cloud.lampFeedback?.let { InfoLine("灯态回读", it) }
        Text(stringResource(R.string.command_section_ambient), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { cloud.sendCommand(VehicleCommand.AmbientStrip(true), R.string.light_on) },
                enabled = enabled,
            ) { Text(stringResource(R.string.light_on)) }
            OutlinedButton(
                onClick = { cloud.sendCommand(VehicleCommand.AmbientStrip(false), R.string.light_off) },
                enabled = enabled,
            ) { Text(stringResource(R.string.light_off)) }
        }
    }
    Panel {
        Text(stringResource(R.string.command_section_power), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { cloud.sendCommand(VehicleCommand.CarEnable(true), R.string.power_arm) },
                enabled = enabled,
            ) { Text(stringResource(R.string.power_arm)) }
            OutlinedButton(
                onClick = { cloud.sendCommand(VehicleCommand.CarEnable(false), R.string.power_estop) },
                enabled = enabled,
            ) { Text(stringResource(R.string.power_estop)) }
        }
    }
    Panel {
        Text(stringResource(R.string.command_section_motion), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    cloud.sendCommand(VehicleCommand.VehicleMotion(40, 0, 300), R.string.motion_forward)
                },
                enabled = enabled,
            ) { Text(stringResource(R.string.motion_forward)) }
            OutlinedButton(
                onClick = {
                    cloud.sendCommand(VehicleCommand.VehicleMotion(-40, 0, 300), R.string.motion_reverse)
                },
                enabled = enabled,
            ) { Text(stringResource(R.string.motion_reverse)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    cloud.sendCommand(VehicleCommand.VehicleMotion(0, -60, 300), R.string.motion_left)
                },
                enabled = enabled,
            ) { Text(stringResource(R.string.motion_left)) }
            OutlinedButton(
                onClick = {
                    cloud.sendCommand(VehicleCommand.VehicleMotion(0, 60, 300), R.string.motion_right)
                },
                enabled = enabled,
            ) { Text(stringResource(R.string.motion_right)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    cloud.sendCommand(VehicleCommand.VehicleMotion(0, 0, 100), R.string.motion_stop)
                },
                enabled = enabled,
            ) { Text(stringResource(R.string.motion_stop)) }
        }
    }
    Panel {
        Text(stringResource(R.string.command_section_actuator), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    cloud.sendCommand(
                        VehicleCommand.ActuatorAction(ActuatorMode.LOAD, false),
                        R.string.actuator_load,
                    )
                },
                enabled = enabled,
            ) { Text(stringResource(R.string.actuator_load)) }
            OutlinedButton(
                onClick = {
                    cloud.sendCommand(
                        VehicleCommand.ActuatorAction(ActuatorMode.DUMP, false),
                        R.string.actuator_dump,
                    )
                },
                enabled = enabled,
            ) { Text(stringResource(R.string.actuator_dump)) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    cloud.sendCommand(
                        VehicleCommand.ActuatorAction(ActuatorMode.ALARM, true),
                        R.string.actuator_alarm,
                    )
                },
                enabled = enabled,
            ) { Text(stringResource(R.string.actuator_alarm)) }
            OutlinedButton(
                onClick = {
                    cloud.sendCommand(
                        VehicleCommand.ActuatorAction(ActuatorMode.IDLE, false),
                        R.string.actuator_idle,
                    )
                },
                enabled = enabled,
            ) { Text(stringResource(R.string.actuator_idle)) }
        }
    }
    Panel {
        Text(stringResource(R.string.command_section_buzzer), style = MaterialTheme.typography.titleMedium)
        val reading = cloud.telemetry
        val buzzerStatus = when {
            reading?.buzzerAlarmActive == true -> R.string.buzzer_alarm_active
            reading?.buzzerActive == true -> R.string.buzzer_active
            reading?.buzzerActive == false -> R.string.buzzer_inactive
            else -> R.string.buzzer_unknown
        }
        InfoLine(
            stringResource(if (cloud.cloudMode) R.string.buzzer_readback else R.string.buzzer_simulated),
            stringResource(buzzerStatus),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { cloud.sendCommand(VehicleCommand.BuzzerControl(true), R.string.buzzer_on) },
                enabled = enabled,
            ) { Text(stringResource(R.string.buzzer_on)) }
            OutlinedButton(
                onClick = { cloud.sendCommand(VehicleCommand.BuzzerControl(false), R.string.buzzer_off) },
                enabled = enabled,
            ) { Text(stringResource(R.string.buzzer_off)) }
        }
    }
    Panel {
        Text(stringResource(R.string.command_section_policy), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = {
                    cloud.sendCommand(
                        VehicleCommand.EdgePolicy(
                            autoHeadlight = true,
                            autoFan = true,
                            speedLimitPct = 100,
                        ),
                        R.string.policy_default,
                    )
                },
                enabled = enabled,
            ) { Text(stringResource(R.string.policy_default)) }
            OutlinedButton(
                onClick = {
                    cloud.sendCommand(
                        VehicleCommand.EdgePolicy(
                            autoHeadlight = true,
                            autoFan = true,
                            speedLimitPct = 40,
                        ),
                        R.string.policy_slow,
                    )
                },
                enabled = enabled,
            ) { Text(stringResource(R.string.policy_slow)) }
        }
    }
}

@Composable
private fun commandStatus(cloud: VehicleCloudViewModel): String {
    val statusRes = cloud.commandStatus
    if (statusRes == R.string.command_rejected) {
        return stringResource(statusRes, cloud.commandResultCode ?: 0)
    }
    val message = stringResource(statusRes)
    val http = cloud.commandHttpStatus
        ?: return message
    return if (statusRes == R.string.cloud_auth_error) message
    else stringResource(R.string.command_http_status, message, http)
}

@Composable
private fun SettingsPanel(cloud: VehicleCloudViewModel, onImport: () -> Unit) {
    Panel {
        InfoLine(
            stringResource(R.string.data_source),
            stringResource(if (cloud.cloudMode) R.string.cloud_source else R.string.local_samples),
        )
        HorizontalDivider()
        InfoLine(stringResource(R.string.cloud_connection), cloudStatus(cloud))
        HorizontalDivider()
        InfoLine(stringResource(R.string.truck_id), cloud.truckId)
        HorizontalDivider()
        InfoLine(
            stringResource(R.string.twin_url),
            cloud.twinServerUrl.ifEmpty { stringResource(R.string.not_configured) },
        )
        HorizontalDivider()
        InfoLine(
            stringResource(R.string.twin_status),
            twinStatus(cloud),
        )
        cloud.twinMode?.let { mode ->
            HorizontalDivider()
            InfoLine(stringResource(R.string.twin_mode), mode)
        }
        cloud.config?.let { config ->
            HorizontalDivider()
            InfoLine(stringResource(R.string.device_id), config.deviceId)
        }
        Text(
            text = stringResource(R.string.config_persisted),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Panel {
        Button(onClick = onImport, enabled = !cloud.busy) {
            Text(stringResource(R.string.cloud_import))
        }
        if (cloud.cloudMode) {
            OutlinedButton(onClick = cloud::useSamples, enabled = !cloud.busy) {
                Text(stringResource(R.string.cloud_use_samples))
            }
        }
        if (cloud.config?.twinServerUrl?.isNotEmpty() == true) {
            OutlinedButton(onClick = cloud::refreshTwin, enabled = !cloud.busy) {
                Text(stringResource(R.string.twin_refresh))
            }
        }
    }
}

@Composable
private fun cloudStatus(cloud: VehicleCloudViewModel): String {
    val message = stringResource(cloud.status)
    val status = cloud.httpStatus ?: return message
    return if (cloud.status == R.string.cloud_auth_error) message
    else stringResource(R.string.cloud_http_status, message, status)
}

@Composable
private fun twinStatus(cloud: VehicleCloudViewModel): String {
    val message = stringResource(cloud.twinStatus)
    val status = cloud.twinHttpStatus ?: return message
    return stringResource(R.string.twin_http_status, message, status)
}

@Composable
private fun Panel(content: @Composable () -> Unit) {
    Surface(modifier = Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun InfoLine(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        Text(
            text = value,
            modifier = Modifier.weight(2f),
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

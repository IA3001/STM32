package com.miningtruck.experiment.hmi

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
                    DashboardContent(page, cloud, importConfiguration, Modifier.weight(1f))
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    DashboardContent(page, cloud, importConfiguration, Modifier.weight(1f))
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
    onImport: () -> Unit,
    modifier: Modifier,
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        key(page) {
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
                cloud.currentTask?.let { task ->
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
                                text = "${task.taskId} · ${task.status}",
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                style = MaterialTheme.typography.titleMedium,
                            )
                        }
                    }
                }
                when (page) {
                    DashboardPage.Vision -> VisionPanel(cloud)
                    DashboardPage.Status -> StatusPanel(cloud)
                    DashboardPage.Controls -> ControlsPanel(cloud)
                    DashboardPage.Settings -> SettingsPanel(cloud, onImport)
                }
            }
        }
    }
}

@Composable
private fun VisionPanel(cloud: VehicleCloudViewModel) {
    Panel {
        Text(
            text = stringResource(R.string.vision_banner),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.primaryContainer,
        ) {
            Text(
                text = cloud.visionAlert ?: stringResource(R.string.vision_no_alert),
                modifier = Modifier.padding(16.dp),
                style = MaterialTheme.typography.titleMedium,
            )
        }
    }
    Panel {
        Text(
            text = stringResource(R.string.vision_scenario),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ScenarioButton("ADAS", R.string.scenario_adas, cloud)
            ScenarioButton("DMS", R.string.scenario_dms, cloud)
            ScenarioButton("HELMET", R.string.scenario_helmet, cloud)
        }
        Text(
            text = stringResource(R.string.vision_scenario_pending),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
    Panel {
        Text(
            text = stringResource(R.string.vision_frame_source),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FrameSourceButton("camera", R.string.frame_camera, cloud)
            FrameSourceButton("sample", R.string.frame_sample, cloud)
        }
    }
}

@Composable
private fun ScenarioButton(key: String, @StringRes label: Int, cloud: VehicleCloudViewModel) {
    val active = cloud.visionScenario == key
    if (active) {
        Button(onClick = { cloud.selectScenario(key) }) { Text(stringResource(label)) }
    } else {
        OutlinedButton(onClick = { cloud.selectScenario(key) }) { Text(stringResource(label)) }
    }
}

@Composable
private fun FrameSourceButton(key: String, @StringRes label: Int, cloud: VehicleCloudViewModel) {
    val active = cloud.frameSource == key
    if (active) {
        Button(onClick = { cloud.selectFrameSource(key) }) { Text(stringResource(label)) }
    } else {
        OutlinedButton(onClick = { cloud.selectFrameSource(key) }) { Text(stringResource(label)) }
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
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCard(stringResource(R.string.temperature), temperature, Modifier.weight(1f))
            MetricCard(stringResource(R.string.humidity), humidity, Modifier.weight(1f))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MetricCard(
                label = stringResource(R.string.light_pct),
                value = stringResource(R.string.percent_value, reading.lightPct),
                modifier = Modifier.weight(1f),
            )
            MetricCard(
                label = stringResource(R.string.speed_pct),
                value = stringResource(R.string.percent_value, reading.speedPct),
                modifier = Modifier.weight(1f),
            )
        }
        Panel {
            InfoLine(
                stringResource(R.string.ambient_light),
                stringResource(if (reading.ambientOn) R.string.value_on else R.string.value_off),
            )
            HorizontalDivider()
            InfoLine(
                stringResource(R.string.motor_armed),
                stringResource(if (reading.motorArmed) R.string.value_armed else R.string.value_locked),
            )
            HorizontalDivider()
            InfoLine(
                stringResource(R.string.fan_pct),
                stringResource(R.string.percent_value, reading.fanPct),
            )
            HorizontalDivider()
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
        cloud.commandLabelRes?.let { label ->
            HorizontalDivider()
            InfoLine(stringResource(R.string.last_command_label), stringResource(label))
        }
    }
    Panel {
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

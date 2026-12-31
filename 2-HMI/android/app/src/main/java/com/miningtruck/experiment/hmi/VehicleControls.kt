package com.miningtruck.experiment.hmi

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun ControlsPanel(cloud: VehicleCloudViewModel) {
    var showDetails by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = showDetails) { showDetails = false }

    BoxWithConstraints(Modifier.widthIn(max = 1320.dp).fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale
        val sideBySide = maxWidth >= 840.dp && maxWidth > maxHeight
        val compact = maxHeight < (if (sideBySide) 580.dp else 870.dp) * fontScale
        val spacing = if (compact) 8.dp else 12.dp
        val actionHeight = if (compact) 48.dp else 60.dp
        val driveHeight = if (compact) 52.dp else 72.dp
        val pairedFunctions = maxWidth >= (if (sideBySide) 1040.dp else 490.dp)
        val managedDrive = cloud.fieldDriveClient
        val readback = controlsReadback(cloud)

        Column(
            Modifier.fillMaxSize().padding(horizontal = spacing, vertical = spacing),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.controls_title),
                    modifier = Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmall,
                )
                if (managedDrive != null) {
                    Text(
                        "${cloud.truckId}  ·  实车台架  ·  仅支持人工驾驶",
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
                OutlinedButton(
                    onClick = { showDetails = !showDetails },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(if (showDetails) R.string.controls_hide_details else R.string.overview_details))
                }
            }
            val secondary: @Composable (Modifier) -> Unit = { modifier ->
                if (showDetails) {
                    ControlsDetails(cloud, readback, modifier.fillMaxHeight())
                } else {
                    VehicleFunctions(cloud, pairedFunctions, actionHeight, spacing, modifier)
                }
            }
            if (managedDrive == null) {
                CommandReadings(cloud, readback)
                ControlColumns(sideBySide, spacing, { TwinRequiredDriveGate(it) }, secondary)
            } else {
                key(managedDrive) {
                    FieldDrivePanel(
                        managedDrive, cloud.drivePairing, cloud::stopFieldDrive, driveHeight, sideBySide, spacing,
                        alarmTestActive = cloud.alarmTestActive,
                        refreshTelemetry = cloud::refresh,
                    ) {
                        Column(it, verticalArrangement = Arrangement.spacedBy(spacing)) {
                            CommandReadings(cloud, readback)
                            secondary(Modifier.fillMaxWidth().weight(1f, fill = false))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ControlColumns(
    sideBySide: Boolean,
    spacing: Dp,
    drive: @Composable (Modifier) -> Unit,
    secondary: @Composable (Modifier) -> Unit,
) {
    if (sideBySide) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
            drive(Modifier.weight(2f))
            secondary(Modifier.weight(3f))
        }
    } else {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(spacing)) {
            drive(Modifier.fillMaxWidth())
            secondary(Modifier.fillMaxWidth().weight(1f, fill = false))
        }
    }
}

@Composable
private fun TwinRequiredDriveGate(modifier: Modifier) {
    ControlSurface(modifier) {
        SectionTitle(R.string.controls_drive)
        Text(
            "未连接完整孪生服务，驾驶已锁定。请先导入配置并连接 8000 端口的 Twin Server。",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun CommandReadings(cloud: VehicleCloudViewModel, @StringRes readback: Int) {
    val target = if (cloud.cloudMode) cloud.truckId else cloud.telemetry?.deviceId ?: cloud.truckId
    val lastCommand = cloud.commandLabelRes
    ControlSurface {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (cloud.fieldDriveAvailable) "车辆功能回执" else stringResource(R.string.controls_target, target),
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.titleSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                stringResource(if (cloud.cloudMode) R.string.cloud_source else R.string.controls_sample_mode),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
            )
        }
        HorizontalDivider()
        Row(
            Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ControlReading(
                R.string.last_command_label,
                stringResource(lastCommand ?: R.string.controls_no_command),
                Modifier.weight(1f),
            )
            ControlReading(
                R.string.command_status_label,
                commandStatus(cloud, compact = true),
                Modifier.weight(1f),
            )
            ControlReading(
                R.string.command_readback_label,
                stringResource(shortReadback(readback)),
                Modifier.weight(1f),
            )
        }
    }
}

@Composable
internal fun ControlSurface(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier, shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
    }
}

@Composable
private fun ControlReading(@StringRes label: Int, value: String, modifier: Modifier) {
    Column(modifier.semantics(mergeDescendants = true) {}) {
        Text(
            stringResource(label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            minLines = 2,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DriveControls(cloud: VehicleCloudViewModel, actionHeight: Dp, modifier: Modifier) {
    val reading = cloud.telemetry
    val interlocked = reading?.safetyHold == true || cloud.currentTask?.status == SAFETY_HOLD
    val interlockStatus = when {
        interlocked -> R.string.overview_safety_hold
        reading == null -> R.string.overview_safety_unknown
        else -> R.string.overview_safety_clear
    }
    val lockStatus = when (reading?.motorArmed) {
        true -> R.string.overview_power_unlocked
        false -> R.string.overview_power_locked
        null -> R.string.overview_power_unknown
    }

    DisposableEffect(cloud) {
        onDispose { cloud.stopContinuousMotion() }
    }
    val motionEnabled = cloud.canCommand || cloud.continuousMotionActive

    ControlSurface(modifier) {
        SectionTitle(R.string.controls_drive)
        Row(
            Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(interlockStatus),
                Modifier.weight(1f),
                style = MaterialTheme.typography.bodyMedium,
                color = if (interlocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                minLines = 2,
                maxLines = 2,
            )
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text(
                    stringResource(lockStatus),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    stringResource(
                        R.string.controls_speed,
                        reading?.let { stringResource(R.string.percent_value, it.speedPct) } ?: "—",
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (cloud.continuousMotionActive) {
            Text(
                stringResource(R.string.controls_motion_running),
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.labelLarge,
            )
        }

        DirectionPad(actionHeight, motionEnabled, onDirection = { direction ->
            cloud.startContinuousMotion(direction.motion(40, 60), direction.label)
        }) {
            ControlButton(
                stop.buttonLabel,
                stop.icon,
                actionHeight,
                Modifier.weight(1f),
                motionEnabled,
                tone = CommandTone.Stop,
            ) {
                cloud.stopContinuousMotion()
            }
        }
        HorizontalDivider(Modifier.padding(vertical = 2.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CommandButton(cloud, parkAndLock, actionHeight, Modifier.weight(3f), tone = CommandTone.Lock)
            CommandButton(cloud, unlock, actionHeight, Modifier.weight(2f))
        }
    }
}

@Composable
internal fun DirectionPad(
    height: Dp,
    enabled: Boolean,
    onDirection: (DriveDirection) -> Unit,
    center: @Composable RowScope.() -> Unit,
) {
    @Composable
    fun RowScope.directionButton(direction: DriveDirection) {
        ControlButton(direction.label, direction.icon, height, Modifier.weight(1f), enabled) {
            onDirection(direction)
        }
    }
    val row = Modifier.widthIn(max = 440.dp).fillMaxWidth()
    val gap = Arrangement.spacedBy(6.dp)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = gap) {
        Row(row, horizontalArrangement = gap) {
            Box(Modifier.weight(1f))
            directionButton(DriveDirection.Forward)
            Box(Modifier.weight(1f))
        }
        Row(row, horizontalArrangement = gap, verticalAlignment = Alignment.CenterVertically) {
            directionButton(DriveDirection.Left)
            center()
            directionButton(DriveDirection.Right)
        }
        Row(row, horizontalArrangement = gap) {
            Box(Modifier.weight(1f))
            directionButton(DriveDirection.Reverse)
            Box(Modifier.weight(1f))
        }
    }
}

@Composable
private fun VehicleFunctions(
    cloud: VehicleCloudViewModel,
    paired: Boolean,
    actionHeight: Dp,
    spacing: Dp,
    modifier: Modifier,
) {
    val reading = cloud.telemetry
    val ambientStatus = when (reading?.ambientOn) {
        true -> R.string.value_on
        false -> R.string.value_off
        null -> R.string.controls_unknown
    }
    val actuator = actuatorActions(cloud.managedAlarm)
    val sound = cloud.soundReading
    val buzzerStatus = when {
        sound?.buzzerAlarmActive == true && sound.buzzerEnabled == true -> R.string.buzzer_both_active
        sound?.buzzerAlarmActive == true && sound.buzzerActive == true -> R.string.buzzer_alarm_active
        sound?.buzzerAlarmActive == true && sound.buzzerActive == false -> R.string.buzzer_alarm_muted
        sound?.buzzerActive == true -> R.string.buzzer_active
        sound?.buzzerActive == false -> R.string.buzzer_inactive
        else -> R.string.buzzer_unknown
    }
    val actuatorStatus = when (sound?.actuatorMode) {
        ActuatorMode.IDLE -> if (cloud.alarmTestActive) {
            R.string.alarm_testing
        } else {
            R.string.overview_actuator_idle
        }
        ActuatorMode.LOAD -> R.string.overview_loading
        ActuatorMode.DUMP -> R.string.overview_dumping
        ActuatorMode.ALARM -> if (cloud.managedAlarm) R.string.alarm_safety_hold else R.string.overview_actuator_alarm
        null -> R.string.controls_unknown
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing)) {
        if (paired) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing)) {
                    FunctionGroup(cloud, R.string.command_section_ambient, ambientStatus, ambient, actionHeight)
                    FunctionGroup(cloud, R.string.command_section_buzzer, buzzerStatus, buzzer, actionHeight)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(spacing)) {
                    FunctionGroup(cloud, R.string.command_section_actuator, actuatorStatus, actuator, actionHeight)
                    FunctionGroup(cloud, R.string.command_section_policy, null, policy, actionHeight)
                }
            }
        } else {
            FunctionGroup(cloud, R.string.command_section_ambient, ambientStatus, ambient, actionHeight)
            FunctionGroup(cloud, R.string.command_section_actuator, actuatorStatus, actuator, actionHeight)
            FunctionGroup(cloud, R.string.command_section_buzzer, buzzerStatus, buzzer, actionHeight)
            FunctionGroup(cloud, R.string.command_section_policy, null, policy, actionHeight)
        }
    }
}

@Composable
private fun FunctionGroup(
    cloud: VehicleCloudViewModel,
    @StringRes title: Int,
    @StringRes state: Int?,
    actions: List<ControlAction>,
    actionHeight: Dp,
) {
    ControlSurface(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SectionTitle(title, Modifier.weight(1f))
            state?.let {
                Text(
                    stringResource(it),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        actions.chunked(2).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                row.forEach { action ->
                    CommandButton(cloud, action, actionHeight, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(@StringRes title: Int, modifier: Modifier = Modifier) {
    Text(
        stringResource(title),
        modifier.semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
    )
}

@Composable
private fun CommandButton(
    cloud: VehicleCloudViewModel,
    action: ControlAction,
    height: Dp,
    modifier: Modifier,
    tone: CommandTone = CommandTone.Standard,
) {
    val awaitingVehicle = action.label == R.string.actuator_alarm && cloud.cloudMode && cloud.telemetry == null
    ControlButton(action.buttonLabel, action.icon, height, modifier, cloud.canCommand && !awaitingVehicle, tone) {
        cloud.sendCommand(action.command, action.label)
    }
}

@Composable
internal fun ControlButton(
    @StringRes label: Int,
    @DrawableRes icon: Int?,
    height: Dp,
    modifier: Modifier,
    enabled: Boolean,
    tone: CommandTone = CommandTone.Standard,
    onClick: () -> Unit,
) {
    val size = modifier.heightIn(min = height)
    val padding = PaddingValues(horizontal = 6.dp, vertical = 6.dp)
    val content: @Composable RowScope.() -> Unit = {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Icon(painterResource(it), contentDescription = null, Modifier.size(20.dp)) }
            Text(
                stringResource(label),
                style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center,
            )
        }
    }
    if (tone == CommandTone.Standard) {
        OutlinedButton(
            onClick = onClick,
            modifier = size,
            enabled = enabled,
            colors = ButtonDefaults.outlinedButtonColors(
                disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.56f),
            ),
            shape = MaterialTheme.shapes.medium,
            contentPadding = padding,
            content = content,
        )
    } else {
        val colors = if (tone == CommandTone.Lock) {
            ButtonDefaults.buttonColors(containerColor = Color(0xFFA72E35), contentColor = Color.White)
        } else {
            ButtonDefaults.buttonColors(containerColor = Color(0xFFFFCE82), contentColor = Color(0xFF332207))
        }
        Button(
            onClick = onClick,
            modifier = size,
            enabled = enabled,
            shape = MaterialTheme.shapes.medium,
            colors = colors,
            contentPadding = padding,
            content = content,
        )
    }
}

@Composable
private fun ControlsDetails(cloud: VehicleCloudViewModel, @StringRes readback: Int, modifier: Modifier) {
    ControlSurface(modifier) {
        SectionTitle(R.string.controls_details_title)
        HorizontalDivider()
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            DetailReading(R.string.truck_id, cloud.truckId)
            (cloud.config?.deviceId ?: cloud.telemetry?.deviceId)?.let { DetailReading(R.string.device_id, it) }
            if (cloud.cloudMode) {
                val shadowStatus = stringResource(cloud.status)
                DetailReading(
                    R.string.overview_query_status,
                    cloud.httpStatus?.let { stringResource(R.string.cloud_http_status, shadowStatus, it) } ?: shadowStatus,
                )
            }
            DetailReading(R.string.last_command_label, stringResource(cloud.commandLabelRes ?: R.string.controls_no_command))
            DetailReading(R.string.command_status_label, commandStatus(cloud, compact = false))
            DetailReading(R.string.command_readback_label, stringResource(readback))
            DetailReading(
                if (cloud.cloudMode) R.string.overview_reported_at else R.string.sampled_at,
                cloud.telemetry?.sampledAt ?: stringResource(R.string.controls_unknown),
            )
            cloud.telemetry?.let {
                DetailReading(R.string.command_section_ambient, stringResource(if (it.ambientOn) R.string.value_on else R.string.value_off))
            }
            cloud.currentTask?.let {
                DetailReading(R.string.task_id_label, it.taskId)
                DetailReading(R.string.task_status_label, it.status)
            }
        }
    }
}

@Composable
private fun DetailReading(@StringRes label: Int, value: String) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun commandStatus(cloud: VehicleCloudViewModel, compact: Boolean): String {
    val status = cloud.commandStatus
    if (status == R.string.command_rejected) {
        if (compact && cloud.commandResultCode == 2) {
            val reading = cloud.soundReading
            when (cloud.commandLabelRes) {
                R.string.actuator_idle, R.string.alarm_test -> {
                    if (reading?.safetyHold == true) return stringResource(R.string.alarm_safety_hold)
                    if (reading?.motorArmed == true) return stringResource(R.string.alarm_lock_first)
                    if (reading?.actuatorMode == ActuatorMode.LOAD || reading?.actuatorMode == ActuatorMode.DUMP) {
                        return stringResource(R.string.alarm_idle_first)
                    }
                }
            }
        }
        return stringResource(
            if (compact) R.string.controls_rejected else status,
            cloud.commandResultCode ?: 0,
        )
    }
    if (compact) {
        return stringResource(
            when (status) {
                R.string.command_waiting -> R.string.controls_waiting
                R.string.command_confirmed -> R.string.controls_confirmed
                R.string.command_simulated_confirmed -> R.string.controls_simulated_confirmed
                R.string.command_unconfirmed, R.string.ambient_unconfirmed -> R.string.controls_unconfirmed
                R.string.command_timeout -> R.string.controls_timeout
                R.string.command_forbidden -> R.string.controls_forbidden
                R.string.cloud_auth_error -> R.string.controls_auth_error
                R.string.cloud_device_not_found -> R.string.controls_device_not_found
                R.string.cloud_request_error -> R.string.controls_command_error
                else -> status
            },
        )
    }
    val message = stringResource(status)
    return cloud.commandHttpStatus?.let { stringResource(R.string.command_http_status, message, it) } ?: message
}

@StringRes
private fun controlsReadback(cloud: VehicleCloudViewModel): Int {
    val status = cloud.commandReadbackStatus
    if (!cloud.cloudMode) return status
    if (cloud.commandLabelRes == null && cloud.status == R.string.cloud_loading) return R.string.overview_querying

    return when (cloud.commandLabelRes) {
        R.string.light_on, R.string.light_off -> cloud.ambientReadbackStatus ?: status
        R.string.policy_default, R.string.policy_slow -> when {
            status == R.string.command_readback_confirmed -> R.string.controls_sample_received
            status == R.string.command_readback_pending && cloud.canCommand -> R.string.command_readback_no_fresh_sample
            else -> status
        }
        else -> status
    }
}

@StringRes
private fun shortReadback(@StringRes status: Int): Int = when (status) {
    R.string.command_readback_pending -> R.string.controls_readback_waiting
    R.string.command_readback_no_fresh_sample -> R.string.controls_no_fresh_sample
    R.string.command_readback_confirmed -> R.string.controls_readback_match
    R.string.command_readback_mismatch -> R.string.controls_readback_mismatch
    R.string.command_readback_motion_not_observed -> R.string.controls_motion_not_observed
    R.string.command_readback_unavailable -> R.string.controls_readback_unavailable
    else -> status
}

internal enum class CommandTone { Standard, Stop, Lock }

private data class ControlAction(
    val command: VehicleCommand,
    @get:StringRes val label: Int,
    @get:DrawableRes val icon: Int? = null,
    @get:StringRes val buttonLabel: Int = label,
)

internal enum class DriveDirection(
    @get:StringRes val label: Int,
    @get:DrawableRes val icon: Int,
    private val longitudinal: Int,
    private val lateral: Int,
) {
    Forward(R.string.motion_forward, R.drawable.control_forward, 1, 0),
    Reverse(R.string.motion_reverse, R.drawable.control_reverse, -1, 0),
    Left(R.string.motion_left, R.drawable.control_left, 0, -1),
    Right(R.string.motion_right, R.drawable.control_right, 0, 1);

    fun motion(throttle: Int, steer: Int) = VehicleCommand.VehicleMotion(longitudinal * throttle, lateral * steer)
}

private val stop = ControlAction(VehicleCommand.VehicleMotion(0, 0), R.string.motion_stop, R.drawable.control_stop)
private val parkAndLock = ControlAction(VehicleCommand.CarEnable(false), R.string.power_estop, R.drawable.control_lock)
private val unlock = ControlAction(VehicleCommand.CarEnable(true), R.string.power_arm, R.drawable.control_unlock)
private val ambient = listOf(
    ControlAction(VehicleCommand.AmbientStrip(true), R.string.light_on, R.drawable.control_light_on),
    ControlAction(VehicleCommand.AmbientStrip(false), R.string.light_off, R.drawable.control_light_off),
)
private fun actuatorActions(managed: Boolean) = listOf(
    ControlAction(VehicleCommand.ActuatorAction(ActuatorMode.LOAD, false), R.string.actuator_load, R.drawable.control_load, R.string.overview_loading),
    ControlAction(VehicleCommand.ActuatorAction(ActuatorMode.DUMP, false), R.string.actuator_dump, R.drawable.control_dump, R.string.overview_dumping),
    if (managed) {
        ControlAction(VehicleCommand.ActuatorAction(ActuatorMode.IDLE, true), R.string.alarm_test, R.drawable.control_alarm)
    } else {
        ControlAction(VehicleCommand.ActuatorAction(ActuatorMode.ALARM, true), R.string.actuator_alarm, R.drawable.control_alarm, R.string.controls_alarm)
    },
    ControlAction(VehicleCommand.ActuatorAction(ActuatorMode.IDLE, false), R.string.actuator_idle, R.drawable.control_clear_alarm, R.string.controls_clear_alarm),
)
private val buzzer = listOf(
    ControlAction(VehicleCommand.BuzzerControl(true), R.string.buzzer_on, R.drawable.control_buzzer_on),
    ControlAction(VehicleCommand.BuzzerControl(false), R.string.buzzer_off, R.drawable.control_buzzer_off),
)
private val policy = listOf(
    ControlAction(VehicleCommand.EdgePolicy(autoHeadlight = true, autoFan = true, speedLimitPct = 100), R.string.policy_default, buttonLabel = R.string.controls_policy_default),
    ControlAction(VehicleCommand.EdgePolicy(autoHeadlight = true, autoFan = true, speedLimitPct = 40), R.string.policy_slow, buttonLabel = R.string.controls_policy_slow),
)

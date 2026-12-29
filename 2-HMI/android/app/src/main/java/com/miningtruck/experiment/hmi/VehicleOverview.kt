package com.miningtruck.experiment.hmi

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.math.abs

internal const val SAFETY_HOLD = "SAFETY_HOLD"
private val reportTimeFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss").withZone(ZoneOffset.UTC)
private val taskStages = listOf(
    "TO_LOAD" to R.string.overview_to_load,
    "LOADING" to R.string.overview_loading,
    "HAULING" to R.string.overview_hauling,
    "DUMPING" to R.string.overview_dumping,
    "COMPLETED" to R.string.overview_completed,
)

@Composable
internal fun VehicleOverview(cloud: VehicleCloudViewModel) {
    LifecycleResumeEffect(cloud) {
        cloud.setOverviewInForeground(true)
        onPauseOrDispose { cloud.setOverviewInForeground(false) }
    }
    var showDetails by rememberSaveable { mutableStateOf(false) }
    val reading = cloud.telemetry
    val task = cloud.currentTask
    val held = reading?.safetyHold == true || task?.status == SAFETY_HOLD

    BoxWithConstraints(Modifier.widthIn(max = 1360.dp).fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale
        val compact = maxHeight < 540.dp * fontScale
        val sideBySide = maxWidth >= 540.dp && maxWidth > maxHeight
        val singleRowHeader = maxWidth >= 880.dp * fontScale
        val titleWithActions = maxWidth >= 500.dp * fontScale
        val spacing = if (compact) 6.dp else 12.dp
        Column(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = spacing),
            verticalArrangement = Arrangement.spacedBy(spacing),
        ) {
            OverviewHeader(cloud, singleRowHeader, titleWithActions)
            val cockpit = Modifier.weight(1f, fill = false).heightIn(max = if (sideBySide) 420.dp else 520.dp)
            if (sideBySide) {
                Row(cockpit.fillMaxWidth().fillMaxHeight(), horizontalArrangement = Arrangement.spacedBy(spacing)) {
                    PowerPanel(reading, held, compact, Modifier.weight(2f).fillMaxHeight())
                    EnvironmentGrid(reading, compact, Modifier.weight(3f).fillMaxHeight())
                }
            } else {
                Column(cockpit.fillMaxWidth().fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(spacing)) {
                    PowerPanel(reading, held, compact, Modifier.weight(4f).fillMaxWidth())
                    EnvironmentGrid(reading, compact, Modifier.weight(5f).fillMaxWidth())
                }
            }
            StateStrip(reading, cloud.lampFeedback)
            TaskStrip(task, held, onDetails = { showDetails = true })
        }
    }
    if (showDetails) OverviewDetails(cloud, onClose = { showDetails = false })
}

@Composable
private fun OverviewHeader(cloud: VehicleCloudViewModel, singleRow: Boolean, titleWithActions: Boolean) {
    val title: @Composable () -> Unit = {
        Text(
            text = stringResource(R.string.status_title),
            modifier = Modifier.semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
        )
    }
    if (singleRow) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            title()
            QueryStatus(cloud, Modifier.weight(1f))
            ReportTime(cloud.telemetry, cloud.cloudMode)
            RefreshActions(cloud)
        }
    } else {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (titleWithActions) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    title()
                    RefreshActions(cloud)
                }
            } else {
                title()
                RefreshActions(cloud)
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                QueryStatus(cloud, Modifier.weight(1f))
                ReportTime(cloud.telemetry, cloud.cloudMode, Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun QueryStatus(cloud: VehicleCloudViewModel, modifier: Modifier = Modifier) {
    val label = when (cloud.status) {
        R.string.cloud_loading -> R.string.overview_querying
        R.string.cloud_connected -> R.string.overview_query_ok
        R.string.cloud_stale -> R.string.cloud_stale
        R.string.cloud_no_reading -> R.string.overview_query_empty
        R.string.cloud_auth_error -> R.string.overview_auth_error
        R.string.cloud_shadow_config_error, R.string.cloud_device_not_found, R.string.cloud_invalid_config ->
            R.string.overview_config_error
        R.string.cloud_request_error -> R.string.overview_query_failed
        else -> cloud.status
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            stringResource(if (cloud.cloudMode) R.string.cloud_source else R.string.local_samples),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (cloud.cloudMode) Text(stringResource(label), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ReportTime(reading: VehicleTelemetry?, cloudMode: Boolean, modifier: Modifier = Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            stringResource(if (cloudMode) R.string.overview_reported_at else R.string.sampled_at),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            shadowTime(reading?.sampledAt)?.let(reportTimeFormat::format) ?: reading?.sampledAt ?: "—",
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun RefreshActions(cloud: VehicleCloudViewModel) {
    if (!cloud.cloudMode) {
        Button(onClick = cloud::nextSample) { Text(stringResource(R.string.next_sample)) }
        return
    }
    var expanded by remember { mutableStateOf(false) }
    val refreshIconColor = MaterialTheme.colorScheme.onPrimary
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = cloud::refresh, enabled = !cloud.shadowQueryRunning) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
                    if (cloud.shadowQueryRunning) {
                        CircularProgressIndicator(Modifier.fillMaxSize(), strokeWidth = 2.dp)
                    } else {
                        Canvas(Modifier.fillMaxSize()) {
                            val inset = 2.dp.toPx()
                            val stroke = 1.5.dp.toPx()
                            drawArc(
                                color = refreshIconColor,
                                startAngle = 0f,
                                sweepAngle = 290f,
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = Size(size.width - 2 * inset, size.height - 2 * inset),
                                style = Stroke(stroke, cap = StrokeCap.Round),
                            )
                            val tip = Offset(size.width - inset, inset)
                            drawLine(refreshIconColor, tip, tip.copy(x = size.width / 2), stroke, StrokeCap.Round)
                            drawLine(refreshIconColor, tip, tip.copy(y = size.height / 2), stroke, StrokeCap.Round)
                        }
                    }
                }
                Text(stringResource(R.string.cloud_refresh))
            }
        }
        Box {
            OutlinedButton(onClick = { expanded = true }) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.overview_auto_refresh, intervalLabel(cloud.refreshInterval)))
                    val color = MaterialTheme.colorScheme.primary
                    Canvas(Modifier.size(12.dp)) {
                        val midpoint = Offset(size.width / 2, size.height * 0.67f)
                        val stroke = 1.5.dp.toPx()
                        drawLine(color, Offset(1.dp.toPx(), size.height * 0.35f), midpoint, stroke, StrokeCap.Round)
                        drawLine(color, midpoint, Offset(size.width - 1.dp.toPx(), size.height * 0.35f), stroke, StrokeCap.Round)
                    }
                }
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                ShadowRefreshInterval.entries.forEach { interval ->
                    val active = cloud.refreshInterval == interval
                    DropdownMenuItem(
                        text = { Text(intervalLabel(interval)) },
                        modifier = Modifier.semantics { selected = active },
                        trailingIcon = { if (active) Text("✓") },
                        onClick = {
                            cloud.selectRefreshInterval(interval)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun intervalLabel(interval: ShadowRefreshInterval): String =
    if (interval == ShadowRefreshInterval.OFF) stringResource(R.string.overview_auto_off)
    else stringResource(R.string.overview_auto_seconds, interval.seconds)

@Composable
private fun PowerPanel(reading: VehicleTelemetry?, held: Boolean, compact: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val accent = if (held) colors.error else colors.primary
    val speed = reading?.speedPct
    val minimumDial = 124.dp * LocalDensity.current.fontScale
    Surface(modifier, shape = MaterialTheme.shapes.large) {
        Column(
            Modifier.fillMaxSize().padding(if (compact) 8.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(stringResource(R.string.overview_power_output), style = MaterialTheme.typography.titleMedium)
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (!compact) {
                    Canvas(Modifier.fillMaxSize()) {
                        val stroke = Stroke(8.dp.toPx(), cap = StrokeCap.Round)
                        val diameter = minOf(size.minDimension - stroke.width, 210.dp.toPx())
                        if (diameter < minimumDial.toPx()) return@Canvas
                        val origin = Offset((size.width - diameter) / 2, (size.height - diameter) / 2)
                        val arc = Size(diameter, diameter)
                        drawArc(colors.outlineVariant, 145f, 250f, false, origin, arc, style = stroke)
                        if (speed != null && speed != 0) {
                            drawArc(accent, 145f, 2.5f * abs(speed), false, origin, arc, style = stroke)
                        }
                    }
                }
                Text(
                    speed?.let { stringResource(R.string.percent_value, it) } ?: "—",
                    style = if (compact) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.displaySmall,
                    color = accent,
                )
            }
            Text(
                stringResource(when (reading?.motorArmed) {
                    true -> R.string.overview_power_unlocked
                    false -> R.string.overview_power_locked
                    null -> R.string.overview_power_unknown
                }),
                style = MaterialTheme.typography.labelLarge,
            )
            Surface(
                Modifier.fillMaxWidth(),
                color = if (held) colors.errorContainer else colors.background,
                contentColor = if (held) colors.onErrorContainer else colors.onSurfaceVariant,
                shape = MaterialTheme.shapes.small,
            ) {
                Text(
                    stringResource(when {
                        held -> R.string.overview_safety_hold
                        reading == null -> R.string.overview_safety_unknown
                        else -> R.string.overview_safety_clear
                    }),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = if (compact) 3.dp else 6.dp),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun EnvironmentGrid(reading: VehicleTelemetry?, compact: Boolean, modifier: Modifier) {
    val temp = reading?.tempC?.let { stringResource(R.string.temperature_value, it) } ?: "—"
    val humidity = reading?.humiPct?.let { stringResource(R.string.humidity_value, it) } ?: "—"
    val light = reading?.let { stringResource(R.string.percent_value, it.lightPct) } ?: "—"
    val fan = reading?.let { stringResource(R.string.percent_value, it.fanPct) } ?: "—"
    val gap = if (compact) 6.dp else 12.dp
    Column(modifier, verticalArrangement = Arrangement.spacedBy(gap)) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
            OverviewMetric(stringResource(R.string.temperature), temp, compact, Modifier.weight(1f))
            OverviewMetric(stringResource(R.string.humidity), humidity, compact, Modifier.weight(1f))
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(gap)) {
            OverviewMetric(stringResource(R.string.light_pct), light, compact, Modifier.weight(1f))
            OverviewMetric(stringResource(R.string.fan_pct), fan, compact, Modifier.weight(1f))
        }
    }
}

@Composable
private fun OverviewMetric(label: String, value: String, compact: Boolean, modifier: Modifier) {
    Surface(modifier.fillMaxHeight(), shape = MaterialTheme.shapes.large) {
        Column(
            Modifier.padding(horizontal = if (compact) 8.dp else 16.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
        ) {
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
            Text(
                value,
                color = MaterialTheme.colorScheme.primary,
                style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
            )
        }
    }
}

@Composable
private fun StateStrip(reading: VehicleTelemetry?, lampFeedback: String?) {
    val actuator = when (reading?.actuatorMode) {
        ActuatorMode.IDLE -> stringResource(R.string.overview_actuator_idle)
        ActuatorMode.LOAD -> stringResource(R.string.overview_loading)
        ActuatorMode.DUMP -> stringResource(R.string.overview_dumping)
        ActuatorMode.ALARM -> stringResource(R.string.overview_actuator_alarm)
        null -> "—"
    }
    val lamp = when (reading?.ambientOn) {
        true -> stringResource(R.string.value_on)
        false -> stringResource(R.string.value_off)
        null -> "—"
    }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.medium) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.overview_actuator_state, actuator), style = MaterialTheme.typography.labelLarge)
            Text(stringResource(R.string.overview_lamp_state, lamp), style = MaterialTheme.typography.labelLarge)
            if (lampFeedback != null) {
                Text(
                    stringResource(R.string.overview_lamp_feedback, lampFeedback),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
private fun TaskStrip(task: DispatchTask?, held: Boolean, onDetails: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val stage = if (task?.status == SAFETY_HOLD) task.heldFrom else task?.status
    val stageIndex = taskStages.indexOfFirst { it.first == stage }
    Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large) {
        Column(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        stringResource(R.string.task_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        task?.taskId ?: stringResource(R.string.task_none),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                TextButton(onClick = onDetails) { Text(stringResource(R.string.overview_details)) }
            }
            if (task != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    taskStages.forEachIndexed { index, (_, label) ->
                        val active = index == stageIndex
                        Surface(
                            modifier = Modifier.weight(1f).semantics { selected = active },
                            shape = MaterialTheme.shapes.small,
                            color = when {
                                active && held -> colors.errorContainer
                                active -> colors.primaryContainer
                                index < stageIndex -> colors.surfaceVariant
                                else -> colors.background
                            },
                            contentColor = when {
                                active && held -> colors.onErrorContainer
                                active -> colors.onPrimaryContainer
                                else -> colors.onSurfaceVariant
                            },
                        ) {
                            Text(
                                stringResource(label),
                                modifier = Modifier.padding(vertical = 6.dp),
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OverviewDetails(cloud: VehicleCloudViewModel, onClose: () -> Unit) {
    val reading = cloud.telemetry
    val task = cloud.currentTask
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.overview_details_title)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (task == null) {
                    Text(stringResource(R.string.task_none))
                } else {
                    DetailValue(stringResource(R.string.task_id_label), task.taskId)
                    DetailValue(stringResource(R.string.task_type_label), task.taskType)
                    DetailValue(stringResource(R.string.task_status_label), task.status)
                    DetailValue(stringResource(R.string.task_updated_label), task.updatedAt)
                    task.history.lastOrNull()?.let { entry ->
                        DetailValue(stringResource(R.string.task_event_label), "${entry.event} · ${entry.at}")
                    }
                }
                DetailValue(stringResource(R.string.device_id), reading?.deviceId ?: cloud.config?.deviceId)
                DetailValue(
                    stringResource(if (cloud.cloudMode) R.string.overview_reported_at else R.string.sampled_at),
                    reading?.sampledAt,
                )
                DetailValue(stringResource(R.string.lamp_mask), reading?.lampMask?.toString())
                DetailValue(stringResource(R.string.safety_hold), reading?.let {
                    stringResource(if (it.safetyHold) R.string.value_yes else R.string.value_no)
                })
                if (cloud.cloudMode) {
                    val status = stringResource(cloud.status)
                    val message = cloud.httpStatus?.let { stringResource(R.string.cloud_http_status, status, it) } ?: status
                    DetailValue(stringResource(R.string.overview_query_status), message)
                }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.overview_close)) } },
    )
}

@Composable
private fun DetailValue(label: String, value: String?) {
    Column {
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value ?: "—")
    }
}

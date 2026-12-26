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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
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
    Status(R.string.menu_status, R.string.status_title),
    Controls(R.string.menu_controls, R.string.controls_title),
    Settings(R.string.menu_settings, R.string.settings_title),
}

@Composable
internal fun VehicleDashboard(cloud: VehicleCloudViewModel) {
    var page by rememberSaveable { mutableStateOf(DashboardPage.Status) }
    var sampleIndex by rememberSaveable { mutableIntStateOf(0) }
    val reading = sampleReadings[sampleIndex]
    val nextSample = { sampleIndex = (sampleIndex + 1) % sampleReadings.size }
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
                    DashboardContent(page, reading, nextSample, cloud, importConfiguration, Modifier.weight(1f))
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    DashboardContent(page, reading, nextSample, cloud, importConfiguration, Modifier.weight(1f))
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
    reading: VehicleReading,
    onNextSample: () -> Unit,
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
                when (page) {
                    DashboardPage.Status -> StatusPanel(reading, onNextSample, cloud)
                    DashboardPage.Controls -> ControlsPanel(cloud)
                    DashboardPage.Settings -> SettingsPanel(cloud, onImport)
                }
            }
        }
    }
}

@Composable
private fun StatusPanel(sample: VehicleReading, onNextSample: () -> Unit, cloud: VehicleCloudViewModel) {
    val reading = if (cloud.cloudMode) cloud.reading else sample
    if (reading != null) {
        ReadingCards(reading)
    }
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
            Button(onClick = cloud::refresh, enabled = cloud.canRequest) {
                Text(stringResource(R.string.cloud_refresh))
            }
        } else {
            Button(onClick = onNextSample) {
                Text(stringResource(R.string.next_sample))
            }
        }
    }
}

@Composable
private fun ReadingCards(reading: VehicleReading) {
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        MetricCard(
            label = stringResource(R.string.temperature),
            value = stringResource(R.string.temperature_value, reading.temperatureC),
            modifier = Modifier.weight(1f),
        )
        MetricCard(
            label = stringResource(R.string.humidity),
            value = stringResource(R.string.humidity_value, reading.relativeHumidityPct),
            modifier = Modifier.weight(1f),
        )
    }
    Panel {
        InfoLine(stringResource(R.string.device_id), reading.deviceId)
        HorizontalDivider()
        InfoLine(stringResource(R.string.sampled_at), reading.sampledAt)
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
    Panel {
        val status = if (cloud.cloudMode) cloud.ambientStatus else R.string.vehicle_disconnected
        val message = stringResource(status)
        val httpStatus = cloud.ambientHttpStatus
        val detail = if (httpStatus == null) message else stringResource(R.string.cloud_http_status, message, httpStatus)
        InfoLine(stringResource(R.string.ambient_light), detail)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { cloud.setAmbientStrip(true) }, enabled = cloud.canRequest) {
                Text(stringResource(R.string.light_on))
            }
            OutlinedButton(onClick = { cloud.setAmbientStrip(false) }, enabled = cloud.canRequest) {
                Text(stringResource(R.string.light_off))
            }
        }
    }
}

@Composable
private fun SettingsPanel(cloud: VehicleCloudViewModel, onImport: () -> Unit) {
    Panel {
        val source = if (cloud.cloudMode) R.string.cloud_source else R.string.local_samples
        InfoLine(stringResource(R.string.data_source), stringResource(source))
        HorizontalDivider()
        InfoLine(stringResource(R.string.cloud_connection), cloudStatus(cloud))
        Button(onClick = onImport, enabled = !cloud.busy) {
            Text(stringResource(R.string.cloud_import))
        }
        if (cloud.cloudMode) {
            OutlinedButton(onClick = cloud::useSamples, enabled = !cloud.busy) {
                Text(stringResource(R.string.cloud_use_samples))
            }
        }
    }
}

@Composable
private fun cloudStatus(cloud: VehicleCloudViewModel): String {
    val message = stringResource(cloud.status)
    val status = cloud.httpStatus ?: return message
    return stringResource(R.string.cloud_http_status, message, status)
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

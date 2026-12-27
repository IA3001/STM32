package com.miningtruck.experiment.hmi

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import android.os.BatteryManager
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.IOException
import java.util.Properties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class VehicleCloudViewModel(application: Application) : AndroidViewModel(application) {
    private val configStore = VehicleConfigStore(
        PrefsKeyValueStore(
            application.getSharedPreferences(PREFS_NAME, Application.MODE_PRIVATE),
        ),
    )
    private var gateway: VehicleGateway? = null
    private var sampleVehicle = SampleVehicleGateway(sampleTelemetry.first())
    private var twin: TwinClient? = null
    private var twinJob: Job? = null
    private var generation = 0

    var config by mutableStateOf<VehicleConfig?>(null)
        private set
    val cloudMode: Boolean get() = config != null
    val truckId: String get() = config?.truckId ?: VehicleConfig.DEFAULT_TRUCK_ID
    val twinServerUrl: String get() = config?.twinServerUrl.orEmpty()

    var cloudTelemetry by mutableStateOf<VehicleTelemetry?>(null)
        private set
    private var sampleIndex by mutableStateOf(0)
    var sampleReading by mutableStateOf(sampleVehicle.telemetry)
        private set
    val telemetry: VehicleTelemetry? get() = if (cloudMode) cloudTelemetry else sampleReading

    var busy by mutableStateOf(false)
        private set
    @get:StringRes
    var status by mutableStateOf(R.string.not_configured)
        private set
    var httpStatus by mutableStateOf<Int?>(null)
        private set

    @get:StringRes
    var commandStatus by mutableStateOf(R.string.command_idle)
        private set
    var commandLabelRes by mutableStateOf<Int?>(null)
        private set
    var commandResultCode by mutableStateOf<Int?>(null)
        private set
    var commandHttpStatus by mutableStateOf<Int?>(null)
        private set

    @get:StringRes
    var twinStatus by mutableStateOf(R.string.twin_not_configured)
        private set
    var twinMode by mutableStateOf<String?>(null)
        private set
    var twinHttpStatus by mutableStateOf<Int?>(null)
        private set
    var currentTask by mutableStateOf<DispatchTask?>(null)
        private set
    var lastEventAck by mutableStateOf<EventAck?>(null)
        private set

    var visionScenario by mutableStateOf<String?>(null)
        private set
    var frameSource by mutableStateOf<String?>(null)
        private set

    /** 驾驶视觉页的预警横幅文字，由视觉流水线写入。 */
    var visionAlert by mutableStateOf<String?>(null)
        private set

    val canCommand: Boolean get() = !busy

    init {
        configStore.load()?.let { applyConfiguration(it, persist = false) }
    }

    fun importConfiguration(resolver: ContentResolver, uri: Uri) {
        if (busy) return
        busy = true
        status = R.string.cloud_loading
        httpStatus = null
        val requestGeneration = generation
        viewModelScope.launch {
            val prepared = try {
                withContext(Dispatchers.IO) {
                    val stream = resolver.openInputStream(uri) ?: throw IOException()
                    val properties = Properties()
                    stream.bufferedReader(Charsets.UTF_8).use(properties::load)
                    val parsed = VehicleConfig.fromProperties(properties)
                    parsed to IotdaVehicleGateway(parsed)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            } catch (_: IllegalStateException) {
                null
            }
            if (requestGeneration != generation) return@launch
            if (prepared == null) {
                busy = false
                status = R.string.cloud_invalid_config
                return@launch
            }
            busy = false
            applyConfiguration(prepared.first, persist = true, preparedGateway = prepared.second)
        }
    }

    fun refresh() {
        val activeGateway = gateway ?: return
        if (busy) return
        busy = true
        status = R.string.cloud_loading
        httpStatus = null
        val requestGeneration = generation
        viewModelScope.launch {
            try {
                when (val result = withContext(Dispatchers.IO) { activeGateway.readTelemetry() }) {
                    is GatewayResult.Success -> {
                        if (requestGeneration != generation) return@launch
                        cloudTelemetry = result.value
                        status = if (result.value == null) R.string.cloud_no_reading else R.string.cloud_connected
                    }
                    is GatewayResult.HttpError -> {
                        if (requestGeneration != generation) return@launch
                        httpStatus = result.httpStatus
                        status = when (result.httpStatus) {
                            401, 403 -> R.string.cloud_auth_error
                            404 -> R.string.cloud_device_not_found
                            else -> R.string.cloud_request_error
                        }
                    }
                    is GatewayResult.TransportError -> {
                        if (requestGeneration != generation) return@launch
                        status = R.string.cloud_request_error
                    }
                }
            } finally {
                if (requestGeneration == generation) busy = false
            }
        }
    }

    fun sendCommand(command: VehicleCommand, @StringRes label: Int) {
        if (busy) return
        commandLabelRes = label
        commandResultCode = null
        commandHttpStatus = null
        if (!cloudMode) {
            val result = sampleVehicle.send(command) as GatewayResult.Success
            sampleReading = sampleVehicle.telemetry
            applyReceipt(command, result.value)
            return
        }
        val activeGateway = gateway ?: return
        busy = true
        commandStatus = R.string.command_waiting
        val requestGeneration = generation
        viewModelScope.launch {
            try {
                when (val result = withContext(Dispatchers.IO) { activeGateway.send(command) }) {
                    is GatewayResult.Success -> {
                        if (requestGeneration == generation) applyReceipt(command, result.value)
                    }
                    is GatewayResult.HttpError -> {
                        if (requestGeneration != generation) return@launch
                        commandHttpStatus = result.httpStatus
                        commandStatus = when (result.httpStatus) {
                            401 -> R.string.cloud_auth_error
                            403 -> R.string.command_forbidden
                            404 -> R.string.cloud_device_not_found
                            else -> R.string.cloud_request_error
                        }
                    }
                    is GatewayResult.TransportError -> {
                        if (requestGeneration == generation) {
                            commandStatus = R.string.command_unconfirmed
                        }
                    }
                }
            } finally {
                if (requestGeneration == generation) busy = false
            }
        }
    }

    fun nextSample() {
        if (cloudMode) return
        sampleIndex = (sampleIndex + 1) % sampleTelemetry.size
        sampleVehicle = SampleVehicleGateway(sampleTelemetry[sampleIndex])
        this.sampleReading = sampleVehicle.telemetry
        commandLabelRes = null
        commandStatus = R.string.command_idle
        commandResultCode = null
        commandHttpStatus = null
    }

    fun useSamples() {
        generation++
        gateway = null
        twinJob?.cancel()
        twinJob = null
        twin = null
        config = null
        configStore.clear()
        cloudTelemetry = null
        sampleIndex = 0
        sampleVehicle = SampleVehicleGateway(sampleTelemetry.first())
        sampleReading = sampleVehicle.telemetry
        busy = false
        status = R.string.not_configured
        httpStatus = null
        commandLabelRes = null
        commandStatus = R.string.command_idle
        commandResultCode = null
        commandHttpStatus = null
        currentTask = null
        twinStatus = R.string.twin_not_configured
        twinMode = null
        twinHttpStatus = null
        lastEventAck = null
    }

    fun selectScenario(scenario: String) {
        visionScenario = scenario
        if (twin != null) viewModelScope.launch { sendHeartbeat() }
    }

    fun selectFrameSource(source: String?) {
        frameSource = source
    }

    /** 视觉流水线写入当前预警横幅，传 null 表示清除。 */
    fun showVisionAlert(text: String?) {
        visionAlert = text
    }

    fun reportDetectionEvent(event: DetectionEvent) {
        viewModelScope.launch { submitDetectionEvent(event) }
    }

    suspend fun submitDetectionEvent(event: DetectionEvent): TwinResult<EventAck> {
        val activeTwin = twin
        if (activeTwin == null) {
            return TwinResult.Failure(null, "NOT_CONFIGURED", "未配置孪生服务")
        }
        val result = activeTwin.reportEvent(event)
        if (result is TwinResult.Success) {
            lastEventAck = result.value
            sendHeartbeat()
        }
        return result
    }

    fun refreshTwin() {
        val activeTwin = twin ?: return
        viewModelScope.launch { checkHealth(activeTwin) }
        viewModelScope.launch { sendHeartbeat() }
    }

    private fun applyConfiguration(
        config: VehicleConfig,
        persist: Boolean,
        preparedGateway: VehicleGateway? = null,
    ) {
        val newGateway = preparedGateway ?: try {
            IotdaVehicleGateway(config)
        } catch (_: IllegalArgumentException) {
            status = R.string.cloud_invalid_config
            return
        }
        generation++
        this.config = config
        gateway = newGateway
        cloudTelemetry = null
        busy = false
        commandLabelRes = null
        commandStatus = R.string.command_idle
        commandResultCode = null
        commandHttpStatus = null
        if (persist) configStore.save(config)
        attachTwin(config)
        refresh()
    }

    private fun attachTwin(config: VehicleConfig) {
        twinJob?.cancel()
        twinJob = null
        twin = null
        currentTask = null
        twinMode = null
        twinHttpStatus = null
        val client = config.twinServerUrl.takeIf { it.isNotEmpty() }
            ?.let { TwinClient(it, config.truckId) }
        twin = client
        if (client == null) {
            twinStatus = R.string.twin_not_configured
            return
        }
        twinStatus = R.string.twin_connecting
        viewModelScope.launch { checkHealth(client) }
        twinJob = viewModelScope.launch {
            while (isActive) {
                sendHeartbeat()
                delay(HEARTBEAT_INTERVAL_MS)
            }
        }
    }

    private suspend fun checkHealth(client: TwinClient) {
        val requestGeneration = generation
        when (val result = client.health()) {
            is TwinResult.Success -> {
                if (requestGeneration != generation) return
                twinMode = result.value.mode
                if (twinStatus == R.string.twin_connecting) twinStatus = R.string.twin_online
            }
            is TwinResult.Failure -> {
                if (requestGeneration != generation) return
                twinHttpStatus = result.httpStatus
                twinStatus = R.string.twin_unreachable
            }
        }
    }

    private suspend fun sendHeartbeat() {
        val activeTwin = twin ?: return
        val requestGeneration = generation
        val payload = HeartbeatPayload(
            scenario = visionScenario,
            frameSource = frameSource,
            batteryPct = currentBatteryPct(),
        )
        when (val result = activeTwin.sendHeartbeat(payload)) {
            is TwinResult.Success -> {
                if (requestGeneration != generation) return
                twinHttpStatus = null
                twinStatus = R.string.twin_online
                currentTask = result.value.task
            }
            is TwinResult.Failure -> {
                if (requestGeneration != generation) return
                twinHttpStatus = result.httpStatus
                twinStatus = R.string.twin_unreachable
            }
        }
    }

    private fun currentBatteryPct(): Int? {
        val manager = getApplication<Application>().getSystemService(BatteryManager::class.java) ?: return null
        return manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 }
    }

    private fun applyReceipt(command: VehicleCommand, receipt: CommandReceipt) {
        when (receipt) {
            CommandReceipt.Confirmed -> commandStatus = when (command) {
                is VehicleCommand.AmbientStrip ->
                    if (command.on) R.string.ambient_on_confirmed else R.string.ambient_off_confirmed
                else -> R.string.command_confirmed
            }
            is CommandReceipt.Rejected -> {
                commandResultCode = receipt.resultCode
                commandStatus = R.string.command_rejected
            }
            CommandReceipt.Offline -> commandStatus = R.string.command_offline
            CommandReceipt.Timeout -> commandStatus = R.string.command_timeout
            CommandReceipt.Unconfirmed -> commandStatus = when (command) {
                is VehicleCommand.AmbientStrip -> R.string.ambient_unconfirmed
                else -> R.string.command_unconfirmed
            }
        }
    }

    private companion object {
        const val PREFS_NAME = "smartmine_config"
        const val HEARTBEAT_INTERVAL_MS = 5_000L
    }
}

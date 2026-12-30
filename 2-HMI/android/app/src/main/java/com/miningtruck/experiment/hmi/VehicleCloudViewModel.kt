package com.miningtruck.experiment.hmi

import android.app.Application
import android.content.ContentResolver
import android.net.Uri
import android.os.BatteryManager
import android.os.SystemClock
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.miningtruck.experiment.hmi.vision.VisionEventDelivery
import java.io.IOException
import java.time.Instant
import java.util.Properties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal class VehicleCloudViewModel(application: Application) : AndroidViewModel(application) {
    private val preferences = PrefsKeyValueStore(
        application.getSharedPreferences(PREFS_NAME, Application.MODE_PRIVATE),
    )
    private val configStore = VehicleConfigStore(preferences)
    private val refreshPreference = ShadowRefreshPreference(preferences)
    private var gateway: VehicleGateway? = null
    private var sampleVehicle = SampleVehicleGateway(sampleTelemetry.first())
    private var twin: TwinClient? = null
    var fieldDriveAvailable by mutableStateOf(false)
        private set
    var drivePairing by mutableStateOf(false)
        private set
    val fieldDriveClient: TwinClient? get() = twin.takeIf { fieldDriveAvailable }

    fun stopFieldDrive(client: TwinClient, token: String, panelId: String) {
        viewModelScope.launch { client.driveControl(token, "stop", panelId = panelId) }
    }
    private var generation = 0
    val configurationGeneration: Int get() = generation
    private var frameSourceFresh: (() -> Boolean)? = null
    private val eventDelivery = VisionEventDelivery(viewModelScope)
    private val heartbeatRequests = Channel<Unit>(Channel.CONFLATED)
    private val healthRequests = Channel<Unit>(Channel.CONFLATED)
    private var visibleEventId: String? = null

    var config by mutableStateOf<VehicleConfig?>(null)
        private set
    val cloudMode: Boolean get() = config != null
    val truckId: String get() = config?.truckId ?: VehicleConfig.DEFAULT_TRUCK_ID
    val twinServerUrl: String get() = config?.twinServerUrl.orEmpty()

    private var shadow by mutableStateOf(ShadowRefreshState())
    private val shadowQueryLock = Mutex()
    private var readbackQueryRunning by mutableStateOf(false)
    private var overviewActive by mutableStateOf(false)
    var refreshInterval by mutableStateOf(refreshPreference.load())
        private set
    val shadowQueryRunning: Boolean get() = shadow.querying
    private val cloudTelemetry: VehicleTelemetry? get() = shadow.reading
    private var sampleIndex by mutableStateOf(0)
    var sampleReading by mutableStateOf(sampleVehicle.telemetry)
        private set
    val telemetry: VehicleTelemetry? get() = if (cloudMode) cloudTelemetry else sampleReading

    var busy by mutableStateOf(false)
        private set
    var continuousMotionActive by mutableStateOf(false)
        private set
    private var configurationStatus by mutableStateOf<Int?>(null)
    @get:StringRes val status: Int get() = configurationStatus ?: shadow.status
    val httpStatus: Int? get() = shadow.httpStatus.takeIf { configurationStatus == null }

    @get:StringRes
    var commandStatus by mutableStateOf(R.string.command_idle)
        private set
    @get:StringRes
    var commandReadbackStatus by mutableStateOf(R.string.command_readback_idle)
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
    /** 当前 2×2 画面源选择的模式与朝向；测试图回放时为 null。 */
    var sceneMode by mutableStateOf<String?>(null)
        private set
    var cameraFacing by mutableStateOf<String?>(null)
        private set

    /** 驾驶视觉页的预警横幅文字，由视觉流水线写入。 */
    var visionAlert by mutableStateOf<String?>(null)
        private set

    /** 最近一次视觉事件上报结果（供驾驶视觉页显示「已上报/未上报」）。 */
    var visionReportStatus by mutableStateOf<String?>(null)
        private set

    private var lampCheck by mutableStateOf<LampReadback?>(null)
    private var commandReadbackJob: Job? = null
    private var continuousMotionJob: Job? = null
    private var continuousMotionGeneration = 0
    private var soundCommandAt by mutableStateOf<Instant?>(null)
    val soundReading: VehicleTelemetry?
        get() {
            val after = soundCommandAt ?: return telemetry
            return telemetry?.takeIf { shadowTime(it.sampledAt)?.isAfter(after) == true }
        }

    val managedAlarm: Boolean get() = fieldDriveAvailable || telemetry?.managedDrive == true
    val alarmTestActive: Boolean
        get() = managedAlarm && soundReading?.let {
            it.actuatorMode == ActuatorMode.IDLE && it.buzzerAlarmActive == true && !it.safetyHold
        } == true

    val canCommand: Boolean get() = !busy

    init {
        viewModelScope.launch {
            snapshotFlow { automaticRefreshDeadline() }.collectLatest { deadline ->
                if (deadline != null) {
                    delay((deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    if (automaticRefreshDeadline() == deadline) refresh()
                }
            }
        }
        viewModelScope.launch { for (request in heartbeatRequests) sendHeartbeat() }
        viewModelScope.launch { for (request in healthRequests) twin?.let { checkHealth(it) } }
        viewModelScope.launch {
            while (isActive) {
                delay(HEARTBEAT_INTERVAL_MS)
                requestHeartbeat()
            }
        }
        configStore.load()?.let { applyConfiguration(it, persist = false) }
    }

    fun importConfiguration(resolver: ContentResolver, uri: Uri) {
        if (busy) return
        busy = true
        configurationStatus = R.string.cloud_loading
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
                configurationStatus = R.string.cloud_invalid_config
                return@launch
            }
            busy = false
            applyConfiguration(prepared.first, persist = true, preparedGateway = prepared.second)
        }
    }

    val lampFeedback: String?
        get() = lampCheck?.let { check ->
            val state = if (check.on) "开灯" else "关灯"
            if (cloudTelemetry?.let(check::matches) == true) "$state · 新采样一致"
            else "$state · 待刷新核对"
        }

    @get:StringRes
    val ambientReadbackStatus: Int? get() = lampCheck?.status(cloudTelemetry)

    fun selectRefreshInterval(interval: ShadowRefreshInterval) {
        refreshInterval = interval
        refreshPreference.save(interval)
    }

    fun setOverviewInForeground(visible: Boolean) {
        overviewActive = visible
    }

    private fun automaticRefreshDeadline(): Long? =
        if (busy || readbackQueryRunning) null else shadow.automaticDeadline(refreshInterval, overviewActive)

    fun refresh() {
        val activeGateway = gateway ?: return
        if (!shadow.canRefresh) return
        configurationStatus = null
        shadow = shadow.start()
        val requestGeneration = generation
        viewModelScope.launch {
            val result = shadowQueryLock.withLock {
                if (requestGeneration != generation) null
                else withContext(Dispatchers.IO) { activeGateway.readTelemetry() }
            }
            shadow = shadow.finish(result, SystemClock.elapsedRealtime())
            if (shadow.needsInitialRefresh) refresh()
        }
    }

    fun sendCommand(command: VehicleCommand, @StringRes label: Int) {
        if (busy) return
        commandReadbackJob?.cancel()
        commandLabelRes = label
        commandResultCode = null
        commandHttpStatus = null
        if (!cloudMode) {
            val result = sampleVehicle.sendPanelCommand(command).receipt as GatewayResult.Success
            sampleReading = sampleVehicle.telemetry
            applyReceipt(command, result.value)
            commandReadbackStatus = R.string.command_readback_simulated
            return
        }
        val activeGateway = gateway ?: return
        busy = true
        if (command is VehicleCommand.AmbientStrip) lampCheck = null
        val sent = Instant.now()
        val previousSample = cloudTelemetry?.sampledAt
        commandStatus = R.string.command_waiting
        commandReadbackStatus = R.string.command_readback_pending
        val readbackAfter = maxOf(sent, shadowTime(previousSample) ?: sent)
        val soundCommand = command is VehicleCommand.ActuatorAction || command is VehicleCommand.BuzzerControl
        if (soundCommand) soundCommandAt = readbackAfter
        val requestGeneration = generation
        viewModelScope.launch {
            try {
                val control = withContext(Dispatchers.IO) { activeGateway.sendPanelCommand(command) }
                if (requestGeneration != generation) return@launch
                if (control.manualMuteFailed) commandLabelRes = R.string.alarm_cleared_mute_failed
                when (val result = control.receipt) {
                    is GatewayResult.Success -> applyReceipt(command, result.value)
                    is GatewayResult.HttpError -> {
                        commandHttpStatus = result.httpStatus
                        commandStatus = when (result.httpStatus) {
                            401 -> R.string.cloud_auth_error
                            403 -> R.string.command_forbidden
                            404 -> R.string.cloud_device_not_found
                            else -> R.string.cloud_request_error
                        }
                    }
                    is GatewayResult.TransportError -> commandStatus = R.string.command_unconfirmed
                }
                val confirmed = (control.receipt as? GatewayResult.Success)?.value == CommandReceipt.Confirmed
                if (!soundCommand && !confirmed) {
                    commandReadbackStatus = R.string.command_readback_unavailable
                } else if (soundCommand || command is VehicleCommand.CarEnable || command is VehicleCommand.VehicleMotion) {
                    commandReadbackJob = viewModelScope.launch {
                        pollCommandReadback(activeGateway, command, readbackAfter)
                    }
                } else {
                    val readback = readCommandReadback(activeGateway, command, readbackAfter)
                    if (requestGeneration != generation) return@launch
                    commandReadbackStatus = readback
                    if (command is VehicleCommand.AmbientStrip) lampCheck = LampReadback(command.on, sent, previousSample)
                }
            } finally {
                if (requestGeneration == generation) busy = false
            }
        }
    }

    fun startContinuousMotion(command: VehicleCommand.VehicleMotion, @StringRes label: Int) {
        continuousMotionGeneration++
        val requestGeneration = continuousMotionGeneration
        continuousMotionJob?.cancel()
        continuousMotionActive = true
        continuousMotionJob = viewModelScope.launch {
            try {
                // VehicleMotion without duration_ms is a latched velocity
                // update. Send once per state change instead of point-shooting
                // the same command every 150 ms.
                if (requestGeneration == continuousMotionGeneration) sendMotionRenewal(command, label)
            } finally {
                if (requestGeneration == continuousMotionGeneration) continuousMotionActive = false
            }
        }
    }

    fun stopContinuousMotion() {
        continuousMotionGeneration++
        continuousMotionActive = false
        val previous = continuousMotionJob
        continuousMotionJob = null
        previous?.cancel()
        viewModelScope.launch {
            previous?.join()
            sendCommand(VehicleCommand.VehicleMotion(0, 0), R.string.motion_stop)
        }
    }

    private suspend fun sendMotionRenewal(
        command: VehicleCommand.VehicleMotion,
        @StringRes label: Int,
    ): Boolean {
        withTimeoutOrNull(MOTION_BUSY_WAIT_TIMEOUT_MS) {
            while (busy) delay(MOTION_BUSY_POLL_MS)
        } ?: return false
        commandReadbackJob?.cancel()
        commandLabelRes = label
        commandResultCode = null
        commandHttpStatus = null
        if (!cloudMode) {
            val result = sampleVehicle.sendPanelCommand(command).receipt as? GatewayResult.Success ?: return false
            sampleReading = sampleVehicle.telemetry
            applyReceipt(command, result.value)
            commandReadbackStatus = R.string.command_readback_simulated
            return result.value == CommandReceipt.Confirmed
        }
        val activeGateway = gateway ?: return false
        busy = true
        commandStatus = R.string.command_waiting
        commandReadbackStatus = R.string.command_readback_pending
        val requestGeneration = generation
        return try {
            val control = withContext(Dispatchers.IO) { activeGateway.sendPanelCommand(command) }
            when (val receipt = control.receipt) {
                is GatewayResult.Success -> {
                    if (requestGeneration != generation) return false
                    applyReceipt(command, receipt.value)
                    receipt.value == CommandReceipt.Confirmed
                }
                is GatewayResult.HttpError -> {
                    commandHttpStatus = receipt.httpStatus
                    commandStatus = when (receipt.httpStatus) {
                        401 -> R.string.cloud_auth_error
                        403 -> R.string.command_forbidden
                        404 -> R.string.cloud_device_not_found
                        else -> R.string.cloud_request_error
                    }
                    false
                }
                is GatewayResult.TransportError -> {
                    commandStatus = R.string.command_unconfirmed
                    false
                }
            }
        } finally {
            if (requestGeneration == generation) busy = false
        }
    }

    fun nextSample() {
        if (cloudMode) return
        sampleIndex = (sampleIndex + 1) % sampleTelemetry.size
        sampleVehicle = SampleVehicleGateway(sampleTelemetry[sampleIndex])
        this.sampleReading = sampleVehicle.telemetry
        commandLabelRes = null
        commandStatus = R.string.command_idle
        commandReadbackStatus = R.string.command_readback_idle
        commandResultCode = null
        commandHttpStatus = null
    }

    fun useSamples() {
        commandReadbackJob?.cancel()
        generation++
        gateway = null
        twin = null
        config = null
        configStore.clear()
        soundCommandAt = null
        fieldDriveAvailable = false
        lampCheck = null
        shadow = shadow.configure(generation, configured = false)
        sampleIndex = 0
        sampleVehicle = SampleVehicleGateway(sampleTelemetry.first())
        sampleReading = sampleVehicle.telemetry
        busy = false
        configurationStatus = null
        commandLabelRes = null
        commandStatus = R.string.command_idle
        commandReadbackStatus = R.string.command_readback_idle
        commandResultCode = null
        commandHttpStatus = null
        currentTask = null
        twinStatus = R.string.twin_not_configured
        twinMode = null
        twinHttpStatus = null
        lastEventAck = null
        clearVisionReportStatus()
    }

    fun selectScenario(scenario: String) {
        if (visionScenario == scenario) return
        visionScenario = scenario
        requestHeartbeat()
    }

    fun selectVisionSource(mode: String?, facing: String?) {
        if (sceneMode == mode && cameraFacing == facing) return
        sceneMode = mode
        cameraFacing = facing
        requestHeartbeat()
    }

    fun selectFrameSource(source: String?, isFresh: (() -> Boolean)? = null) {
        frameSourceFresh = isFresh
        if (frameSource == source && isFresh == null) return
        frameSource = source
        requestHeartbeat()
    }

    /** 视觉流水线写入当前预警横幅，传 null 表示清除。 */
    fun showVisionAlert(text: String?) {
        visionAlert = text
    }

    /** Leave confirmed events in delivery, but keep their replies off a different screen/mode. */
    fun clearVisionReportStatus() {
        visibleEventId = null
        visionReportStatus = null
    }

    fun submitDetectionEvent(event: DetectionEvent, requestGeneration: Int) {
        if (requestGeneration != generation || event.truckId != truckId) {
            clearVisionReportStatus()
            visionReportStatus = "车辆配置已变更，事件未上报"
            return
        }
        visibleEventId = event.eventId
        val activeTwin = twin
        if (activeTwin == null) {
            visionReportStatus = "未配置孪生服务，事件未上报"
            return
        }
        visionReportStatus = "检测事件等待上报"
        val queued = eventDelivery.enqueue(
            stillConfigured = { requestGeneration == generation },
            post = { activeTwin.reportEvent(event) },
            complete = { result ->
                if (result is TwinResult.Success) {
                    lastEventAck = result.value
                    requestHeartbeat()
                }
                if (visibleEventId == event.eventId) {
                    visionReportStatus = when (result) {
                        is TwinResult.Success -> "已上报孪生服务（${result.value.taskStatus ?: "已受理"}）"
                        is TwinResult.Failure -> "孪生上报失败：${result.message}"
                    }
                }
            },
        )
        if (!queued) visionReportStatus = "上报队列已满，事件未上报"
    }

    fun refreshTwin() {
        if (twin == null) return
        healthRequests.trySend(Unit)
        requestHeartbeat()
    }

    private fun requestHeartbeat() {
        if (twin != null) heartbeatRequests.trySend(Unit)
    }

    private fun applyConfiguration(
        config: VehicleConfig,
        persist: Boolean,
        preparedGateway: VehicleGateway? = null,
    ) {
        val newGateway = preparedGateway ?: try {
            IotdaVehicleGateway(config)
        } catch (_: IllegalArgumentException) {
            configurationStatus = R.string.cloud_invalid_config
            return
        }
        commandReadbackJob?.cancel()
        generation++
        this.config = config
        gateway = newGateway
        lampCheck = null
        soundCommandAt = null
        shadow = shadow.configure(generation, configured = true)
        configurationStatus = null
        busy = false
        commandLabelRes = null
        commandStatus = R.string.command_idle
        commandReadbackStatus = R.string.command_readback_idle
        commandResultCode = null
        commandHttpStatus = null
        if (persist) configStore.save(config)
        attachTwin(config)
        refresh()
    }

    private fun attachTwin(config: VehicleConfig) {
        twin = null
        fieldDriveAvailable = false
        drivePairing = false
        currentTask = null
        twinMode = null
        twinHttpStatus = null
        lastEventAck = null
        clearVisionReportStatus()
        val client = config.twinServerUrl.takeIf { it.isNotEmpty() }
            ?.let { TwinClient(it, config.truckId) }
        twin = client
        if (client == null) {
            twinStatus = R.string.twin_not_configured
            return
        }
        twinStatus = R.string.twin_connecting
        refreshTwin()
    }

    private suspend fun checkHealth(client: TwinClient) {
        if (client !== twin) return
        val requestGeneration = generation
        when (val result = client.health()) {
            is TwinResult.Success -> {
                if (requestGeneration != generation) return
                twinMode = result.value.mode
                drivePairing = result.value.drivePairing
                fieldDriveAvailable = result.value.driveControl && result.value.mode == "live"
                if (twinStatus == R.string.twin_connecting) twinStatus = R.string.twin_online
            }
            is TwinResult.Failure -> {
                if (requestGeneration != generation) return
                if (twinStatus == R.string.twin_connecting) {
                    twinHttpStatus = result.httpStatus
                    twinStatus = R.string.twin_unreachable
                }
            }
        }
    }

    private suspend fun sendHeartbeat() {
        val activeTwin = twin ?: return
        val requestGeneration = generation
        val payload = HeartbeatPayload(
            scenario = visionScenario,
            frameSource = frameSource.takeIf { frameSourceFresh?.invoke() != false },
            sceneMode = sceneMode,
            cameraFacing = cameraFacing,
            batteryPct = currentBatteryPct(),
        )
        when (val result = activeTwin.sendHeartbeat(payload)) {
            is TwinResult.Success -> {
                if (requestGeneration != generation) return
                if (twinStatus == R.string.twin_unreachable || twinMode == null) healthRequests.trySend(Unit)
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
                else -> if (cloudMode) R.string.command_confirmed else R.string.command_simulated_confirmed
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

    private suspend fun pollCommandReadback(
        activeGateway: VehicleGateway,
        command: VehicleCommand,
        after: Instant,
    ) {
        var lastStatus = R.string.command_readback_no_fresh_sample
        withTimeoutOrNull<Unit>(COMMAND_READBACK_TIMEOUT_MS) {
            while (true) {
                when (val status = readCommandReadback(activeGateway, command, after)) {
                    R.string.command_readback_confirmed -> {
                        lastStatus = status
                        return@withTimeoutOrNull
                    }
                    R.string.command_readback_mismatch, R.string.command_readback_motion_not_observed -> {
                        lastStatus = status
                        if (command is VehicleCommand.ActuatorAction && soundReading?.safetyHold == true) {
                            return@withTimeoutOrNull
                        }
                    }
                    R.string.command_readback_unavailable -> {
                        if (lastStatus == R.string.command_readback_no_fresh_sample) lastStatus = status
                    }
                    R.string.command_readback_pending -> {
                        if (lastStatus == R.string.command_readback_unavailable) {
                            lastStatus = R.string.command_readback_no_fresh_sample
                        }
                    }
                }
                delay(COMMAND_READBACK_INTERVAL_MS)
            }
        }
        commandReadbackStatus = lastStatus
    }

    private suspend fun readCommandReadback(
        activeGateway: VehicleGateway,
        command: VehicleCommand,
        after: Instant,
    ): Int {
        val requestGeneration = generation
        val result = shadowQueryLock.withLock {
            if (activeGateway !== gateway || requestGeneration != generation) {
                return R.string.command_readback_unavailable
            }
            readbackQueryRunning = true
            try {
                withContext(Dispatchers.IO) { activeGateway.readTelemetry() }
            } finally {
                readbackQueryRunning = false
            }
        }
        if (requestGeneration != generation) return R.string.command_readback_unavailable
        val reading = (result as? GatewayResult.Success)?.value
        val sampleTime = shadowTime(reading?.sampledAt)
        val currentTime = shadowTime(cloudTelemetry?.sampledAt)
        return when {
            reading == null && result is GatewayResult.Success -> R.string.command_readback_pending
            reading == null -> R.string.command_readback_unavailable
            sampleTime == null || sampleTime <= after -> R.string.command_readback_pending
            currentTime != null && sampleTime < currentTime -> R.string.command_readback_pending
            else -> {
                shadow = shadow.withCommandReadback(reading)
                commandReadbackForSample(command, reading)
            }
        }
    }

    private companion object {
        const val PREFS_NAME = "smartmine_config"
        const val HEARTBEAT_INTERVAL_MS = 5_000L
        const val COMMAND_READBACK_TIMEOUT_MS = 4_000L
        const val COMMAND_READBACK_INTERVAL_MS = 500L
        const val MOTION_RENEW_INTERVAL_MS = 150L
        const val MOTION_BUSY_POLL_MS = 20L
        const val MOTION_BUSY_WAIT_TIMEOUT_MS = 3_000L
    }
}

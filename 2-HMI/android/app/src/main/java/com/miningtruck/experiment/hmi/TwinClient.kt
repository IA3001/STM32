package com.miningtruck.experiment.hmi

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class TwinHealth(
    val status: String,
    val mode: String,
    val version: String,
    val iotdaConfigured: Boolean,
    val driveControl: Boolean = false,
    val drivePairing: Boolean = false,
)

internal data class DriveReadback(
    val operator: String,
    val role: String,
    val owner: String,
    val leaseId: String?,
    val requestId: String?,
    val requester: String?,
    val status: String,
    val canConfirm: Boolean,
    val motorArmed: Boolean,
    val safetyHold: Boolean,
    val left: Int,
    val right: Int,
    val renewAfterMs: Long,
)

internal data class TaskHistoryEntry(
    val status: String,
    val at: String,
    val event: String,
)

internal data class DispatchTask(
    val taskId: String,
    val truckId: String,
    val taskType: String,
    val status: String,
    val heldFrom: String?,
    val updatedAt: String,
    val history: List<TaskHistoryEntry>,
)

internal data class HeartbeatPayload(
    val scenario: String? = null,
    val frameSource: String? = null,
    val sceneMode: String? = null,
    val cameraFacing: String? = null,
    val batteryPct: Int? = null,
)

internal data class HeartbeatAck(
    val serverTime: String,
    val truckId: String,
    val task: DispatchTask?,
)

internal data class DebounceInfo(
    val confirmFrames: Int,
    val cooldownMs: Int,
    val suppressedCount: Int,
)

internal data class DetectionEvent(
    val eventId: String,
    val truckId: String,
    val scenario: String,
    val eventType: String,
    val severity: String,
    val label: String?,
    val confidence: Double?,
    val distanceM: Double?,
    val bbox: List<Double>?,
    val frameSource: String?,
    val frameId: String?,
    val sceneMode: String? = null,
    val cameraFacing: String? = null,
    val occurredAt: String,
    val debounce: DebounceInfo,
)

internal data class EventCommandResult(
    val commandName: String,
    val paras: JsonNode?,
    val status: String,
    val resultCode: Int?,
    val errorCode: String?,
)

internal data class EventAck(
    val accepted: Boolean,
    val eventId: String?,
    val taskStatus: String?,
    val commands: List<EventCommandResult>,
)

internal sealed interface TwinResult<out T> {
    data class Success<T>(val value: T) : TwinResult<T>
    data class Failure(
        val httpStatus: Int?,
        val code: String,
        val message: String,
    ) : TwinResult<Nothing>
}

internal class TwinClient(
    baseUrl: String,
    private val truckId: String,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val baseUrl = baseUrl.trim().trimEnd('/')
    private val mapper = ObjectMapper()
    private val timeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'")
        .withZone(ZoneOffset.UTC)

    suspend fun health(): TwinResult<TwinHealth> = withContext(Dispatchers.IO) {
        request("GET", "/api/v1/health").map { json ->
            TwinHealth(
                status = json.path("status").asText(),
                mode = json.path("mode").asText(),
                version = json.path("version").asText(),
                iotdaConfigured = json.path("iotda_configured").asBoolean(false),
                driveControl = json.path("drive_control_enabled").asBoolean(false),
                drivePairing = json.path("drive_pairing_enabled").asBoolean(false),
            )
        }
    }

    // Scoped to this configured client. Never persist the access code in saved state.
    var fieldLoginCode: String = ""

    suspend fun pairDrive(pin: String): TwinResult<String> = withContext(Dispatchers.IO) {
        if (!isLocalTwinUrl() && !baseUrl.startsWith("https://", ignoreCase = true) || !pin.matches(Regex("[0-9]{4}"))) {
            return@withContext TwinResult.Failure(null, "FORBIDDEN", "请通过本机孪生服务输入四位数字驾驶码")
        }
        request("POST", "/api/v1/trucks/$truckId/drive-pair", driveToken = pin).map { json ->
            json.path("token").textValue()?.takeIf {
                it.matches(Regex("[a-f0-9]{64}")) && json.path("expires_in").asInt() > 0
            }
        }
    }

    suspend fun driveControl(
        token: String,
        action: String? = null,
        fields: Map<String, Any> = emptyMap(),
        panelId: String? = null,
    ): TwinResult<DriveReadback> = withContext(Dispatchers.IO) {
        if (!isLocalTwinUrl() && !baseUrl.startsWith("https://", ignoreCase = true) || !token.matches(Regex("[A-Za-z0-9]{32,256}"))) {
            return@withContext TwinResult.Failure(null, "FORBIDDEN", "实车控制需要本机孪生服务和有效凭据")
        }
        val body = action?.let { mapper.writeValueAsString(fields + ("action" to it)) }
        val method = if (body == null) "GET" else "POST"
        request(method, "/api/v1/trucks/$truckId/drive-control", body, token, panelId).map { json ->
            val role = json.path("role").asText()
            val owner = json.path("owner").asText()
            if (role !in setOf("local", "dispatcher", "safety") || owner !in setOf("none", "local", "dispatcher")) {
                return@map null
            }
            if (!json.path("MotorArmed").isBoolean || !json.path("SafetyHold").isBoolean ||
                !json.path("left").isInt || !json.path("right").isInt
            ) return@map null
            DriveReadback(json.path("operator").asText(), role, owner, json.path("lease_id").textValue(), json.path("request_id").textValue(),
                json.path("requester").textValue(), json.path("status").asText(), json.path("can_confirm").asBoolean(),
                json.path("MotorArmed").asBoolean(), json.path("SafetyHold").asBoolean(),
                json.path("left").asInt(), json.path("right").asInt(), json.path("renew_after_ms").asLong(250))
        }
    }

    suspend fun sendHeartbeat(payload: HeartbeatPayload): TwinResult<HeartbeatAck> =
        withContext(Dispatchers.IO) {
            val body = mapper.createObjectNode().apply {
                put("ts", timeFormatter.format(Instant.ofEpochMilli(clock())))
                if (payload.scenario != null) put("scenario", payload.scenario) else putNull("scenario")
                if (payload.frameSource != null) put("frame_source", payload.frameSource) else putNull("frame_source")
                if (payload.sceneMode != null) put("scene_mode", payload.sceneMode) else putNull("scene_mode")
                if (payload.cameraFacing != null) put("camera_facing", payload.cameraFacing) else putNull("camera_facing")
                put("app_version", APP_VERSION)
                if (payload.batteryPct != null) put("battery_pct", payload.batteryPct)
            }
            request("POST", "/api/v1/trucks/$truckId/heartbeat", body.toString()).map { json ->
                HeartbeatAck(
                    serverTime = json.path("server_time").asText(),
                    truckId = json.path("truck_id").asText(),
                    task = json.path("task").takeUnless { it.isNull || it.isMissingNode }?.let(::parseTask),
                )
            }
        }

    suspend fun reportEvent(event: DetectionEvent): TwinResult<EventAck> =
        withContext(Dispatchers.IO) {
            val body = mapper.createObjectNode().apply {
                put("event_id", event.eventId)
                put("truck_id", event.truckId)
                put("scenario", event.scenario)
                put("event_type", event.eventType)
                put("severity", event.severity)
                event.label?.let { put("label", it) } ?: putNull("label")
                event.confidence?.let { put("confidence", it) } ?: putNull("confidence")
                event.distanceM?.let { put("distance_m", it) } ?: putNull("distance_m")
                if (event.bbox != null) {
                    putArray("bbox").apply { event.bbox.forEach { add(it) } }
                } else {
                    putNull("bbox")
                }
                event.frameSource?.let { put("frame_source", it) } ?: putNull("frame_source")
                event.frameId?.let { put("frame_id", it) } ?: putNull("frame_id")
                event.sceneMode?.let { put("scene_mode", it) } ?: putNull("scene_mode")
                event.cameraFacing?.let { put("camera_facing", it) } ?: putNull("camera_facing")
                put("occurred_at", event.occurredAt)
                putObject("debounce").apply {
                    put("confirm_frames", event.debounce.confirmFrames)
                    put("cooldown_ms", event.debounce.cooldownMs)
                    put("suppressed_count", event.debounce.suppressedCount)
                }
            }
            request("POST", "/api/v1/trucks/$truckId/events", body.toString()).map { json ->
                EventAck(
                    accepted = json.path("accepted").asBoolean(false),
                    eventId = json.path("event_id").takeUnless { it.isNull || it.isMissingNode }?.asText(),
                    taskStatus = json.path("task_status").takeUnless { it.isNull || it.isMissingNode }?.asText(),
                    commands = json.path("commands").orEmptyArray().mapNotNull { node ->
                        EventCommandResult(
                            commandName = node.path("command_name").asText(),
                            paras = node.path("paras").takeUnless { it.isNull || it.isMissingNode },
                            status = node.path("status").asText(),
                            resultCode = node.path("result_code").takeUnless { it.isNull || it.isMissingNode }?.asInt(),
                            errorCode = node.path("error_code").takeUnless { it.isNull || it.isMissingNode }?.asText(),
                        )
                    },
                )
            }
        }

    private fun isLocalTwinUrl(): Boolean = baseUrl == "http://127.0.0.1:8000" || baseUrl == "http://localhost:8000"

    private fun request(
        method: String,
        path: String,
        body: String? = null,
        driveToken: String? = null,
        panelId: String? = null,
    ): TwinResult<JsonNode> {
        val connection = try {
            (URL(baseUrl + path).openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                setRequestProperty("Accept", "application/json")
                if (driveToken != null) {
                    instanceFollowRedirects = false
                    if (panelId != null) setRequestProperty("X-Drive-Panel", panelId)
                    setRequestProperty("Authorization", "Bearer $driveToken")
                }
                if (body != null) {
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                }
            }
        } catch (_: IOException) {
            return TwinResult.Failure(null, "IOTDA_ERROR", "无法连接孪生服务")
        }

        return try {
            val status = connection.responseCode
            val payload = (if (status in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = runCatching { mapper.readTree(payload) }.getOrNull()
            if (status in 200..299 && json != null) return TwinResult.Success(json)
            val error = json?.path("error")
            TwinResult.Failure(
                httpStatus = status,
                code = error?.path("code")?.asText()?.takeIf { it.isNotBlank() } ?: "IOTDA_ERROR",
                message = error?.path("message")?.asText()?.takeIf { it.isNotBlank() } ?: "孪生服务返回 HTTP $status",
            )
        } catch (_: IOException) {
            TwinResult.Failure(null, "IOTDA_ERROR", "无法连接孪生服务")
        } finally {
            connection.disconnect()
        }
    }

    private fun JsonNode.orEmptyArray(): List<JsonNode> =
        if (isArray) toList() else emptyList()

    private fun parseTask(node: JsonNode): DispatchTask? {
        val taskId = node.path("task_id").asText().takeIf { it.isNotBlank() } ?: return null
        return DispatchTask(
            taskId = taskId,
            truckId = node.path("truck_id").asText(),
            taskType = node.path("task_type").asText(),
            status = node.path("status").asText(),
            heldFrom = node.path("held_from").takeUnless { it.isNull || it.isMissingNode }?.asText(),
            updatedAt = node.path("updated_at").asText(),
            history = node.path("history").orEmptyArray().map { item ->
                TaskHistoryEntry(
                    status = item.path("status").asText(),
                    at = item.path("at").asText(),
                    event = item.path("event").asText(),
                )
            },
        )
    }

    private inline fun <T, R> TwinResult<T>.map(transform: (T) -> R?): TwinResult<R> = when (this) {
        is TwinResult.Failure -> this
        is TwinResult.Success -> {
            val mapped = transform(value)
            if (mapped != null) TwinResult.Success(mapped)
            else TwinResult.Failure(null, "VALIDATION_ERROR", "孪生服务响应缺少必要字段")
        }
    }

    companion object {
        const val APP_VERSION = "0.2.0"
        private const val CONNECT_TIMEOUT_MS = 3000
        private const val READ_TIMEOUT_MS = 5000
    }
}

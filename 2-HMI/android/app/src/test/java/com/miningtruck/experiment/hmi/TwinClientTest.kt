package com.miningtruck.experiment.hmi

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TwinClientTest {
    private val mapper = ObjectMapper()

    private data class RecordedRequest(val method: String, val path: String, val body: String)

    private class FakeTwinServer(
        private val onRequest: (RecordedRequest) -> Pair<Int, String>,
    ) : AutoCloseable {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val baseUrl: String get() = "http://127.0.0.1:${socket.localPort}"

        init {
            thread(isDaemon = true, name = "fake-twin-server") {
                while (running.get()) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: break
                    client.use { stream ->
                        val reader = BufferedReader(InputStreamReader(stream.getInputStream()))
                        val requestLine = reader.readLine() ?: return@use
                        val parts = requestLine.split(" ")
                        var contentLength = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLength = line.substringAfter(':').trim().toIntOrNull() ?: 0
                            }
                        }
                        val bodyChars = CharArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val n = reader.read(bodyChars, read, contentLength - read)
                            if (n < 0) break
                            read += n
                        }
                        val request = RecordedRequest(parts[0], parts[1].substringBefore('?'), String(bodyChars, 0, read))
                        requests += request
                        val (status, responseBody) = onRequest(request)
                        writeResponse(stream.getOutputStream(), status, responseBody)
                    }
                }
            }
        }

        private fun writeResponse(out: OutputStream, status: Int, body: String) {
            val bytes = body.toByteArray(Charsets.UTF_8)
            val head = "HTTP/1.1 $status ${reason(status)}\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n"
            out.write(head.toByteArray(Charsets.US_ASCII))
            out.write(bytes)
            out.flush()
        }

        private fun reason(status: Int): String = when (status) {
            200 -> "OK"
            202 -> "Accepted"
            400 -> "Bad Request"
            else -> "Error"
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
        }
    }

    private val taskJson = """
        {"task_id":"t-20261226-0007","truck_id":"DEMO-01","task_type":"HAUL",
         "status":"LOADING","created_at":"2026-12-26T11:58:00.000Z",
         "updated_at":"2026-12-26T12:00:00.000Z","held_from":null,"duration_s":null,
         "history":[{"status":"TO_LOAD","at":"2026-12-26T11:58:00.000Z","event":"dispatch"},
                    {"status":"LOADING","at":"2026-12-26T12:00:00.000Z","event":"enter LOAD_ZONE"}]}
    """.trimIndent()

    @Test
    fun `健康检查读取服务运行模式`() {
        runBlocking {
            FakeTwinServer { _ ->
                200 to """{"status":"ok","mode":"live","version":"0.2.0","started_at":"2026-12-26T11:50:00.000Z","server_time":"2026-12-26T12:00:01.000Z","iotda_configured":true}"""
            }.use { server ->
                val client = TwinClient(server.baseUrl, "DEMO-01") { 0L }

                val result = client.health()

                assertEquals(TwinResult.Success(TwinHealth("ok", "live", "0.2.0", true)), result)
                assertEquals("/api/v1/health", server.requests.single().path)
                assertEquals("GET", server.requests.single().method)
            }
        }
    }

    @Test
    fun `心跳 POST 契约路径和载荷并取回当前任务`() {
        runBlocking {
            FakeTwinServer { _ ->
                200 to """{"server_time":"2026-12-26T12:00:00.120Z","truck_id":"DEMO-01","task":$taskJson}"""
            }.use { server ->
                val client = TwinClient(server.baseUrl, "DEMO-01") { 0L }

                val result = client.sendHeartbeat(
                    HeartbeatPayload(
                        scenario = "HELMET",
                        frameSource = "camera",
                        sceneMode = "reality",
                        cameraFacing = "front",
                        batteryPct = 78,
                    ),
                )

                val ack = (result as TwinResult.Success).value
                assertEquals("2026-12-26T12:00:00.120Z", ack.serverTime)
                assertEquals("DEMO-01", ack.truckId)
                assertEquals("t-20261226-0007", ack.task?.taskId)
                assertEquals("LOADING", ack.task?.status)
                assertEquals("HAUL", ack.task?.taskType)
                assertEquals("enter LOAD_ZONE", ack.task?.history?.last()?.event)

                val request = server.requests.single()
                assertEquals("POST", request.method)
                assertEquals("/api/v1/trucks/DEMO-01/heartbeat", request.path)
                val sent: JsonNode = mapper.readTree(request.body)
                assertEquals("1970-01-01T00:00:00.000Z", sent["ts"].asText())
                assertEquals("HELMET", sent["scenario"].asText())
                assertEquals("camera", sent["frame_source"].asText())
                assertEquals("reality", sent["scene_mode"].asText())
                assertEquals("front", sent["camera_facing"].asText())
                assertEquals("0.2.0", sent["app_version"].asText())
                assertEquals(78, sent["battery_pct"].asInt())
            }
        }
    }

    @Test
    fun `无任务心跳返回 null 任务且可选字段为空时省略`() {
        runBlocking {
            FakeTwinServer { _ ->
                200 to """{"server_time":"2026-12-26T12:00:05.120Z","truck_id":"DEMO-01","task":null}"""
            }.use { server ->
                val client = TwinClient(server.baseUrl, "DEMO-01") { 0L }

                val result = client.sendHeartbeat(HeartbeatPayload())

                val ack = (result as TwinResult.Success).value
                assertEquals(null, ack.task)
                val sent: JsonNode = mapper.readTree(server.requests.single().body)
                assertTrue(sent.has("ts"))
                assertTrue(sent["scenario"].isNull)
                assertTrue(sent["frame_source"].isNull)
                assertTrue(sent["scene_mode"].isNull)
                assertTrue(sent["camera_facing"].isNull)
                assertEquals("0.2.0", sent["app_version"].asText())
                assertTrue(!sent.has("battery_pct") || sent["battery_pct"].isNull)
            }
        }
    }

    @Test
    fun `上报 DetectionEvent 到契约路径并解析 accepted 和任务状态`() {
        runBlocking {
            FakeTwinServer { _ ->
                202 to """{"accepted":true,"event_id":"3f2a9c1e-7b4d-4e8a-9c21-5d6f7a8b9c0d","task_status":"SAFETY_HOLD","commands":[{"command_name":"CarEnable","paras":{"armed":false},"status":"confirmed","result_code":0},{"command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true},"status":"confirmed","result_code":0}]}"""
            }.use { server ->
                val client = TwinClient(server.baseUrl, "DEMO-01") { 0L }
                val event = DetectionEvent(
                    eventId = "3f2a9c1e-7b4d-4e8a-9c21-5d6f7a8b9c0d",
                    truckId = "DEMO-01",
                    scenario = "HELMET",
                    eventType = "NO_HELMET",
                    severity = "CRITICAL",
                    label = "head",
                    confidence = 0.87,
                    distanceM = null,
                    bbox = listOf(0.41, 0.22, 0.58, 0.61),
                    frameSource = "camera",
                    frameId = "road-000173",
                    sceneMode = "reality",
                    cameraFacing = "rear",
                    occurredAt = "2026-12-26T12:03:10.123Z",
                    debounce = DebounceInfo(confirmFrames = 3, cooldownMs = 3000, suppressedCount = 2),
                )

                val result = client.reportEvent(event)

                val ack = (result as TwinResult.Success).value
                assertTrue(ack.accepted)
                assertEquals("SAFETY_HOLD", ack.taskStatus)
                assertEquals("CarEnable", ack.commands.first().commandName)

                val request = server.requests.single()
                assertEquals("POST", request.method)
                assertEquals("/api/v1/trucks/DEMO-01/events", request.path)
                val sent: JsonNode = mapper.readTree(request.body)
                assertEquals("3f2a9c1e-7b4d-4e8a-9c21-5d6f7a8b9c0d", sent["event_id"].asText())
                assertEquals("DEMO-01", sent["truck_id"].asText())
                assertEquals("HELMET", sent["scenario"].asText())
                assertEquals("NO_HELMET", sent["event_type"].asText())
                assertEquals("CRITICAL", sent["severity"].asText())
                assertEquals("head", sent["label"].asText())
                assertEquals(0.87, sent["confidence"].asDouble(), 0.0)
                assertTrue(sent["distance_m"].isNull)
                assertEquals(0.41, sent["bbox"][0].asDouble(), 0.0)
                assertEquals("camera", sent["frame_source"].asText())
                assertEquals("road-000173", sent["frame_id"].asText())
                assertEquals("reality", sent["scene_mode"].asText())
                assertEquals("rear", sent["camera_facing"].asText())
                assertEquals("2026-12-26T12:03:10.123Z", sent["occurred_at"].asText())
                assertEquals(3, sent["debounce"]["confirm_frames"].asInt())
                assertEquals(3000, sent["debounce"]["cooldown_ms"].asInt())
                assertEquals(2, sent["debounce"]["suppressed_count"].asInt())
            }
        }
    }

    @Test
    fun `非 2xx 响应解析错误包络的 code 和 message`() {
        runBlocking {
            FakeTwinServer { _ ->
                400 to """{"error":{"code":"VALIDATION_ERROR","message":"请求参数不合法","details":{"field":"task_type"}}}"""
            }.use { server ->
                val client = TwinClient(server.baseUrl, "DEMO-01") { 0L }

                val result = client.sendHeartbeat(HeartbeatPayload(scenario = "ADAS"))

                assertEquals(
                    TwinResult.Failure(httpStatus = 400, code = "VALIDATION_ERROR", message = "请求参数不合法"),
                    result,
                )
            }
        }
    }

    @Test
    fun `孪生服务不可达时返回失败而不是抛异常`() {
        runBlocking {
            val client = TwinClient("http://127.0.0.1:1", "DEMO-01") { 0L }

            val result = client.health()

            assertTrue(result is TwinResult.Failure)
        }
    }
}

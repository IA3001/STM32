package com.miningtruck.experiment.hmi

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.miningtruck.experiment.hmi.vision.CameraFacing
import com.miningtruck.experiment.hmi.vision.CameraFrameSource
import com.miningtruck.experiment.hmi.vision.FrameSource
import com.miningtruck.experiment.hmi.vision.RawImage
import com.miningtruck.experiment.hmi.vision.SampleFrameSource
import com.miningtruck.experiment.hmi.vision.SamplePlayback
import com.miningtruck.experiment.hmi.vision.VisionEventDelivery
import com.miningtruck.experiment.hmi.vision.SceneMode
import com.miningtruck.experiment.hmi.vision.SourceSelection
import com.miningtruck.experiment.hmi.vision.VirtualDualFrameSource
import com.miningtruck.experiment.hmi.vision.VirtualLane
import com.miningtruck.experiment.hmi.vision.VisionFrame
import com.miningtruck.experiment.hmi.vision.VisionPipeline
import com.miningtruck.experiment.hmi.vision.VisionScenario
import com.miningtruck.experiment.hmi.vision.VisionSourceKind
import com.miningtruck.experiment.hmi.vision.VisionSourceState
import com.miningtruck.experiment.hmi.vision.YoloSession
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 视觉流水线到孪生服务事件上报的端到端测试（本地假 HTTP 服务，经真实 TwinClient）。
 * 不依赖 Android 运行时与原生推理。
 */
class VisionEventPipelineTest {
    private val mapper = ObjectMapper()

    private data class RecordedRequest(val method: String, val path: String, val body: String)

    private class FakeTwinServer(private val eventsResponse: String = EVENT_ACK) : AutoCloseable {
        val requests = CopyOnWriteArrayList<RecordedRequest>()
        private val socket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
        private val running = AtomicBoolean(true)
        val baseUrl: String get() = "http://127.0.0.1:${socket.localPort}"

        init {
            thread(isDaemon = true, name = "fake-twin-server-pipeline") {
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
                        val request = RecordedRequest(
                            parts[0],
                            parts[1].substringBefore('?'),
                            String(bodyChars, 0, read),
                        )
                        requests += request
                        val response = if (request.path.endsWith("/events")) eventsResponse else HEARTBEAT_RESPONSE
                        writeResponse(stream.getOutputStream(), 202, response)
                    }
                }
            }
        }

        private fun writeResponse(out: OutputStream, status: Int, body: String) {
            val bytes = body.toByteArray(Charsets.UTF_8)
            val head = "HTTP/1.1 $status Accepted\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n"
            out.write(head.toByteArray(Charsets.US_ASCII))
            out.write(bytes)
            out.flush()
        }

        override fun close() {
            running.set(false)
            runCatching { socket.close() }
        }
    }

    private class FakeSession(private val output: Array<FloatArray>) : YoloSession {
        override fun run(input: FloatArray): Array<FloatArray> = output
        override fun close() = Unit
    }

    private fun zeroOutput(channels: Int, count: Int = 4): Array<FloatArray> =
        Array(channels) { FloatArray(count) }

    /**
     * 在 320 尺度、原图 640×480（scale=0.5, padY=40）下落到指定原图框的锚点：
     * cx=(x1+x2)/2*0.5, cy=(y1+y2)/2*0.5+40, w=(x2-x1)*0.5, h=(y2-y1)*0.5
     */
    private fun setAnchorFor640x480(
        output: Array<FloatArray>,
        index: Int,
        x1: Float,
        y1: Float,
        x2: Float,
        y2: Float,
        classId: Int,
        confidence: Float,
    ) {
        output[0][index] = (x1 + x2) * 0.5f * 0.5f
        output[1][index] = (y1 + y2) * 0.5f * 0.5f + 40f
        output[2][index] = (x2 - x1) * 0.5f
        output[3][index] = (y2 - y1) * 0.5f
        for (c in 4 until output.size) output[c][index] = 0f
        output[4 + classId][index] = confidence
    }

    private fun syntheticSource(playback: SamplePlayback = SamplePlayback()) =
        SampleFrameSource(playback) { RawImage(640, 480, IntArray(640 * 480)) }

    @Test
    fun `多人和截断的裸头框不能触发单人安检联锁`() {
        val out = zeroOutput(7)
        setAnchorFor640x480(out, 0, 0f, 80f, 100f, 170f, 1, 0.9f)
        var time = 0L
        val pipe = pipeline(FakeSession(out)) { time += 200L; time }
        pipe.selectScenario(VisionScenario.HELMET)
        pipe.selectSource(syntheticSource())
        repeat(3) { assertNull(pipe.processNext()!!.emittedEvent) }
        setAnchorFor640x480(out, 0, 40f, 80f, 100f, 170f, 1, 0.9f)
        setAnchorFor640x480(out, 1, 200f, 80f, 300f, 170f, 1, 0.9f)
        repeat(3) { assertNull(pipe.processNext()!!.emittedEvent) }
    }

    @Test
    fun `统一 baseline 模型按能力运行且切换来源清除确认历史`() {
        val out = zeroOutput(13)
        setAnchorFor640x480(out, 0, 192f, 168f, 320f, 432f, 0, 0.88f)
        val requested = mutableListOf<String>()
        var time = 1000L
        val pipe = VisionPipeline({ asset ->
            requested += asset
            FakeSession(out)
        }) { time += 200L; time }
        pipe.selectScenarios(setOf(VisionScenario.ADAS, VisionScenario.DMS))
        pipe.selectSource(syntheticSource())
        repeat(4) { assertNull(pipe.processNext()!!.emittedEvent) }
        assertTrue(requested.contains("adas9.onnx"))
        assertTrue(requested.contains("dms6_best.onnx"))
        val frame = pipe.processNext()!!
        assertEquals("ADAS", frame.emittedEvent?.scenario)
        pipe.selectScenarios(setOf(VisionScenario.HELMET))
        assertNull(pipe.processNext()!!.emittedEvent)
    }

    @Test
    fun `同类目标连续命中才确认道路风险并在前车消失后清除TTC`() {
        val out = zeroOutput(13)
        var time = 0L
        val pipe = VisionPipeline({ FakeSession(out) }) {
            time += 100L
            time
        }
        pipe.selectScenario(VisionScenario.ADAS)
        pipe.selectSource(syntheticSource())
        repeat(6) {
            setAnchorFor640x480(out, 0, 130f, 120f, 260f, 350f, 1 + it % 2, 0.89f)
            assertNull(pipe.processNext()!!.emittedEvent)
        }
        for (height in listOf(80f, 90f, 102f, 120f)) {
            setAnchorFor640x480(out, 0, 180f, 120f, 320f, 120f + height, 2, 0.9f)
            val frame = pipe.processNext()!!
            if (height == 120f) assertTrue(frame.review!!.contains("TTC"))
            // baseline ADAS now classifies vehicle/pedestrian risks through the same capability path;
            // the TTC-only sequence may confirm a local event on the fifth frame.
            if (height != 120f) assertNull(frame.emittedEvent)
        }
        out[6][0] = 0f
        assertTrue(pipe.processNext()!!.review?.contains("TTC") != true)
    }

    private fun pipeline(
        session: YoloSession,
        clock: () -> Long,
    ) = VisionPipeline(
        sessionFactory = { session },
        clock = clock,
    )

    @Test
    fun `上报与后续心跳暂停时确认帧和下一帧仍给出本地告警`() = runBlocking {
        val post = CompletableDeferred<Unit>()
        val heartbeat = CompletableDeferred<Unit>()
        val request = CompletableDeferred<DetectionEvent>()
        val acknowledged = CompletableDeferred<TwinResult<EventAck>>()
        val heartbeatStarted = CompletableDeferred<Unit>()
        val deliveryScope = CoroutineScope(coroutineContext + kotlinx.coroutines.SupervisorJob())
        val delivery = VisionEventDelivery(deliveryScope)
        val output = zeroOutput(7)
        setAnchorFor640x480(output, 0, 240f, 136f, 400f, 392f, classId = 1, confidence = 0.88f)
        val pipeline = VisionPipeline(
            sessionFactory = { FakeSession(output) },
            clock = { 1_000L },
        )
        pipeline.selectScenario(VisionScenario.HELMET)
        pipeline.selectSource(syntheticSource())
        repeat(2) { pipeline.processNext() }
        try {
            val confirmed = withTimeout(750) { pipeline.processNext()!! }
            val event = requireNotNull(confirmed.emittedEvent)
            assertTrue(confirmed.overlays.single().highlighted)
            assertNotNull(confirmed.bannerText)
            assertEquals(2, confirmed.alarmLevel)
            assertTrue(delivery.enqueue(
                stillConfigured = { true },
                post = {
                    request.complete(event)
                    post.await()
                    TwinResult.Success(EventAck(true, event.eventId, null, emptyList()))
                },
                complete = { result ->
                    acknowledged.complete(result)
                    launch {
                        heartbeatStarted.complete(Unit)
                        heartbeat.await()
                    }
                },
            ))
            assertEquals(event, withTimeout(750) { request.await() })
            assertNull(withTimeout(750) { pipeline.processNext()!! }.emittedEvent)
            post.complete(Unit)
            withTimeout(750) { heartbeatStarted.await() }
            assertTrue(acknowledged.await() is TwinResult.Success)
            assertNull(withTimeout(750) { pipeline.processNext()!! }.emittedEvent)
        } finally {
            heartbeat.complete(Unit)
            deliveryScope.cancel()
        }
    }

    @Test
    fun `样本连续帧和冷却都不能影响相机的第一个事件`() {
        val output = zeroOutput(7)
        setAnchorFor640x480(output, 0, 240f, 136f, 400f, 392f, classId = 1, confidence = 0.88f)
        val camera = CameraFrameSource()
        val image = RawImage(640, 480, IntArray(640 * 480))
        val pipeline = pipeline(FakeSession(output)) { 10_000L }
        pipeline.selectScenario(VisionScenario.HELMET)
        pipeline.selectSource(syntheticSource())
        repeat(2) { assertNull(pipeline.processNext()!!.emittedEvent) }
        pipeline.selectSource(camera)
        repeat(2) {
            camera.submit(image)
            assertNull(pipeline.processNext()!!.emittedEvent)
        }
        camera.submit(image)
        assertEquals("camera", pipeline.processNext()!!.emittedEvent!!.frameSource)

        pipeline.selectSource(syntheticSource())
        repeat(2) { assertNull(pipeline.processNext()!!.emittedEvent) }
        assertEquals("sample", pipeline.processNext()!!.emittedEvent!!.frameSource)
        pipeline.selectSource(null)
        assertNull(pipeline.processNext())
        pipeline.selectSource(camera)
        repeat(2) {
            camera.submit(image)
            assertNull(pipeline.processNext()!!.emittedEvent)
        }
        camera.submit(image)
        val event = requireNotNull(pipeline.processNext()!!.emittedEvent)
        assertEquals("camera", event.frameSource)
        assertEquals("camera--6", event.frameId)
        assertEquals(0, event.debounce.suppressedCount)
    }

    @Test
    fun `无帧初启与过期缓存不算取流 恢复帧开启新确认序列`() {
        val image = RawImage(640, 480, IntArray(640 * 480))
        val output = zeroOutput(7)
        setAnchorFor640x480(output, 0, 240f, 136f, 400f, 392f, classId = 1, confidence = 0.88f)
        var now = 10_000L
        val camera = CameraFrameSource { now }
        val pipeline = pipeline(FakeSession(output)) { now }
        pipeline.selectScenario(VisionScenario.HELMET)
        pipeline.selectSource(camera)
        assertTrue(!camera.isStreaming())
        assertNull(pipeline.processNext())
        repeat(2) {
            camera.submit(image)
            assertNull(pipeline.processNext()!!.emittedEvent)
            now += 100
        }
        camera.submit(image)
        val previousEpoch = pipeline.processNext()!!.streamEpoch
        camera.submit(image) // buffered before the stall
        now += 1_250
        assertTrue(!camera.isStreaming())
        assertNull(pipeline.processNext())
        repeat(2) {
            camera.submit(image)
            assertTrue(camera.isStreaming())
            assertTrue(!camera.isStreaming(previousEpoch))
            assertNull(pipeline.processNext()!!.emittedEvent)
            now += 100
        }
        camera.submit(image)
        val found = requireNotNull(pipeline.processNext()!!.emittedEvent)
        assertEquals("camera--7", found.frameId)
        assertEquals("1970-01-01T00:00:11.450Z", found.occurredAt)
    }

    @Test
    fun `样本回放连续命中三帧后构造契约事件并经 TwinClient 上报`() {
        runBlocking {
            FakeTwinServer().use { server ->
                val twin = TwinClient(server.baseUrl, "DEMO-01")
                val output = zeroOutput(7)
                // 原图 640x480 下 head 框 [240,136]-[400,392]
                setAnchorFor640x480(output, 0, 240f, 136f, 400f, 392f, classId = 1, confidence = 0.88f)
                var clockMs = 10_000L
                val pipeline = pipeline(FakeSession(output)) { clockMs }
                pipeline.selectScenario(VisionScenario.HELMET)
                pipeline.selectSource(syntheticSource())

                // 连续三帧命中：前两帧不产生事件，第三帧触发上报
                clockMs = 10_000L
                val first = pipeline.processNext()!!
                clockMs = 10_100L
                val second = pipeline.processNext()!!
                clockMs = 10_200L
                val third = pipeline.processNext()!!

                assertNull(first.emittedEvent)
                assertNull(second.emittedEvent)
                val event = third.emittedEvent!!
                assertEquals("HELMET", event.scenario)
                assertEquals("NO_HELMET", event.eventType)
                assertEquals("CRITICAL", event.severity)
                assertEquals("DEMO-01", event.truckId)
                assertEquals("head", event.label)
                assertEquals(0.88, event.confidence!!, 1e-3)
                assertNull(event.distanceM)
                val bbox = requireNotNull(event.bbox)
                assertEquals(0.375, bbox[0], 1e-4)
                assertEquals(0.2833, bbox[1], 1e-4)
                assertEquals(0.625, bbox[2], 1e-4)
                assertEquals(0.8167, bbox[3], 1e-4)
                assertEquals("sample", event.frameSource)
                assertEquals("sample-helmet-1-2", event.frameId)
                assertEquals(3, event.debounce.confirmFrames)
                assertEquals(3000, event.debounce.cooldownMs)
                assertEquals(0, event.debounce.suppressedCount)
                // occurred_at 是连续命中的第一帧时刻（10_000ms）
                assertEquals("1970-01-01T00:00:10.000Z", event.occurredAt)
                assertTrue(
                    event.eventId.matches(
                        Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}"),
                    ),
                )
                val ack = twin.reportEvent(event) as TwinResult.Success
                assertEquals("SAFETY_HOLD", ack.value.taskStatus)
                assertEquals(2, third.alarmLevel)

                // 事件已被上报到假孪生服务
                val request = server.requests.single { it.path == "/api/v1/trucks/DEMO-01/events" }
                assertEquals("POST", request.method)
                val body: JsonNode = mapper.readTree(request.body)
                assertEquals(event.eventId, body["event_id"].asText())
                assertEquals("DEMO-01", body["truck_id"].asText())
                assertEquals("HELMET", body["scenario"].asText())
                assertEquals("NO_HELMET", body["event_type"].asText())
                assertEquals("CRITICAL", body["severity"].asText())
                assertEquals("sample", body["frame_source"].asText())
                assertEquals("sample-helmet-1-2", body["frame_id"].asText())
                assertEquals("1970-01-01T00:00:10.000Z", body["occurred_at"].asText())
                assertEquals(3, body["debounce"]["confirm_frames"].asInt())
                assertEquals(3000, body["debounce"]["cooldown_ms"].asInt())
                assertEquals(0, body["debounce"]["suppressed_count"].asInt())
            }
        }
    }

    @Test
    fun `ADAS 样本连续五帧确认后事件携带距离 冷却期内重复命中被抑制并累计`() {
        runBlocking {
            FakeTwinServer().use { server ->
                val twin = TwinClient(server.baseUrl, "DEMO-01")
                val output = zeroOutput(13)
                // 原图 640x480 下 pedestrian 框 [192,168]-[320,432]：h=264 → d=0.8*640*1.65/264=3.2m
                setAnchorFor640x480(output, 0, 192f, 168f, 320f, 432f, classId = 0, confidence = 0.77f)
                var clockMs = 20_000L
                val pipeline = pipeline(FakeSession(output)) { clockMs }
                pipeline.selectScenario(VisionScenario.ADAS)
                pipeline.selectSource(syntheticSource())

                var last: com.miningtruck.experiment.hmi.vision.FrameOutcome? = null
                repeat(5) { index ->
                    clockMs += 100L
                    last = pipeline.processNext()!!
                    if (index < 4) assertNull(last.emittedEvent)
                }
                val event = last!!.emittedEvent!!
                assertEquals("ADAS", event.scenario)
                assertEquals("ADAS_COLLISION_RISK", event.eventType)
                assertEquals("CRITICAL", event.severity)
                assertEquals("pedestrian", event.label)
                assertEquals(3.2, event.distanceM!!, 0.02)
                assertEquals(5, event.debounce.confirmFrames)
                assertEquals(5000, event.debounce.cooldownMs)
                assertEquals("sample-adas-1-4", event.frameId)
                // occurred_at 为连续命中第一帧（20_100ms）
                assertEquals("1970-01-01T00:00:20.100Z", event.occurredAt)

                // 冷却期内再连续命中应被抑制并累计 suppressed_count
                val suppressedFrames = mutableListOf<Int>()
                repeat(3) {
                    clockMs += 100L
                    val suppressed = pipeline.processNext()!!
                    assertNull(suppressed.emittedEvent)
                    suppressedFrames += suppressed.suppressedCount
                }
                assertEquals(listOf(1, 2, 3), suppressedFrames)
                twin.reportEvent(event)
                assertEquals(1, server.requests.count { it.path.endsWith("/events") })
            }
        }
    }

    @Test
    fun `冷却结束后再次确认生成新事件 携带上一次被抑制次数且 event_id 不同`() {
        runBlocking {
            FakeTwinServer().use { server ->
                val twin = TwinClient(server.baseUrl, "DEMO-01")
                val output = zeroOutput(7)
                setAnchorFor640x480(output, 0, 240f, 136f, 400f, 392f, classId = 1, confidence = 0.88f)
                var clockMs = 1_000L
                val pipeline = pipeline(FakeSession(output)) { clockMs }
                pipeline.selectScenario(VisionScenario.HELMET)
                pipeline.selectSource(syntheticSource())

                var firstEvent: DetectionEvent? = null
                var secondEvent: DetectionEvent? = null
                // 三个确认帧 + 冷却期三帧 + 6000ms 后三个确认帧
                val presses = listOf(100L, 200L, 300L, 400L, 500L, 600L, 6_400L, 6_500L, 6_600L)
                presses.forEachIndexed { i, delta ->
                    clockMs = 1_000L + delta
                    val outcome = pipeline.processNext()!!
                    if (i == 2) firstEvent = outcome.emittedEvent
                    if (i == 8) secondEvent = outcome.emittedEvent
                }
                val first = requireNotNull(firstEvent)
                val second = requireNotNull(secondEvent)
                assertTrue(first.eventId != second.eventId)
                assertEquals(3, second.debounce.suppressedCount)
                assertEquals(3, second.debounce.confirmFrames)
                assertEquals("1970-01-01T00:00:07.400Z", second.occurredAt)
                twin.reportEvent(first)
                twin.reportEvent(second)
                assertEquals(2, server.requests.count { it.path.endsWith("/events") })
            }
        }
    }

    @Test
    fun `无命中帧时告警横幅为空 场景切换重置防抖累计`() {
        runBlocking {
            val helmetOut = zeroOutput(7)
            setAnchorFor640x480(helmetOut, 0, 240f, 136f, 400f, 392f, classId = 1, confidence = 0.9f)
            val adasEmpty = zeroOutput(13)
            var clockMs = 10_000L
            val pipeline = VisionPipeline(
                sessionFactory = { asset ->
                    FakeSession(if (asset == "helmet3_trained.onnx") helmetOut else adasEmpty)
                },
                clock = { clockMs },
            )
            pipeline.selectSource(syntheticSource())
            pipeline.selectScenario(VisionScenario.HELMET)

            // 两帧命中不足以确认
            clockMs = 10_100L
            pipeline.processNext()
            clockMs = 10_200L
            val second = pipeline.processNext()!!
            assertNull(second.emittedEvent)

            // 切到 ADAS（无命中）再切回 HELMET：连续帧清零，需重新累计 3 帧
            pipeline.selectScenario(VisionScenario.ADAS)
            clockMs = 10_300L
            val adasOutcome = pipeline.processNext()!!
            assertNull(adasOutcome.finding)
            assertNull(adasOutcome.bannerText)
            assertNull(adasOutcome.emittedEvent)

            pipeline.selectScenario(VisionScenario.HELMET)
            clockMs = 10_400L
            assertNull(pipeline.processNext()!!.emittedEvent)
            clockMs = 10_500L
            assertNull(pipeline.processNext()!!.emittedEvent)
            clockMs = 10_600L
            val confirmed = pipeline.processNext()!!
            assertNotNull(confirmed.emittedEvent)
            assertEquals("1970-01-01T00:00:10.400Z", confirmed.emittedEvent!!.occurredAt)
        }
    }

    @Test
    fun `本地告警与事件构造不需要孪生服务`() {
        runBlocking {
            val output = zeroOutput(7)
            setAnchorFor640x480(output, 0, 240f, 136f, 400f, 392f, classId = 1, confidence = 0.9f)
            var clockMs = 1_000L
            val pipeline = pipeline(FakeSession(output)) { clockMs }
            pipeline.selectScenario(VisionScenario.HELMET)
            pipeline.selectSource(syntheticSource())

            var outcome: com.miningtruck.experiment.hmi.vision.FrameOutcome? = null
            repeat(3) {
                clockMs += 50L
                outcome = pipeline.processNext()!!
            }
            val last = outcome!!
            assertNotNull(last.emittedEvent)
            assertEquals("CRITICAL", last.severity)
            assertTrue(last.bannerText!!.contains("安全帽"))
            assertEquals(2, last.alarmLevel)
        }
    }

    @Test
    fun `同一帧检测结果给出叠加框与告警横幅文案`() {
        runBlocking {
            val output = zeroOutput(13)
            // 原图 640x480 pedestrian 近距：h=264, d=3.2m -> CRITICAL
            setAnchorFor640x480(output, 0, 192f, 168f, 320f, 432f, classId = 0, confidence = 0.77f)
            var clockMs = 1_000L
            val pipeline = pipeline(FakeSession(output)) { clockMs }
            pipeline.selectScenario(VisionScenario.ADAS)
            pipeline.selectSource(syntheticSource())

            clockMs = 1_100L
            val outcome = pipeline.processNext()!!
            assertEquals(1, outcome.detections.size)
            assertEquals("pedestrian", outcome.detections.single().label)
            assertEquals(1, outcome.overlays.size)
            assertEquals("CRITICAL", outcome.severity)
            assertTrue(outcome.bannerText!!.contains("3.2"))
            assertTrue(outcome.bannerText.contains("危险"))
            assertTrue(outcome.overlays.single().label == "pedestrian")
            assertEquals(0.77f, outcome.overlays.single().confidence, 1e-3f)
        }
    }

    @Test
    fun `场景切换后使用对应模型资产会话并输出其他场景叠加框`() {
        runBlocking {
            val helmetOut = zeroOutput(7)
            setAnchorFor640x480(helmetOut, 0, 100f, 100f, 160f, 160f, classId = 0, confidence = 0.9f)
            val dmsOut = zeroOutput(9)
            setAnchorFor640x480(dmsOut, 0, 330f, 190f, 440f, 320f, classId = 3, confidence = 0.91f)
            val sessions = mutableMapOf(
                "helmet3_trained.onnx" to FakeSession(helmetOut),
                "dms6_best.onnx" to FakeSession(dmsOut),
            )
            val requested = mutableListOf<String>()
            var clockMs = 1_000L
            val pipeline = VisionPipeline(
                sessionFactory = { asset -> requested += asset; sessions.getValue(asset) },
                clock = { clockMs },
            )
            pipeline.selectSource(syntheticSource())
            pipeline.selectScenario(VisionScenario.HELMET)
            clockMs = 1_100L
            pipeline.processNext()
            pipeline.selectScenario(VisionScenario.DMS)
            clockMs = 1_200L
            val dms = pipeline.processNext()!!

            assertEquals(listOf("helmet3_trained.onnx", "dms6_best.onnx"), requested)
            assertEquals(VisionScenario.DMS, dms.scenario)
            assertEquals("DMS_DRIVER_ALERT", dms.finding!!.eventType)
            assertEquals("CRITICAL", dms.severity)
            assertEquals("Phone", dms.overlays.single().label)
            assertTrue(dms.bannerText!!.contains("手机"))
        }
    }

    @Test
    fun `真实孪生服务不可达时上报失败不阻断本地告警`() {
        runBlocking {
            val output = zeroOutput(7)
            setAnchorFor640x480(output, 0, 240f, 136f, 400f, 392f, classId = 1, confidence = 0.9f)
            var clockMs = 1_000L
            val pipeline = pipeline(FakeSession(output)) { clockMs }
            pipeline.selectScenario(VisionScenario.HELMET)
            pipeline.selectSource(syntheticSource())

            var last: com.miningtruck.experiment.hmi.vision.FrameOutcome? = null
            repeat(3) {
                clockMs += 50L
                last = pipeline.processNext()!!
            }
            val event = requireNotNull(last!!.emittedEvent)
            assertTrue(TwinClient("http://127.0.0.1:1", "DEMO-01").reportEvent(event) is TwinResult.Failure)
            assertEquals(2, last.alarmLevel)
        }
    }

    @Test
    fun `2x2 热切换保留识别配置且事件携带来源模式与朝向`() {
        val out = zeroOutput(9)
        val adasOut = zeroOutput(13)
        setAnchorFor640x480(out, 0, 330f, 190f, 440f, 320f, classId = 3, confidence = 0.91f)
        var time = 1_000L
        val pipeline = VisionPipeline(
            sessionFactory = { asset ->
                when (asset) {
                    "dms6_best.onnx" -> FakeSession(out)
                    "adas9.onnx" -> FakeSession(adasOut)
                    else -> error("unexpected $asset")
                }
            },
            clock = { time },
        )
        var state = VisionSourceState()
            .selectScenario(VisionScenario.DMS)
        state = state.toggleCapability(VisionScenario.ADAS)
        assertTrue(VisionScenario.ADAS in state.enabledScenarios)
        assertTrue(state.scenario == VisionScenario.DMS)

        val twinSource = VirtualDualFrameSource(frameTimeoutMs = 2_000L, elapsedMs = { time })
        val image = RawImage(640, 480, IntArray(640 * 480))

        // 孪生前摄（驾驶舱）
        state = state.selectCell(SceneMode.TWIN, CameraFacing.FRONT)
        pipeline.selectScenario(state.scenario)
        pipeline.selectScenarios(state.enabledScenarios)
        twinSource.selectLane(state.selection.virtualLane)
        pipeline.selectSource(twinSource)
        var event: DetectionEvent? = null
        repeat(5) { index ->
            time += 100L
            twinSource.submitFrame(
                state.selection.virtualLane,
                VisionFrame(image, VisionSourceKind.TWIN.wire, "twin-cab-${index + 1}"),
            )
            event = pipeline.processNext()!!.emittedEvent
        }
        val cabEvent = requireNotNull(event)
        assertEquals("twin", cabEvent.frameSource)
        assertEquals("twin", cabEvent.sceneMode)
        assertEquals("front", cabEvent.cameraFacing)
        assertEquals("twin-cab-5", cabEvent.frameId)
        assertEquals("DMS", cabEvent.scenario)

        // 热切换到孪生后摄（前方道路），识别配置不变
        state = state.selectCell(SceneMode.TWIN, CameraFacing.REAR)
        assertEquals(VisionScenario.DMS, state.scenario)
        assertTrue(VisionScenario.ADAS in state.enabledScenarios)
        assertEquals(VirtualLane.ROAD, state.selection.virtualLane)
        // 旧车道残留帧不串入新车道
        twinSource.submitFrame(VirtualLane.CAB, VisionFrame(image, "twin", "cab-stale"))
        twinSource.selectLane(state.selection.virtualLane)
        assertNull(pipeline.processNext())
        event = null
        repeat(5) { index ->
            time += 100L
            twinSource.submitFrame(
                state.selection.virtualLane,
                VisionFrame(image, VisionSourceKind.TWIN.wire, "twin-road-${index + 1}"),
            )
            event = pipeline.processNext()!!.emittedEvent
        }
        val roadEvent = requireNotNull(event)
        assertEquals("twin", roadEvent.frameSource)
        assertEquals("twin", roadEvent.sceneMode)
        assertEquals("rear", roadEvent.cameraFacing)
        assertEquals("twin-road-5", roadEvent.frameId)
        assertEquals("DMS", roadEvent.scenario)

        // 热切换到现实前摄，场景与模型开关保持不变
        state = state.selectCell(SceneMode.REALITY, CameraFacing.FRONT)
        assertEquals(VisionScenario.DMS, state.scenario)
        assertTrue(VisionScenario.ADAS in state.enabledScenarios)
        val camera = CameraFrameSource(state.selection.facing.wire) { time }
        pipeline.selectSource(camera)
        event = null
        repeat(5) { index ->
            time += 100L
            camera.submit(image)
            event = pipeline.processNext()!!.emittedEvent
        }
        val cameraEvent = requireNotNull(event)
        assertEquals("camera", cameraEvent.frameSource)
        assertEquals("reality", cameraEvent.sceneMode)
        assertEquals("front", cameraEvent.cameraFacing)
        assertEquals("DMS", cameraEvent.scenario)
    }

    @Test
    fun `孪生或相机暂时无帧时不静默回退且超时后能恢复新流`() {
        val out = zeroOutput(9)
        setAnchorFor640x480(out, 0, 330f, 190f, 440f, 320f, classId = 3, confidence = 0.91f)
        var time = 1_000L
        val pipeline = VisionPipeline(
            sessionFactory = { asset -> if (asset == "dms6_best.onnx") FakeSession(out) else error("unexpected $asset") },
            clock = { time },
        )
        val twinSource = VirtualDualFrameSource(frameTimeoutMs = 2_000L, elapsedMs = { time })
        pipeline.selectScenario(VisionScenario.DMS)
        pipeline.selectSource(twinSource)
        twinSource.selectLane(VirtualLane.ROAD)
        assertNull(pipeline.processNext())

        val image = RawImage(640, 480, IntArray(640 * 480))
        var event: DetectionEvent? = null
        repeat(5) { index ->
            time += 100L
            twinSource.submitFrame(VirtualLane.ROAD, VisionFrame(image, "twin", "road-${index + 1}"))
            event = pipeline.processNext()!!.emittedEvent
        }
        val beforeOutage = requireNotNull(event)
        time += 2_500L
        assertTrue(!twinSource.isStreaming(VirtualLane.ROAD))
        assertNull(pipeline.processNext())
        repeat(5) { index ->
            time += 100L
            twinSource.submitFrame(VirtualLane.ROAD, VisionFrame(image, "twin", "road-resumed-${index + 1}"))
            event = pipeline.processNext()!!.emittedEvent
        }
        val resumed = requireNotNull(event)
        assertEquals("road-resumed-5", resumed.frameId)
        assertEquals(beforeOutage.scenario, resumed.scenario)
        assertEquals("twin", resumed.frameSource)
    }

    private companion object {
        const val EVENT_ACK =
            """{"accepted":true,"event_id":"x","task_status":"SAFETY_HOLD","commands":[{"command_name":"CarEnable","paras":{"armed":false},"status":"applied"},{"command_name":"ActuatorAction","paras":{"mode":"ALARM","alarm":true},"status":"applied"}]}"""
        const val HEARTBEAT_RESPONSE =
            """{"server_time":"2026-12-26T12:03:10.400Z","truck_id":"DEMO-01","task":null}"""
    }
}

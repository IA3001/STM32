package com.miningtruck.experiment.hmi.vision

import com.miningtruck.experiment.hmi.EventAck
import com.miningtruck.experiment.hmi.TwinResult
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** One FIFO worker for all confirmed events. Heartbeats use a separate worker. */
internal class VisionEventDelivery(scope: CoroutineScope, capacity: Int = 16) {
    private data class Submission(
        val stillConfigured: () -> Boolean,
        val post: suspend () -> TwinResult<EventAck>,
        val complete: (TwinResult<EventAck>) -> Unit,
    )

    private val pending = Channel<Submission>(capacity)

    init {
        scope.launch {
            for (item in pending) {
                if (!item.stillConfigured()) continue
                val result = try {
                    item.post()
                } catch (_: IOException) {
                    TwinResult.Failure(null, "IOTDA_ERROR", "无法连接孪生服务")
                }
                if (item.stillConfigured()) {
                    item.complete(if (result is TwinResult.Success && !result.value.accepted) {
                        TwinResult.Failure(null, "VALIDATION_ERROR", "孪生服务未受理事件")
                    } else {
                        result
                    })
                }
            }
        }.invokeOnCompletion { pending.cancel() }
    }

    /** True means queued, not delivered. Saturation is explicit and never replaces an older event. */
    fun enqueue(
        stillConfigured: () -> Boolean,
        post: suspend () -> TwinResult<EventAck>,
        complete: (TwinResult<EventAck>) -> Unit,
    ): Boolean = pending.trySend(Submission(stillConfigured, post, complete)).isSuccess
}

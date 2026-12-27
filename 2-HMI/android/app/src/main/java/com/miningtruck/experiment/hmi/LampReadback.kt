package com.miningtruck.experiment.hmi

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

private val basicUtc = DateTimeFormatter.ofPattern("uuuuMMdd'T'HHmmss'Z'")
    .withResolverStyle(ResolverStyle.STRICT).withZone(ZoneOffset.UTC)

internal fun shadowTime(text: String?): Instant? {
    if (text == null) return null
    return runCatching { Instant.parse(text) }
        .recoverCatching { basicUtc.parse(text, Instant::from) }.getOrNull()
}

/** 独立核对灯态。影子不能代替与命令匹配的设备回执。 */
internal class LampReadback(val on: Boolean, sent: Instant, previousSample: String?) {
    private val after = maxOf(sent, shadowTime(previousSample) ?: sent)

    fun matches(reading: VehicleTelemetry): Boolean =
        reading.ambientOn == on && shadowTime(reading.sampledAt)?.isAfter(after) == true
}

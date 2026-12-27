package com.miningtruck.experiment.hmi.vision

/** 防抖冷却器产生的一次事件元信息。 */
internal data class DebounceEmission(
    val occurredAtMs: Long,
    val confirmFrames: Int,
    val cooldownMs: Long,
    val suppressedCount: Int,
)

/**
 * 连续帧确认 + 冷却抑制（契约 [9] 的 `confirm_frames` / `cooldown_ms` / `suppressed_count`）。
 *
 * 语义：
 * - 连续命中 `confirmFrames` 帧才生成事件，`occurredAtMs` 记录这一段连续命中的第一帧时刻。
 * - 生成事件后进入 `cooldownMs` 冷却期，期间再次命中被抑制并累计 `suppressedCount`，不产生事件。
 * - 冷却结束后重新从 0 累计连续帧；命中中断会清零连续帧。
 */
internal class VisionDebouncer(
    private val confirmFrames: Int,
    private val cooldownMs: Long,
) {
    init {
        require(confirmFrames >= 1) { "confirmFrames 必须至少为 1" }
        require(cooldownMs >= 0L) { "cooldownMs 不能为负" }
    }

    private var streak = 0
    private var streakStartMs = 0L
    private var lastEmitMs: Long? = null
    private var suppressed = 0

    /** 当前命中片段是否已满足连续帧确认（用于界面持续告警显示）。 */
    var isConfirmed: Boolean = false
        private set

    /** 自上次事件以来被冷却抑制的检出次数。 */
    val suppressedCount: Int get() = suppressed

    /**
     * 推进一帧。
     * @return 满足确认且不在冷却期时返回事件元信息，否则 null。
     */
    fun onFrame(hit: Boolean, nowMs: Long): DebounceEmission? {
        if (!hit) {
            streak = 0
            isConfirmed = false
            return null
        }
        val lastEmit = lastEmitMs
        if (lastEmit != null && nowMs - lastEmit < cooldownMs) {
            suppressed++
            isConfirmed = true
            return null
        }
        if (streak == 0) {
            streakStartMs = nowMs
        }
        streak++
        if (streak < confirmFrames) {
            return null
        }
        val emission = DebounceEmission(
            occurredAtMs = streakStartMs,
            confirmFrames = confirmFrames,
            cooldownMs = cooldownMs,
            suppressedCount = suppressed,
        )
        isConfirmed = true
        streak = 0
        suppressed = 0
        lastEmitMs = nowMs
        return emission
    }

    fun interruptStreak() {
        streak = 0
        isConfirmed = false
    }

    fun reset() {
        streak = 0
        streakStartMs = 0L
        lastEmitMs = null
        suppressed = 0
        isConfirmed = false
    }
}

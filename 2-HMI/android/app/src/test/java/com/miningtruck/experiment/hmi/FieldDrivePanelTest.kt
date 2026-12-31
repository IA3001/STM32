package com.miningtruck.experiment.hmi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FieldDrivePanelTest {
    private fun state(
        requestId: String? = "request-1",
        canConfirm: Boolean = true,
        status: String = "requested",
    ) = DriveReadback(
        operator = "现场驾驶员",
        role = "local",
        owner = "local",
        leaseId = "lease-1",
        requestId = requestId,
        requester = "大屏调度员",
        status = status,
        canConfirm = canConfirm,
        motorArmed = true,
        safetyHold = false,
        left = 0,
        right = 0,
        renewAfterMs = 250,
    )

    @Test
    fun `停车待确认时仍显示交接入口但保持禁用`() {
        val action = handoffRequest(state(status = "parking_unconfirmed"), pendingStop = true)

        assertNotNull(action)
        assertEquals("request-1", action?.requestId)
        assertFalse(action?.enabled == true)
        assertEquals("停车并同意接管（等待停车确认）", action?.label)
    }

    @Test
    fun `待确认请求在停车完成后可执行交接`() {
        val action = handoffRequest(state(), pendingStop = false)

        assertNotNull(action)
        assertTrue(action?.enabled == true)
        assertEquals("停车并同意接管", action?.label)
    }

    @Test
    fun `没有现场确认请求时不显示交接入口`() {
        assertNull(handoffRequest(state(requestId = null), pendingStop = false))
        assertNull(handoffRequest(state(canConfirm = false), pendingStop = false))
    }

    @Test
    fun `停车待确认且没有请求时仍显示交接入口原因`() {
        assertEquals(
            "交接入口：等待车端确认停车",
            handoffPlaceholder(state(requestId = null, status = "parking_unconfirmed"), pendingStop = true),
        )
    }

    @Test
    fun `本平板持有租约时不应遮住解锁动力入口`() {
        assertNull(handoffPlaceholder(state(requestId = null), pendingStop = false))
    }

    @Test
    fun `现场驾驶员没有租约时才显示等待大屏接管`() {
        val withoutLease = state(requestId = null).copy(leaseId = null)

        assertEquals(
            "等待大屏发起接管",
            handoffPlaceholder(withoutLease, pendingStop = false),
        )
    }
}

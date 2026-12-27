package com.miningtruck.experiment.hmi.vision

import java.nio.ByteBuffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class RawImageSupportTest {
    private fun pixel(argb: Int) = argb

    @Test
    fun `0 度旋转原样返回`() {
        val image = RawImage(2, 1, intArrayOf(1, 2))
        assertSame(image, rotateRawImage(image, 0))
        assertSame(image, rotateRawImage(image, 360))
    }

    @Test
    fun `顺时针 90 度旋转把 2x1 变为 1x2 且左上为原左下`() {
        // 原图 2x1: [A, B]；顺时针 90° → 1x2: 上 A，下 B
        val a = pixel(0xFF112233.toInt())
        val b = pixel(0xFF445566.toInt())
        val rotated = rotateRawImage(RawImage(2, 1, intArrayOf(a, b)), 90)

        assertEquals(1, rotated.width)
        assertEquals(2, rotated.height)
        assertEquals(a, rotated.pixels[0])
        assertEquals(b, rotated.pixels[1])
    }

    @Test
    fun `180 度旋转把 2x1 反转为 2x1 交换左右`() {
        val a = pixel(0xFF111111.toInt())
        val b = pixel(0xFF222222.toInt())
        val rotated = rotateRawImage(RawImage(2, 1, intArrayOf(a, b)), 180)
        assertEquals(2, rotated.width)
        assertEquals(1, rotated.height)
        assertEquals(b, rotated.pixels[0])
        assertEquals(a, rotated.pixels[1])
    }

    @Test
    fun `270 度旋转把 2x1 变为 1x2 且上为原右侧`() {
        val a = pixel(0xFFAAAAAA.toInt())
        val b = pixel(0xFFBBBBBB.toInt())
        val rotated = rotateRawImage(RawImage(2, 1, intArrayOf(a, b)), 270)
        assertEquals(1, rotated.width)
        assertEquals(2, rotated.height)
        assertEquals(b, rotated.pixels[0])
        assertEquals(a, rotated.pixels[1])
    }

    @Test
    fun `RGBA 行填充被忽略 像素按 RGBA 顺序解析`() {
        // 2x2 图，rowStride=12（多 4 字节填充），pixelStride=4
        val buffer = ByteBuffer.allocate(24)
        fun put(r: Int, g: Int, b: Int, a: Int) {
            buffer.put(r.toByte()); buffer.put(g.toByte()); buffer.put(b.toByte()); buffer.put(a.toByte())
        }
        put(10, 20, 30, 255); put(40, 50, 60, 255)
        put(0, 0, 0, 0) // 行尾 4 字节填充
        put(70, 80, 90, 255); put(100, 110, 120, 255)
        put(0, 0, 0, 0) // 行尾 4 字节填充
        buffer.position(0)

        val raw = rgbaImageProxyToRawImage(2, 2, 4, 12, buffer)

        assertEquals(2, raw.width)
        assertEquals(2, raw.height)
        assertEquals(0xFF0A141E.toInt(), raw.pixels[0])
        assertEquals(0xFF28323C.toInt(), raw.pixels[1])
        assertEquals(0xFF46505A.toInt(), raw.pixels[2])
        assertEquals(0xFF646E78.toInt(), raw.pixels[3])
    }
}

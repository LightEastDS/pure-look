package io.github.lighteastds.purelook.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

class TcpFrameParserTest {

    private fun makeBoundaryStream(jpeg: ByteArray, accel: Int, trailingPad: Int = 0): ByteArray {
        val payload = jpeg.copyOf(jpeg.size + trailingPad)
        // Firmware inverts middle byte of payload
        val mid = payload.size ushr 1
        payload[mid] = (payload[mid].toInt() xor 0xFF).toByte()

        val header = ByteArray(32)
        header[1] = 0 // video
        header[2] = ProtocolConstants.VIDEO_FORMAT_MJPEG.toByte()
        PacketCodec.putI32Le(header, 4, payload.size)
        PacketCodec.putI32Le(header, 12, 99)
        PacketCodec.putI32Le(header, 20, accel)
        PacketCodec.putI32Le(header, 24, 1280)
        PacketCodec.putI32Le(header, 28, 720)

        val out = ByteArrayOutputStream()
        out.write("BoundaryS".toByteArray(Charsets.US_ASCII))
        out.write(header)
        out.write(payload)
        out.write("BoundaryE".toByteArray(Charsets.US_ASCII))
        return out.toByteArray()
    }

    @Test
    fun boundaryMode_handlesSplitReadsAndMiddleByteDescramble() {
        val jpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0x10, 0x20, 0x30, 0x40, 0x50,
            0xFF.toByte(), 0xD9.toByte()
        )
        val stream = makeBoundaryStream(jpeg, accel = 0x123456, trailingPad = 4)
        val combined = stream + stream

        val parser = TcpFrameParser()
        val frames = mutableListOf<VideoFrame>()

        // Feed 3 bytes at a time to stress delimiter and header splitting
        var pos = 0
        while (pos < combined.size) {
            val end = minOf(pos + 3, combined.size)
            val slice = combined.copyOfRange(pos, end)
            parser.feed(slice, slice.size) { frames.add(it) }
            pos = end
        }

        assertEquals(2, frames.size)
        for (frame in frames) {
            assertEquals("TCP-Boundary", frame.transport)
            assertEquals(1280, frame.width)
            assertEquals(720, frame.height)
            assertEquals(0x123456, frame.accelerometerRaw)
            assertArrayEquals(jpeg, frame.jpegBytes)
        }
    }

    @Test
    fun rawMjpegMode_extractsConsecutiveJpegsAcrossSplits() {
        val j1 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x01, 0xFF.toByte(), 0x02, 0xFF.toByte(), 0xD9.toByte())
        val j2 = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x09, 0x0A, 0xFF.toByte(), 0xD9.toByte())
        val rawStream = byteArrayOf(0x00, 0x11) + j1 + byteArrayOf(0x22) + j2

        val parser = TcpFrameParser()
        val frames = mutableListOf<VideoFrame>()
        for (b in rawStream) {
            parser.feed(byteArrayOf(b), 1) { frames.add(it) }
        }

        assertEquals(2, frames.size)
        assertEquals("TCP-Raw", frames[0].transport)
        assertArrayEquals(j1, frames[0].jpegBytes)
        assertArrayEquals(j2, frames[1].jpegBytes)
    }
}

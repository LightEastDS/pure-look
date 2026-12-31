package io.github.lighteastds.purelook.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class UdpFrameAssemblerTest {

    private fun makeFakeJpeg(bodyLen: Int): ByteArray {
        val arr = ByteArray(bodyLen + 4)
        arr[0] = 0xFF.toByte()
        arr[1] = 0xD8.toByte()
        for (i in 0 until bodyLen) {
            arr[2 + i] = ((i * 31 + 7) and 0x7F).toByte()
        }
        arr[arr.size - 2] = 0xFF.toByte()
        arr[arr.size - 1] = 0xD9.toByte()
        return arr
    }

    private fun makeU3Packet(
        frameId: Int,
        totalFrameSize: Int,
        chunkSeq: Int,
        totalChunks: Int,
        payload: ByteArray,
        width: Int = 1280,
        height: Int = 720,
        accel: Int = 0x01020304,
        encFlag: Int = 0,
        seed: Int = 0x13579BDF
    ): ByteArray {
        val pkt = ByteArray(ProtocolConstants.U3_HEADER_SIZE + payload.size)
        pkt[0] = 0x01 // non-0x66
        PacketCodec.putU16Le(pkt, 2, ProtocolConstants.U3_PACKET_TYPE_VIDEO)
        PacketCodec.putI32Le(pkt, 8, accel)
        PacketCodec.putI32Le(pkt, 16, encFlag)
        pkt[24] = ProtocolConstants.VIDEO_FORMAT_MJPEG.toByte()
        PacketCodec.putI32Le(pkt, 25, frameId)
        PacketCodec.putI32Le(pkt, 29, totalFrameSize)
        PacketCodec.putU16Le(pkt, 33, chunkSeq)
        PacketCodec.putU16Le(pkt, 35, totalChunks)
        PacketCodec.putU16Le(pkt, 37, payload.size)
        PacketCodec.putU16Le(pkt, 43, width)
        PacketCodec.putU16Le(pkt, 45, height)
        PacketCodec.putI32Le(pkt, 47, seed)
        System.arraycopy(payload, 0, pkt, ProtocolConstants.U3_HEADER_SIZE, payload.size)
        return pkt
    }

    @Test
    fun variantU3_reassemblesOutOfOrderInterleavedAndDescrambles() {
        val assembler = UdpFrameAssembler()
        val jpeg1 = makeFakeJpeg(3000)
        val jpeg2 = makeFakeJpeg(2500)

        val seed1 = -102938475
        val scrambled1 = jpeg1.copyOf()
        val flipIdx1 = PacketCodec.encodeIndex(seed1, scrambled1.size)
        scrambled1[flipIdx1] = (scrambled1[flipIdx1].toInt() xor 0xFF).toByte()

        // Split jpeg1 into 3 chunks (custom MTU 1200) and jpeg2 into 2 chunks (encFlag = 0x22 plain)
        val f1c1 = scrambled1.copyOfRange(0, 1200)
        val f1c2 = scrambled1.copyOfRange(1200, 2400)
        val f1c3 = scrambled1.copyOfRange(2400, scrambled1.size)

        val f2c1 = jpeg2.copyOfRange(0, 1400)
        val f2c2 = jpeg2.copyOfRange(1400, jpeg2.size)

        // Feed out-of-order and interleaved across the 2 double-buffer slots
        assertNull(assembler.feed(makeU3Packet(10, scrambled1.size, 2, 3, f1c2, seed = seed1), ProtocolConstants.U3_HEADER_SIZE + f1c2.size))
        assertNull(assembler.feed(makeU3Packet(11, jpeg2.size, 2, 2, f2c2, encFlag = 0x22), ProtocolConstants.U3_HEADER_SIZE + f2c2.size))
        // Duplicate chunk should be ignored
        assertNull(assembler.feed(makeU3Packet(10, scrambled1.size, 2, 3, f1c2, seed = seed1), ProtocolConstants.U3_HEADER_SIZE + f1c2.size))
        assertNull(assembler.feed(makeU3Packet(10, scrambled1.size, 1, 3, f1c1, seed = seed1), ProtocolConstants.U3_HEADER_SIZE + f1c1.size))

        // Complete frame 11 first
        val out2 = assembler.feed(makeU3Packet(11, jpeg2.size, 1, 2, f2c1, encFlag = 0x22), ProtocolConstants.U3_HEADER_SIZE + f2c1.size)
        assertNotNull(out2)
        assertEquals(11L, out2!!.frameId)
        assertEquals("UDP-U3", out2.transport)
        assertArrayEquals(jpeg2, out2.jpegBytes)

        // Complete frame 10 next
        val out1 = assembler.feed(makeU3Packet(10, scrambled1.size, 3, 3, f1c3, accel = 0x00112233, seed = seed1), ProtocolConstants.U3_HEADER_SIZE + f1c3.size)
        assertNotNull(out1)
        assertEquals(10L, out1!!.frameId)
        assertEquals(0x00112233, out1.accelerometerRaw)
        assertEquals(1280, out1.width)
        assertEquals(720, out1.height)
        assertArrayEquals(jpeg1, out1.jpegBytes)
    }

    @Test
    fun variantU3_singleChunkFrameWorksImmediately() {
        val assembler = UdpFrameAssembler()
        val jpeg = makeFakeJpeg(400)
        val seed = 98765
        val scrambled = jpeg.copyOf()
        val idx = PacketCodec.encodeIndex(seed, scrambled.size)
        scrambled[idx] = (scrambled[idx].toInt() xor 0xFF).toByte()

        val pkt = makeU3Packet(1, scrambled.size, 1, 1, scrambled, seed = seed)
        val out = assembler.feed(pkt, pkt.size)
        assertNotNull(out)
        assertArrayEquals(jpeg, out!!.jpegBytes)
    }

    @Test
    fun variantU1_reassemblesStartMidEnd() {
        val assembler = UdpFrameAssembler()
        val jpeg = makeFakeJpeg(300)
        val c0 = jpeg.copyOfRange(0, 100)
        val c1 = jpeg.copyOfRange(100, 200)
        val c2 = jpeg.copyOfRange(200, jpeg.size)

        fun buildU1(posType: Int, chunkIdx: Int, chunk: ByteArray): ByteArray {
            val pkt = ByteArray(24 + chunk.size)
            pkt[0] = ProtocolConstants.U1_MAGIC.toByte()
            pkt[1] = posType.toByte()
            pkt[2] = ProtocolConstants.VIDEO_FORMAT_MJPEG.toByte()
            pkt[3] = 7 // frameId
            PacketCodec.putI32Le(pkt, 4, jpeg.size)
            PacketCodec.putU16Le(pkt, 8, 640)
            PacketCodec.putU16Le(pkt, 10, 480)
            PacketCodec.putU16Le(pkt, 12, chunkIdx)
            PacketCodec.putU16Le(pkt, 14, chunk.size)
            PacketCodec.putI32Le(pkt, 16, 0x050607)
            System.arraycopy(chunk, 0, pkt, 24, chunk.size)
            return pkt
        }

        val p0 = buildU1(1, 0, c0)
        val p1 = buildU1(3, 1, c1)
        val p2 = buildU1(2, 2, c2)
        assertNull(assembler.feed(p0, p0.size))
        assertNull(assembler.feed(p1, p1.size))
        val out = assembler.feed(p2, p2.size)
        assertNotNull(out)
        assertEquals("UDP-U1", out!!.transport)
        assertEquals(640, out.width)
        assertEquals(480, out.height)
        assertEquals(0x050607, out.accelerometerRaw)
        assertArrayEquals(jpeg, out.jpegBytes)
    }

    @Test
    fun variantU2_latchesOn1472PacketAndReassembles() {
        val assembler = UdpFrameAssembler()
        val jpeg = makeFakeJpeg(1600)
        val firstPayload = jpeg.copyOfRange(0, 1464)
        val secondPayload = jpeg.copyOfRange(1464, jpeg.size)

        val p0 = ByteArray(1472)
        p0[0] = 5 // frameId
        p0[1] = 0 // not end
        p0[2] = 2 // totalChunks
        PacketCodec.putI32Le(p0, 3, 0x00010203)
        System.arraycopy(firstPayload, 0, p0, 8, firstPayload.size)

        val p1 = ByteArray(8 + secondPayload.size)
        p1[0] = 5
        p1[1] = 1 // end
        p1[2] = 2
        PacketCodec.putI32Le(p1, 3, 0x00010203)
        System.arraycopy(secondPayload, 0, p1, 8, secondPayload.size)

        assertNull(assembler.feed(p0, p0.size))
        val out = assembler.feed(p1, p1.size)
        assertNotNull(out)
        assertEquals("UDP-U2", out!!.transport)
        assertEquals(0x00010203, out.accelerometerRaw)
        assertArrayEquals(jpeg, out.jpegBytes)
    }
}

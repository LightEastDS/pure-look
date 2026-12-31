package io.github.lighteastds.purelook.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PacketCodecTest {

    @Test
    fun buildCmdPacket_matchesLittleEndianWireFormat() {
        val pkt = PacketCodec.buildCmdPacket(ProtocolConstants.CMD_GET_BATTERY2, 42)
        assertEquals(24, pkt.size)
        assertEquals(0x9999, PacketCodec.u16Le(pkt, 0))
        assertEquals(0x1017, PacketCodec.u16Le(pkt, 2))
        assertEquals(42, PacketCodec.i32Le(pkt, 4))
        for (i in 8 until 24) {
            assertEquals(0.toByte(), pkt[i])
        }
    }

    @Test
    fun buildStreamControlPacket_matchesStartAndStop() {
        val start = PacketCodec.buildStreamControlPacket(ProtocolConstants.UDP_STREAM_START)
        assertEquals(24, start.size)
        assertEquals(0x9999, PacketCodec.u16Le(start, 0))
        assertEquals(1, PacketCodec.u16Le(start, 2))

        val stop = PacketCodec.buildStreamControlPacket(ProtocolConstants.UDP_STREAM_STOP)
        assertEquals(0x9999, PacketCodec.u16Le(stop, 0))
        assertEquals(2, PacketCodec.u16Le(stop, 2))
    }

    @Test
    fun parseBatteryResponse_modernFirmware_normalChargingAndFull() {
        // Modern firmware, 85%, not charging
        val buf = ByteArray(24)
        PacketCodec.putU16Le(buf, 0, ProtocolConstants.MAGIC)
        PacketCodec.putU16Le(buf, 2, ProtocolConstants.CMD_GET_BATTERY2)
        PacketCodec.putI32Le(buf, 8, (0x08 shl 16) or 0x0001) // flags=0x08, val0>0
        PacketCodec.putI32Le(buf, 16, 0x10000 or 85)

        val status = PacketCodec.parseBatteryResponse(buf, buf.size)
        assertNotNull(status)
        assertTrue(status!!.online)
        assertTrue(status.isModernFirmware)
        assertEquals(85, status.percent)
        assertFalse(status.isCharging)
        assertFalse(status.isFull)
        assertEquals(((85 - 20) * 0.63 + 15).toInt(), status.estimatedMinutes(null))
        assertEquals(((85 - 20) * 0.875 + 20).toInt(), status.estimatedMinutes("H5Pro"))

        // Charging (flag bit 0 set)
        PacketCodec.putI32Le(buf, 8, (0x01 shl 16) or 1)
        val charging = PacketCodec.parseBatteryResponse(buf, buf.size)!!
        assertTrue(charging.isCharging)
        assertFalse(charging.isFull)

        // Full (flag bit 0 & bit 1 set)
        PacketCodec.putI32Le(buf, 8, (0x03 shl 16) or 1)
        val full = PacketCodec.parseBatteryResponse(buf, buf.size)!!
        assertTrue(full.isCharging)
        assertTrue(full.isFull)
    }

    @Test
    fun parseBatteryResponse_legacyFirmwareAndInvalidHeader() {
        val buf = ByteArray(24)
        PacketCodec.putU16Le(buf, 0, ProtocolConstants.MAGIC)
        PacketCodec.putU16Le(buf, 2, ProtocolConstants.CMD_GET_BATTERY2)
        PacketCodec.putI32Le(buf, 8, 60)
        PacketCodec.putI32Le(buf, 16, 0) // bit 16 clear -> legacy

        val status = PacketCodec.parseBatteryResponse(buf, buf.size)!!
        assertTrue(status.online)
        assertFalse(status.isModernFirmware)
        assertEquals(60, status.percent)

        // Invalid magic
        buf[0] = 0x11
        assertNull(PacketCodec.parseBatteryResponse(buf, buf.size))
    }

    @Test
    fun parseBoardInfoResponse_validatesXorAndParsesJson() {
        val json = """{"model":"P4","ssid_head":"AIR-ES-"}"""
        val payload = json.toByteArray(Charsets.UTF_8)
        var xor = 0
        for (b in payload) xor = xor xor (b.toInt() and 0xFF)

        val buf = ByteArray(24 + payload.size)
        PacketCodec.putU16Le(buf, 0, ProtocolConstants.MAGIC)
        PacketCodec.putU16Le(buf, 2, ProtocolConstants.CMD_GET_BOARD_INFO)
        PacketCodec.putI32Le(buf, 8, xor)
        PacketCodec.putI32Le(buf, 12, payload.size)
        System.arraycopy(payload, 0, buf, 24, payload.size)

        val info = PacketCodec.parseBoardInfoResponse(buf, buf.size)
        assertNotNull(info)
        assertEquals("P4", info!!.model)
        assertEquals("AIR-ES-", info.ssidHead)

        // Corrupt 1 byte -> XOR fails
        buf[24] = (buf[24].toInt() xor 1).toByte()
        assertNull(PacketCodec.parseBoardInfoResponse(buf, buf.size))
    }

    @Test
    fun encodeIndex_matchesUnsigned32BitFormulaIncludingHighBitSeeds() {
        // Verify exact formula with small, odd, even, and unsigned high-bit seeds
        fun reference(seed: Int, len: Int): Int {
            val s = seed.toLong() and 0xFFFFFFFFL
            val l = len.toLong() and 0xFFFFFFFFL
            val invEvenBit = ((l.inv() and 1L))
            val t = (((l xor s) + l + invEvenBit) and 0xFFFFFFFFL) xor l
            return (t % l).toInt()
        }

        val seeds = listOf(0, 1, 42, 0x12345678, 0x7FFFFFFF, -1, Int.MIN_VALUE, -123456789)
        val lengths = listOf(1, 2, 100, 1001, 16384, 48231)
        for (seed in seeds) {
            for (len in lengths) {
                val actual = PacketCodec.encodeIndex(seed, len)
                val expected = reference(seed, len)
                assertEquals("seed=$seed len=$len", expected, actual)
                assertTrue(actual in 0 until len)
            }
        }
        assertEquals(0, PacketCodec.encodeIndex(123, 0))
    }

    @Test
    fun descrambleUdpAndTcpFrame_roundTripsCleanly() {
        val original = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0x11, 0x22, 0x33, 0x44, 0xFF.toByte(), 0xD9.toByte())

        // UDP with encFlag != 0x22
        val udpScrambled = original.copyOf()
        val seed = -559038737 // 0xDEADBEEF
        val idx = PacketCodec.encodeIndex(seed, udpScrambled.size)
        udpScrambled[idx] = (udpScrambled[idx].toInt() xor 0xFF).toByte()
        PacketCodec.descrambleUdpFrame(udpScrambled, seed, encFlag = 0)
        assertArrayEquals(original, udpScrambled)

        // UDP with encFlag == 0x22 -> no change
        val udpPlain = original.copyOf()
        PacketCodec.descrambleUdpFrame(udpPlain, seed, encFlag = ProtocolConstants.U3_ENC_SKIP_FLAG)
        assertArrayEquals(original, udpPlain)

        // TCP middle byte
        val tcpScrambled = original.copyOf()
        val mid = tcpScrambled.size ushr 1
        tcpScrambled[mid] = (tcpScrambled[mid].toInt() xor 0xFF).toByte()
        PacketCodec.descrambleTcpFrame(tcpScrambled)
        assertArrayEquals(original, tcpScrambled)
    }

    @Test
    fun trimJpegTrailingPadding_stripsTrailingBytesAfterEoi() {
        val raw = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0x01, 0x02, 0x03,
            0xFF.toByte(), 0xD9.toByte(), 0x00, 0x00, 0x00
        )
        val trimmed = PacketCodec.trimJpegTrailingPadding(raw)
        assertEquals(7, trimmed.size)
        assertEquals(0xD9.toByte(), trimmed.last())
    }
}

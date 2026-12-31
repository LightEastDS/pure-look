package io.github.lighteastds.purelook.protocol

import java.nio.charset.StandardCharsets

data class BatteryStatus(
    val online: Boolean,
    val percent: Int,
    val isCharging: Boolean,
    val isFull: Boolean,
    val isModernFirmware: Boolean,
    val rawVal0: Int,
    val rawVal1: Int
) {
    fun estimatedMinutes(model: String? = null): Int {
        val pct = percent.coerceIn(0, 100)
        val highCapacity = model != null && ProtocolConstants.HIGH_CAPACITY_MODELS.any { model.contains(it, ignoreCase = true) }
        return if (highCapacity) {
            if (pct >= 20) ((pct - 20) * 0.875 + 20.0).toInt() else pct
        } else {
            if (pct >= 20) ((pct - 20) * 0.63 + 15.0).toInt() else (pct * 15 / 20)
        }
    }
}

data class BoardInfo(
    val rawJson: String,
    val model: String?,
    val ssidHead: String?
)

data class DeviceVersion(
    val low: Long,
    val high: Long,
    val versionCode: Int
)

data class VideoFrame(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
    val format: Int,
    val accelerometerRaw: Int,
    val frameId: Long,
    val transport: String
)

object PacketCodec {

    fun buildCmdPacket(cmdId: Int, seq: Int): ByteArray {
        val buf = ByteArray(24)
        putU16Le(buf, 0, ProtocolConstants.MAGIC)
        putU16Le(buf, 2, cmdId)
        putI32Le(buf, 4, seq)
        return buf
    }

    fun buildStreamControlPacket(cmd: Int): ByteArray {
        val buf = ByteArray(24)
        putU16Le(buf, 0, ProtocolConstants.MAGIC)
        putU16Le(buf, 2, cmd)
        return buf
    }

    fun parseBatteryResponse(buf: ByteArray, len: Int): BatteryStatus? {
        if (len < 20 || buf.size < 20) return null
        if (u16Le(buf, 0) != ProtocolConstants.MAGIC || u16Le(buf, 2) != ProtocolConstants.CMD_GET_BATTERY2) {
            return null
        }
        val val0 = i32Le(buf, 8)
        val raw1 = i32Le(buf, 16)
        val val1 = if ((raw1 and 0x10000) != 0) (raw1 and 0xFFFF) else -1
        if (val0 <= 0) {
            return BatteryStatus(
                online = false,
                percent = 0,
                isCharging = false,
                isFull = false,
                isModernFirmware = val1 != -1,
                rawVal0 = val0,
                rawVal1 = val1
            )
        }
        return if (val1 != -1) {
            val flags = val0 ushr 16
            val charging = (flags and 0x01) != 0
            val full = charging && ((flags and 0x02) != 0)
            BatteryStatus(
                online = true,
                percent = val1.coerceIn(0, 100),
                isCharging = charging,
                isFull = full,
                isModernFirmware = true,
                rawVal0 = val0,
                rawVal1 = val1
            )
        } else {
            BatteryStatus(
                online = true,
                percent = (val0 and 0xFFFF).coerceIn(0, 100),
                isCharging = false,
                isFull = false,
                isModernFirmware = false,
                rawVal0 = val0,
                rawVal1 = -1
            )
        }
    }

    fun parseBoardInfoResponse(buf: ByteArray, len: Int): BoardInfo? {
        if (len < 24 || buf.size < 24) return null
        if (u16Le(buf, 0) != ProtocolConstants.MAGIC || u16Le(buf, 2) != ProtocolConstants.CMD_GET_BOARD_INFO) {
            return null
        }
        val expectedXor = i32Le(buf, 8)
        val dataLen = i32Le(buf, 12)
        if (dataLen < 1 || 24 + dataLen > len || 24 + dataLen > buf.size) return null

        var xorAcc = 0
        for (i in 0 until dataLen) {
            xorAcc = xorAcc xor (buf[24 + i].toInt() and 0xFF)
        }
        if ((xorAcc and 0xFF) != expectedXor) return null

        val rawJson = String(buf, 24, dataLen, StandardCharsets.UTF_8).trimEnd('\u0000', ' ', '\r', '\n')
        return BoardInfo(
            rawJson = rawJson,
            model = extractJsonString(rawJson, "model"),
            ssidHead = extractJsonString(rawJson, "ssid_head")
        )
    }

    fun parseVersionResponse(buf: ByteArray, len: Int): DeviceVersion? {
        if (len < 20 || buf.size < 20) return null
        if (u16Le(buf, 0) != ProtocolConstants.MAGIC || u16Le(buf, 2) != ProtocolConstants.CMD_GET_VERSION) {
            return null
        }
        val low = u32Le(buf, 8)
        val high = u32Le(buf, 16)
        if (low == 0L) return null
        val ver = if (high in 1L..9_999_998L) high.toInt() else 0
        return DeviceVersion(low = low, high = high, versionCode = ver)
    }

    /**
     * Exact unsigned 32-bit index mapping used by UDP Variant U3 streams.
     */
    fun encodeIndex(seed: Int, length: Int): Int {
        val uSeed = seed.toUInt()
        val uLen = length.toUInt()
        if (uLen == 0u) return 0
        val t = ((uLen xor uSeed) + uLen + (uLen.inv() and 1u)) xor uLen
        return (t % uLen).toInt()
    }

    fun descrambleUdpFrame(data: ByteArray, seed: Int, encFlag: Int) {
        if (encFlag == ProtocolConstants.U3_ENC_SKIP_FLAG || data.isEmpty()) return
        val idx = encodeIndex(seed, data.size)
        if (idx in data.indices) {
            data[idx] = (data[idx].toInt() xor 0xFF).toByte()
        }
    }

    fun descrambleTcpFrame(data: ByteArray) {
        if (data.isEmpty()) return
        val mid = data.size ushr 1
        data[mid] = (data[mid].toInt() xor 0xFF).toByte()
    }

    fun isJpegStart(data: ByteArray): Boolean =
        data.size >= 2 && (data[0].toInt() and 0xFF) == 0xFF && (data[1].toInt() and 0xFF) == 0xD8

    /**
     * If payload starts with JPEG SOI (FF D8) and has up to 16 trailing padding bytes after EOI (FF D9),
     * trim to the exact EOI boundary.
     */
    fun trimJpegTrailingPadding(data: ByteArray): ByteArray {
        if (!isJpegStart(data) || data.size < 4) return data
        val searchStart = (data.size - 16).coerceAtLeast(2)
        for (i in searchStart until data.size - 1) {
            if ((data[i].toInt() and 0xFF) == 0xFF && (data[i + 1].toInt() and 0xFF) == 0xD9) {
                val endLen = i + 2
                return if (endLen == data.size) data else data.copyOf(endLen)
            }
        }
        return data
    }

    fun u16Le(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    fun i32Le(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)

    fun u32Le(buf: ByteArray, offset: Int): Long = i32Le(buf, offset).toLong() and 0xFFFFFFFFL

    fun putU16Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    fun putI32Le(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun extractJsonString(json: String, key: String): String? {
        val pattern = Regex("\"${Regex.escape(key)}\"\\s*:\\s*\"([^\"]*)\"")
        return pattern.find(json)?.groupValues?.getOrNull(1)?.takeIf { it.isNotBlank() }
    }
}

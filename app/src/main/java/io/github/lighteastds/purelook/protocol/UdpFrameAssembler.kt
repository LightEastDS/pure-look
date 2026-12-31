package io.github.lighteastds.purelook.protocol

import java.io.ByteArrayOutputStream

/**
 * Reassembles UDP video datagrams for all three compatible otoscope stream variants:
 * - Variant U1: 24-byte header starting with 0x66 (ordered start/mid/end chunks)
 * - Variant U2: 8-byte header with 1472-byte datagrams
 * - Variant U3: 51-byte header (pktType == 3), double-buffered out-of-order reassembly + encodeIndex descramble
 */
class UdpFrameAssembler {

    var packetsReceived: Long = 0L
        private set
    var framesAssembled: Long = 0L
        private set
    var packetsDropped: Long = 0L
        private set
    var lastVariant: String = "none"
        private set

    // Variant U1 state
    private val u1Buffer = ByteArrayOutputStream(65536)
    private var u1FrameId: Int = -1
    private var u1LastChunkIdx: Int = -1
    private var u1Active: Boolean = false

    // Variant U2 state
    private var u2Latched: Boolean = false
    private val u2Buffer = ByteArrayOutputStream(65536)
    private var u2FrameId: Int = -1
    private var u2ChunkCount: Int = 0
    private var u2Mismatch: Boolean = false

    // Variant U3 double-buffer state
    private class U3Slot {
        var active: Boolean = false
        var frameId: Long = -1L
        var totalFrameSize: Int = 0
        var totalChunks: Int = 0
        var receivedCount: Int = 0
        var format: Int = ProtocolConstants.VIDEO_FORMAT_MJPEG
        var width: Int = 0
        var height: Int = 0
        var accel: Int = 0
        var encFlag: Int = 0
        var encodeSeed: Int = 0
        var chunks: Array<ByteArray?> = emptyArray()

        fun reset(
            frameId: Long,
            totalFrameSize: Int,
            totalChunks: Int,
            format: Int,
            width: Int,
            height: Int,
            accel: Int,
            encFlag: Int,
            encodeSeed: Int
        ) {
            this.active = true
            this.frameId = frameId
            this.totalFrameSize = totalFrameSize
            this.totalChunks = totalChunks
            this.receivedCount = 0
            this.format = format
            this.width = width
            this.height = height
            this.accel = accel
            this.encFlag = encFlag
            this.encodeSeed = encodeSeed
            this.chunks = arrayOfNulls(totalChunks)
        }

        fun clear() {
            active = false
            frameId = -1L
            receivedCount = 0
            chunks = emptyArray()
        }
    }

    private val u3SlotA = U3Slot()
    private val u3SlotB = U3Slot()

    fun reset() {
        u1Buffer.reset()
        u1Active = false
        u1FrameId = -1
        u1LastChunkIdx = -1

        u2Latched = false
        u2Buffer.reset()
        u2FrameId = -1
        u2ChunkCount = 0
        u2Mismatch = false

        u3SlotA.clear()
        u3SlotB.clear()
    }

    fun feed(packet: ByteArray, length: Int): VideoFrame? {
        if (length <= 0 || length > packet.size) return null
        packetsReceived++

        val b0 = packet[0].toInt() and 0xFF
        if (b0 == ProtocolConstants.U1_MAGIC) {
            return handleVariantU1(packet, length)
        }

        if (!u2Latched && length == ProtocolConstants.U2_PACKET_LEN) {
            // Confirm not a U3 packet (U3 has packet type 3 at offset 2 and valid chunk fields)
            val looksLikeU3 = length >= ProtocolConstants.U3_HEADER_SIZE &&
                PacketCodec.u16Le(packet, 2) == ProtocolConstants.U3_PACKET_TYPE_VIDEO &&
                PacketCodec.u16Le(packet, 35) in 1..ProtocolConstants.U3_MAX_CHUNKS &&
                PacketCodec.u16Le(packet, 33) in 1..PacketCodec.u16Le(packet, 35) &&
                ProtocolConstants.U3_HEADER_SIZE + PacketCodec.u16Le(packet, 37) <= length
            if (!looksLikeU3) {
                u2Latched = true
            }
        }

        return if (u2Latched) {
            handleVariantU2(packet, length)
        } else {
            handleVariantU3(packet, length)
        }
    }

    private fun handleVariantU1(pkt: ByteArray, len: Int): VideoFrame? {
        if (len < 24) {
            packetsDropped++
            return null
        }
        val posType = pkt[1].toInt() and 0xFF
        val format = pkt[2].toInt() and 0xFF
        val frameId = pkt[3].toInt() and 0xFF
        val totalLen = PacketCodec.i32Le(pkt, 4)
        val width = PacketCodec.u16Le(pkt, 8)
        val height = PacketCodec.u16Le(pkt, 10)
        val chunkIdx = PacketCodec.u16Le(pkt, 12)
        val chunkLen = PacketCodec.u16Le(pkt, 14)
        val accel = PacketCodec.i32Le(pkt, 16)

        if (24 + chunkLen > len || chunkLen <= 0) {
            packetsDropped++
            return null
        }

        when (posType) {
            1 -> {
                u1Buffer.reset()
                u1Buffer.write(pkt, 24, chunkLen)
                u1FrameId = frameId
                u1LastChunkIdx = 0
                u1Active = true
                return null
            }
            3 -> {
                if (!u1Active || frameId != u1FrameId || u1Buffer.size() > 0x0F0001 ||
                    chunkIdx != ((u1LastChunkIdx + 1) and 0xFFFF)
                ) {
                    u1Active = false
                    u1Buffer.reset()
                    packetsDropped++
                    return null
                }
                u1Buffer.write(pkt, 24, chunkLen)
                u1LastChunkIdx = chunkIdx
                return null
            }
            2 -> {
                if (!u1Active || frameId != u1FrameId ||
                    chunkIdx != ((u1LastChunkIdx + 1) and 0xFFFF)
                ) {
                    u1Active = false
                    u1Buffer.reset()
                    packetsDropped++
                    return null
                }
                u1Buffer.write(pkt, 24, chunkLen)
                val assembled = u1Buffer.toByteArray()
                u1Active = false
                u1Buffer.reset()
                if (assembled.size != totalLen) {
                    packetsDropped++
                    return null
                }
                framesAssembled++
                lastVariant = "UDP-U1"
                return VideoFrame(
                    jpegBytes = PacketCodec.trimJpegTrailingPadding(assembled),
                    width = width,
                    height = height,
                    format = if (format == 0) ProtocolConstants.VIDEO_FORMAT_MJPEG else format,
                    accelerometerRaw = accel,
                    frameId = frameId.toLong(),
                    transport = "UDP-U1"
                )
            }
            else -> {
                packetsDropped++
                return null
            }
        }
    }

    private fun handleVariantU2(pkt: ByteArray, len: Int): VideoFrame? {
        if (len <= 8) {
            packetsDropped++
            return null
        }
        val frameId = pkt[0].toInt() and 0xFF
        val isEnd = pkt[1].toInt() and 0xFF
        val totalChunks = pkt[2].toInt() and 0xFF
        val accel = PacketCodec.i32Le(pkt, 3)

        if (u2Buffer.size() + (len - 8) > ProtocolConstants.MAX_FRAME_SIZE) {
            resetU2()
            packetsDropped++
            return null
        }

        if (u2FrameId == -1) {
            u2FrameId = frameId
        } else if (u2FrameId != frameId) {
            u2Mismatch = true
        }

        u2Buffer.write(pkt, 8, len - 8)
        u2ChunkCount++

        if (isEnd == 0) {
            return null
        }
        if (isEnd != 1) {
            resetU2()
            packetsDropped++
            return null
        }

        val ok = !u2Mismatch && u2ChunkCount == totalChunks && u2Buffer.size() > 0
        val payload = if (ok) u2Buffer.toByteArray() else null
        resetU2()

        if (payload == null) {
            packetsDropped++
            return null
        }

        framesAssembled++
        lastVariant = "UDP-U2"
        return VideoFrame(
            jpegBytes = PacketCodec.trimJpegTrailingPadding(payload),
            width = 1280,
            height = 720,
            format = ProtocolConstants.VIDEO_FORMAT_MJPEG,
            accelerometerRaw = accel,
            frameId = frameId.toLong(),
            transport = "UDP-U2"
        )
    }

    private fun resetU2() {
        u2Buffer.reset()
        u2FrameId = -1
        u2ChunkCount = 0
        u2Mismatch = false
    }

    private fun handleVariantU3(pkt: ByteArray, len: Int): VideoFrame? {
        if (len < ProtocolConstants.U3_HEADER_SIZE) {
            packetsDropped++
            return null
        }
        val pktType = PacketCodec.u16Le(pkt, 2)
        if (pktType != ProtocolConstants.U3_PACKET_TYPE_VIDEO) {
            return null
        }

        val accel = PacketCodec.i32Le(pkt, 8)
        val encFlag = PacketCodec.i32Le(pkt, 16)
        val format = pkt[24].toInt() and 0xFF
        val frameId = PacketCodec.u32Le(pkt, 25)
        val totalFrameSize = PacketCodec.i32Le(pkt, 29)
        val chunkSeq = PacketCodec.u16Le(pkt, 33)      // 1-based
        val totalChunks = PacketCodec.u16Le(pkt, 35)
        val chunkPayloadLen = PacketCodec.u16Le(pkt, 37)
        val width = PacketCodec.u16Le(pkt, 43)
        val height = PacketCodec.u16Le(pkt, 45)
        val encodeSeed = PacketCodec.i32Le(pkt, 47)

        if (totalChunks !in 1..ProtocolConstants.U3_MAX_CHUNKS ||
            chunkSeq !in 1..totalChunks ||
            totalFrameSize !in 1..ProtocolConstants.MAX_FRAME_SIZE ||
            ProtocolConstants.U3_HEADER_SIZE + chunkPayloadLen > len
        ) {
            packetsDropped++
            return null
        }

        val slot = when {
            u3SlotA.active && u3SlotA.frameId == frameId -> u3SlotA
            u3SlotB.active && u3SlotB.frameId == frameId -> u3SlotB
            !u3SlotA.active -> u3SlotA.also {
                it.reset(frameId, totalFrameSize, totalChunks, format, width, height, accel, encFlag, encodeSeed)
            }
            !u3SlotB.active -> u3SlotB.also {
                it.reset(frameId, totalFrameSize, totalChunks, format, width, height, accel, encFlag, encodeSeed)
            }
            else -> {
                // Recycle the older slot (smaller frameId)
                val target = if (u3SlotA.frameId < u3SlotB.frameId) u3SlotA else u3SlotB
                target.reset(frameId, totalFrameSize, totalChunks, format, width, height, accel, encFlag, encodeSeed)
                target
            }
        }

        // Update latest accel/metadata on the slot
        slot.accel = accel
        slot.totalFrameSize = totalFrameSize

        val idx = chunkSeq - 1
        if (idx !in slot.chunks.indices) {
            packetsDropped++
            return null
        }

        if (slot.chunks[idx] == null) {
            slot.chunks[idx] = pkt.copyOfRange(
                ProtocolConstants.U3_HEADER_SIZE,
                ProtocolConstants.U3_HEADER_SIZE + chunkPayloadLen
            )
            slot.receivedCount++
        }

        if (slot.receivedCount < slot.totalChunks) {
            return null
        }

        // Assemble complete frame from ordered chunks
        val out = ByteArrayOutputStream(slot.totalFrameSize)
        for (chunk in slot.chunks) {
            if (chunk == null) {
                slot.clear()
                packetsDropped++
                return null
            }
            out.write(chunk)
        }
        val rawBytes = out.toByteArray()
        val frameBytes = when {
            rawBytes.size == slot.totalFrameSize -> rawBytes
            rawBytes.size > slot.totalFrameSize -> rawBytes.copyOf(slot.totalFrameSize)
            else -> rawBytes
        }

        PacketCodec.descrambleUdpFrame(frameBytes, slot.encodeSeed, slot.encFlag)

        val result = VideoFrame(
            jpegBytes = PacketCodec.trimJpegTrailingPadding(frameBytes),
            width = slot.width,
            height = slot.height,
            format = if (slot.format == 0) ProtocolConstants.VIDEO_FORMAT_MJPEG else slot.format,
            accelerometerRaw = slot.accel,
            frameId = slot.frameId,
            transport = "UDP-U3"
        )
        slot.clear()
        framesAssembled++
        lastVariant = "UDP-U3"
        return result
    }
}

package io.github.lighteastds.purelook.protocol

import java.io.ByteArrayOutputStream

/**
 * Stateful parser for TCP video streams (port 7060):
 * - Mode T1: "BoundaryS" ... "BoundaryE" delimited frames with 32-byte header & middle-byte inversion
 * - Mode T2: Raw MJPEG stream delimited by JPEG SOI (FF D8) .. EOI (FF D9)
 */
class TcpFrameParser {

    private enum class Mode { UNKNOWN, BOUNDARY, RAW_MJPEG }

    private var mode = Mode.UNKNOWN
    private val probeBuf = ByteArrayOutputStream(16)

    // Mode T1 state
    private val frameBuf = ByteArrayOutputStream(65536)
    private var capturingBoundary = false
    private var boundaryMatchIdx = 0

    // Mode T2 state (0=seek FF, 1=expect D8, 2=in JPEG, 3=saw FF in JPEG)
    private var rawState = 0
    private var rawFrameId = 0L

    var framesParsed: Long = 0L
        private set

    fun reset() {
        mode = Mode.UNKNOWN
        probeBuf.reset()
        frameBuf.reset()
        capturingBoundary = false
        boundaryMatchIdx = 0
        rawState = 0
        rawFrameId = 0L
    }

    fun feed(chunk: ByteArray, length: Int, onFrame: (VideoFrame) -> Unit) {
        var offset = 0
        if (mode == Mode.UNKNOWN) {
            val need = 9 - probeBuf.size()
            val take = minOf(need, length)
            probeBuf.write(chunk, 0, take)
            offset += take
            if (probeBuf.size() < 9) return

            val prefix = probeBuf.toByteArray()
            mode = if (prefix.contentEquals(BOUNDARY_S)) Mode.BOUNDARY else Mode.RAW_MJPEG
            probeBuf.reset()
            processBytes(prefix, 0, prefix.size, onFrame)
        }
        if (offset < length) {
            processBytes(chunk, offset, length - offset, onFrame)
        }
    }

    private fun processBytes(buf: ByteArray, start: Int, count: Int, onFrame: (VideoFrame) -> Unit) {
        if (mode == Mode.BOUNDARY) {
            processBoundary(buf, start, count, onFrame)
        } else {
            processRawMjpeg(buf, start, count, onFrame)
        }
    }

    private fun processBoundary(buf: ByteArray, start: Int, count: Int, onFrame: (VideoFrame) -> Unit) {
        for (i in start until start + count) {
            val b = buf[i]
            if (capturingBoundary) {
                if (frameBuf.size() < ProtocolConstants.MAX_FRAME_SIZE) {
                    frameBuf.write(b.toInt() and 0xFF)
                } else {
                    capturingBoundary = false
                    frameBuf.reset()
                }
            }

            if (boundaryMatchIdx < 8) {
                if (b == BOUNDARY_PREFIX[boundaryMatchIdx]) {
                    boundaryMatchIdx++
                } else {
                    boundaryMatchIdx = if (b == BOUNDARY_PREFIX[0]) 1 else 0
                }
            } else {
                // 9th byte: 'S' (0x53) starts frame, 'E' (0x45) ends frame
                when (b.toInt() and 0xFF) {
                    0x53 -> { // 'S'
                        frameBuf.reset()
                        capturingBoundary = true
                        boundaryMatchIdx = 0
                    }
                    0x45 -> { // 'E'
                        if (capturingBoundary) {
                            val raw = frameBuf.toByteArray()
                            // Strip trailing 9 bytes ("BoundaryE")
                            if (raw.size >= 9 + ProtocolConstants.TCP_HEADER_SIZE) {
                                decodeBoundaryFrame(raw, raw.size - 9)?.let {
                                    framesParsed++
                                    onFrame(it)
                                }
                            }
                        }
                        capturingBoundary = false
                        frameBuf.reset()
                        boundaryMatchIdx = 0
                    }
                    else -> {
                        boundaryMatchIdx = if (b == BOUNDARY_PREFIX[0]) 1 else 0
                    }
                }
            }
        }
    }

    private fun decodeBoundaryFrame(frame: ByteArray, frameLen: Int): VideoFrame? {
        if (frameLen <= ProtocolConstants.TCP_HEADER_SIZE) return null
        val kind = frame[1].toInt() and 0xFF
        if (kind != 0) return null // 0 = video, 1 = audio

        val rawFormat = frame[2].toInt() and 0xFF
        val format = if (rawFormat == 0) ProtocolConstants.VIDEO_FORMAT_MJPEG else rawFormat
        val payloadLen = PacketCodec.i32Le(frame, 4)
        val frameId = PacketCodec.u32Le(frame, 12)
        val accel = PacketCodec.i32Le(frame, 20)
        val width = PacketCodec.i32Le(frame, 24)
        val height = PacketCodec.i32Le(frame, 28)

        if (payloadLen <= 0 || payloadLen != frameLen - ProtocolConstants.TCP_HEADER_SIZE) {
            return null
        }

        val payload = frame.copyOfRange(
            ProtocolConstants.TCP_HEADER_SIZE,
            ProtocolConstants.TCP_HEADER_SIZE + payloadLen
        )
        PacketCodec.descrambleTcpFrame(payload)

        val cleaned = if (format == ProtocolConstants.VIDEO_FORMAT_MJPEG) {
            if (!PacketCodec.isJpegStart(payload)) return null
            PacketCodec.trimJpegTrailingPadding(payload)
        } else {
            payload
        }

        return VideoFrame(
            jpegBytes = cleaned,
            width = width,
            height = height,
            format = format,
            accelerometerRaw = accel,
            frameId = frameId,
            transport = "TCP-Boundary"
        )
    }

    private fun processRawMjpeg(buf: ByteArray, start: Int, count: Int, onFrame: (VideoFrame) -> Unit) {
        for (i in start until start + count) {
            val v = buf[i].toInt() and 0xFF
            when (rawState) {
                0 -> {
                    if (v == 0xFF) {
                        frameBuf.reset()
                        frameBuf.write(0xFF)
                        rawState = 1
                    }
                }
                1 -> {
                    when (v) {
                        0xD8 -> {
                            frameBuf.write(0xD8)
                            rawState = 2
                        }
                        0xFF -> {
                            // Stay in state 1 (keep single 0xFF)
                        }
                        else -> {
                            frameBuf.reset()
                            rawState = 0
                        }
                    }
                }
                2 -> {
                    if (frameBuf.size() >= ProtocolConstants.MAX_FRAME_SIZE) {
                        frameBuf.reset()
                        rawState = 0
                    } else {
                        frameBuf.write(v)
                        if (v == 0xFF) {
                            rawState = 3
                        }
                    }
                }
                3 -> {
                    frameBuf.write(v)
                    when (v) {
                        0xD9 -> {
                            val jpeg = frameBuf.toByteArray()
                            frameBuf.reset()
                            rawState = 0
                            framesParsed++
                            rawFrameId++
                            onFrame(
                                VideoFrame(
                                    jpegBytes = jpeg,
                                    width = 0,
                                    height = 0,
                                    format = ProtocolConstants.VIDEO_FORMAT_MJPEG,
                                    accelerometerRaw = 0,
                                    frameId = rawFrameId,
                                    transport = "TCP-Raw"
                                )
                            )
                        }
                        0xFF -> {
                            // Remain in state 3
                        }
                        else -> {
                            rawState = 2
                        }
                    }
                }
            }
        }
    }

    companion object {
        private val BOUNDARY_PREFIX = "Boundary".toByteArray(Charsets.US_ASCII)
        private val BOUNDARY_S = "BoundaryS".toByteArray(Charsets.US_ASCII)
    }
}

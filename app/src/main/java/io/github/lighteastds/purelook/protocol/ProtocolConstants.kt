package io.github.lighteastds.purelook.protocol

object ProtocolConstants {
    val DEFAULT_IPS = listOf("192.168.0.10", "192.168.10.123", "192.168.1.1")

    const val PORT_CMD = 50000          // 0xC350 UDP command port
    const val PORT_UDP_VIDEO = 8032     // 0x1F60 UDP video stream port
    const val PORT_TCP_VIDEO = 7060     // 0x1B94 TCP video stream port

    const val MAGIC = 0x9999

    const val CMD_GET_VERSION = 0x1002
    const val CMD_GET_BATTERY2 = 0x1017
    const val CMD_GET_BOARD_INFO = 0x1060

    const val UDP_STREAM_START = 1
    const val UDP_STREAM_STOP = 2
    const val UDP_CONTROL_BURST_COUNT = 11
    const val UDP_KEEPALIVE_INTERVAL_MS = 1000L
    const val UDP_RECV_BUFFER_SIZE = 4296

    const val VIDEO_FORMAT_MJPEG = 1
    const val VIDEO_FORMAT_YUYV = 4

    const val U1_MAGIC = 0x66
    const val U2_PACKET_LEN = 1472      // 0x5C0
    const val U3_HEADER_SIZE = 51       // 0x33
    const val U3_PACKET_TYPE_VIDEO = 3
    const val U3_ENC_SKIP_FLAG = 0x22
    const val U3_MAX_CHUNKS = 1024

    const val TCP_HEADER_SIZE = 32
    const val MAX_FRAME_SIZE = 2 * 1024 * 1024

    val HIGH_CAPACITY_MODELS = listOf("P5", "H5Pro", "H5", "H6", "H9")
}

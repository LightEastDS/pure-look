package io.github.lighteastds.purelook.network

import io.github.lighteastds.purelook.protocol.BatteryStatus
import io.github.lighteastds.purelook.protocol.BoardInfo
import io.github.lighteastds.purelook.protocol.DeviceVersion
import io.github.lighteastds.purelook.protocol.PacketCodec
import io.github.lighteastds.purelook.protocol.ProtocolConstants
import io.github.lighteastds.purelook.protocol.TcpFrameParser
import io.github.lighteastds.purelook.protocol.UdpFrameAssembler
import io.github.lighteastds.purelook.protocol.VideoFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

data class DeviceStatus(
    val connected: Boolean = false,
    val deviceIp: String? = null,
    val battery: BatteryStatus? = null,
    val boardInfo: BoardInfo? = null,
    val version: DeviceVersion? = null
)

data class StreamStats(
    val activeTransport: String = "searching",
    val deviceIp: String = "",
    val fps: Int = 0,
    val width: Int = 0,
    val height: Int = 0,
    val totalFrames: Long = 0L,
    val totalPackets: Long = 0L,
    val droppedPackets: Long = 0L,
    val lastAccelRaw: Int = 0
)

class OtoscopeClient(private val wifiBinder: WifiNetworkBinder) {

    private val seqCounter = AtomicInteger(1)

    private val _deviceStatus = MutableStateFlow(DeviceStatus())
    val deviceStatus: StateFlow<DeviceStatus> = _deviceStatus.asStateFlow()

    private val _streamStats = MutableStateFlow(StreamStats())
    val streamStats: StateFlow<StreamStats> = _streamStats.asStateFlow()

    @Volatile
    var customIp: String? = null

    fun candidateIps(): List<String> {
        val list = mutableListOf<String>()
        customIp?.trim()?.takeIf { it.isNotEmpty() }?.let { list.add(it) }
        list.add("192.168.0.10")
        wifiBinder.gatewayIp.value?.let { list.add(it) }
        list.addAll(ProtocolConstants.DEFAULT_IPS)
        return list.distinct()
    }

    fun startStatusPolling(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        var cachedIp: String? = null
        var cachedBoard: BoardInfo? = null
        var cachedVersion: DeviceVersion? = null

        while (isActive) {
            val ips = if (cachedIp != null) {
                (listOf(cachedIp) + candidateIps()).distinct()
            } else {
                candidateIps()
            }

            var foundIp: String? = null
            var battery: BatteryStatus? = null
            for (ip in ips) {
                if (!isActive) break
                val res = queryBattery(ip)
                if (res != null && res.online) {
                    foundIp = ip
                    battery = res
                    break
                }
            }

            if (foundIp != null && battery != null) {
                if (cachedIp != foundIp) {
                    DiagnosticLog.log("Cmd", "Device responded at $foundIp (battery=${battery.percent}%, modern=${battery.isModernFirmware})")
                    cachedIp = foundIp
                    cachedBoard = queryBoardInfo(foundIp)?.also {
                        DiagnosticLog.log("Cmd", "Board info: model=${it.model}, ssid_head=${it.ssidHead}")
                    }
                    cachedVersion = queryVersion(foundIp)?.also {
                        DiagnosticLog.log("Cmd", "Remote version: ${it.versionCode}")
                    }
                } else if (cachedBoard == null) {
                    cachedBoard = queryBoardInfo(foundIp)
                }

                _deviceStatus.value = DeviceStatus(
                    connected = true,
                    deviceIp = foundIp,
                    battery = battery,
                    boardInfo = cachedBoard,
                    version = cachedVersion
                )
            } else {
                if (cachedIp != null) {
                    DiagnosticLog.log("Cmd", "Device disconnected from $cachedIp")
                }
                cachedIp = null
                cachedBoard = null
                cachedVersion = null
                _deviceStatus.value = DeviceStatus(connected = false)
            }

            delay(2000L)
        }
    }

    suspend fun queryBattery(ip: String): BatteryStatus? = withContext(Dispatchers.IO) {
        val req = PacketCodec.buildCmdPacket(ProtocolConstants.CMD_GET_BATTERY2, seqCounter.incrementAndGet())
        val reply = udpCommandExchange(ip, req, recvSize = 1024, retries = 3) ?: return@withContext null
        PacketCodec.parseBatteryResponse(reply.first, reply.second)
    }

    suspend fun queryBoardInfo(ip: String): BoardInfo? = withContext(Dispatchers.IO) {
        val req = PacketCodec.buildCmdPacket(ProtocolConstants.CMD_GET_BOARD_INFO, seqCounter.incrementAndGet())
        val reply = udpCommandExchange(ip, req, recvSize = 1400, retries = 3) ?: return@withContext null
        PacketCodec.parseBoardInfoResponse(reply.first, reply.second)
    }

    suspend fun queryVersion(ip: String): DeviceVersion? = withContext(Dispatchers.IO) {
        val req = PacketCodec.buildCmdPacket(ProtocolConstants.CMD_GET_VERSION, seqCounter.incrementAndGet())
        val reply = udpCommandExchange(ip, req, recvSize = 1024, retries = 2) ?: return@withContext null
        PacketCodec.parseVersionResponse(reply.first, reply.second)
    }

    private fun udpCommandExchange(
        ip: String,
        request: ByteArray,
        recvSize: Int,
        retries: Int
    ): Pair<ByteArray, Int>? {
        var socket: DatagramSocket? = null
        return try {
            val addr = InetAddress.getByName(ip)
            socket = DatagramSocket().apply {
                soTimeout = 300
                wifiBinder.bindSocket(this)
            }
            val sendPkt = DatagramPacket(request, request.size, addr, ProtocolConstants.PORT_CMD)
            val recvBuf = ByteArray(recvSize)
            val recvPkt = DatagramPacket(recvBuf, recvBuf.size)

            repeat(retries) {
                socket.send(sendPkt)
                try {
                    socket.receive(recvPkt)
                    if (recvPkt.length >= 20 &&
                        PacketCodec.u16Le(recvBuf, 0) == ProtocolConstants.MAGIC &&
                        PacketCodec.u16Le(recvBuf, 2) == PacketCodec.u16Le(request, 2)
                    ) {
                        return Pair(recvBuf.copyOf(recvPkt.length), recvPkt.length)
                    }
                } catch (_: SocketTimeoutException) {
                    // Retry
                }
            }
            null
        } catch (_: Throwable) {
            null
        } finally {
            try {
                socket?.close()
            } catch (_: Throwable) {
            }
        }
    }

    /**
     * Launches UDP 8032 and TCP 7060 listeners concurrently against the target IP.
     * As soon as one transport produces valid frames, the idle transport is automatically cancelled.
     */
    fun startStream(
        scope: CoroutineScope,
        explicitIp: String?,
        onFrame: (VideoFrame) -> Unit
    ): Job {
        val targetIp = explicitIp?.takeIf { it.isNotBlank() }
            ?: _deviceStatus.value.deviceIp
            ?: candidateIps().first()

        DiagnosticLog.log("Stream", "Starting dual-transport stream to $targetIp (UDP:8032 + TCP:7060)")
        _streamStats.value = StreamStats(activeTransport = "connecting", deviceIp = targetIp)

        val winnerClaimed = AtomicBoolean(false)
        var udpJob: Job? = null
        var tcpJob: Job? = null

        val parentJob = scope.launch(Dispatchers.IO) {
            val fpsFrames = AtomicInteger(0)
            var fpsWindowStart = System.currentTimeMillis()
            var totalFrames = 0L

            fun handleFrame(frame: VideoFrame, packets: Long, dropped: Long, isUdp: Boolean) {
                if (winnerClaimed.compareAndSet(false, true)) {
                    DiagnosticLog.log("Stream", "Active transport locked: ${frame.transport} (${frame.width}x${frame.height})")
                    if (isUdp) tcpJob?.cancel() else udpJob?.cancel()
                }
                totalFrames++
                val cnt = fpsFrames.incrementAndGet()
                val now = System.currentTimeMillis()
                val elapsed = now - fpsWindowStart
                var currentFps = _streamStats.value.fps
                if (elapsed >= 1000L) {
                    currentFps = ((cnt * 1000L) / elapsed).toInt()
                    fpsFrames.set(0)
                    fpsWindowStart = now
                }
                _streamStats.value = StreamStats(
                    activeTransport = frame.transport,
                    deviceIp = targetIp,
                    fps = currentFps,
                    width = frame.width,
                    height = frame.height,
                    totalFrames = totalFrames,
                    totalPackets = packets,
                    droppedPackets = dropped,
                    lastAccelRaw = frame.accelerometerRaw
                )
                onFrame(frame)
            }

            udpJob = launch(Dispatchers.IO) {
                runUdpStreamLoop(targetIp) { frame, packets, dropped ->
                    handleFrame(frame, packets, dropped, isUdp = true)
                }
            }

            tcpJob = launch(Dispatchers.IO) {
                runTcpStreamLoop(targetIp) { frame ->
                    handleFrame(frame, totalFrames, 0L, isUdp = false)
                }
            }
        }

        return parentJob
    }

    private suspend fun runUdpStreamLoop(
        ip: String,
        onFrame: (VideoFrame, Long, Long) -> Unit
    ) {
        val assembler = UdpFrameAssembler()
        val startPktBytes = PacketCodec.buildStreamControlPacket(ProtocolConstants.UDP_STREAM_START)
        val stopPktBytes = PacketCodec.buildStreamControlPacket(ProtocolConstants.UDP_STREAM_STOP)

        var socket: DatagramSocket? = null
        try {
            val addr = InetAddress.getByName(ip)
            socket = DatagramSocket().apply {
                soTimeout = 300
                receiveBufferSize = 256 * 1024
                wifiBinder.bindSocket(this)
            }
            val startPkt = DatagramPacket(startPktBytes, startPktBytes.size, addr, ProtocolConstants.PORT_UDP_VIDEO)
            val stopPkt = DatagramPacket(stopPktBytes, stopPktBytes.size, addr, ProtocolConstants.PORT_UDP_VIDEO)
            val recvBuf = ByteArray(ProtocolConstants.UDP_RECV_BUFFER_SIZE)
            val recvPkt = DatagramPacket(recvBuf, recvBuf.size)

            fun sendBurst(pkt: DatagramPacket) {
                repeat(ProtocolConstants.UDP_CONTROL_BURST_COUNT) {
                    try {
                        socket.send(pkt)
                    } catch (_: Throwable) {
                    }
                }
            }

            sendBurst(startPkt)
            var lastKeepAlive = System.currentTimeMillis()
            DiagnosticLog.log("UDP", "Sent START burst (11x) to $ip:${ProtocolConstants.PORT_UDP_VIDEO}")

            while (currentCoroutineContext().isActive) {
                val now = System.currentTimeMillis()
                if (now - lastKeepAlive >= ProtocolConstants.UDP_KEEPALIVE_INTERVAL_MS) {
                    sendBurst(startPkt)
                    lastKeepAlive = now
                }
                try {
                    socket.receive(recvPkt)
                    if (recvPkt.length > 0) {
                        val frame = assembler.feed(recvBuf, recvPkt.length)
                        if (frame != null) {
                            onFrame(frame, assembler.packetsReceived, assembler.packetsDropped)
                        }
                    }
                } catch (_: SocketTimeoutException) {
                    // Loop back to keep-alive check
                }
            }
        } catch (t: Throwable) {
            DiagnosticLog.log("UDP", "Stream loop ended: ${t.javaClass.simpleName}: ${t.message}")
        } finally {
            socket?.let { sock ->
                try {
                    val addr = InetAddress.getByName(ip)
                    val stopPkt = DatagramPacket(stopPktBytes, stopPktBytes.size, addr, ProtocolConstants.PORT_UDP_VIDEO)
                    repeat(ProtocolConstants.UDP_CONTROL_BURST_COUNT) {
                        try {
                            sock.send(stopPkt)
                        } catch (_: Throwable) {
                        }
                    }
                    DiagnosticLog.log("UDP", "Sent STOP burst (11x) to $ip:${ProtocolConstants.PORT_UDP_VIDEO}")
                } catch (_: Throwable) {
                }
                try {
                    sock.close()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private suspend fun runTcpStreamLoop(
        ip: String,
        onFrame: (VideoFrame) -> Unit
    ) {
        val parser = TcpFrameParser()
        val readBuf = ByteArray(32768)

        while (currentCoroutineContext().isActive) {
            var sock: java.net.Socket? = null
            try {
                sock = wifiBinder.createBoundTcpSocket()
                sock.soTimeout = 2000
                sock.connect(InetSocketAddress(ip, ProtocolConstants.PORT_TCP_VIDEO), 1500)
                DiagnosticLog.log("TCP", "Connected to $ip:${ProtocolConstants.PORT_TCP_VIDEO}")
                parser.reset()

                val input = sock.getInputStream()
                while (currentCoroutineContext().isActive) {
                    val n = input.read(readBuf)
                    if (n <= 0) break
                    parser.feed(readBuf, n) { frame ->
                        onFrame(frame)
                    }
                }
            } catch (_: Throwable) {
                // Retry after short pause if UDP has not already taken over
                delay(600L)
            } finally {
                try {
                    sock?.close()
                } catch (_: Throwable) {
                }
            }
        }
    }
}

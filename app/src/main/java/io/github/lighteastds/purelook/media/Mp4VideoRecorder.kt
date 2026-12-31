package io.github.lighteastds.purelook.media

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import java.io.File

/**
 * Hardware-accelerated H.264 MP4 recorder using MediaCodec Surface input + MediaMuxer.
 * Zero FFmpeg/x264 native libraries required.
 */
class Mp4VideoRecorder(
    private val outputFile: File,
    rawWidth: Int,
    rawHeight: Int,
    private val frameRate: Int = 20,
    private val bitRate: Int = 2_500_000
) {
    // Hardware AVC encoders require dimensions aligned to multiples of 16
    val width: Int = ((rawWidth.coerceIn(320, 1280)) and 15.inv()).coerceAtLeast(320)
    val height: Int = ((rawHeight.coerceIn(320, 1280)) and 15.inv()).coerceAtLeast(320)

    private var codec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var muxer: MediaMuxer? = null
    private var trackIndex = -1
    private var muxerStarted = false
    private var started = false
    private val bufferInfo = MediaCodec.BufferInfo()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private var firstFrameNs = -1L
    private var lastPtsUs = -1L

    @Synchronized
    fun start() {
        if (started) return
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, frameRate)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val surface = encoder.createInputSurface()
        encoder.start()

        val mediaMuxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        codec = encoder
        inputSurface = surface
        muxer = mediaMuxer
        trackIndex = -1
        muxerStarted = false
        firstFrameNs = -1L
        lastPtsUs = -1L
        started = true
    }

    @Synchronized
    fun encodeFrame(bitmap: Bitmap) {
        if (!started) return
        val surface = inputSurface ?: return
        try {
            val canvas: Canvas = surface.lockCanvas(null)
            try {
                canvas.drawColor(Color.BLACK)
                val dst = Rect(0, 0, width, height)
                canvas.drawBitmap(bitmap, null, dst, paint)
            } finally {
                surface.unlockCanvasAndPost(canvas)
            }
            drainEncoder(endOfStream = false)
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    fun stop(): Boolean {
        if (!started) return false
        started = false
        var success = false
        try {
            codec?.signalEndOfInputStream()
            drainEncoder(endOfStream = true)
            success = muxerStarted && outputFile.exists() && outputFile.length() > 0L
        } catch (_: Throwable) {
            success = false
        } finally {
            try {
                codec?.stop()
            } catch (_: Throwable) {
            }
            try {
                codec?.release()
            } catch (_: Throwable) {
            }
            try {
                inputSurface?.release()
            } catch (_: Throwable) {
            }
            try {
                if (muxerStarted) {
                    muxer?.stop()
                }
            } catch (_: Throwable) {
                success = false
            }
            try {
                muxer?.release()
            } catch (_: Throwable) {
            }
            codec = null
            inputSurface = null
            muxer = null
            muxerStarted = false
        }
        return success
    }

    private fun drainEncoder(endOfStream: Boolean) {
        val encoder = codec ?: return
        val mediaMuxer = muxer ?: return
        val timeoutUs = if (endOfStream) 20_000L else 0L
        var eosRetries = 0

        while (true) {
            val outputIndex = encoder.dequeueOutputBuffer(bufferInfo, timeoutUs)
            when {
                outputIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!endOfStream) break
                    if (++eosRetries > 50) break
                }
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    if (!muxerStarted) {
                        trackIndex = mediaMuxer.addTrack(encoder.outputFormat)
                        mediaMuxer.start()
                        muxerStarted = true
                    }
                }
                outputIndex >= 0 -> {
                    val encodedData = encoder.getOutputBuffer(outputIndex)
                    if (encodedData != null && (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && bufferInfo.size > 0 && muxerStarted) {
                        val nowNs = System.nanoTime()
                        if (firstFrameNs < 0L) firstFrameNs = nowNs
                        val computedPtsUs = (nowNs - firstFrameNs) / 1000L
                        val pts = if (computedPtsUs <= lastPtsUs) lastPtsUs + 1_000L else computedPtsUs
                        lastPtsUs = pts
                        bufferInfo.presentationTimeUs = pts

                        encodedData.position(bufferInfo.offset)
                        encodedData.limit(bufferInfo.offset + bufferInfo.size)
                        mediaMuxer.writeSampleData(trackIndex, encodedData, bufferInfo)
                    }
                    encoder.releaseOutputBuffer(outputIndex, false)
                    if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        break
                    }
                }
            }
        }
    }
}

package io.github.lighteastds.purelook.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.os.Bundle
import android.view.View
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import io.github.lighteastds.purelook.R
import io.github.lighteastds.purelook.databinding.ActivityPreviewBinding
import io.github.lighteastds.purelook.media.MediaStorage
import io.github.lighteastds.purelook.media.Mp4VideoRecorder
import io.github.lighteastds.purelook.network.DiagnosticLog
import io.github.lighteastds.purelook.network.OtoscopeClient
import io.github.lighteastds.purelook.network.WifiNetworkBinder
import io.github.lighteastds.purelook.protocol.GyroOrientationCalculator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

class PreviewActivity : AppCompatActivity() {

    private lateinit var binding: ActivityPreviewBinding
    private lateinit var wifiBinder: WifiNetworkBinder
    private lateinit var client: OtoscopeClient

    private val gyro = GyroOrientationCalculator()
    private var gyroLocked = false
    private var showDiag = false

    private var streamJob: Job? = null
    private var statusJob: Job? = null
    private var timerJob: Job? = null

    private val isRecording = AtomicBoolean(false)
    private var recorder: Mp4VideoRecorder? = null
    private var tempVideoFile: File? = null
    private var recordStartMs = 0L

    private var targetIp: String? = null
    private var hasReceivedFirstFrame = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityPreviewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.previewRoot) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.topBar.setPadding(14 + sys.left, 12 + sys.top, 14 + sys.right, 12)
            binding.bottomBar.setPadding(20 + sys.left, 18, 20 + sys.right, 18 + sys.bottom)
            insets
        }

        val prefs = getSharedPreferences(HomeActivity.PREFS_NAME, Context.MODE_PRIVATE)
        targetIp = intent.getStringExtra(EXTRA_DEVICE_IP) ?: prefs.getString(HomeActivity.KEY_CUSTOM_IP, null)

        wifiBinder = WifiNetworkBinder(this)
        client = OtoscopeClient(wifiBinder)
        client.customIp = prefs.getString(HomeActivity.KEY_CUSTOM_IP, null)

        setupButtons()
        observeFlows()
    }

    private fun setupButtons() {
        binding.btnBack.setOnClickListener { finish() }

        binding.btnGyroLock.setOnClickListener {
            gyroLocked = !gyroLocked
            binding.btnGyroLock.setImageResource(
                if (gyroLocked) R.drawable.ic_lock else R.drawable.ic_lock_open
            )
            Toast.makeText(
                this,
                if (gyroLocked) R.string.preview_gyro_locked else R.string.preview_gyro_unlocked,
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnRotateOffset.setOnClickListener {
            val offset = gyro.rotateOffset90()
            binding.otoscopeSurface.rotationDeg = gyro.effectiveAngle()
            binding.otoscopeSurface.redrawLatest()
            Toast.makeText(this, getString(R.string.preview_rotate_fmt, offset), Toast.LENGTH_SHORT).show()
        }

        binding.btnShape.setOnClickListener {
            val nextCircular = !binding.otoscopeSurface.circularMode
            binding.otoscopeSurface.circularMode = nextCircular
            binding.btnShape.setImageResource(
                if (nextCircular) R.drawable.ic_circle else R.drawable.ic_crop_free
            )
            Toast.makeText(
                this,
                if (nextCircular) R.string.preview_shape_circle else R.string.preview_shape_full,
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnDiagOverlay.setOnClickListener {
            showDiag = !showDiag
            binding.tvDiagOverlay.visibility = if (showDiag) View.VISIBLE else View.GONE
        }

        binding.btnMirror.setOnClickListener {
            val nextMirror = !binding.otoscopeSurface.mirrored
            binding.otoscopeSurface.mirrored = nextMirror
            binding.btnMirror.backgroundTintList = if (nextMirror) {
                ColorStateList.valueOf(ContextCompat.getColor(this, R.color.accent_primary_dark))
            } else {
                null
            }
            Toast.makeText(
                this,
                if (nextMirror) R.string.preview_mirror_right else R.string.preview_mirror_left,
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnPreviewGallery.setOnClickListener {
            startActivity(Intent(this, GalleryActivity::class.java))
        }

        binding.btnTakePhoto.setOnClickListener {
            capturePhoto()
        }

        binding.btnRecordVideo.setOnClickListener {
            if (isRecording.get()) {
                stopVideoRecording()
            } else {
                startVideoRecording()
            }
        }
    }

    private fun observeFlows() {
        lifecycleScope.launch {
            client.streamStats.collectLatest { stats ->
                val bat = client.deviceStatus.value.battery
                val batSuffix = if (bat != null && bat.online) " · ${bat.percent}%" else ""
                if (stats.totalFrames > 0) {
                    binding.tvStreamBadge.text =
                        getString(R.string.preview_connected_fmt, stats.activeTransport, stats.fps) + batSuffix
                } else {
                    binding.tvStreamBadge.text = getString(R.string.preview_waiting)
                }

                if (showDiag) {
                    binding.tvDiagOverlay.text = buildString {
                        appendLine("IP: ${stats.deviceIp} | Transport: ${stats.activeTransport}")
                        appendLine("Res: ${stats.width}x${stats.height} | FPS: ${stats.fps} | Frames: ${stats.totalFrames}")
                        appendLine("Packets: ${stats.totalPackets} | Dropped: ${stats.droppedPackets}")
                        appendLine(
                            "Accel raw=0x${stats.lastAccelRaw.toString(16)} " +
                                "(X=${gyro.lastRawX}, Y=${gyro.lastRawY}, Z=${gyro.lastRawZ}) " +
                                "angle=${gyro.effectiveAngle().toInt()}° still=${gyro.isStill}"
                        )
                    }
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        wifiBinder.start()
        hasReceivedFirstFrame = false
        binding.waitingOverlay.visibility = View.VISIBLE

        statusJob?.cancel()
        statusJob = client.startStatusPolling(lifecycleScope)

        streamJob?.cancel()
        streamJob = client.startStream(lifecycleScope, targetIp) { frame ->
            val bitmap = try {
                BitmapFactory.decodeByteArray(frame.jpegBytes, 0, frame.jpegBytes.size)
            } catch (_: Throwable) {
                null
            } ?: return@startStream

            val angle = gyro.update(frame.accelerometerRaw, locked = gyroLocked)
            binding.otoscopeSurface.submitFrame(bitmap, angle)

            if (isRecording.get()) {
                val rec = recorder
                if (rec != null) {
                    val snapshot = binding.otoscopeSurface.renderSnapshot(bitmap, rec.width, rec.height)
                    rec.encodeFrame(snapshot)
                    snapshot.recycle()
                }
            }

            if (!hasReceivedFirstFrame) {
                hasReceivedFirstFrame = true
                runOnUiThread {
                    binding.waitingOverlay.visibility = View.GONE
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        if (isRecording.get()) {
            stopVideoRecording()
        }
        streamJob?.cancel()
        streamJob = null
        statusJob?.cancel()
        statusJob = null
        wifiBinder.release()
    }

    private fun capturePhoto() {
        val raw = binding.otoscopeSurface.getLatestRawBitmap()
        if (raw == null || raw.isRecycled) {
            Toast.makeText(this, R.string.no_frame_yet, Toast.LENGTH_SHORT).show()
            return
        }
        val outW = if (binding.otoscopeSurface.circularMode) 720 else raw.width.coerceAtLeast(640)
        val outH = if (binding.otoscopeSurface.circularMode) 720 else raw.height.coerceAtLeast(480)
        val snapshot = binding.otoscopeSurface.renderSnapshot(raw, outW, outH)

        lifecycleScope.launch(Dispatchers.IO) {
            val uri = MediaStorage.savePhoto(this@PreviewActivity, snapshot)
            snapshot.recycle()
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    this@PreviewActivity,
                    if (uri != null) R.string.photo_saved else R.string.photo_save_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun startVideoRecording() {
        val raw = binding.otoscopeSurface.getLatestRawBitmap()
        if (raw == null || raw.isRecycled) {
            Toast.makeText(this, R.string.no_frame_yet, Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val tmpFile = MediaStorage.createTempVideoFile(this)
            val recW = if (binding.otoscopeSurface.circularMode) 720 else raw.width
            val recH = if (binding.otoscopeSurface.circularMode) 720 else raw.height
            val rec = Mp4VideoRecorder(tmpFile, recW, recH, frameRate = 20)
            rec.start()
            tempVideoFile = tmpFile
            recorder = rec
            isRecording.set(true)
            recordStartMs = System.currentTimeMillis()

            binding.btnRecordVideo.setImageResource(R.drawable.ic_stop)
            binding.tvRecordTimer.visibility = View.VISIBLE
            startTimerLoop()
            DiagnosticLog.log("Rec", "Started H.264 MP4 recording ${rec.width}x${rec.height}")
            Toast.makeText(this, R.string.video_started, Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            isRecording.set(false)
            recorder = null
            DiagnosticLog.log("Rec", "Failed to start recording: ${t.message}")
            Toast.makeText(this, getString(R.string.video_failed, t.message ?: "codec"), Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopVideoRecording() {
        if (!isRecording.compareAndSet(true, false)) return
        timerJob?.cancel()
        timerJob = null
        binding.btnRecordVideo.setImageResource(R.drawable.ic_videocam)
        binding.tvRecordTimer.visibility = View.GONE

        val rec = recorder
        val tmpFile = tempVideoFile
        recorder = null
        tempVideoFile = null

        lifecycleScope.launch(Dispatchers.IO) {
            val ok = rec?.stop() == true
            val uri = if (ok && tmpFile != null) {
                MediaStorage.publishVideoToGallery(this@PreviewActivity, tmpFile)
            } else {
                tmpFile?.delete()
                null
            }
            DiagnosticLog.log("Rec", "Stopped recording: ok=$ok, uri=$uri")
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    this@PreviewActivity,
                    if (uri != null) R.string.video_saved else R.string.photo_save_failed,
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    private fun startTimerLoop() {
        timerJob?.cancel()
        timerJob = lifecycleScope.launch {
            while (isActive && isRecording.get()) {
                val sec = ((System.currentTimeMillis() - recordStartMs) / 1000L).coerceAtLeast(0L)
                val mm = sec / 60L
                val ss = sec % 60L
                binding.tvRecordTimer.text = String.format(Locale.US, "● %02d:%02d", mm, ss)
                delay(500L)
            }
        }
    }

    companion object {
        const val EXTRA_DEVICE_IP = "extra_device_ip"
        const val EXTRA_DEVICE_MODEL = "extra_device_model"
    }
}

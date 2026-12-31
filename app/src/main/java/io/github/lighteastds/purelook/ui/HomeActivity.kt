package io.github.lighteastds.purelook.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.provider.Settings
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import io.github.lighteastds.purelook.BuildConfig
import io.github.lighteastds.purelook.R
import io.github.lighteastds.purelook.databinding.ActivityHomeBinding
import io.github.lighteastds.purelook.network.DeviceStatus
import io.github.lighteastds.purelook.network.DiagnosticLog
import io.github.lighteastds.purelook.network.OtoscopeClient
import io.github.lighteastds.purelook.network.WifiNetworkBinder
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class HomeActivity : AppCompatActivity() {

    private lateinit var binding: ActivityHomeBinding
    private lateinit var wifiBinder: WifiNetworkBinder
    private lateinit var client: OtoscopeClient
    private var pollJob: Job? = null

    private val prefs by lazy { getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityHomeBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.rootScroll) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            insets
        }

        wifiBinder = WifiNetworkBinder(this)
        client = OtoscopeClient(wifiBinder)
        client.customIp = prefs.getString(KEY_CUSTOM_IP, null)

        binding.tvVersion.text = "Pure Look v${BuildConfig.VERSION_NAME} · Open Source"

        binding.btnOpenWifi.setOnClickListener {
            startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
        }

        binding.btnStartPreview.setOnClickListener {
            val status = client.deviceStatus.value
            val intent = Intent(this, PreviewActivity::class.java).apply {
                putExtra(PreviewActivity.EXTRA_DEVICE_IP, status.deviceIp ?: client.customIp)
                putExtra(PreviewActivity.EXTRA_DEVICE_MODEL, status.boardInfo?.model)
            }
            startActivity(intent)
        }

        binding.btnGallery.setOnClickListener {
            startActivity(Intent(this, GalleryActivity::class.java))
        }

        binding.btnDiagnostics.setOnClickListener {
            showDiagnosticsDialog()
        }

        lifecycleScope.launch {
            wifiBinder.wifiNetwork.collectLatest { net ->
                if (net != null) {
                    binding.tvWifiState.text = getString(R.string.status_wifi_bound)
                    binding.tvWifiState.setTextColor(ContextCompat.getColor(this@HomeActivity, R.color.accent_green))
                } else {
                    binding.tvWifiState.text = getString(R.string.status_wifi_unbound)
                    binding.tvWifiState.setTextColor(ContextCompat.getColor(this@HomeActivity, R.color.text_secondary))
                }
            }
        }

        lifecycleScope.launch {
            client.deviceStatus.collectLatest { status ->
                renderStatus(status)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        wifiBinder.start()
        pollJob?.cancel()
        pollJob = client.startStatusPolling(lifecycleScope)
    }

    override fun onStop() {
        super.onStop()
        pollJob?.cancel()
        pollJob = null
        wifiBinder.release()
    }

    private fun renderStatus(status: DeviceStatus) {
        val placeholder = getString(R.string.value_placeholder)
        if (status.connected && status.battery != null) {
            binding.tvConnectionStatus.text = getString(R.string.status_connected)
            binding.statusDot.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.accent_green)
            )
            binding.tvDeviceIp.text = status.deviceIp ?: placeholder
            binding.tvModel.text = status.boardInfo?.model
                ?: status.boardInfo?.ssidHead?.trimEnd('-')
                ?: "Wi-Fi Otoscope"

            val bat = status.battery
            when {
                bat.isFull -> {
                    binding.tvBattery.text = getString(R.string.battery_full)
                    binding.tvRemaining.text = getString(R.string.battery_full)
                }
                bat.isCharging -> {
                    binding.tvBattery.text = getString(R.string.battery_charging)
                    binding.tvRemaining.text = getString(R.string.battery_charging)
                }
                else -> {
                    binding.tvBattery.text = "${bat.percent}%"
                    val mins = bat.estimatedMinutes(status.boardInfo?.model)
                    binding.tvRemaining.text = getString(R.string.minutes_fmt, mins)
                }
            }

            binding.btnStartPreview.text = getString(R.string.btn_start_preview)
            binding.btnStartPreview.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.accent_primary)
            )
        } else {
            binding.tvConnectionStatus.text = if (wifiBinder.wifiNetwork.value != null) {
                getString(R.string.status_searching)
            } else {
                getString(R.string.status_disconnected)
            }
            binding.statusDot.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.text_muted)
            )
            binding.tvBattery.text = placeholder
            binding.tvRemaining.text = placeholder
            binding.tvModel.text = placeholder
            binding.tvDeviceIp.text = client.customIp?.takeIf { it.isNotBlank() } ?: placeholder

            binding.btnStartPreview.text = getString(R.string.btn_force_preview)
            binding.btnStartPreview.backgroundTintList = ColorStateList.valueOf(
                ContextCompat.getColor(this, R.color.accent_primary_dark)
            )
        }
    }

    private fun showDiagnosticsDialog() {
        val view = layoutInflater.inflate(R.layout.dialog_diagnostics, null)
        val etIp = view.findViewById<EditText>(R.id.etCustomIp)
        val tvLogs = view.findViewById<TextView>(R.id.tvDiagLogs)

        etIp.setText(client.customIp ?: "")
        val header = buildString {
            appendLine("Pure Look v${BuildConfig.VERSION_NAME} (SDK ${android.os.Build.VERSION.SDK_INT})")
            appendLine("Wi-Fi bound: ${wifiBinder.wifiNetwork.value != null}")
            appendLine("Gateway IP: ${wifiBinder.gatewayIp.value ?: "none"}")
            appendLine("Candidates: ${client.candidateIps().joinToString()}")
            appendLine("Board JSON: ${client.deviceStatus.value.boardInfo?.rawJson ?: "none"}")
            appendLine("--- Log ---")
            append(DiagnosticLog.dump())
        }
        tvLogs.text = header

        AlertDialog.Builder(this)
            .setTitle(R.string.diag_title)
            .setView(view)
            .setPositiveButton(R.string.diag_save_ip) { _, _ ->
                val newIp = etIp.text.toString().trim().ifEmpty { null }
                client.customIp = newIp
                prefs.edit().putString(KEY_CUSTOM_IP, newIp).apply()
                Toast.makeText(this, R.string.diag_ip_saved, Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton(R.string.diag_copy_logs) { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("PureLookDiagnostics", header))
                Toast.makeText(this, R.string.diag_logs_copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(R.string.diag_close, null)
            .show()
    }

    companion object {
        const val PREFS_NAME = "pure_look_prefs"
        const val KEY_CUSTOM_IP = "custom_ip"
    }
}

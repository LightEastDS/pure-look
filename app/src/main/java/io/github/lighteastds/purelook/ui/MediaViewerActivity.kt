package io.github.lighteastds.purelook.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.MediaController
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import io.github.lighteastds.purelook.R
import io.github.lighteastds.purelook.databinding.ActivityMediaViewerBinding
import io.github.lighteastds.purelook.media.MediaStorage

class MediaViewerActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMediaViewerBinding
    private lateinit var mediaUri: Uri
    private var isVideo = false
    private var localPath: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityMediaViewerBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.viewerRoot) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            binding.viewerTopBar.setPadding(12 + sys.left, 10 + sys.top, 12 + sys.right, 10)
            insets
        }

        val uriStr = intent.getStringExtra(EXTRA_URI)
        if (uriStr.isNullOrBlank()) {
            finish()
            return
        }
        mediaUri = Uri.parse(uriStr)
        isVideo = intent.getBooleanExtra(EXTRA_IS_VIDEO, false)
        localPath = intent.getStringExtra(EXTRA_LOCAL_PATH)
        binding.tvMediaName.text = intent.getStringExtra(EXTRA_NAME) ?: ""

        binding.btnViewerBack.setOnClickListener { finish() }
        binding.btnViewerShare.setOnClickListener { shareMedia() }
        binding.btnViewerDelete.setOnClickListener { confirmDelete() }

        if (isVideo) {
            binding.vvFullVideo.visibility = View.VISIBLE
            val controller = MediaController(this)
            controller.setAnchorView(binding.vvFullVideo)
            binding.vvFullVideo.setMediaController(controller)
            binding.vvFullVideo.setVideoURI(mediaUri)
            binding.vvFullVideo.setOnPreparedListener { mp ->
                mp.isLooping = true
                binding.vvFullVideo.start()
            }
        } else {
            binding.ivFullPhoto.visibility = View.VISIBLE
            binding.ivFullPhoto.setImageURI(mediaUri)
        }
    }

    override fun onPause() {
        super.onPause()
        if (isVideo) {
            binding.vvFullVideo.pause()
        }
    }

    private fun shareMedia() {
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = if (isVideo) "video/mp4" else "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, mediaUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        startActivity(Intent.createChooser(shareIntent, getString(R.string.action_share)))
    }

    private fun confirmDelete() {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_confirm_title)
            .setMessage(R.string.delete_confirm_msg)
            .setPositiveButton(R.string.action_confirm) { _, _ ->
                val ok = MediaStorage.deleteMedia(this, mediaUri, localPath)
                Toast.makeText(
                    this,
                    if (ok) R.string.deleted_ok else R.string.deleted_fail,
                    Toast.LENGTH_SHORT
                ).show()
                if (ok) finish()
            }
            .setNegativeButton(R.string.action_cancel, null)
            .show()
    }

    companion object {
        const val EXTRA_URI = "extra_uri"
        const val EXTRA_NAME = "extra_name"
        const val EXTRA_IS_VIDEO = "extra_is_video"
        const val EXTRA_LOCAL_PATH = "extra_local_path"
    }
}

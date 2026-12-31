package io.github.lighteastds.purelook.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.lighteastds.purelook.R
import io.github.lighteastds.purelook.databinding.ActivityGalleryBinding
import io.github.lighteastds.purelook.media.MediaItem
import io.github.lighteastds.purelook.media.MediaStorage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class GalleryActivity : AppCompatActivity() {

    private lateinit var binding: ActivityGalleryBinding
    private val items = mutableListOf<MediaItem>()
    private lateinit var adapter: MediaAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        binding = ActivityGalleryBinding.inflate(layoutInflater)
        setContentView(binding.root)

        ViewCompat.setOnApplyWindowInsetsListener(binding.galleryRoot) { v, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(sys.left, sys.top, sys.right, sys.bottom)
            insets
        }

        binding.btnGalleryBack.setOnClickListener { finish() }

        adapter = MediaAdapter(items) { item ->
            val intent = Intent(this, MediaViewerActivity::class.java).apply {
                putExtra(MediaViewerActivity.EXTRA_URI, item.uri.toString())
                putExtra(MediaViewerActivity.EXTRA_NAME, item.displayName)
                putExtra(MediaViewerActivity.EXTRA_IS_VIDEO, item.isVideo)
                putExtra(MediaViewerActivity.EXTRA_LOCAL_PATH, item.localFile?.absolutePath)
            }
            startActivity(intent)
        }

        binding.recyclerMedia.layoutManager = GridLayoutManager(this, 3)
        binding.recyclerMedia.adapter = adapter
    }

    override fun onResume() {
        super.onResume()
        loadMedia()
    }

    private fun loadMedia() {
        lifecycleScope.launch(Dispatchers.IO) {
            val loaded = MediaStorage.queryMedia(this@GalleryActivity)
            withContext(Dispatchers.Main) {
                items.clear()
                items.addAll(loaded)
                adapter.notifyDataSetChanged()
                binding.tvEmptyGallery.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
            }
        }
    }

    private inner class MediaAdapter(
        private val list: List<MediaItem>,
        private val onClick: (MediaItem) -> Unit
    ) : RecyclerView.Adapter<MediaAdapter.Holder>() {

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val ivThumb: ImageView = view.findViewById(R.id.ivThumb)
            val ivVideoBadge: ImageView = view.findViewById(R.id.ivVideoBadge)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_media, parent, false)
            return Holder(v)
        }

        override fun getItemCount(): Int = list.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = list[position]
            holder.ivThumb.setImageBitmap(null)
            holder.ivThumb.tag = item.uri.toString()
            holder.ivVideoBadge.visibility = if (item.isVideo) View.VISIBLE else View.GONE
            holder.itemView.setOnClickListener { onClick(item) }

            lifecycleScope.launch(Dispatchers.IO) {
                val thumb = decodeThumb(item)
                withContext(Dispatchers.Main) {
                    if (holder.ivThumb.tag == item.uri.toString() && thumb != null) {
                        holder.ivThumb.setImageBitmap(thumb)
                    }
                }
            }
        }

        private fun decodeThumb(item: MediaItem): Bitmap? {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentResolver.loadThumbnail(item.uri, Size(300, 300), null)
                } else if (item.isVideo) {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(this@GalleryActivity, item.uri)
                        retriever.getFrameAtTime(0)
                    } finally {
                        retriever.release()
                    }
                } else {
                    contentResolver.openInputStream(item.uri)?.use { stream ->
                        val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
                        BitmapFactory.decodeStream(stream, null, opts)
                    }
                }
            } catch (_: Throwable) {
                null
            }
        }
    }
}

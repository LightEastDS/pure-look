package io.github.lighteastds.purelook.media

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class MediaItem(
    val uri: Uri,
    val displayName: String,
    val isVideo: Boolean,
    val dateAddedSec: Long,
    val localFile: File? = null
)

/**
 * Zero-permission media storage:
 * - Android 10+ (API 29+): writes & queries Pure Look's own MediaStore entries directly
 * - Android 8-9 (API 26-28): uses app-specific external Pictures/Movies directories
 */
object MediaStorage {

    private const val FOLDER_NAME = "PureLook"

    private fun timestampName(prefix: String, ext: String): String {
        val ts = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        return "${prefix}_$ts.$ext"
    }

    fun savePhoto(context: Context, bitmap: Bitmap): Uri? {
        val name = timestampName("PL_IMG", "jpg")
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$FOLDER_NAME")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } catch (_: Throwable) {
                resolver.delete(uri, null, null)
                null
            }
        } else {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), FOLDER_NAME)
            dir.mkdirs()
            val file = File(dir, name)
            try {
                FileOutputStream(file).use { out ->
                    bitmap.compress(Bitmap.CompressFormat.JPEG, 95, out)
                }
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            } catch (_: Throwable) {
                null
            }
        }
    }

    fun createTempVideoFile(context: Context): File {
        val dir = File(context.cacheDir, "rec_tmp").apply { mkdirs() }
        return File(dir, timestampName("PL_VID", "mp4"))
    }

    fun publishVideoToGallery(context: Context, tempFile: File): Uri? {
        if (!tempFile.exists() || tempFile.length() == 0L) {
            tempFile.delete()
            return null
        }
        val name = tempFile.name
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/$FOLDER_NAME")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: run {
                tempFile.delete()
                return null
            }
            try {
                resolver.openOutputStream(uri)?.use { out ->
                    tempFile.inputStream().use { input -> input.copyTo(out) }
                }
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                tempFile.delete()
                uri
            } catch (_: Throwable) {
                resolver.delete(uri, null, null)
                tempFile.delete()
                null
            }
        } else {
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), FOLDER_NAME)
            dir.mkdirs()
            val dest = File(dir, name)
            try {
                tempFile.copyTo(dest, overwrite = true)
                tempFile.delete()
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", dest)
            } catch (_: Throwable) {
                tempFile.delete()
                null
            }
        }
    }

    fun queryMedia(context: Context): List<MediaItem> {
        val items = mutableListOf<MediaItem>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            queryMediaStore(
                context = context,
                collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                relativePath = "${Environment.DIRECTORY_PICTURES}/$FOLDER_NAME/",
                isVideo = false,
                out = items
            )
            queryMediaStore(
                context = context,
                collection = MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                relativePath = "${Environment.DIRECTORY_MOVIES}/$FOLDER_NAME/",
                isVideo = true,
                out = items
            )
        } else {
            val picDir = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), FOLDER_NAME)
            picDir.listFiles()?.filter { it.isFile }?.forEach { file ->
                items.add(
                    MediaItem(
                        uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file),
                        displayName = file.name,
                        isVideo = false,
                        dateAddedSec = file.lastModified() / 1000L,
                        localFile = file
                    )
                )
            }
            val movDir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), FOLDER_NAME)
            movDir.listFiles()?.filter { it.isFile }?.forEach { file ->
                items.add(
                    MediaItem(
                        uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file),
                        displayName = file.name,
                        isVideo = true,
                        dateAddedSec = file.lastModified() / 1000L,
                        localFile = file
                    )
                )
            }
        }
        return items.sortedByDescending { it.dateAddedSec }
    }

    private fun queryMediaStore(
        context: Context,
        collection: Uri,
        relativePath: String,
        isVideo: Boolean,
        out: MutableList<MediaItem>
    ) {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED
        )
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?"
        val selectionArgs = arrayOf("$relativePath%")
        try {
            context.contentResolver.query(
                collection,
                projection,
                selection,
                selectionArgs,
                "${MediaStore.MediaColumns.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(idCol)
                    val name = cursor.getString(nameCol) ?: continue
                    val date = cursor.getLong(dateCol)
                    val contentUri = ContentUris.withAppendedId(collection, id)
                    out.add(MediaItem(contentUri, name, isVideo, date))
                }
            }
        } catch (_: Throwable) {
        }
    }

    fun deleteMedia(context: Context, uri: Uri, localFilePath: String?): Boolean {
        return try {
            if (localFilePath != null) {
                File(localFilePath).delete()
            } else {
                context.contentResolver.delete(uri, null, null) > 0
            }
        } catch (_: Throwable) {
            false
        }
    }
}

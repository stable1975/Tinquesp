package com.music.bitchord.feature.artistimage.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.mutableStateOf
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The portraits the listener picked for artists themselves, which win over the
 * online photo and the album-art fallback wherever that artist is drawn.
 *
 * A picked picture is copied into the app's own storage (downscaled, as JPEG)
 * rather than kept as a gallery URI, so it survives the gallery moving it and
 * the permission lapsing. Each pick gets a fresh file name, so the path itself
 * says when the picture changed and the image caches never serve a stale one.
 *
 * The paths are Compose state: a screen that reads [pathFor] while composing is
 * recomposed when a picture is set or cleared.
 */
object CustomArtistImageStore {
    private const val DIR = "artist_images"
    private const val PREFS = "custom_artist_images"

    /** The longest edge kept, plenty for the hero portrait and far below a camera's. */
    private const val MAX_EDGE = 1600
    private const val JPEG_QUALITY = 92

    private var appContext: Context? = null
    private val paths = mutableStateOf<Map<String, String>>(emptyMap())

    /** Reads what was saved before; call once at app start. */
    fun init(context: Context) {
        val app = context.applicationContext
        appContext = app
        val saved = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).all
        paths.value = buildMap {
            for ((key, value) in saved) {
                val path = value as? String ?: continue
                if (File(path).exists()) put(key, path)
            }
        }
    }

    /** The saved picture for [artist], or null if there is none. */
    fun pathFor(artist: String): String? = paths.value[keyOf(artist)]

    /**
     * Saves the picture at [uri] as [artist]'s portrait. False if it could not
     * be read as an image; the previous portrait, if any, is then left alone.
     */
    suspend fun set(artist: String, uri: Uri): Boolean = withContext(Dispatchers.IO) {
        val context = appContext ?: return@withContext false
        runCatching {
            val bitmap = decode(context, uri) ?: return@runCatching false
            val key = keyOf(artist)
            val dir = File(context.filesDir, DIR).apply { mkdirs() }
            val target = File(dir, "${key.hashCode().toUInt()}_${System.currentTimeMillis()}.jpg")
            FileOutputStream(target).use { bitmap.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }
            bitmap.recycle()
            replace(context, key, target.absolutePath)
            true
        }.getOrDefault(false)
    }

    /** Back to the online / album-art portrait; removes the saved copy. */
    fun clear(artist: String) {
        val context = appContext ?: return
        replace(context, keyOf(artist), null)
    }

    private fun replace(context: Context, key: String, newPath: String?) {
        val old = paths.value[key]
        if (old != null && old != newPath) File(old).delete()
        paths.value = if (newPath != null) paths.value + (key to newPath) else paths.value - key
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            if (newPath != null) putString(key, newPath) else remove(key)
        }.apply()
    }

    private fun keyOf(artist: String) = artist.trim().lowercase()

    private fun decode(context: Context, uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Applies the photo's rotation, which the plain decoder does not.
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val longest = max(info.size.width, info.size.height)
                if (longest > MAX_EDGE) {
                    val scale = MAX_EDGE.toFloat() / longest
                    decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1),
                    )
                }
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        return resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }
}

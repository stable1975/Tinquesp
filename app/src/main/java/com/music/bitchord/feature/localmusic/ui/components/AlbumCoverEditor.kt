package com.music.bitchord.feature.localmusic.ui.components

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.music.bitchord.R
import com.music.bitchord.data.model.Song
import com.music.bitchord.feature.tageditor.data.TagLibWriter
import com.music.bitchord.feature.tageditor.domain.model.SongTagData
import com.music.bitchord.feature.tageditor.domain.model.TagField
import kotlin.math.max
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The songs of the album an album page shows, which that page lets the listener give
 * a new cover (long-press it). Null on every other page: a playlist, an artist, a
 * folder have no cover of their own to change.
 */
val LocalAlbumCoverSongs = compositionLocalOf<List<Song>?> { null }

/**
 * Returns what opens the "change the album's cover" dialog for [songs], or null if none of
 * them is a file on this device (a streamed album has no files to write a cover into).
 *
 * The dialog says what will happen; on "Choose image" the system photo picker opens, and
 * the picture picked is written as the front cover of every song, inside its file.
 */
@Composable
fun rememberAlbumCoverEditor(songs: List<Song>?): (() -> Unit)? {
    val targets = remember(songs) {
        songs.orEmpty().filter { !it.localUri.isNullOrBlank() || !it.localPath.isNullOrBlank() }
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var dialogOpen by remember { mutableStateOf(false) }
    var waitingForPermission by remember { mutableStateOf<Bitmap?>(null) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        val cover = waitingForPermission
        waitingForPermission = null
        if (result.resultCode == Activity.RESULT_OK && cover != null) {
            AlbumCoverWriter.start(context, targets, cover)
        } else {
            Toast.makeText(context, R.string.l10n_no_edit_permission, Toast.LENGTH_SHORT).show()
        }
    }

    // Asks once for every file Tinque may not write yet: one system prompt for the whole
    // album, as the tag editor does, not one per song.
    fun writeWithPermission(cover: Bitmap) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val needed = targets.mapNotNull { song ->
                val raw = song.localUri ?: song.videoId
                val uri = if (raw.startsWith("content://")) Uri.parse(raw) else null
                uri?.takeIf {
                    context.checkUriPermission(
                        it,
                        Process.myPid(),
                        Process.myUid(),
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    ) != PackageManager.PERMISSION_GRANTED
                }
            }
            if (needed.isNotEmpty()) {
                val request = runCatching {
                    MediaStore.createWriteRequest(context.contentResolver, needed)
                }.getOrNull()
                if (request != null) {
                    waitingForPermission = cover
                    permissionLauncher.launch(IntentSenderRequest.Builder(request.intentSender).build())
                    return
                }
            }
        }
        AlbumCoverWriter.start(context, targets, cover)
    }

    val picker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val cover = AlbumCoverWriter.decode(context, uri)
                if (cover != null) {
                    writeWithPermission(cover)
                } else {
                    Toast.makeText(context, R.string.album_cover_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    if (dialogOpen) {
        AlertDialog(
            onDismissRequest = { dialogOpen = false },
            title = { Text(stringResource(R.string.album_cover_dialog_title)) },
            text = { Text(stringResource(R.string.album_cover_dialog_body, targets.size)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        dialogOpen = false
                        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                ) { Text(stringResource(R.string.album_cover_choose)) }
            },
            dismissButton = {
                TextButton(onClick = { dialogOpen = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }

    val open = remember { { dialogOpen = true } }
    return if (targets.isEmpty()) null else open
}

/**
 * Writes one picture as the front cover of every song of an album, inside the files.
 * It runs on its own scope, so leaving the page does not stop it half way through.
 * The library reloads on its own as each file is rescanned, and the new covers show
 * (their address carries the file's modified time).
 */
object AlbumCoverWriter {
    /** Covers are rarely larger; bigger ones only make every file of the album heavier. */
    private const val MAX_EDGE = 1500

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    suspend fun decode(context: Context, uri: Uri): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                // Applies the picture's rotation, which the plain decoder does not.
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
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
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_EDGE) sample *= 2
                val options = BitmapFactory.Options().apply { inSampleSize = sample }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
            }
        }.getOrNull()
    }

    fun start(context: Context, songs: List<Song>, cover: Bitmap) {
        val app = context.applicationContext
        scope.launch {
            toast(app, app.getString(R.string.album_cover_saving, songs.size))
            val data = SongTagData(artworkBitmap = cover, artworkChanged = true)
            var written = 0
            for (song in songs) {
                if (TagLibWriter.writeTags(app, song, data, setOf(TagField.ARTWORK))) written++
            }
            toast(
                app,
                when {
                    written == songs.size -> app.getString(R.string.album_cover_done_all, written)
                    written > 0 -> app.getString(R.string.album_cover_done_some, written, songs.size)
                    else -> app.getString(R.string.album_cover_failed)
                },
            )
        }
    }

    private suspend fun toast(context: Context, text: String) = withContext(Dispatchers.Main) {
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }
}

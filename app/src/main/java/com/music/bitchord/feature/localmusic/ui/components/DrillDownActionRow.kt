package com.music.bitchord.feature.localmusic.ui.components

import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LibraryAdd
import androidx.compose.material.icons.rounded.LibraryAddCheck
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.OpenWith
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.music.bitchord.R
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.LibraryViewType
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.feature.library.data.LibraryEntryStore
import com.music.bitchord.feature.library.data.LibraryEntryType
import com.music.bitchord.feature.library.data.albumKey
import com.music.bitchord.ui.components.LocalLiquidGlassEnabled
import com.music.bitchord.ui.components.PAGE_GUTTER
import com.music.bitchord.ui.components.glassContentColor
import com.music.bitchord.ui.components.isGlassSupported
import com.music.bitchord.ui.components.lightweightLiquidGlass
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.icons.BitChordIcons
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** M3 Expressive "fast spatial" spring, for the buttons' squash and the icon morph. */
private const val FAST_DAMPING = 0.6f
private const val FAST_STIFFNESS = 800f

/**
 * A round button a page adds at the end of the action row — the album page's
 * "Add to library". Provided around the page rather than passed down through
 * each of the list's header variants.
 */
val LocalDrillDownActionExtra = compositionLocalOf<(@Composable () -> Unit)?> { null }

private val SIDE_BUTTON = 52.dp
private val PLAY_BUTTON = 72.dp

/**
 * The buttons under a collection's header — shuffle, play, list/grid, move
 * (playlists) and more — as one M3 Expressive button group across the page.
 *
 * Play is the widest and the one solid button: white on a dark page, with the
 * page's own colour for its ink, and the other way round on a light one. A
 * press squashes the pressed button's corners and lets it grow a little while
 * its neighbours give way, springing back on release. Move is a toggle: it
 * squares off and takes the accent colour while on.
 *
 * The list/grid button looks the same in either view (neither is the special
 * one); its icon morphs between the two layouts — see [ViewTypeMorphIcon].
 */
@Composable
fun DrillDownActionRow(
    songs: List<Song>,
    viewType: LibraryViewType? = null,
    onViewTypeToggle: (() -> Unit)? = null,
    onSongClick: (List<Song>, Int) -> Unit,
    onShuffle: (List<Song>) -> Unit,
    onMore: (() -> Unit)? = null,
    reorderEnabled: Boolean = false,
    onReorderToggle: (() -> Unit)? = null,
    /** The colour of the page behind the row; the play button is cut from it. */
    pageColor: Color? = null,
    /**
     * The list/grid icon's animation, kept by the page: switching views builds
     * this row anew, and the icon would otherwise start in its new shape.
     */
    viewMorph: List<Animatable<Float, androidx.compose.animation.core.AnimationVector1D>>? = null,
    modifier: Modifier = Modifier,
) {
    val page = pageColor ?: MaterialTheme.colorScheme.background
    val darkPage = page.luminance() < 0.5f
    val playContainer = if (darkPage) Color.White else androidx.compose.ui.graphics.lerp(page, Color.Black, 0.82f)
    val playInk = if (darkPage) androidx.compose.ui.graphics.lerp(page, Color.Black, 0.35f) else Color.White
    val tonal = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f)
    val tonalBorder = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val tonalInk = MaterialTheme.colorScheme.onSurface

    // The artist page's look: round translucent buttons around one big solid
    // Play, which stays centred however many buttons sit either side of it.
    val ink = if (darkPage) Color.White else Color.Black
    val circle = ink.copy(alpha = 0.14f)
    val circleBorder = ink.copy(alpha = 0.28f)
    // The round side buttons are Glass, like the tab bar, so their glyphs take
    // the glass's own ink rather than the page's.
    val glassOn = LocalLiquidGlassEnabled.current && isGlassSupported()
    val sideInk = if (glassOn) glassContentColor() else ink

    // One element (row and the gap under it), so a grid, which overlays an
    // item's separate pieces instead of stacking them, keeps the gap too.
    androidx.compose.foundation.layout.Column(modifier = modifier) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = PAGE_GUTTER, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onViewTypeToggle != null && viewType != null) {
                    val grid = viewType == LibraryViewType.GRID
                    CircleButton(
                        size = SIDE_BUTTON, container = circle, border = circleBorder, glass = true,
                        label = stringResource(if (grid) R.string.switch_to_list_view else R.string.switch_to_grid_view),
                        onClick = onViewTypeToggle,
                    ) {
                        ViewTypeMorphIcon(grid = grid, color = sideInk, modifier = Modifier.size(22.dp), state = viewMorph)
                    }
                }
                CircleButton(
                    size = SIDE_BUTTON, container = circle, border = circleBorder, glass = true,
                    label = stringResource(R.string.shuffle),
                    onClick = { if (songs.isNotEmpty()) onShuffle(songs) },
                ) {
                    Icon(
                        com.music.bitchord.ui.icons.PlayerControlIcons.Shuffle,
                        contentDescription = null,
                        tint = sideInk,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            CircleButton(
                size = PLAY_BUTTON, container = playContainer, border = null,
                label = stringResource(R.string.play),
                onClick = { if (songs.isNotEmpty()) onSongClick(songs, 0) },
            ) {
                Icon(BitChordIcons.TransportPlay, contentDescription = null, tint = playInk, modifier = Modifier.size(36.dp))
            }
            Spacer(Modifier.width(14.dp))
            Row(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.Start),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onReorderToggle != null) {
                    CircleButton(
                        size = SIDE_BUTTON,
                        container = if (reorderEnabled) MaterialTheme.colorScheme.primaryContainer else circle,
                        border = if (reorderEnabled) null else circleBorder,
                        glass = !reorderEnabled,
                        label = stringResource(R.string.toggle_playlist_reorder),
                        onClick = onReorderToggle,
                    ) {
                        Icon(
                            Icons.Rounded.OpenWith,
                            contentDescription = null,
                            tint = if (reorderEnabled) MaterialTheme.colorScheme.onPrimaryContainer else sideInk,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                if (onMore != null) {
                    CircleButton(
                        size = SIDE_BUTTON, container = circle, border = circleBorder, glass = true,
                        label = stringResource(R.string.more),
                        onClick = onMore,
                    ) {
                        Icon(Icons.Rounded.MoreHoriz, contentDescription = null, tint = sideInk, modifier = Modifier.size(24.dp))
                    }
                }
                LocalDrillDownActionExtra.current?.invoke()
            }
        }
        Spacer(Modifier.height(4.dp))
    }
}

/**
 * One round button of [DrillDownActionRow]. With [glass] it is lightweight
 * Liquid Glass (the same tint, highlight and hairline as the bars), falling back
 * to [container] when glass is off; the glass draws its own edge, so [border]
 * only applies to the plain button.
 */
@Composable
private fun CircleButton(
    size: Dp,
    container: Color,
    border: Color?,
    label: String,
    onClick: () -> Unit,
    glass: Boolean = false,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(size)
            .then(
                if (glass) {
                    Modifier.lightweightLiquidGlass(shape = CircleShape, fallbackColor = container)
                } else {
                    Modifier
                        .clip(CircleShape)
                        .background(container, CircleShape)
                        .then(if (border != null) Modifier.border(1.dp, border, CircleShape) else Modifier)
                },
            )
            .clickable(onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/**
 * The list/grid icon, drawn as four rounded rectangles that change places:
 * in the grid, four squares; in the list, the left two become small sleeves
 * and the right two the title lines beside them — the same items, laid out
 * the other way. Each moves a beat after the one before and settles on a
 * spring. The icon shows the view the page is in.
 */
@Composable
fun ViewTypeMorphIcon(
    grid: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    state: List<Animatable<Float, androidx.compose.animation.core.AnimationVector1D>>? = null,
) {
    val own = remember { List(4) { Animatable(if (grid) 0f else 1f) } }
    val progress = state ?: own
    LaunchedEffect(grid) {
        val target = if (grid) 0f else 1f
        progress.forEachIndexed { i, anim ->
            launch {
                delay(i * 30L)
                anim.animateTo(target, spring(0.5f, 700f))
            }
        }
    }
    Canvas(modifier) {
        val unit = size.minDimension / 22f
        for (i in 0 until 4) {
            val t = progress[i].value
            val from = GRID_RECTS[i]
            val to = LIST_RECTS[i]
            fun mix(a: Float, b: Float) = a + (b - a) * t
            val w = mix(from[2], to[2]).coerceAtLeast(0.5f)
            val h = mix(from[3], to[3]).coerceAtLeast(0.5f)
            drawRoundRect(
                color = color,
                topLeft = Offset(mix(from[0], to[0]) * unit, mix(from[1], to[1]) * unit),
                size = Size(w * unit, h * unit),
                cornerRadius = CornerRadius(mix(from[4], to[4]).coerceAtMost(minOf(w, h) / 2f) * unit),
            )
        }
    }
}

/** x, y, width, height, corner — in a 22-unit box. */
private val GRID_RECTS = listOf(
    floatArrayOf(0f, 0f, 10f, 10f, 3f),
    floatArrayOf(12f, 0f, 10f, 10f, 3f),
    floatArrayOf(0f, 12f, 10f, 10f, 3f),
    floatArrayOf(12f, 12f, 10f, 10f, 3f),
)
private val LIST_RECTS = listOf(
    floatArrayOf(0f, 1f, 8f, 8f, 2.5f),
    floatArrayOf(11f, 3.3f, 11f, 3.4f, 1.7f),
    floatArrayOf(0f, 13f, 8f, 8f, 2.5f),
    floatArrayOf(11f, 15.3f, 11f, 3.4f, 1.7f),
)

/**
 * The album page's "Add to library" as one more round Glass button in the
 * action row: a toggle that reads as added once the album is in, and says what
 * it did with a toast.
 */
@Composable
fun LibraryAddCircleButton(
    title: String,
    artist: String?,
    artworkUrl: String?,
) {
    val context = LocalContext.current
    val haptics = rememberHaptics()
    val entries by LibraryEntryStore.entries.collectAsStateWithLifecycle()
    val key = albumKey(title, artist)
    val inLibrary = remember(entries, key) {
        entries.any { it.type == LibraryEntryType.ALBUM && it.key == key }
    }
    val page = MaterialTheme.colorScheme.background
    val ink = if (page.luminance() < 0.5f) Color.White else Color.Black
    val glassOn = LocalLiquidGlassEnabled.current && isGlassSupported()
    CircleButton(
        size = SIDE_BUTTON,
        container = ink.copy(alpha = 0.14f),
        border = ink.copy(alpha = 0.28f),
        glass = true,
        label = stringResource(if (inLibrary) R.string.remove_from_library else R.string.add_to_library),
        onClick = {
            haptics.play(Haptic.Select)
            if (inLibrary) {
                LibraryEntryStore.remove(LibraryEntryType.ALBUM, key)
                Toast.makeText(context, R.string.removed_from_library, Toast.LENGTH_SHORT).show()
            } else {
                LibraryEntryStore.addAlbum(title, artist, artworkUrl)
                Toast.makeText(context, R.string.added_to_library, Toast.LENGTH_SHORT).show()
            }
        },
    ) {
        Icon(
            imageVector = if (inLibrary) Icons.Rounded.LibraryAddCheck else Icons.Rounded.LibraryAdd,
            contentDescription = null,
            tint = if (glassOn) glassContentColor() else ink,
            modifier = Modifier.size(24.dp),
        )
    }
}

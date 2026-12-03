package com.music.bitchord.data.lyrics

import android.content.Context
import android.content.SharedPreferences
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.durationMillis
import com.music.bitchord.data.settings.AppSettings
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Picks the lyrics for a song from the catalog by itself, the way the listener
 * would in "Choose lyrics", and keeps the pick for that song
 * ([LyricsOverrideStore]) so it is chosen once and not again.
 *
 * The pick is the best match among what every enabled source returned: lyrics
 * that really are this song's (see [MIN_MATCH]) and, among the ones that match
 * about equally well, the best timed (word over line over plain, word-timed
 * only when the listener prefers it) and then the one from the source highest
 * in their priority list. A song nothing matches well is left for the listener
 * to choose, and is not searched for again for a week.
 */
object LyricsAutoChoose {
    /** The least a result's [LyricsCandidate.match] may be to be taken without asking. */
    private const val MIN_MATCH = 0.8f

    /** Matches this close to the best one count as equally good, so timing can decide. */
    private const val TIE_BAND = 0.05f

    private const val SEARCH_TIMEOUT_MS = 25_000L
    private const val RETRY_AFTER_MS = 7L * 24 * 60 * 60 * 1000
    private const val PREFS = "lyrics_auto_choose"

    private var prefs: SharedPreferences? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** One search per song at a time, whoever asks: the player and the lock-screen lyrics both do. */
    private val inFlight = ConcurrentHashMap<String, Deferred<LyricsOverrideStore.Override?>>()

    fun init(context: Context) {
        prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    /**
     * Chooses and keeps lyrics for the song, or returns null if there are none
     * worth taking (or the song was already searched without luck recently, unless
     * [ignoreRecentMiss]). The returned override is already saved.
     */
    suspend fun chooseFor(
        videoId: String,
        localUri: String?,
        title: String,
        artist: String,
        album: String?,
        durationMs: Long,
        ignoreRecentMiss: Boolean = false,
    ): LyricsOverrideStore.Override? {
        val key = LyricsOverrideStore.keyFor(videoId, localUri)
        LyricsOverrideStore.get(key)?.let { return it }
        if (durationMs <= 0L || title.isBlank()) return null
        if (!ignoreRecentMiss && missedRecently(key)) return null

        val search = inFlight.computeIfAbsent(key) {
            scope.async { search(key, title, artist, album, durationMs) }
        }
        // Dropped once answered, win or lose, so the next ask searches afresh.
        return try {
            search.await()
        } finally {
            inFlight.remove(key, search)
        }
    }

    private suspend fun search(
        key: String,
        title: String,
        artist: String,
        album: String?,
        durationMs: Long,
    ): LyricsOverrideStore.Override? {
        // The sources switched on in Settings; the CTC aligner makes timing, it does not look lyrics up.
        val sources = AppSettings.lyricsSources.value.filterNot { it.id.equals("ctc_align", ignoreCase = true) }
        if (sources.isEmpty()) return null

        val query = LyricsQuery.of(
            title = title.trim(),
            artist = artist.trim(),
            album = album?.trim()?.ifEmpty { null },
            durationMs = durationMs,
            strictness = LyricsCatalog.autoStrictness(),
        )
        val found = mutableListOf<LyricsCandidate>()
        try {
            withTimeoutOrNull(SEARCH_TIMEOUT_MS) {
                LyricsCatalog.search(query, sources).collect { event ->
                    if (event is CatalogEvent.Results) found += event.candidates
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Whatever arrived before it failed is still worth choosing from.
        }

        val chosen = best(found)
        if (chosen == null) {
            // Nothing found may only mean the sources were unreachable; don't remember a miss then.
            if (found.isNotEmpty()) markMissed(key)
            return null
        }
        val override = LyricsOverrideStore.Override(
            sourceId = chosen.source.id,
            sourceLabel = chosen.source.label,
            raw = LyricsCatalog.serialize(
                chosen,
                wordSync = true,
                keepTranslation = AppSettings.lyricsKeepTranslation.value,
                keepFurigana = true,
            ),
        )
        LyricsOverrideStore.set(key, override)
        clearMiss(key)
        return override
    }

    /** The candidate to take among [candidates], or null if none matches the song well enough. */
    internal fun best(candidates: List<LyricsCandidate>): LyricsCandidate? {
        val pool = candidates.filter { it.match >= MIN_MATCH && it.lines.isNotEmpty() }
        if (pool.isEmpty()) return null
        val top = pool.maxOf { it.match }
        val wordFirst = AppSettings.prioritizeSyllableSync.value
        val order = AppSettings.lyricsSourceOrder.value
        fun timing(c: LyricsCandidate) = when (c.format) {
            LyricsFormat.WORD -> if (wordFirst) 2 else 1
            LyricsFormat.LINE -> 1
            LyricsFormat.PLAIN -> 0
        }
        fun priority(c: LyricsCandidate) = order.indexOfFirst { it.id == c.source.id }.let { if (it < 0) Int.MAX_VALUE else it }
        return pool.filter { it.match >= top - TIE_BAND }
            .sortedWith(compareByDescending<LyricsCandidate> { timing(it) }.thenBy { priority(it) }.thenByDescending { it.match })
            .first()
    }

    private fun missedRecently(key: String): Boolean {
        val at = prefs?.getLong(key, 0L) ?: 0L
        return at > 0L && System.currentTimeMillis() - at < RETRY_AFTER_MS
    }

    private fun markMissed(key: String) {
        prefs?.edit()?.putLong(key, System.currentTimeMillis())?.apply()
    }

    private fun clearMiss(key: String) {
        prefs?.edit()?.remove(key)?.apply()
    }
}

/**
 * "Choose lyrics for my whole library": runs [LyricsAutoChoose] over a list of
 * songs, a few at a time, and reports progress. Songs that already have lyrics
 * — chosen before, or written into the file — are left alone.
 */
object LyricsAutoChooseBatch {
    data class State(
        val running: Boolean = false,
        val total: Int = 0,
        val done: Int = 0,
        /** Songs that got lyrics now. */
        val chosen: Int = 0,
        /** Songs that already had lyrics, or have no length to match against. */
        val skipped: Int = 0,
    ) {
        /** Songs searched with nothing good enough to take. */
        val notFound: Int get() = (done - chosen - skipped).coerceAtLeast(0)
    }

    private const val PARALLEL = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()
    private var job: Job? = null

    fun start(context: Context, songs: List<Song>) {
        if (_state.value.running) return
        val app = context.applicationContext
        val local = songs.filter { !it.localUri.isNullOrBlank() || !it.localPath.isNullOrBlank() }
        _state.value = State(running = true, total = local.size)
        job = scope.launch {
            val gate = Semaphore(PARALLEL)
            try {
                local.map { song ->
                    launch {
                        gate.withPermit { handle(app, song) }
                    }
                }.forEach { it.join() }
            } finally {
                _state.update { it.copy(running = false) }
            }
        }
    }

    fun stop() {
        job?.cancel()
        _state.update { it.copy(running = false) }
    }

    private suspend fun handle(context: Context, song: Song) {
        var chosen = false
        var skipped = false
        try {
            val key = LyricsOverrideStore.keyFor(song.videoId, song.localUri)
            val target = song.localUri ?: song.localPath
            val durationMs = song.durationMillis()
            when {
                LyricsOverrideStore.get(key) != null -> skipped = true
                durationMs <= 0L -> skipped = true
                target != null && hasEmbeddedLyrics(context, target) -> skipped = true
                else -> chosen = LyricsAutoChoose.chooseFor(
                    videoId = song.videoId,
                    localUri = song.localUri,
                    title = song.title,
                    artist = song.artist,
                    album = song.albumName,
                    durationMs = durationMs,
                    ignoreRecentMiss = true,
                ) != null
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // One song failing is just a song without lyrics.
        }
        _state.update {
            it.copy(
                done = it.done + 1,
                chosen = it.chosen + if (chosen) 1 else 0,
                skipped = it.skipped + if (skipped) 1 else 0,
            )
        }
    }

    private suspend fun hasEmbeddedLyrics(context: Context, target: String): Boolean =
        try {
            !EmbeddedLyrics.forUri(context, target).isNullOrEmpty()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
}

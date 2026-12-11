package com.metrolist.android.key

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.toBitmap
import com.metrolist.android.App
import com.metrolist.android.R
import com.metrolist.android.locale.AppLocale
import com.metrolist.android.playback.PlayerConnection
import com.metrolist.android.ui.screens.AuthData
import com.metrolist.android.xray.ScanActivity
import com.metrolist.android.xray.XrayActivity
import com.metrolist.innertubex.models.AccountInfo
import com.metrolist.innertubex.models.response.AccountsListResponse
import com.metrolist.shared.auth.AccountDiscoveryAction
import com.metrolist.shared.auth.AuthManager
import com.metrolist.shared.auth.accountDiscoveryAction
import com.metrolist.shared.auth.selectionDataSyncId
import com.metrolist.shared.auth.singleAccountDataSyncId
import com.metrolist.shared.db.daos.DatabaseDao
import com.metrolist.shared.db.entities.Playlist
import com.metrolist.shared.db.entities.toSongItem
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.PlaylistItem
import com.metrolist.shared.model.SearchFilter
import com.metrolist.shared.model.SongItem
import com.metrolist.shared.model.YTItem
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.state.SongLikeState
import com.metrolist.shared.state.applyContentRegion
import com.metrolist.shared.ui.hasAuthCookie
import com.metrolist.shared.ui.parseToken
import com.metrolist.shared.ui.resolveCredentials
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.koin.android.ext.android.get
import timber.log.Timber

/**
 * Keypad interface for CT07 in the style of the Key* apps: one custom View (KeyView), lists drilled
 * into with OK, a soft-key bar "Menu · OK · Back", T9 input through TT9. Metrolist's engine
 * (InnerTubeX, Media3 MusicService, Room) does the work; Compose is not loaded here.
 */
class KeyActivity : Activity() {
    companion object {
        const val EXTRA_PLAYER = "key_open_player"

        private const val L_ROOT = 0
        private const val L_LIST = 1
        private const val L_QUEUE = 2
        private const val L_SEARCH = 3

        private const val K_MENU = 1
        private const val K_SONG = 2
        private const val K_ALBUM = 3
        private const val K_ARTIST = 4
        private const val K_PLAYLIST = 5
        private const val K_LOCAL_PLAYLIST = 6
        private const val K_QUERY = 7
        private const val K_NEW_SEARCH = 8
        private const val K_SECTION = 9
        private const val K_QUEUE = 10

        private const val R_PLAYER = 1
        private const val R_SEARCH = 2
        private const val R_HOME = 3
        private const val R_LIKED = 4
        private const val R_LIBRARY = 5
        private const val R_PLAYLISTS = 6
        private const val R_DOWNLOADS = 7
        private const val R_HISTORY = 8
        private const val R_XRAY = 9

        private const val S_MENU = 1
        private const val S_ROW = 2
        private const val S_ACCOUNT = 3
        private const val S_SIGN_IN = 4

        private const val G_GOOGLE = 1
        private const val G_PASTE = 2
        private const val G_SCAN = 3

        private const val REQ_LOGIN = 1
        private const val REQ_SCAN = 2

        private const val M_PLAYER = 1
        private const val M_QUEUE = 2
        private const val M_ROOT = 3
        private const val M_PLAY_ALL = 4
        private const val M_SHUFFLE_ALL = 5
        private const val M_LIKE_CURRENT = 6
        private const val M_XRAY = 7
        private const val M_QUALITY = 8
        private const val M_SIGN_IN = 9
        private const val M_STOP_EXIT = 10
        private const val M_ROW = 11
        private const val M_SIGN_OUT = 12

        private val QUALITIES = arrayOf("LOW", "AUTO", "HIGH")
        private const val TOKEN_CHECK_TIMEOUT_MS = 20_000L

        private const val T_PLAY = 1
        private const val T_NEXT = 2
        private const val T_QUEUE = 3
        private const val T_RADIO = 4
        private const val T_LIKE = 5
        private const val T_ALBUM = 6
        private const val T_ARTIST = 7
        private const val T_OPEN = 8
        private const val T_SHUFFLE = 9

        /** Song lists that play as a finite queue (album, playlist, library) rather than song + radio. */
        private const val CAT_COLLECTION = 1

        private const val HISTORY_KEY = "key_search_history"
        private const val HISTORY_MAX = 12

        private val T9 = arrayOf("", "", "абвгabc", "дежзёdef", "ийклghi", "мнопjkl", "рстуmno", "фхцчpqrs", "шщъыtuv", "ьэюяwxyz")
    }

    /** Next page of a list: returns rows and the next token (null when done). */
    private class Pager(
        var token: String?,
        val load: suspend (String) -> Pair<List<KeyView.Item>, String?>,
    )

    private val scope = MainScope()
    private val h = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var view: KeyView
    private lateinit var audio: AudioManager
    private val stack = ArrayList<KeyView.Level>()
    private var pc: PlayerConnection? = null
    private var ready = false
    private var resumed = false

    private var downCode = -1
    private var okMain = false
    private var scrubbed = false
    private var edit: EditText? = null
    private var inputDown = -1
    private var inputCancel = false
    private var digitOpen = -1
    private var artJob: Job? = null
    private var artKey: String? = null

    private val tick =
        object : Runnable {
            override fun run() {
                if (resumed && view.screen == KeyView.PLAYER) {
                    refresh()
                    h.postDelayed(this, 500)
                }
            }
        }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(runCatching { AppLocale.wrap(newBase) }.getOrDefault(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        audio = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        root = FrameLayout(this)
        root.isFocusable = true
        root.isFocusableInTouchMode = true
        view = KeyView(this)
        view.t = ThemeColors.from(ThemeColors.SEEDS[ThemeColors.defaultSeed(this, 1)], true)
        view.sLoading = getString(R.string.loading)
        view.sNowPlaying = getString(R.string.now_playing)
        view.sNothing = getString(R.string.keypad_empty)
        view.sNothingHint = getString(R.string.keypad_nothing_hint)
        view.sSelect = getString(R.string.select)
        view.sBack = getString(R.string.back)
        view.sDone = getString(R.string.done)
        view.sErase = getString(R.string.keypad_erase)
        view.sInputHint = getString(R.string.keypad_search_hint)
        view.empty = getString(R.string.keypad_empty)
        root.addView(view)
        setContentView(root)
        window.setBackgroundDrawable(null)
        window
            .setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
            )

        val boot = KeyView.Level()
        boot.kind = L_ROOT
        boot.title = "Metrolist"
        stack.add(boot)
        view.level = boot
        view.loading = true
        refresh()
        start(intent?.getBooleanExtra(EXTRA_PLAYER, false) == true)
    }

    private fun start(openPlayer: Boolean) {
        val app = application as App
        scope.launch {
            if (app.recovery.isRecovering) {
                failStart()
                return@launch
            }
            try {
                app.startup.await()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                failStart()
                return@launch
            }
            if (!app.onboardingManager.isComplete) app.completeOnboarding(false)
            GlobalYouTube.applyContentRegion(
                contentCountry = Settings.shared.contentCountry,
                contentLanguage = Settings.shared.contentLanguage,
                systemLocale = AppLocale.systemLocale(this@KeyActivity),
            )
            val connection = get<PlayerConnection>()
            pc = connection
            connection.ensureConnected()
            launch(Dispatchers.IO) { runCatching { AuthManager().restoreSession() } }
            ready = true
            view.loading = false
            buildRoot(stack[0])
            if (openPlayer) openPlayer()
            refresh()
            launch {
                combine(connection.currentSong, connection.isPlaying, connection.queueState) { _, _, _ -> }
                    .collect { onPlayerChanged() }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_PLAYER, false) && ready) {
            openPlayer()
            refresh()
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (ready) {
            (application as App).playbackNetworkMonitor.refresh()
            refreshQueueLevel()
        }
        refresh()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        h.removeCallbacks(tick)
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    // ---------------- levels ----------------

    private fun top(): KeyView.Level = stack[stack.size - 1]

    private fun push(lv: KeyView.Level) {
        stack.add(lv)
        view.level = lv
        view.screen = KeyView.LIST
    }

    private fun level(
        kind: Int,
        title: String,
    ): KeyView.Level {
        val lv = KeyView.Level()
        lv.kind = kind
        lv.title = title
        return lv
    }

    private fun item(
        kind: Int,
        main: String,
        sub: String? = null,
        data: Any? = null,
    ): KeyView.Item {
        val it = KeyView.Item()
        it.kind = kind
        it.main = main
        it.sub = sub
        it.data = data
        return it
    }

    private fun buildRoot(lv: KeyView.Level) {
        lv.items.clear()
        val current = pc?.currentSong?.value
        lv.items.add(item(K_MENU, getString(R.string.now_playing), current?.title, R_PLAYER))
        lv.items.add(item(K_MENU, getString(R.string.search), null, R_SEARCH))
        lv.items.add(item(K_MENU, getString(R.string.home), getString(R.string.quick_picks), R_HOME))
        lv.items.add(item(K_MENU, getString(R.string.liked_songs), null, R_LIKED))
        lv.items.add(item(K_MENU, getString(R.string.keypad_library_songs), null, R_LIBRARY))
        lv.items.add(item(K_MENU, getString(R.string.playlists), null, R_PLAYLISTS))
        lv.items.add(item(K_MENU, getString(R.string.downloads), null, R_DOWNLOADS))
        lv.items.add(item(K_MENU, getString(R.string.history), null, R_HISTORY))
        lv.items.add(item(K_MENU, getString(R.string.keypad_xray), null, R_XRAY))
    }

    private fun artists(song: SongItem): String = song.artists.joinToString(", ") { it.name }

    private fun itemOf(y: YTItem): KeyView.Item? =
        when (y) {
            is SongItem -> {
                item(K_SONG, y.title, artists(y), y).also {
                    it.key = y.id
                    it.right = y.duration?.takeIf { d -> d > 0 }?.let { d -> KeyView.time(d * 1000) }
                }
            }

            is AlbumItem -> {
                item(
                    K_ALBUM,
                    y.title,
                    listOfNotNull(getString(R.string.album), y.artists.joinToString(", ") { it.name }, y.year)
                        .filter { it.isNotBlank() }
                        .joinToString(" · "),
                    y,
                )
            }

            is ArtistItem -> {
                item(K_ARTIST, y.title, getString(R.string.artist), y)
            }

            is PlaylistItem -> {
                item(
                    K_PLAYLIST,
                    y.title,
                    getString(R.string.playlist)
                        .let { label -> listOfNotNull(label, y.author?.takeIf { a -> !a.equals(label, ignoreCase = true) }) }
                        .filter { it.isNotBlank() }
                        .joinToString(" · "),
                    y,
                )
            }

            else -> {
                null
            }
        }

    private fun songItems(songs: List<SongItem>): List<KeyView.Item> = songs.mapNotNull(::itemOf)

    /** Opens a level at once (with "Loading…") and fills it from [load] off the main thread. */
    private fun openLoading(
        lv: KeyView.Level,
        load: suspend () -> List<KeyView.Item>,
    ) {
        push(lv)
        view.loading = true
        refresh()
        val started = android.os.SystemClock.elapsedRealtime()
        Timber.tag("KeyUi").i("load start: %s", lv.title)
        scope.launch {
            val result =
                try {
                    withContext(Dispatchers.IO) { load() }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Timber.tag("KeyUi").e(e, "load failed: %s", lv.title)
                    view.showSnack(getString(R.string.keypad_failed, e.message ?: e.javaClass.simpleName))
                    emptyList()
                }
            Timber
                .tag("KeyUi")
                .i("load done: %s, %d rows, %d ms", lv.title, result.size, android.os.SystemClock.elapsedRealtime() - started)
            lv.items.clear()
            lv.items.addAll(result)
            if (top() === lv) view.loading = false
            refresh()
        }
    }

    private fun maybeLoadMore(lv: KeyView.Level) {
        val pager = lv.arg as? Pager ?: return
        val token = pager.token ?: return
        if (lv.loadingMore || lv.sel < lv.items.size - 4) return
        lv.loadingMore = true
        scope.launch {
            try {
                val (rows, next) = withContext(Dispatchers.IO) { pager.load(token) }
                val known = lv.items.mapNotNullTo(HashSet()) { it.key }
                lv.items.addAll(rows.filter { it.key == null || it.key !in known })
                pager.token = next
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                pager.token = null
            }
            lv.loadingMore = false
            refresh()
        }
    }

    // ---------------- screens ----------------

    private fun openRootEntry(id: Int) {
        val dao = get<DatabaseDao>()
        when (id) {
            R_PLAYER -> {
                openPlayer()
            }

            R_SEARCH -> {
                openSearchLevel()
            }

            R_HOME -> {
                openHome()
            }

            R_LIKED -> {
                openLoading(level(L_LIST, getString(R.string.liked_songs)).also { it.cat = CAT_COLLECTION }) {
                    songItems(SongLikeState.likedSongs.value)
                }
            }

            R_LIBRARY -> {
                openLoading(level(L_LIST, getString(R.string.keypad_library_songs)).also { it.cat = CAT_COLLECTION }) {
                    songItems(
                        dao
                            .songsByCreateDateAsc()
                            .first()
                            .asReversed()
                            .map { it.toSongItem() },
                    )
                }
            }

            R_DOWNLOADS -> {
                openLoading(level(L_LIST, getString(R.string.downloads)).also { it.cat = CAT_COLLECTION }) {
                    songItems(
                        dao
                            .downloadedSongsByCreateDateAsc()
                            .first()
                            .asReversed()
                            .map { it.toSongItem() },
                    )
                }
            }

            R_HISTORY -> {
                openLoading(level(L_LIST, getString(R.string.history))) {
                    songItems(
                        dao
                            .events()
                            .first()
                            .distinctBy { it.song.id }
                            .take(200)
                            .map { it.song.toSongItem() },
                    )
                }
            }

            R_PLAYLISTS -> {
                openLoading(level(L_LIST, getString(R.string.playlists))) {
                    dao.playlistsByCreateDateAsc().first().asReversed().map { p ->
                        item(K_LOCAL_PLAYLIST, p.title, resources.getQuantityString(R.plurals.n_song, p.songCount, p.songCount), p)
                    }
                }
            }

            R_XRAY -> {
                startActivity(Intent(this, XrayActivity::class.java))
            }
        }
    }

    private fun openHome() {
        val lv = level(L_LIST, getString(R.string.home))
        openLoading(lv) {
            val repo = GlobalYouTubeRepository.instance
            val page = repo.getHomePageData()
            var sections = page.sections
            if (sections.isEmpty()) sections = repo.getHomePageData(browseId = "FEmusic_explore").sections
            lv.arg =
                page.continuation?.let { token ->
                    Pager(token) { t ->
                        val (more, next) = repo.getHomeSectionsContinuation(t)
                        more.mapNotNull { sectionItem(it.title, it.items) } to next
                    }
                }
            sections.mapNotNull { sectionItem(it.title, it.items) }
        }
    }

    private fun sectionItem(
        title: String,
        items: List<YTItem>,
    ): KeyView.Item? {
        val rows = items.mapNotNull(::itemOf)
        if (rows.isEmpty()) return null
        val preview = rows.take(3).joinToString(", ") { it.main }
        return item(K_SECTION, title, preview, rows)
    }

    private fun openSection(it: KeyView.Item) {
        @Suppress("UNCHECKED_CAST")
        val rows = it.data as List<KeyView.Item>
        val lv = level(L_LIST, it.main)
        lv.items.addAll(rows)
        push(lv)
    }

    private fun openSearchLevel() {
        val lv = level(L_SEARCH, getString(R.string.search))
        fillSearchLevel(lv)
        push(lv)
        openInput()
    }

    private fun fillSearchLevel(lv: KeyView.Level) {
        lv.items.clear()
        lv.items.add(item(K_NEW_SEARCH, getString(R.string.keypad_new_search)))
        searchHistory().forEach { q -> lv.items.add(item(K_QUERY, q, null, q)) }
    }

    private fun searchHistory(): List<String> {
        val s = getSharedPreferences("key_ui", MODE_PRIVATE).getString(HISTORY_KEY, "") ?: ""
        return s.split('\n').filter { it.isNotBlank() }
    }

    private fun rememberQuery(q: String) {
        val list = (listOf(q) + searchHistory().filter { !it.equals(q, ignoreCase = true) }).take(HISTORY_MAX)
        getSharedPreferences("key_ui", MODE_PRIVATE).edit().putString(HISTORY_KEY, list.joinToString("\n")).apply()
    }

    private fun runSearch(q: String) {
        rememberQuery(q)
        stack.firstOrNull { it.kind == L_SEARCH }?.let(::fillSearchLevel)
        val lv = level(L_LIST, q)
        val repo = GlobalYouTubeRepository.instance
        openLoading(lv) {
            // Artists, albums and playlists come from the summary; songs from the song filter, because with hl=ru
            // the summary parser puts the result type ("Композиция") in place of the artists.
            coroutineScope {
                val summary = async { repo.getSearchSummary(q, recordSearchHistory = true) }
                val songs = async { runCatching { repo.searchFiltered(q, SearchFilter.SONG) }.getOrNull() }
                val page = summary.await()
                val songPage = songs.await()?.takeIf { it.items.isNotEmpty() }
                val rows = ArrayList<KeyView.Item>()
                val seen = HashSet<String>()
                for (s in page.summaries) {
                    for (y in s.items) {
                        if (songPage != null && y is SongItem) continue
                        if (seen.add(y.id)) itemOf(y)?.let(rows::add)
                    }
                }
                if (songPage != null) {
                    songPage.items.forEach { y -> if (seen.add(y.id)) itemOf(y)?.let(rows::add) }
                    lv.arg =
                        songPage.continuation?.let { token ->
                            Pager(token) { t ->
                                val more = repo.searchFiltered(q, SearchFilter.SONG, continuation = t)
                                more.items.mapNotNull(::itemOf) to more.continuation
                            }
                        }
                }
                rows
            }
        }
    }

    private fun openAlbum(
        id: String,
        title: String,
    ) {
        val lv = level(L_LIST, title).also { it.cat = CAT_COLLECTION }
        openLoading(lv) {
            val page = GlobalYouTubeRepository.instance.getAlbum(id) ?: return@openLoading emptyList()
            lv.title = page.album.title
            songItems(page.songs)
        }
    }

    private fun openPlaylist(
        id: String,
        title: String,
    ) {
        val lv = level(L_LIST, title).also { it.cat = CAT_COLLECTION }
        val repo = GlobalYouTubeRepository.instance
        openLoading(lv) {
            var page = repo.getPlaylistPageData(id, applyContentFilters = false)
            if (page.hasMore) {
                lv.arg =
                    Pager("more") { _ ->
                        val before = page.songs.size
                        page = repo.continuePlaylistPage(page, applyContentFilters = false)
                        songItems(page.songs.drop(before)) to (if (page.hasMore) "more" else null)
                    }
            }
            songItems(page.songs)
        }
    }

    private fun openLocalPlaylist(p: Playlist) {
        val browseId = p.playlist.browseId
        if (browseId != null && !p.playlist.isLocal) {
            openPlaylist(browseId, p.title)
            return
        }
        openLoading(level(L_LIST, p.title).also { it.cat = CAT_COLLECTION }) {
            songItems(get<DatabaseDao>().playlistSongs(p.id).first().map { it.toSongItem() })
        }
    }

    private fun openArtist(a: ArtistItem) {
        val lv = level(L_LIST, a.title)
        openLoading(lv) {
            val page = GlobalYouTubeRepository.instance.getArtist(a.channelId ?: a.id)
            page.sections.mapNotNull { (title, items) -> sectionItem(title, items) }
        }
    }

    private fun openPlayer() {
        view.screen = KeyView.PLAYER
        h.removeCallbacks(tick)
        h.post(tick)
    }

    private fun openQueue() {
        val lv = level(L_QUEUE, getString(R.string.queue))
        lv.arg = view.screen == KeyView.PLAYER // Back returns to the player it was opened from
        fillQueue(lv)
        push(lv)
        lv.sel = pc
            ?.queueState
            ?.value
            ?.currentIndex
            ?.coerceAtLeast(0) ?: 0
    }

    private fun fillQueue(lv: KeyView.Level) {
        val q = pc?.queueState?.value ?: return
        lv.items.clear()
        q.entries.forEachIndexed { i, e ->
            lv.items.add(
                item(K_QUEUE, e.song.title, artists(e.song), i).also {
                    it.key = e.song.id
                    it.right =
                        e.song.duration
                            ?.takeIf { d -> d > 0 }
                            ?.let { d -> KeyView.time(d * 1000) }
                },
            )
        }
    }

    private fun refreshQueueLevel() {
        stack.filter { it.kind == L_QUEUE }.forEach(::fillQueue)
    }

    private fun goRoot() {
        while (stack.size > 1) stack.removeAt(stack.size - 1)
        view.level = stack[0]
        view.screen = KeyView.LIST
    }

    private fun back() {
        when {
            view.screen == KeyView.PLAYER -> {
                view.screen = KeyView.LIST
            }

            stack.size > 1 -> {
                val left = stack.removeAt(stack.size - 1)
                if (left.kind == L_QUEUE && left.arg == true) view.screen = KeyView.PLAYER
                view.level = top()
                view.loading = false
            }

            else -> {
                finish()
            }
        }
    }

    /** The ct07 build has no Compose recovery screen: report and close; the crash report stays in files/crashes. */
    private fun failStart() {
        Toast.makeText(this, R.string.keypad_start_failed, Toast.LENGTH_LONG).show()
        finish()
    }

    private fun qualityLabel(id: String): String =
        getString(
            when (id) {
                "LOW" -> R.string.audio_quality_low
                "HIGH" -> R.string.audio_quality_high
                else -> R.string.audio_quality_auto
            },
        )

    // ---------------- actions ----------------

    private fun openItem() {
        val lv = top()
        val it = lv.items.getOrNull(lv.sel) ?: return
        when (it.kind) {
            K_MENU -> {
                openRootEntry(it.data as Int)
            }

            K_SONG -> {
                playFrom(lv, lv.sel)
            }

            K_ALBUM -> {
                (it.data as AlbumItem).let { a -> openAlbum(a.id, a.title) }
            }

            K_ARTIST -> {
                openArtist(it.data as ArtistItem)
            }

            K_PLAYLIST -> {
                (it.data as PlaylistItem).let { p -> openPlaylist(p.id, p.title) }
            }

            K_LOCAL_PLAYLIST -> {
                openLocalPlaylist(it.data as Playlist)
            }

            K_QUERY -> {
                runSearch(it.data as String)
            }

            K_NEW_SEARCH -> {
                openInput()
            }

            K_SECTION -> {
                openSection(it)
            }

            K_QUEUE -> {
                pc?.skipToQueueItem(it.data as Int)
                openPlayer()
            }
        }
    }

    private fun songsOf(lv: KeyView.Level): List<SongItem> = lv.items.mapNotNull { it.data as? SongItem }

    private fun playFrom(
        lv: KeyView.Level,
        index: Int,
    ) {
        val c = pc ?: return
        val song = lv.items[index].data as SongItem
        if (lv.cat == CAT_COLLECTION) {
            val songs = songsOf(lv)
            c.playQueue(songs, startIndex = songs.indexOf(song).coerceAtLeast(0), queueTitle = lv.title, finite = true)
        } else {
            c.playSong(song, url = "")
        }
        openPlayer()
    }

    private fun playAll(shuffle: Boolean) {
        val lv = top()
        val songs = songsOf(lv)
        if (songs.isEmpty()) return
        val c = pc ?: return
        if (shuffle) c.playQueue(songs.shuffled(), 0, lv.title, finite = true) else c.playQueue(songs, 0, lv.title, finite = true)
        openPlayer()
    }

    // ---------------- YouTube account ----------------

    private class AccountChoice(
        val auth: AuthData,
        val accounts: List<AccountsListResponse.Account>,
    )

    private fun signIn(way: Int) {
        when (way) {
            G_GOOGLE -> {
                startActivityForResult(Intent(this, KeyLoginActivity::class.java), REQ_LOGIN)
            }

            G_PASTE -> {
                val clip = (getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager)?.primaryClip
                val text =
                    clip
                        ?.takeIf { it.itemCount > 0 }
                        ?.getItemAt(0)
                        ?.coerceToText(this)
                        ?.toString()
                if (text.isNullOrBlank()) view.showSnack(getString(R.string.keypad_clipboard_empty)) else applyToken(text)
            }

            G_SCAN -> {
                startActivityForResult(
                    ScanActivity.intent(
                        this,
                        getString(R.string.keypad_token_scan_hint),
                        getString(R.string.keypad_token_parts),
                        getString(R.string.keypad_token_missing),
                    ),
                    REQ_SCAN,
                )
            }
        }
        refresh()
    }

    /** Metrolist's token login (Account → Token): the same text a signed-in Metrolist shows, pasted or scanned. */
    private fun applyToken(text: String) {
        val parsed = parseToken(text)
        if (!hasAuthCookie(parsed.cookie)) {
            view.showSnack(getString(R.string.token_login_error_missing_auth_cookie))
            refresh()
            return
        }
        val auth = AuthManager()
        val credentials =
            parsed.resolveCredentials(
                existingCookie = auth.innerTubeCookie,
                existingVisitorData = auth.visitorData,
                existingDataSyncId = auth.dataSyncId,
                existingAuthUser = auth.authUser,
                existingAccountInfo = AccountInfo(auth.accountName, auth.accountEmail, auth.accountChannelHandle, auth.accountThumbnail),
            )
        view.showSnack(getString(R.string.token_login_saving))
        refresh()
        scope.launch {
            val saved =
                try {
                    // The first request through Xray can take a while on a cold start.
                    withTimeoutOrNull(TOKEN_CHECK_TIMEOUT_MS) {
                        auth
                            .validateAndSaveCredentials(
                                credentials.cookie,
                                credentials.visitorData,
                                credentials.dataSyncId,
                                credentials.authUser,
                            )
                    } == true
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    false
                }
            if (saved) SongLikeState.refreshLikesFromRemoteAsync()
            view.showSnack(getString(if (saved) R.string.keypad_signed_in else R.string.keypad_token_failed))
            refresh()
        }
    }

    /** KeyLoginActivity (its own :login process) returns the session; accounts are checked and saved here. */
    override fun onActivityResult(
        requestCode: Int,
        resultCode: Int,
        data: Intent?,
    ) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SCAN && resultCode == RESULT_OK) {
            data?.getStringExtra("text")?.let(::applyToken)
            return
        }
        if (requestCode != REQ_LOGIN || resultCode != RESULT_OK || data == null) return
        val auth =
            AuthData(
                cookie = data.getStringExtra(KeyLoginActivity.RESULT_COOKIE) ?: return,
                visitorData = data.getStringExtra(KeyLoginActivity.RESULT_VISITOR_DATA) ?: return,
                dataSyncId = data.getStringExtra(KeyLoginActivity.RESULT_DATA_SYNC_ID).orEmpty(),
                authUser = data.getStringExtra(KeyLoginActivity.RESULT_AUTH_USER).orEmpty(),
            )
        view.showSnack(getString(R.string.keypad_login_loading))
        scope.launch {
            val accounts =
                try {
                    AuthManager().fetchAccounts(auth.cookie, auth.visitorData, auth.dataSyncId, auth.authUser)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
            if (accountDiscoveryAction(accounts.size, isSwitchingChannel = false) == AccountDiscoveryAction.SELECT_ACCOUNT) {
                val entries = accounts.mapIndexed { i, a -> i to listOfNotNull(a.displayName, a.channelHandle).joinToString(" · ") }
                sheet(S_ACCOUNT, getString(R.string.choose_youtube_channel), entries, AccountChoice(auth, accounts))
                refresh()
            } else {
                finishLogin(auth.copy(dataSyncId = singleAccountDataSyncId(auth.dataSyncId, accounts)))
            }
        }
    }

    private fun chooseAccount(
        index: Int,
        choice: AccountChoice,
    ) {
        val auth = choice.auth
        val account = choice.accounts[index]
        val identity = account.selectionDataSyncId(auth.dataSyncId)
        val signinUrl = account.signinUrl
        when {
            identity != null -> {
                scope.launch { finishLogin(auth.copy(dataSyncId = identity)) }
            }

            // This channel needs its own sign-in page; its session comes back through onActivityResult.
            !signinUrl.isNullOrBlank() -> {
                startActivityForResult(
                    Intent(this, KeyLoginActivity::class.java).putExtra(
                        KeyLoginActivity.EXTRA_URL,
                        if (signinUrl.startsWith("https://")) signinUrl else "https://music.youtube.com/" + signinUrl.removePrefix("/"),
                    ),
                    REQ_LOGIN,
                )
            }

            else -> {
                view.showSnack(getString(R.string.login_failed_with_error, getString(R.string.error)))
            }
        }
    }

    private suspend fun finishLogin(auth: AuthData) {
        val saved =
            try {
                AuthManager().validateAndSaveCredentials(auth.cookie, auth.visitorData, auth.dataSyncId, auth.authUser)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
        if (saved) SongLikeState.refreshLikesFromRemoteAsync()
        view.showSnack(getString(if (saved) R.string.keypad_signed_in else R.string.keypad_login_failed))
        refresh()
    }

    /** WebView cookies are not cleared here (that would load Chromium into this process); the next sign-in starts clean. */
    private fun signOut() {
        scope.launch {
            AuthManager().clearSessionCredentials()
            view.showSnack(getString(R.string.keypad_signed_out))
        }
    }

    private fun toggleLike(song: SongItem) {
        val liked = SongLikeState.toggleLike(song)
        view.showSnack(getString(if (liked) R.string.keypad_liked else R.string.keypad_unliked))
    }

    private fun onPlayerChanged() {
        val c = pc ?: return
        if (stack.isNotEmpty() && stack[0].items.isNotEmpty()) stack[0].items[0].sub = c.currentSong.value?.title
        refreshQueueLevel()
        val song = c.currentSong.value
        if (song?.id != artKey) {
            artKey = song?.id
            view.art = null
            artJob?.cancel()
            val url = song?.thumbnail
            if (url != null) {
                artJob =
                    scope.launch {
                        val size = (view.width * 0.5f).toInt().coerceIn(96, 240)
                        val bmp: Bitmap? =
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    val req =
                                        ImageRequest
                                            .Builder(this@KeyActivity)
                                            .data(url)
                                            .size(size, size)
                                            .allowHardware(false)
                                            .crossfade(false)
                                            .build()
                                    imageLoader.execute(req).image?.toBitmap()
                                }.getOrNull()
                            }
                        if (artKey == song.id) {
                            view.art = bmp
                            view.invalidate()
                        }
                    }
            }
        }
        refresh()
    }

    // ---------------- refresh ----------------

    private fun refresh() {
        val v = view
        val c = pc
        val song = c?.currentSong?.value
        v.playingKey = song?.id
        v.playing = c?.isPlaying?.value == true
        if (v.screen == KeyView.PLAYER) {
            v.curTitle = song?.title
            v.curSub =
                song?.let { s -> listOfNotNull(artists(s).takeIf { it.isNotBlank() }, s.album?.name).joinToString("  ·  ") }
            v.pos = c?.currentPositionMs() ?: 0
            v.dur = c?.duration?.value ?: 0
            val q = c?.queueState?.value
            v.queuePos = if (q != null && q.entries.isNotEmpty() && q.currentIndex >= 0) "${q.currentIndex + 1}/${q.entries.size}" else null
            val modes = ArrayList<String>()
            if (c?.shuffleModeEnabled?.value == true) modes.add(getString(R.string.shuffle))
            when (c?.repeatMode?.value) {
                1 -> modes.add(getString(R.string.repeat_mode_one))
                2 -> modes.add(getString(R.string.repeat_mode_all))
            }
            v.modes = modes.joinToString(" · ")
            v.softLeft = getString(R.string.menu)
            v.softCenter = if (song == null) "" else getString(if (v.playing) R.string.pause else R.string.play)
            v.softRight = getString(R.string.back)
        } else {
            val lv = top()
            val it = lv.items.getOrNull(lv.sel)
            v.softLeft = getString(R.string.menu)
            v.softCenter =
                when (it?.kind) {
                    null -> ""
                    K_SONG, K_QUEUE -> getString(R.string.play)
                    else -> getString(R.string.keypad_open)
                }
            v.softRight = getString(if (stack.size > 1) R.string.back else R.string.keypad_exit)
            maybeLoadMore(lv)
        }
        v.invalidate()
        if (v.screen == KeyView.PLAYER && resumed) {
            h.removeCallbacks(tick)
            h.postDelayed(tick, 500)
        }
    }

    // ---------------- menus ----------------

    private fun sheet(
        kind: Int,
        title: String,
        entries: List<Pair<Int, String>>,
        arg: Any? = null,
    ) {
        val s = KeyView.Sheet()
        s.kind = kind
        s.title = title
        s.ids = IntArray(entries.size) { entries[it].first }
        s.main = Array(entries.size) { entries[it].second }
        s.arg = arg
        view.sheet = s
    }

    private fun openMenu() {
        val entries = ArrayList<Pair<Int, String>>()
        val song = pc?.currentSong?.value
        val lv = top()
        val row = if (view.screen == KeyView.LIST) lv.items.getOrNull(lv.sel) else null
        if (row != null && rowActions(row).isNotEmpty()) entries.add(M_ROW to row.main)
        if (view.screen == KeyView.LIST && song != null) entries.add(M_PLAYER to getString(R.string.now_playing))
        if (song != null) entries.add(M_QUEUE to getString(R.string.queue))
        if (view.screen == KeyView.PLAYER && song != null) {
            entries.add(M_LIKE_CURRENT to getString(if (SongLikeState.isLiked(song.id)) R.string.unlike else R.string.keypad_like))
        }
        if (view.screen == KeyView.LIST && songsOf(lv).size > 1) {
            entries.add(M_PLAY_ALL to getString(R.string.keypad_play_all))
            entries.add(M_SHUFFLE_ALL to getString(R.string.shuffle))
        }
        if (stack.size > 1 || view.screen == KeyView.PLAYER) entries.add(M_ROOT to getString(R.string.keypad_main_menu))
        entries.add(M_XRAY to getString(R.string.keypad_xray))
        entries.add(M_QUALITY to getString(R.string.keypad_quality, qualityLabel(Settings.shared.audioQuality)))
        if (AuthManager().isLoggedIn) {
            entries.add(M_SIGN_OUT to getString(R.string.logout))
        } else {
            entries.add(M_SIGN_IN to getString(R.string.keypad_sign_in))
        }
        entries.add(M_STOP_EXIT to getString(R.string.keypad_stop_exit))
        sheet(S_MENU, getString(R.string.menu), entries)
    }

    private fun rowActions(it: KeyView.Item): List<Pair<Int, String>> =
        when (it.kind) {
            K_SONG, K_QUEUE -> {
                val s =
                    it.data as? SongItem ?: (
                        pc
                            ?.queueState
                            ?.value
                            ?.entries
                            ?.getOrNull(it.data as Int)
                            ?.song
                    )
                buildList {
                    add(T_PLAY to getString(R.string.play))
                    add(T_NEXT to getString(R.string.play_next))
                    add(T_QUEUE to getString(R.string.add_to_queue))
                    add(T_RADIO to getString(R.string.start_radio))
                    if (s != null) add(T_LIKE to getString(if (SongLikeState.isLiked(s.id)) R.string.unlike else R.string.keypad_like))
                    if (s?.album?.id != null) add(T_ALBUM to getString(R.string.view_album))
                    if (s?.artists?.firstOrNull()?.id != null) add(T_ARTIST to getString(R.string.view_artist))
                }
            }

            K_ALBUM, K_PLAYLIST, K_LOCAL_PLAYLIST -> {
                listOf(
                    T_OPEN to getString(R.string.keypad_open),
                    T_PLAY to getString(R.string.play),
                    T_SHUFFLE to getString(R.string.shuffle),
                )
            }

            K_ARTIST -> {
                listOf(T_OPEN to getString(R.string.keypad_open), T_RADIO to getString(R.string.start_radio))
            }

            else -> {
                emptyList()
            }
        }

    private fun openRowMenu(it: KeyView.Item) {
        val actions = rowActions(it)
        if (actions.isEmpty()) return
        sheet(S_ROW, it.main, actions, it)
    }

    private fun openSongMenu(song: SongItem) {
        val it = item(K_SONG, song.title, artists(song), song).also { r -> r.key = song.id }
        openRowMenu(it)
    }

    private fun select(s: KeyView.Sheet) {
        val id = s.ids[s.sel]
        view.sheet = null
        when (s.kind) {
            S_MENU -> selectMenu(id)
            S_ROW -> rowAction(id, s.arg as KeyView.Item)
            S_ACCOUNT -> chooseAccount(id, s.arg as AccountChoice)
            S_SIGN_IN -> signIn(id)
        }
    }

    private fun selectMenu(id: Int) {
        val c = pc
        when (id) {
            M_ROW -> {
                top().items.getOrNull(top().sel)?.let(::openRowMenu)
            }

            M_PLAYER -> {
                openPlayer()
            }

            M_QUEUE -> {
                openQueue()
            }

            M_ROOT -> {
                goRoot()
            }

            M_PLAY_ALL -> {
                playAll(false)
            }

            M_SHUFFLE_ALL -> {
                playAll(true)
            }

            M_LIKE_CURRENT -> {
                c?.currentSong?.value?.let(::toggleLike)
            }

            M_XRAY -> {
                startActivity(Intent(this, XrayActivity::class.java))
            }

            M_SIGN_IN -> {
                sheet(
                    S_SIGN_IN,
                    getString(R.string.keypad_sign_in),
                    listOf(
                        G_GOOGLE to getString(R.string.keypad_sign_in_google),
                        G_PASTE to getString(R.string.keypad_token_paste),
                        G_SCAN to getString(R.string.keypad_token_scan),
                    ),
                )
            }

            M_SIGN_OUT -> {
                signOut()
            }

            M_QUALITY -> {
                val next = QUALITIES[(QUALITIES.indexOf(Settings.shared.audioQuality) + 1).mod(QUALITIES.size)]
                Settings.shared.audioQuality = next
                view.showSnack(getString(R.string.keypad_quality, qualityLabel(next)))
            }

            M_STOP_EXIT -> {
                c?.stop()
                finish()
            }
        }
    }

    private fun rowAction(
        id: Int,
        it: KeyView.Item,
    ) {
        val c = pc ?: return
        val song =
            it.data as? SongItem ?: (
                if (it.kind == K_QUEUE) {
                    c.queueState.value.entries
                        .getOrNull(it.data as Int)
                        ?.song
                } else {
                    null
                }
            )
        when (it.kind) {
            K_SONG, K_QUEUE -> {
                song ?: return
                when (id) {
                    T_PLAY -> {
                        if (it.kind == K_QUEUE) c.skipToQueueItem(it.data as Int) else c.playSong(song, url = "")
                        openPlayer()
                    }

                    T_NEXT -> {
                        c.playNext(song)
                        view.showSnack(getString(R.string.keypad_queued))
                    }

                    T_QUEUE -> {
                        c.addToQueue(song, false)
                        view.showSnack(getString(R.string.keypad_queued))
                    }

                    T_RADIO -> {
                        c.startRadio(song)
                        openPlayer()
                    }

                    T_LIKE -> {
                        toggleLike(song)
                    }

                    T_ALBUM -> {
                        song.album?.id?.let { a -> openAlbum(a, song.album?.name ?: "") }
                    }

                    T_ARTIST -> {
                        song.artists.firstOrNull()?.let { a ->
                            a.id?.let { aid -> openArtist(ArtistItem(id = aid, title = a.name, thumbnail = a.thumbnail)) }
                        }
                    }
                }
            }

            K_ALBUM -> {
                val a = it.data as AlbumItem
                when (id) {
                    T_OPEN -> {
                        openAlbum(a.id, a.title)
                    }

                    T_PLAY, T_SHUFFLE -> {
                        c.playAlbum(a.id, a.title, shuffle = id == T_SHUFFLE)
                        openPlayer()
                    }
                }
            }

            K_PLAYLIST -> {
                val p = it.data as PlaylistItem
                when (id) {
                    T_OPEN -> {
                        openPlaylist(p.id, p.title)
                    }

                    T_PLAY, T_SHUFFLE -> {
                        c.playPlaylist(p.id, p.title, shuffle = id == T_SHUFFLE)
                        openPlayer()
                    }
                }
            }

            K_LOCAL_PLAYLIST -> {
                val p = it.data as Playlist
                when (id) {
                    T_OPEN -> {
                        openLocalPlaylist(p)
                    }

                    T_PLAY, T_SHUFFLE -> {
                        val browseId = p.playlist.browseId
                        if (browseId != null && !p.playlist.isLocal) {
                            c.playPlaylist(browseId, p.title, shuffle = id == T_SHUFFLE)
                            openPlayer()
                        } else {
                            scope.launch {
                                val songs =
                                    withContext(Dispatchers.IO) {
                                        get<DatabaseDao>().playlistSongs(p.id).first().map { s -> s.toSongItem() }
                                    }
                                if (songs.isNotEmpty()) {
                                    c.playQueue(if (id == T_SHUFFLE) songs.shuffled() else songs, 0, p.title, finite = true)
                                    openPlayer()
                                    refresh()
                                }
                            }
                        }
                    }
                }
            }

            K_ARTIST -> {
                val a = it.data as ArtistItem
                when (id) {
                    T_OPEN -> {
                        openArtist(a)
                    }

                    T_RADIO -> {
                        scope.launch {
                            val songs =
                                runCatching {
                                    withContext(Dispatchers.IO) { GlobalYouTubeRepository.instance.startArtistRadio(a.channelId ?: a.id) }
                                }.getOrDefault(emptyList())
                            if (songs.isNotEmpty()) {
                                c.playQueue(songs, 0, a.title)
                                openPlayer()
                                refresh()
                            }
                        }
                    }
                }
            }
        }
    }

    // ---------------- keys ----------------

    private fun isDigit(code: Int) = code in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9

    override fun onKeyDown(
        code: Int,
        e: KeyEvent,
    ): Boolean {
        if (e.repeatCount == 0) {
            downCode = code
            okMain = false
        }
        if (!ready) return commonDown(code, e)
        val handled =
            when {
                view.sheet != null -> sheetKeyDown(code, e)
                view.screen == KeyView.PLAYER -> playerKeyDown(code, e)
                else -> listKeyDown(code, e)
            }
        if (handled) refresh()
        return handled || super.onKeyDown(code, e)
    }

    private fun commonDown(
        code: Int,
        e: KeyEvent,
    ): Boolean {
        when (code) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_SOFT_RIGHT, KeyEvent.KEYCODE_DEL,
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SOFT_LEFT, KeyEvent.KEYCODE_CALL,
            -> {
                if (e.repeatCount == 0) e.startTracking()
                return true
            }

            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (e.repeatCount == 0) {
                    okMain = true
                    e.startTracking()
                }
                return true
            }
        }
        return isDigit(code) || code == KeyEvent.KEYCODE_STAR || code == KeyEvent.KEYCODE_POUND
    }

    private fun listKeyDown(
        code: Int,
        e: KeyEvent,
    ): Boolean {
        val lv = top()
        val n = lv.items.size
        val first = e.repeatCount == 0
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (n > 0) lv.sel = if (first) (lv.sel + n - 1) % n else maxOf(0, lv.sel - 1)
                return true
            }

            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (n > 0) lv.sel = if (first) (lv.sel + 1) % n else minOf(n - 1, lv.sel + 1)
                return true
            }

            KeyEvent.KEYCODE_STAR -> {
                if (n > 0) lv.sel = maxOf(0, lv.sel - view.pageRows())
                return true
            }

            KeyEvent.KEYCODE_POUND -> {
                if (n > 0) lv.sel = minOf(n - 1, lv.sel + view.pageRows())
                return true
            }

            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (first && stack.size > 1) back()
                return true
            }

            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val kind = lv.items.getOrNull(lv.sel)?.kind
                if (first && kind != null && kind != K_SONG && kind != K_QUEUE) openItem()
                return true
            }
        }
        if (isDigit(code)) {
            if (!first) return true
            val dgt = code - KeyEvent.KEYCODE_0
            when {
                dgt == 0 -> {
                    openPlayer()
                }

                lv.kind == L_ROOT -> {
                    if (dgt - 1 < n) {
                        // open on release: an input field opened on press would get the digit through TT9
                        lv.sel = dgt - 1
                        digitOpen = code
                    }
                }

                dgt == 1 -> {
                    goRoot()
                }

                else -> {
                    t9Jump(lv, dgt)
                }
            }
            return true
        }
        return commonDown(code, e)
    }

    /** A digit jumps to the next row starting with one of its letters (2 = АБВГ/ABC…). */
    private fun t9Jump(
        lv: KeyView.Level,
        dgt: Int,
    ) {
        val n = lv.items.size
        val g = T9[dgt]
        for (k in 1..n) {
            val i = (lv.sel + k) % n
            val ch =
                lv.items[i]
                    .main
                    .firstOrNull { it.isLetterOrDigit() }
                    ?.lowercaseChar() ?: continue
            if (g.indexOf(ch) >= 0 || ch == '0' + dgt) {
                lv.sel = i
                return
            }
        }
    }

    private fun playerKeyDown(
        code: Int,
        e: KeyEvent,
    ): Boolean {
        val first = e.repeatCount == 0
        val c = pc
        when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (first) {
                    scrubbed = false
                    view.scrub = -1
                    return true
                }
                if (c?.currentSong?.value == null) return true
                val dur = c.duration.value
                if (view.scrub < 0) view.scrub = c.currentPositionMs()
                val step =
                    if (e.repeatCount > 20) {
                        15000
                    } else if (e.repeatCount > 8) {
                        6000
                    } else {
                        2000
                    }
                view.scrub += if (code == KeyEvent.KEYCODE_DPAD_RIGHT) step else -step
                view.scrub = maxOf(0, if (dur > 0) minOf(dur, view.scrub) else view.scrub)
                scrubbed = true
                return true
            }

            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                audio.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    if (code == KeyEvent.KEYCODE_DPAD_UP) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER,
                    0,
                )
                view.showSnack(
                    getString(
                        R.string.keypad_volume,
                        audio.getStreamVolume(AudioManager.STREAM_MUSIC),
                        audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
                    ),
                )
                return true
            }

            KeyEvent.KEYCODE_STAR -> {
                if (first && c != null) {
                    c.toggleShuffle()
                    view.showSnack(getString(if (c.shuffleModeEnabled.value) R.string.keypad_shuffle_off else R.string.keypad_shuffle_on))
                }
                return true
            }

            KeyEvent.KEYCODE_POUND -> {
                if (first && c != null) {
                    c.cycleRepeatMode()
                    val next = (c.repeatMode.value + 1) % 3
                    view.showSnack(
                        getString(
                            when (next) {
                                1 -> R.string.repeat_mode_one
                                2 -> R.string.repeat_mode_all
                                else -> R.string.repeat_mode_off
                            },
                        ),
                    )
                }
                return true
            }
        }
        if (isDigit(code)) {
            if (first && c?.currentSong?.value != null) {
                val dur = c.duration.value
                val dgt = code - KeyEvent.KEYCODE_0
                if (dgt == 0) {
                    c.seekTo(0)
                } else if (dur > 0) {
                    c.seekTo(dur * dgt / 10)
                }
            }
            return true
        }
        return commonDown(code, e)
    }

    private fun sheetKeyDown(
        code: Int,
        e: KeyEvent,
    ): Boolean {
        val s = view.sheet
        val n = s.size()
        val first = e.repeatCount == 0
        when (code) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (n > 0) s.sel = (s.sel + (if (code == KeyEvent.KEYCODE_DPAD_UP) n - 1 else 1)) % n
                return true
            }

            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (first && n > 0) select(s)
                return true
            }

            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                return true
            }
        }
        if (isDigit(code) && first && code != KeyEvent.KEYCODE_0 && code - KeyEvent.KEYCODE_1 < n) {
            s.sel = code - KeyEvent.KEYCODE_1
            select(s)
            return true
        }
        commonDown(code, e)
        return true
    }

    override fun onKeyLongPress(
        code: Int,
        e: KeyEvent,
    ): Boolean {
        if (ready && view.sheet == null && okMain && (code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER)) {
            okMain = false
            if (view.screen == KeyView.PLAYER) {
                pc?.currentSong?.value?.let(::openSongMenu)
            } else {
                top().items.getOrNull(top().sel)?.let(::openRowMenu)
            }
            refresh()
        }
        return true
    }

    override fun onKeyUp(
        code: Int,
        e: KeyEvent,
    ): Boolean {
        val mine = code == downCode
        if (mine) downCode = -1
        val longPress = e.isCanceled || (e.flags and KeyEvent.FLAG_CANCELED_LONG_PRESS) != 0
        val act = mine && !longPress && ready
        when (code) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_SOFT_RIGHT, KeyEvent.KEYCODE_DEL -> {
                if (act) {
                    if (view.sheet != null) view.sheet = null else back()
                } else if (mine && !ready) {
                    finish()
                }
            }

            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SOFT_LEFT -> {
                if (act) {
                    if (view.sheet != null) view.sheet = null else openMenu()
                }
            }

            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (act && okMain && view.sheet == null) ok()
                okMain = false
            }

            KeyEvent.KEYCODE_CALL -> {
                if (act && view.sheet == null) {
                    if (view.screen == KeyView.PLAYER) openQueue() else openPlayer()
                }
            }

            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (view.screen == KeyView.PLAYER && view.sheet == null && mine && ready) {
                    val c = pc
                    if (c != null) {
                        if (scrubbed && view.scrub >= 0) {
                            c.seekTo(view.scrub)
                        } else if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                            c.skipToNext()
                        } else {
                            c.skipToPrevious()
                        }
                    }
                    view.scrub = -1
                    scrubbed = false
                } else {
                    return super.onKeyUp(code, e)
                }
            }

            in KeyEvent.KEYCODE_1..KeyEvent.KEYCODE_9 -> {
                if (digitOpen != code) return super.onKeyUp(code, e)
                digitOpen = -1
                if (act && view.sheet == null && view.screen == KeyView.LIST) openItem()
            }

            else -> {
                return super.onKeyUp(code, e)
            }
        }
        refresh()
        return true
    }

    private fun ok() {
        if (view.screen == KeyView.PLAYER) {
            if (pc?.currentSong?.value != null) pc?.togglePlayPause()
        } else {
            openItem()
        }
    }

    // ---------------- search input (TT9) ----------------

    private fun openInput() {
        inputDown = -1
        view.sheet = null
        view.inputTitle = getString(R.string.search)
        val t = view.t
        val ed = EditText(this)
        ed.setSingleLine(true)
        ed.imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
        ed.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        ed.setTextSize(TypedValue.COMPLEX_UNIT_PX, 16 * view.sp)
        ed.setTextColor(t.onSurface)
        ed.highlightColor = ThemeColors.withAlpha(t.primary, 0x60)
        val bg = GradientDrawable()
        bg.setColor(t.surfaceContainerHighest)
        bg.cornerRadius = 10 * view.d
        bg.setStroke(maxOf(1, Math.round(2 * view.d)), t.primary)
        ed.background = bg
        val pad = Math.round(8 * view.d)
        ed.setPadding(pad, pad / 2, pad, pad / 2)
        ed.setOnEditorActionListener { _, action, _ ->
            if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_ACTION_DONE) {
                confirmInput()
                true
            } else {
                false
            }
        }
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP)
        lp.topMargin = Math.round(view.inputCardTop() + view.inputTitleH())
        lp.leftMargin = Math.round(20 * view.d)
        lp.rightMargin = lp.leftMargin
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
        root.addView(ed, lp)
        edit = ed
        ed.requestFocus()
        (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(ed, 0)
        refresh()
    }

    private fun closeInput() {
        val ed = edit ?: return
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(ed.windowToken, 0)
        // TT9 otherwise keeps treating the field as active and intercepts OK/D-pad
        ed.inputType = InputType.TYPE_NULL
        imm.restartInput(ed)
        ed.clearFocus()
        window
            .setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN or WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING,
            )
        root.removeView(ed)
        root.requestFocus()
        imm.restartInput(root)
        imm.hideSoftInputFromWindow(root.windowToken, 0)
        edit = null
        view.inputTitle = null
        refresh()
    }

    private fun confirmInput() {
        val ed = edit ?: return
        val q = ed.text.toString().trim()
        if (q.isEmpty()) return
        closeInput()
        runSearch(q)
    }

    private fun backspace(ed: EditText) {
        val t = ed.text
        var s = ed.selectionStart
        var e = ed.selectionEnd
        if (s < 0) {
            s = t.length
            e = s
        }
        if (s != e) {
            t.delete(minOf(s, e), maxOf(s, e))
        } else if (s > 0) {
            t.delete(s - 1, s)
        }
    }

    /** While typing, TT9 gets keys first; what it skips arrives here. */
    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val ed = edit ?: return super.dispatchKeyEvent(e)
        val code = e.keyCode
        val down = e.action == KeyEvent.ACTION_DOWN
        when (code) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SOFT_LEFT -> {
                if (down && e.repeatCount == 0) {
                    inputDown = code
                } else if (!down && inputDown == code) {
                    confirmInput()
                }
                return true
            }

            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_SOFT_RIGHT -> {
                if (down) {
                    if (e.repeatCount == 0) {
                        inputDown = code
                        inputCancel = ed.length() == 0
                    }
                    if (!inputCancel) backspace(ed)
                    refresh()
                } else if (inputDown == code && inputCancel) {
                    closeInput()
                    // the search level without a query is useless: leave it
                    if (top().kind == L_SEARCH && searchHistory().isEmpty()) back()
                    refresh()
                }
                return true
            }

            KeyEvent.KEYCODE_CALL, KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                return true
            }
        }
        val r = super.dispatchKeyEvent(e)
        refresh()
        return r
    }
}

package se.tony.zidootv

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/** The app's shell: the screen stack, background work and messages. The screens themselves are in Screens.kt. */
class MainActivity : Activity() {
    lateinit var ui: Ui
    lateinit var lib: Library
    lateinit var images: Images
    lateinit var online: OnlineRatings
    lateinit var discover: Discover
    val music = Music()
    lateinit var artists: Artists
    val player = MusicPlayer { (top as? MusicListener)?.musicChanged() }
    private lateinit var content: FrameLayout
    private lateinit var toastView: TextView

    val main = Handler(Looper.getMainLooper())
    /** Reads from the player. The web has threads of its own, so a slow internet connection never holds up the library. */
    private val workers = Executors.newFixedThreadPool(3)
    private val web = Executors.newFixedThreadPool(3)
    /** Playback and marks: one at a time, and never queued behind reads. */
    private val actions = Executors.newSingleThreadExecutor()
    /** The check of watched status, and comparing the new titles with the library. */
    private val checker = Executors.newSingleThreadExecutor()
    private var checking = false
    private var recheck = false
    /** The start page's new and upcoming titles. Worked out in the background: it searches the IMDb file (30 MB). */
    var picks = Picks()
        private set
    /** The question about reading music files is asked once per start. */
    private var askedForFiles = false
    private val stack = ArrayList<Screen>()
    private var loading = false
    /** The line below the spinner on the loading page. Only exists until the library has been read. */
    private var status: TextView? = null
    private val hideToast = Runnable { toastView.animate().alpha(0f).setDuration(250).start() }

    val top get() = stack.lastOrNull()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        ui = Ui(this)
        lib = Library(getSharedPreferences("biograf", Context.MODE_PRIVATE))
        images = Images(cacheDir)
        images.onNotReady = { libraryLost() }
        online = OnlineRatings(filesDir, getSharedPreferences("betyg", Context.MODE_PRIVATE))
        lib.online = online
        discover = Discover(getSharedPreferences("discover", Context.MODE_PRIVATE))
        artists = Artists(getSharedPreferences("artists", Context.MODE_PRIVATE))
        // The IMDb file is ~9 MB to fetch and 30 MB to unpack: a thread of its own, and only after the start page's pictures have loaded.
        Thread {
            try { Thread.sleep(30_000) } catch (e: InterruptedException) { return@Thread }
            // The new titles are filtered by IMDb votes: redraw the start page once the file has arrived.
            if (!isDestroyed && online.refreshImdb()) main.post { updatePicks() }
        }.start()
        workers.execute {
            images.trim()
            // Saved data that is no longer used.
            lib.tidy()
            deleteSharedPreferences("hot")
            online.tidy()
            artists.tidy()
            deleteSharedPreferences("taste")
        }
        // The albums are fetched in advance, so the start page can show how many there are.
        main.postDelayed({
            if (!isDestroyed) bg({ music.scan() }, { if (top is Home) redraw(window.currentFocus?.tag as? String) }, {})
        }, 8000)

        val root = FrameLayout(this)
        root.setBackgroundColor(Ui.BG)
        content = FrameLayout(this)
        root.addView(content, ui.fill())
        toastView = ui.label("", 1.1f).apply {
            alpha = 0f
            setPadding(ui.px(2f), ui.px(1f), ui.px(2f), ui.px(1f))
            background = GradientDrawable().apply { cornerRadius = ui.rem * 3; setColor(0xF518202C.toInt()) }
        }
        root.addView(toastView, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = ui.px(3f)
        })
        setContentView(root)
        start()
        load()
    }

    /** Read from the player in the background. */
    fun <T> bg(work: () -> T, ok: (T) -> Unit, failed: (Exception) -> Unit = { toast(it.message ?: "Something went wrong") }) = run(workers, work, ok, failed)
    /** Fetch from the internet in the background. */
    fun <T> net(work: () -> T, ok: (T) -> Unit) = run(web, work, ok, {})
    /** Something the user asked for: play or mark. */
    fun <T> act(work: () -> T, ok: (T) -> Unit, failed: (Exception) -> Unit) = run(actions, work, ok, failed)

    private fun <T> run(pool: java.util.concurrent.ExecutorService, work: () -> T, ok: (T) -> Unit, failed: (Exception) -> Unit) {
        if (pool.isShutdown) return
        pool.execute {
            val result = try {
                work()
            } catch (e: Exception) {
                main.post { if (!isDestroyed) failed(e) }
                return@execute
            }
            main.post { if (!isDestroyed) ok(result) }
        }
    }

    /** Blocks (background thread) until the library service answers a light query. */
    private fun waitForLibrary() {
        var attempt = 0
        while (!isDestroyed) {
            try {
                lib.ping()
                return
            } catch (e: Api.Failure) { /* not yet */ }
            Thread.sleep(RETRY_DELAYS_MS[attempt.coerceAtMost(RETRY_DELAYS_MS.lastIndex)])
            attempt++
        }
        throw Api.Failure("Closed")
    }

    /**
     * For work on a background thread: if the library is not ready we wait until it answers and
     * try once more. If it fails again the error is real and is passed on.
     */
    fun <T> patient(work: () -> T): T {
        try {
            return work()
        } catch (e: Api.NotReady) {
            // The player gives the same error code when something really is missing. If the service answers, the error is real.
            if (lib.alive()) throw e
        }
        main.post { libraryLost() }
        waitForLibrary()
        return work()
    }

    @Volatile private var watching = false

    /**
     * Something suggests the library service has stopped answering. Check first: if it does answer, only
     * a single picture or detail was missing, and nothing happens. Otherwise watch it and reload the screen when it is back.
     */
    fun libraryLost() {
        if (watching || isDestroyed) return
        watching = true
        Thread {
            if (lib.alive()) {
                main.post { watching = false }
                return@Thread
            }
            main.post { toast("Waiting for the player …") }
            try {
                waitForLibrary()
            } catch (e: Exception) {
                return@Thread
            }
            main.post {
                watching = false
                if (isDestroyed) return@post
                images.retryFailed()
                toast("The player is back")
                if (stack.isNotEmpty()) showAgain()
            }
        }.start()
    }

    fun toast(text: String) {
        toastView.text = text
        toastView.animate().alpha(1f).setDuration(200).start()
        main.removeCallbacks(hideToast)
        main.postDelayed(hideToast, 2800)
    }

    fun setScreen(view: View) {
        content.removeAllViews()
        content.addView(view, ui.fill())
    }

    /** Puts the focus where the user last was, otherwise on [fallback]. */
    fun restoreFocus(screen: Screen, fallback: View?) {
        val saved = screen.focusKey?.let { content.findViewWithTag<View>(it) }?.takeIf { it.isFocusable }
        (saved ?: fallback)?.requestFocus()
    }

    private fun remember() {
        val key = content.findFocus()?.tag as? String
        val screen = top
        if (key != null && screen != null) screen.focusKey = key
    }

    fun go(screen: Screen) {
        remember()
        top?.leave()
        stack.add(screen)
        screen.render()
    }

    fun show() {
        top?.let {
            it.leave()
            it.render()
        }
    }

    /** Redraws with the focus where it is right now. */
    private fun showAgain() {
        remember()
        show()
    }

    /** Redraws the same screen, for example after a setting has changed. */
    fun redraw(key: String?) {
        top?.let {
            it.focusKey = key
            it.leave()
            it.render()
        }
    }

    override fun onBackPressed() {
        if (stack.size > 1) {
            stack.removeAt(stack.size - 1).leave()
            show()
        } else {
            super.onBackPressed()
        }
    }

    private fun canReadFiles() = checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** The music is read as files from the shares. Android asks for permission once. */
    fun askForFiles() {
        if (askedForFiles || canReadFiles()) return
        askedForFiles = true
        requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), FILES)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        if (requestCode == FILES && results.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) redraw(window.currentFocus?.tag as? String)
    }

    /** The remote's media keys control the music wherever you are in the app. */
    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent): Boolean {
        if (player.active) when (keyCode) {
            android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, android.view.KeyEvent.KEYCODE_MEDIA_PLAY, android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> { player.toggle(); return true }
            android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> { player.next(); return true }
            android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { player.previous(); return true }
            android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { player.seek(player.position + 10_000); return true }
            android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> { player.seek(player.position - 10_000); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    /** The music app may put itself on top when it starts playing. Then Biograf is brought back. */
    private var reclaimUntil = 0L

    fun startedMusic() {
        reclaimUntil = android.os.SystemClock.uptimeMillis() + 6000
    }

    override fun onPause() {
        super.onPause()
        player.stop()
        if (android.os.SystemClock.uptimeMillis() < reclaimUntil) {
            reclaimUntil = 0
            main.postDelayed({
                if (!isDestroyed) startActivity(android.content.Intent(this, MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            }, 1200)
        }
        // The clock and slideshow must not run while the app isn't visible. They start again when the screen is redrawn.
        top?.leave()
    }

    override fun onResume() {
        super.onResume()
        player.start()
        // Back from Zidoo's player: read the watched status again.
        if (stack.isNotEmpty()) {
            // Screens without the library (music) start again at once, the others once the library has been read.
            if (top?.usesLibrary == false) showAgain()
            refresh(false)
            refreshDiscover()
        }
    }

    /** The loading page at start. It stays until the library has been read. */
    private fun start() {
        val sub = ui.label("", 1.05f, Ui.MUTED).apply { setPadding(0, ui.px(1.6f), 0, 0) }
        status = sub
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(ui.label("BIOGRAF", 1f, bold = true).apply { letterSpacing = .5f })
            addView(ui.label("Loading library", 2f, light = true).apply { setPadding(0, ui.px(1.6f), 0, ui.px(2f)) })
            addView(ui.spinner(), LinearLayout.LayoutParams(ui.px(3f), ui.px(3f)))
            addView(sub)
        }
        setScreen(box)
    }

    /**
     * Reads the library at start. Shortly after the player has booted it often answers with an error
     * (for example "URL error") before the library is ready, so we try again until it works.
     * After a failed attempt we wait with a light query and only read the whole library once that gets through.
     */
    private fun load(attempt: Int = 0) {
        loading = true
        bg({
            if (attempt > 0) lib.ping()
            val s = lib.read(true)
            s to findPicks(s.rows)
        }, { (s, p) ->
            loading = false
            images.forget(lib.publish(s))
            picks = p
            status = null
            stack.clear()
            stack.add(Home(this))
            show()
            refreshDiscover()
            check()
        }, { e ->
            status?.text = "Waiting for the player … " + (e.message ?: "")
            val delay = RETRY_DELAYS_MS[attempt.coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
            main.postDelayed({ if (!isDestroyed) load(attempt + 1) }, delay)
        })
    }

    /**
     * New and upcoming titles are fetched in the background at most once a day. The start page never waits for them.
     * If it fails, a new attempt is made after a few minutes.
     */
    fun refreshDiscover() {
        main.removeCallbacks(retryDiscover)
        if (!discover.stale || discover.busy) return
        Thread {
            discover.refresh { main.post { if (!isDestroyed) updatePicks(true) } }
            if (discover.problem.isNotEmpty()) main.post { if (!isDestroyed) main.postDelayed(retryDiscover, 5 * 60_000L) }
        }.start()
    }

    private val retryDiscover = Runnable { if (!isDestroyed) refreshDiscover() }

    private fun findPicks(rows: List<Item>) = Picks.of(discover, rows + lib.members.values.flatten(), online)

    /** Works out the rows again when the lists, the library or the IMDb file have changed. */
    fun updatePicks(always: Boolean = false) {
        if (checker.isShutdown) return
        checker.execute {
            val p = try { findPicks(lib.items) } catch (e: Exception) { return@execute }
            main.post {
                if (isDestroyed || (!always && p.same(picks))) return@post
                picks = p
                // The posters arrive slowly: start at once, in the order they are shown.
                (p.hot + p.upcoming).filter { it.tall }.forEach { images.load(it.image) {} }
                (top as? Home)?.picksArrived()
            }
        }
    }

    /** Checks the watched status in the background and redraws if something was wrong. */
    private fun check() {
        if (checker.isShutdown) return
        if (checking) { recheck = true; return }
        checking = true
        checker.execute {
            val c = try { lib.check() } catch (e: Exception) { null }
            main.post {
                checking = false
                if (isDestroyed) return@post
                if (c != null && lib.publish(c) && top?.listsLibrary == true) showAgain()
                updatePicks()
                if (recheck) { recheck = false; check() }
            }
        }
    }

    /** Reads the library again. [loud]: the user chose Reload. Then pictures and descriptions are fetched again too. */
    fun refresh(loud: Boolean) {
        if (loading) return
        loading = true
        if (loud) toast("Reloading library …")
        bg({ patient { lib.read(loud) } }, { s ->
            loading = false
            val renamed = lib.publish(s)
            if (loud) {
                images.clearPlayer()
                toast(Ui.plural(lib.items.size, "title", "titles") + " loaded")
            } else images.forget(renamed)
            if (top?.usesLibrary == true) showAgain()
            check()
        }, {
            loading = false
            if (loud) toast("Could not load the library: ${it.message}")
            if (top?.usesLibrary == true) showAgain()
        })
    }

    fun failed(e: Exception, retry: () -> Unit) {
        val button = ui.button("Try again", "retry", primary = true) { retry() }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.BLACK)
            addView(ui.label(if (e is Api.Silent) "The player is not responding" else "This could not be opened", 2f, light = true))
            addView(ui.label(e.message ?: "", 1.15f, Ui.MUTED).apply { setPadding(0, ui.px(.8f), 0, ui.px(2f)) })
            addView(button)
        }
        setScreen(box)
        button.requestFocus()
    }

    fun play(work: () -> Unit) {
        toast("Starting playback …")
        act(work, {}, { toast("Could not start: ${it.message}") })
    }

    override fun onDestroy() {
        super.onDestroy()
        player.stop()
        reclaimUntil = 0
        listOf(workers, web, actions, checker).forEach { it.shutdown() }
    }

    private companion object {
        val RETRY_DELAYS_MS = longArrayOf(500, 1000, 2000, 3000)
        const val FILES = 7
    }
}

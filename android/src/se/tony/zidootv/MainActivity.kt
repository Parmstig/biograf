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

/** Appens skal: skärmstacken, bakgrundsarbete och meddelanden. Själva skärmarna ligger i Screens.kt. */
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
    /** Läsning från spelaren. Nätet har egna trådar, så att ett långsamt internet aldrig stoppar biblioteket. */
    private val workers = Executors.newFixedThreadPool(3)
    private val web = Executors.newFixedThreadPool(3)
    /** Uppspelning och markeringar: en i taget, och aldrig i kö bakom läsningar. */
    private val actions = Executors.newSingleThreadExecutor()
    /** Kontrollen av sett-status och topplistans jämförelse med biblioteket. */
    private val checker = Executors.newSingleThreadExecutor()
    private var checking = false
    private var recheck = false
    /** Startsidans nya och kommande titlar. Räknas ut i bakgrunden: den letar i IMDb-filen (30 MB). */
    var picks = Picks()
        private set
    /** Frågan om att läsa musikfiler ställs en gång per start. */
    private var askedForFiles = false
    private val stack = ArrayList<Screen>()
    private var loading = false
    /** Raden under spinnern på laddningssidan. Finns bara tills biblioteket är inläst. */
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
        // IMDb-filen är ~9 MB att hämta och 30 MB att packa upp: en egen tråd, och först när startsidans bilder har laddats.
        Thread {
            try { Thread.sleep(30_000) } catch (e: InterruptedException) { return@Thread }
            // Topplistan sorteras med IMDb-röster: rita om startsidan när filen kommit.
            if (!isDestroyed && online.refreshImdb()) main.post { updatePicks() }
        }.start()
        workers.execute {
            images.trim()
            // Sparad data som inte längre används.
            lib.tidy()
            deleteSharedPreferences("hot")
            online.tidy()
            artists.tidy()
            deleteSharedPreferences("taste")
        }
        // Albumen hämtas i förväg, så att startsidan kan visa antalet.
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

    /** Läs från spelaren i bakgrunden. */
    fun <T> bg(work: () -> T, ok: (T) -> Unit, failed: (Exception) -> Unit = { toast(it.message ?: "Something went wrong") }) = run(workers, work, ok, failed)
    /** Hämta från internet i bakgrunden. */
    fun <T> net(work: () -> T, ok: (T) -> Unit) = run(web, work, ok, {})
    /** Något användaren bett om: spela eller markera. */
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

    /** Blockerar (bakgrundstråd) tills bibliotekstjänsten svarar på en lätt fråga. */
    private fun waitForLibrary() {
        var attempt = 0
        while (!isDestroyed) {
            try {
                lib.ping()
                return
            } catch (e: Api.Failure) { /* inte än */ }
            Thread.sleep(RETRY_DELAYS_MS[attempt.coerceAtMost(RETRY_DELAYS_MS.lastIndex)])
            attempt++
        }
        throw Api.Failure("Closed")
    }

    /**
     * För arbete på bakgrundstråd: om biblioteket inte är redo väntar vi tills det svarar och
     * försöker en gång till. Misslyckas det igen är felet äkta och skickas vidare.
     */
    fun <T> patient(work: () -> T): T {
        try {
            return work()
        } catch (e: Api.NotReady) {
            // Spelaren ger samma felkod när något saknas på riktigt. Svarar tjänsten är felet äkta.
            if (lib.alive()) throw e
        }
        main.post { libraryLost() }
        waitForLibrary()
        return work()
    }

    @Volatile private var watching = false

    /**
     * Något tyder på att bibliotekstjänsten slutat svara. Kontrollera först: svarar den saknades bara
     * en enskild bild eller detalj, och då händer ingenting. Annars bevaka den och ladda om skärmen när den är tillbaka.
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

    /** Sätter fokus där användaren var senast, annars på [fallback]. */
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

    /** Ritar om med fokus där det är just nu. */
    private fun showAgain() {
        remember()
        show()
    }

    /** Ritar om samma skärm, till exempel efter att en inställning ändrats. */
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

    /** Musiken läses som filer från delningarna. Android frågar en gång om lov. */
    fun askForFiles() {
        if (askedForFiles || canReadFiles()) return
        askedForFiles = true
        requestPermissions(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE), FILES)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, results: IntArray) {
        if (requestCode == FILES && results.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED) redraw(window.currentFocus?.tag as? String)
    }

    /** Fjärrkontrollens mediaknappar styr musiken var man än är i appen. */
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

    /** Musikappen kan lägga sig överst när den börjar spela. Då tas Biograf tillbaka. */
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
        // Klocka och bildspel ska inte gå när appen inte syns. De startas igen när skärmen ritas om.
        top?.leave()
    }

    override fun onResume() {
        super.onResume()
        player.start()
        // Tillbaka från Zidoos spelare: läs om sedd-status.
        if (stack.isNotEmpty()) {
            // Skärmar utan bibliotek (musiken) startar direkt igen, de andra när biblioteket är läst.
            if (top?.usesLibrary == false) showAgain()
            refresh(false)
            refreshDiscover()
        }
    }

    /** Laddningssidan vid start. Den står kvar tills biblioteket är inläst. */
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
     * Läser biblioteket vid start. Strax efter att spelaren startat svarar den ofta med fel
     * (till exempel "URL error") innan biblioteket är redo, så vi försöker igen tills det lyckas.
     * Efter ett misslyckat försök väntar vi med en lätt fråga och läser hela biblioteket först när den går igenom.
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
     * Nya och kommande titlar hämtas i bakgrunden högst en gång per dygn. Startsidan väntar aldrig på dem.
     * Misslyckas det görs ett nytt försök efter några minuter.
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

    /** Räknar om raderna när listorna, biblioteket eller IMDb-filen ändrats. */
    fun updatePicks(always: Boolean = false) {
        if (checker.isShutdown) return
        checker.execute {
            val p = try { findPicks(lib.items) } catch (e: Exception) { return@execute }
            main.post {
                if (isDestroyed || (!always && p.same(picks))) return@post
                picks = p
                // Affischerna kommer långsamt: börja direkt, i den ordning de visas.
                (p.hot + p.upcoming).filter { it.tall }.forEach { images.load(it.image) {} }
                (top as? Home)?.picksArrived()
            }
        }
    }

    /** Kontrollerar sett-status i bakgrunden och ritar om om något var fel. */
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

    /** Läser om biblioteket. [loud]: användaren valde Reload. Då hämtas även bilder och beskrivningar på nytt. */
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

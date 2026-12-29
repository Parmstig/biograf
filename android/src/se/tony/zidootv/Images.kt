package se.tony.zidootv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Bildladdaren: minne -> disk -> spelaren.
 *
 * Spelaren skickar ofta bilderna i originalstorlek (1-1,5 MB, 4K), så de skalas ner en gång och
 * sparas på disk. Bilderna avkodas till grafikminnet (Config.HARDWARE). Då slipper ritandet
 * ladda upp dem till grafikkretsen mitt i en scrollning, vilket annars ger hack.
 * Kön är sist-in-först-ut: det man tittar på just nu går före det man bläddrade förbi.
 */
class Images(private val cacheRoot: File) {
    private val main = Handler(Looper.getMainLooper())
    /** Bilder på väg in, med alla som väntar på dem: väggen och bakgrunden kan vilja ha samma bild. */
    private val pending = HashMap<String, ArrayList<(Bitmap?) -> Unit>>()
    /** När en bild senast misslyckades. Utan spärren frågar väggen om den i varje ritning. */
    private val failed = HashMap<String, Long>()
    private val memory = object : LruCache<String, Bitmap>(128 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.width * value.height * 4
    }
    private class Lifo : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable) = offerFirst(e)
    }
    private fun lane(threads: Int) = ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS, Lifo()).apply { allowCoreThreadTimeOut(true) }
    private val pool = lane(4)
    /** En stor bakgrundsbild tar 2-4 s, en affisch 0,4. De har en egen kö, så att affischerna aldrig väntar på dem. */
    private val slow = lane(2)
    /** Wikipedias bilder: en i taget och i ordning, för servern bromsar den som hämtar flera samtidigt. */
    private val web = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue<Runnable>()).apply { allowCoreThreadTimeOut(true) }
    private val dir get() = File(cacheRoot, "img")

    /** Körs (på huvudtråden) när spelaren svarar med ett felmeddelande i stället för en bild. */
    var onNotReady: () -> Unit = {}

    fun peek(path: String): Bitmap? = memory.get(path)

    /** Bibliotekstjänsten är tillbaka: släpp spärren så att misslyckade bilder hämtas igen. Huvudtråden. */
    fun retryFailed() = failed.clear()

    /** [wanted] frågas när det blir bildens tur, så att bilder man redan bläddrat förbi hoppas över. */
    fun load(path: String, wanted: () -> Boolean = { true }, done: (Bitmap?) -> Unit) {
        memory.get(path)?.let { done(it); return }
        failed[path]?.let { if (SystemClock.elapsedRealtime() - it < RETRY_MS) { done(null); return } }
        pending[path]?.let { it.add(done); return }
        pending[path] = arrayListOf(done)
        (if (path.startsWith("https://")) web else if ("getBackdrop" in path) slow else pool).execute {
            if (!wanted()) {
                // Den som frågade först har bläddrat vidare, men andra kan vänta på samma bild.
                main.post { pending.remove(path)?.drop(1)?.forEach { load(path, done = it) } }
                return@execute
            }
            val bmp = try { fetch(path) } catch (e: Exception) { null }
            main.post {
                if (bmp != null) {
                    memory.put(path, bmp)
                    failed.remove(path)
                } else {
                    failed[path] = SystemClock.elapsedRealtime()
                }
                pending.remove(path)?.forEach { it(bmp) }
            }
        }
    }

    /** Bilder från nätet har en egen början på namnet, så att spelarens kan rensas för sig. */
    private fun fileOf(path: String) =
        File(dir, (if (path.startsWith("https://")) "w" else "p") + Integer.toHexString(path.hashCode()) + "-" + path.length + ".jpg")

    /** Glömmer spelarens bilder för titlar vars ID numera hör till något annat. */
    fun forget(ids: List<Int>) {
        if (ids.isEmpty()) return
        val paths = ids.flatMap { id -> POSTERS.map { Api.poster(id, it) } + BACKDROPS.map { Api.backdrop(id, it) } }
        paths.forEach { memory.remove(it); failed.remove(it) }
        pool.execute { paths.forEach { fileOf(it).delete() } }
    }

    /** Reload: hämta alla bilder från spelaren på nytt, så att bytta affischer syns. */
    fun clearPlayer() {
        memory.snapshot().keys.filter { !it.startsWith("https://") }.forEach { memory.remove(it) }
        failed.clear()
        dir.listFiles()?.filter { !it.name.startsWith("w") }?.forEach { it.delete() }
    }

    /** Annat bildarbete som inte får ske på huvudtråden. */
    fun <T> work(job: () -> T, done: (T) -> Unit) = pool.execute {
        val r = job()
        main.post { done(r) }
    }

    private fun fetch(path: String, attempt: Int = 0): Bitmap? {
        val file = fileOf(path)
        if (file.length() > 0) {
            decode(file.readBytes())?.let { return it }
            file.delete()
        }
        // Bilder från nätet (topplistans affischer) har hel adress, spelarens bilder bara en sökväg.
        val web = path.startsWith("https://")
        val conn = URL(if (web) path else Api.BASE + path).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 30000
            if (web) conn.setRequestProperty("User-Agent", Discover.USER_AGENT)
            if (web && conn.responseCode == 429 && attempt < 8) {
                // Servern ber oss vänta en stund. Raden fylls på allt eftersom.
                Thread.sleep(((conn.getHeaderField("Retry-After")?.toLongOrNull() ?: 1L).coerceIn(1, 10)) * 1000 + 300)
                return fetch(path, attempt + 1)
            }
            if (conn.responseCode != 200) return null
            val raw = Api.readAll(conn.inputStream)
            // När bibliotekstjänsten ligger nere svarar spelaren 200 med en kort JSON-text i stället för en bild.
            if (!web && raw.firstOrNull() == '{'.code.toByte()) {
                if (raw.size < 1000) main.post { onNotReady() }
                return null
            }
            val width = Regex("[?&]w=(\\d+)").find(path)?.groupValues?.get(1)?.toInt() ?: 0
            val out = shrink(raw, width)
            val bmp = decode(out) ?: return null
            if (out.size > 1000) {
                // Mycket små svar är spelarens "ingen bild" och ska inte sparas.
                dir.mkdirs()
                val tmp = File(dir, file.name + ".tmp")
                tmp.writeBytes(out)
                tmp.renameTo(file)
            }
            return bmp
        } finally {
            conn.disconnect()
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.HARDWARE }
        val hw = try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) } catch (e: Exception) { null }
        if (hw != null) return hw
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 })
    }

    private fun shrink(raw: ByteArray, width: Int): ByteArray {
        if (width <= 0) return raw
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outWidth <= width * 1.15) return raw
        val opts = BitmapFactory.Options().apply { inSampleSize = 1 }
        while (bounds.outWidth / (opts.inSampleSize * 2) >= width) opts.inSampleSize *= 2
        var bmp = BitmapFactory.decodeByteArray(raw, 0, raw.size, opts) ?: return raw
        if (bmp.width > width * 1.15) {
            val scaled = Bitmap.createScaledBitmap(bmp, width, Math.round(bmp.height * (width / bmp.width.toFloat())), true)
            if (scaled != bmp) bmp.recycle()
            bmp = scaled
        }
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 84, out)
        bmp.recycle()
        return out.toByteArray()
    }

    /** Håller bildcachen under ungefär 300 MB genom att ta bort de äldsta filerna. */
    fun trim() {
        val files = dir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total < 300L * 1024 * 1024) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total < 200L * 1024 * 1024) break
            total -= f.length()
            f.delete()
        }
    }

    private companion object {
        const val RETRY_MS = 60_000L
        /** Bredderna som appen ber om. */
        val POSTERS = listOf(300, 500)
        val BACKDROPS = listOf(480, 640, 1280, 1920)
    }
}

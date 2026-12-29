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
 * The image loader: memory -> disk -> the player.
 *
 * The player often sends pictures in their original size (1-1.5 MB, 4K), so they are scaled down once and
 * saved to disk. They are decoded to graphics memory (Config.HARDWARE). That way drawing doesn't have to
 * upload them to the GPU in the middle of a scroll, which would cause stutter.
 * The queue is last in, first out: what you are looking at now goes before what you scrolled past.
 */
class Images(private val cacheRoot: File) {
    private val main = Handler(Looper.getMainLooper())
    /** Pictures on their way in, with everyone waiting for them: the wall and the backdrop may want the same one. */
    private val pending = HashMap<String, ArrayList<(Bitmap?) -> Unit>>()
    /** When a picture last failed. Without this guard the wall would ask for it on every draw. */
    private val failed = HashMap<String, Long>()
    private val memory = object : LruCache<String, Bitmap>(128 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.width * value.height * 4
    }
    private class Lifo : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable) = offerFirst(e)
    }
    private fun lane(threads: Int) = ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS, Lifo()).apply { allowCoreThreadTimeOut(true) }
    private val pool = lane(4)
    /** A large backdrop takes 2-4 s, a poster 0.4. They have a queue of their own, so posters never wait for them. */
    private val slow = lane(2)
    /** Wikipedia's pictures: one at a time and in order, because the server throttles anyone fetching several at once. */
    private val web = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue<Runnable>()).apply { allowCoreThreadTimeOut(true) }
    private val dir get() = File(cacheRoot, "img")

    /** Called (on the main thread) when the player answers with an error message instead of a picture. */
    var onNotReady: () -> Unit = {}

    fun peek(path: String): Bitmap? = memory.get(path)

    /** The library service is back: lift the guard so failed pictures are fetched again. Main thread. */
    fun retryFailed() = failed.clear()

    /** [wanted] is asked when the picture's turn comes, so pictures already scrolled past are skipped. */
    fun load(path: String, wanted: () -> Boolean = { true }, done: (Bitmap?) -> Unit) {
        memory.get(path)?.let { done(it); return }
        failed[path]?.let { if (SystemClock.elapsedRealtime() - it < RETRY_MS) { done(null); return } }
        pending[path]?.let { it.add(done); return }
        pending[path] = arrayListOf(done)
        (if (path.startsWith("https://")) web else if ("getBackdrop" in path) slow else pool).execute {
            if (!wanted()) {
                // Whoever asked first has scrolled on, but others may be waiting for the same picture.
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

    /** Pictures from the web get a file name prefix of their own, so the player's can be cleared separately. */
    private fun fileOf(path: String) =
        File(dir, (if (path.startsWith("https://")) "w" else "p") + Integer.toHexString(path.hashCode()) + "-" + path.length + ".jpg")

    /** Forgets the player's pictures for titles whose ID now belongs to something else. */
    fun forget(ids: List<Int>) {
        if (ids.isEmpty()) return
        val paths = ids.flatMap { id -> POSTERS.map { Api.poster(id, it) } + BACKDROPS.map { Api.backdrop(id, it) } }
        paths.forEach { memory.remove(it); failed.remove(it) }
        pool.execute { paths.forEach { fileOf(it).delete() } }
    }

    /** Reload: fetch all pictures from the player again, so replaced posters show up. */
    fun clearPlayer() {
        memory.snapshot().keys.filter { !it.startsWith("https://") }.forEach { memory.remove(it) }
        failed.clear()
        dir.listFiles()?.filter { !it.name.startsWith("w") }?.forEach { it.delete() }
    }

    /** Other image work that must not run on the main thread. */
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
        // Pictures from the web (posters of titles you don't have) have a full address, the player's only a path.
        val web = path.startsWith("https://")
        val conn = URL(if (web) path else Api.BASE + path).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 5000
            conn.readTimeout = 30000
            if (web) conn.setRequestProperty("User-Agent", Discover.USER_AGENT)
            if (web && conn.responseCode == 429 && attempt < 8) {
                // The server asks us to wait a moment. The row fills up as we go.
                Thread.sleep(((conn.getHeaderField("Retry-After")?.toLongOrNull() ?: 1L).coerceIn(1, 10)) * 1000 + 300)
                return fetch(path, attempt + 1)
            }
            if (conn.responseCode != 200) return null
            val raw = Api.readAll(conn.inputStream)
            // When the library service is down, the player answers 200 with a short JSON text instead of a picture.
            if (!web && raw.firstOrNull() == '{'.code.toByte()) {
                if (raw.size < 1000) main.post { onNotReady() }
                return null
            }
            val width = Regex("[?&]w=(\\d+)").find(path)?.groupValues?.get(1)?.toInt() ?: 0
            val out = shrink(raw, width)
            val bmp = decode(out) ?: return null
            if (out.size > 1000) {
                // Very small answers are the player's "no picture" and must not be saved.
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

    /** Keeps the image cache below roughly 300 MB by deleting the oldest files. */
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
        /** The widths the app asks for. */
        val POSTERS = listOf(300, 500)
        val BACKDROPS = listOf(480, 640, 1280, 1920)
    }
}

package se.tony.zidootv

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.text.TextPaint
import android.text.TextUtils
import android.view.KeyEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * The poster wall: rounded posters with space between them. The whole grid is drawn by this single view, no matter how many
 * titles the library has. The chosen one grows a little and gets a bright frame. The screen shows its facts above ([onInfo]).
 */
class PosterWall(ctx: Context, ui: Ui, private val images: Images) : View(ctx) {
    var onOpen: (Item) -> Unit = {}
    var onSelect: (Item) -> Unit = {}
    /** Facts to show about the chosen title. Comes at once, and again when the description and ratings have been fetched. */
    var onInfo: (Item, Summary?) -> Unit = { _, _ -> }
    var summaryOf: (Item) -> Summary? = { null }
    /** Fetches the description. Second argument: is the title still chosen? The answer can come twice, the last time with ratings from the web. */
    var loadSummary: (Item, () -> Boolean, (Summary) -> Unit) -> Unit = { _, _, _ -> }

    private val cols = 7
    private val rem = ui.rem
    private val side = 4.5f * rem
    private val gapX = 1.8f * rem
    private val gapY = 2.2f * rem
    /** Space at the top, so the chosen poster has room to grow. */
    private val topPad = 1.6f * rem
    private val bottomPad = 2.6f * rem
    private val radius = .7f * rem
    private var tileW = 0f
    private var tileH = 0f
    private var rowH = 0f

    private var list: List<Item> = emptyList()
    private var sel = 0
    private var scroll = 0f
    private var scrollAnim: ValueAnimator? = null
    /** How far the chosen one has grown (0-1). The previous one shrinks just as much. */
    private var zoom = 1f
    private var leaving = -1
    private var zoomAnim: ValueAnimator? = null
    private var appear = 1f
    private var appearAnim: ValueAnimator? = null
    private val placeholders = HashMap<Int, String>()

    private val rect = RectF()
    private val empty = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.PANEL }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xD1000000.toInt() }
    private val gold = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.GOLD }
    private val ringW = max(2f, .22f * rem)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.INK; style = Paint.Style.STROKE; strokeWidth = ringW }
    private val smallText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.MUTED; textSize = .95f * rem }
    private val checkText = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.GOLD; textSize = 1f * rem; textAlign = Paint.Align.CENTER }

    /**
     * Rounded corners are drawn with the poster as a pattern (shader), which is much cheaper than clipping each cell.
     * The patterns are kept for the latest posters: roughly two screens.
     */
    private val brushes = object : LinkedHashMap<Bitmap, Paint>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Bitmap, Paint>?) = size > 56
    }

    private val dwell = Runnable { dwelled() }
    private val prefetch: Runnable = Runnable { prefetchRows() }
    private var tries = 0

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        // The frame shows where you are. Otherwise Android puts a grey tint over the whole wall.
        defaultFocusHighlightEnabled = false
    }

    val selectedItem get() = list.getOrNull(sel)

    fun setItems(items: List<Item>, selectId: Int?) {
        list = items
        placeholders.clear()
        sel = items.indexOfFirst { it.id == selectId }.coerceAtLeast(0)
        if (rowH > 0) scroll = targetScroll()
        selectedItem?.let { onInfo(it, summaryOf(it)) }
        invalidate()
    }

    /** The posters fade in like a wave from the top left corner. Only the first time the screen is opened. */
    fun playEntrance() {
        appear = 0f
        appearAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 480
            startDelay = 40
            interpolator = DecelerateInterpolator(1.2f)
            addUpdateListener { appear = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        tileW = (w - 2 * side - (cols - 1) * gapX) / cols
        tileH = tileW * 1.5f
        rowH = tileH + gapY
        brushes.clear()
        scroll = targetScroll()
    }

    private fun rowOf(i: Int) = i / cols
    private fun left(i: Int) = side + (i % cols) * (tileW + gapX)
    private fun top(i: Int) = topPad + rowOf(i) * rowH - Math.round(scroll)

    /** The chosen row is at the top, with the next row visible below. */
    private fun targetScroll(): Float {
        if (list.isEmpty()) return 0f
        val rows = rowOf(list.size - 1) + 1
        val most = max(0f, topPad + rows * rowH - gapY + bottomPad - height)
        return min(rowOf(sel) * rowH, most)
    }

    private fun select(i: Int, repeat: Boolean) {
        if (i == sel) return
        leaving = sel
        sel = i
        zoomAnim?.cancel()
        zoom = 0f
        zoomAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (repeat) 90 else 160
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { zoom = it.animatedValue as Float; invalidate() }
            start()
        }
        selectedItem?.let(onSelect)
        selected()
        val from = scroll
        val to = targetScroll()
        if (from != to) {
            scrollAnim?.cancel()
            scrollAnim = ValueAnimator.ofFloat(from, to).apply {
                duration = if (repeat) 130 else 240
                interpolator = DecelerateInterpolator(1.8f)
                addUpdateListener { scroll = it.animatedValue as Float; invalidate() }
                start()
            }
        }
        removeCallbacks(prefetch)
        tries = 0
        postDelayed(prefetch, PREFETCH_MS)
        invalidate()
    }

    private fun missing(row: Int) = (0 until cols).mapNotNull { list.getOrNull(row * cols + it) }
        .filter { row >= 0 && images.peek(Api.poster(it.id)) == null }

    /**
     * The rows just outside the screen are fetched in advance, but only once the visible posters are done:
     * what is requested last goes first in the queue, so otherwise they would jump ahead.
     */
    private fun prefetchRows() {
        val row = rowOf(sel)
        if (++tries < 20 && (missing(row) + missing(row + 1)).isNotEmpty()) {
            postDelayed(prefetch, PREFETCH_MS)
            return
        }
        for (r in intArrayOf(row - 1, row + 3, row + 2)) for (it in missing(r)) {
            images.load(Api.poster(it.id), { abs(r - rowOf(sel)) <= 4 }) { }
        }
    }

    private fun selected() {
        removeCallbacks(dwell)
        val it = selectedItem ?: return
        onInfo(it, summaryOf(it))
        if (hasFocus()) postDelayed(dwell, DWELL_MS)
    }

    private fun dwelled() {
        val it = selectedItem ?: return
        val wanted = { selectedItem === it }
        images.load(Api.poster(it.id, 500), wanted) { b -> if (b != null) invalidate() }
        loadSummary(it, wanted) { s -> if (selectedItem === it) onInfo(it, s) }
    }

    override fun onDraw(c: Canvas) {
        if (list.isEmpty() || rowH <= 0f) return
        val first = max(0, ((scroll - topPad) / rowH).toInt())
        val last = min(rowOf(list.size - 1), ((scroll - topPad + height) / rowH).toInt())
        val entering = appear < 1f
        val focused = hasFocus() && !entering
        val span = (last - first).coerceAtLeast(1) + cols * .5f
        for (i in first * cols until min(list.size, (last + 1) * cols)) {
            if (focused && (i == sel || (i == leaving && zoom < 1f))) continue
            val fade = if (entering) (appear * 1.7f - .7f * ((rowOf(i) - first) + (i % cols) * .5f) / span).coerceIn(0f, 1f) else 1f
            drawTile(c, i, 0f, fade)
        }
        if (!focused) return
        // Last, so they grow over their neighbours.
        if (zoom < 1f && leaving in list.indices) drawTile(c, leaving, 1 - zoom, 1f)
        drawTile(c, sel, zoom, 1f)
    }

    private fun bitmapFor(i: Int): Bitmap? {
        val id = list[i].id
        if (i == sel) images.peek(Api.poster(id, 500))?.let { return it }
        return images.peek(Api.poster(id)) ?: run {
            images.load(Api.poster(id), { abs(rowOf(i) - rowOf(sel)) <= 4 }) { b -> if (b != null) invalidate() }
            null
        }
    }

    private fun brush(bmp: Bitmap) = brushes.getOrPut(bmp) {
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                val s = max(tileW / bmp.width, tileH / bmp.height)
                setLocalMatrix(Matrix().apply {
                    setScale(s, s)
                    postTranslate((tileW - bmp.width * s) / 2, (tileH - bmp.height * s) / 2)
                })
            }
        }
    }

    /** [grown]: 0 = normal, 1 = chosen and fully grown. */
    private fun drawTile(c: Canvas, i: Int, grown: Float, fade: Float) {
        val it = list[i]
        val bmp = bitmapFor(i)
        if (fade <= 0f) return
        c.save()
        c.translate(left(i), top(i) + (1 - fade) * 1.4f * rem)
        if (grown > 0f) {
            val s = 1 + GROW * grown
            c.scale(s, s, tileW / 2, tileH / 2)
        }
        rect.set(0f, 0f, tileW, tileH)
        val alpha = (255 * fade).toInt()
        if (bmp != null) {
            val p = brush(bmp)
            p.alpha = alpha
            c.drawRoundRect(rect, radius, radius, p)
        } else {
            empty.alpha = alpha
            c.drawRoundRect(rect, radius, radius, empty)
            val name = placeholders.getOrPut(it.id) {
                TextUtils.ellipsize(it.name, smallText, tileW - 1.6f * rem, TextUtils.TruncateAt.END).toString()
            }
            if (fade == 1f) c.drawText(name, .8f * rem, tileH - 1f * rem, smallText)
        }
        if (fade == 1f) drawMarks(c, it)
        if (grown > 0f) {
            ring.alpha = (255 * grown).toInt()
            val out = ringW * 1.3f
            rect.set(-out, -out, tileW + out, tileH + out)
            c.drawRoundRect(rect, radius + out, radius + out, ring)
        }
        c.restore()
    }

    private fun drawMarks(c: Canvas, it: Item) {
        if (it.watched) {
            val cx = tileW - 1.5f * rem
            val cy = 1.5f * rem
            c.drawCircle(cx, cy, .85f * rem, shade)
            c.drawText("✓", cx, cy + .36f * rem, checkText)
        }
        if (it.progress > 0f) {
            val h = .36f * rem
            val x = .8f * rem
            val y = tileH - 1.1f * rem
            val w = tileW - 2 * x
            rect.set(x, y, x + w, y + h)
            c.drawRoundRect(rect, h / 2, h / 2, shade)
            rect.right = x + max(h, w * it.progress)
            c.drawRoundRect(rect, h / 2, h / 2, gold)
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val n = list.size
        if (n == 0) return false
        val repeat = event.repeatCount > 0
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> if (sel % cols > 0) select(sel - 1, repeat)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if ((sel + 1) % cols != 0 && sel + 1 < n) select(sel + 1, repeat)
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (sel + cols < n) select(sel + cols, repeat)
                else if (rowOf(sel) < rowOf(n - 1)) select(n - 1, repeat)
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (sel < cols) return false
                select(sel - cols, repeat)
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (!repeat) selectedItem?.let(onOpen)
            }
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    override fun onFocusChanged(gain: Boolean, direction: Int, previous: Rect?) {
        super.onFocusChanged(gain, direction, previous)
        if (gain) selectedItem?.let(onSelect)
        selected()
        invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(dwell)
        removeCallbacks(prefetch)
        scrollAnim?.cancel()
        zoomAnim?.cancel()
        appearAnim?.cancel()
        brushes.clear()
    }

    private companion object {
        const val GROW = .07f
        /** How long you have to stay on a title before anything is fetched. */
        const val DWELL_MS = 300L
        const val PREFETCH_MS = 250L
    }
}

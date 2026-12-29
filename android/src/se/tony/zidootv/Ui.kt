package se.tony.zidootv

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.text.style.StyleSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import kotlin.math.max

/** All sizes are in rem, where 1 rem = 1/96 of the screen width, so everything scales the same at any resolution. */
class Ui(val ctx: Context) {
    val rem: Float = ctx.resources.displayMetrics.let { max(it.widthPixels, it.heightPixels) } / 96f

    fun px(x: Float) = Math.round(x * rem)

    fun label(text: CharSequence, size: Float, color: Int = INK, light: Boolean = false, bold: Boolean = false, lines: Int = 0) =
        TextView(ctx).apply {
            this.text = text
            includeFontPadding = false
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, size * rem)
            typeface = when {
                light -> Typeface.create("sans-serif-light", Typeface.NORMAL)
                bold -> Typeface.DEFAULT_BOLD
                else -> Typeface.DEFAULT
            }
            if (lines > 0) {
                maxLines = lines
                ellipsize = TextUtils.TruncateAt.END
            }
        }

    /** "Watched: **Hidden**": the last part in bold. */
    fun strong(prefix: String, value: String) = SpannableString(prefix + value).apply {
        setSpan(StyleSpan(Typeface.BOLD), prefix.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }

    private fun focusable(v: TextView, key: String, normalBg: Int, normalText: Int, stroke: Boolean, radius: Float, onClick: () -> Unit) {
        val bg = GradientDrawable().apply { cornerRadius = radius * rem; setColor(normalBg) }
        if (stroke) bg.setStroke(px(.1f), 0x73F3EEE5)
        v.background = bg
        v.tag = key
        v.isFocusable = true
        v.defaultFocusHighlightEnabled = false
        v.isClickable = true
        v.setTextColor(normalText)
        v.setOnClickListener { onClick() }
        v.setOnFocusChangeListener { _, on ->
            bg.setColor(if (on) INK else normalBg)
            v.setTextColor(if (on) 0xFF0B0E14.toInt() else normalText)
            // No enlarging: the colour shows which button is chosen, and then nothing can be clipped.
        }
    }

    fun pill(text: CharSequence, key: String, active: Boolean = false, onClick: () -> Unit) =
        label(text, 1f).apply {
            setPadding(px(1.3f), px(.6f), px(1.3f), px(.6f))
            focusable(this, key, 0x14FFFFFF, if (active) INK else MUTED, active, 3f, onClick)
        }

    fun button(text: CharSequence, key: String, primary: Boolean = false, onClick: () -> Unit) =
        label(text, 1f, bold = true).apply {
            setPadding(px(1.5f), px(.65f), px(1.5f), px(.65f))
            focusable(this, key, if (primary) GOLD else 0x1FFFFFFF, if (primary) 0xFF17110A.toInt() else INK, false, 3f, onClick)
        }

    /** Large button on the start page: "Movies  283 unwatched". */
    fun category(title: String, sub: String, key: String, onClick: () -> Unit) = button(
        SpannableString("$title   $sub").apply {
            setSpan(RelativeSizeSpan(1.35f), 0, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(RelativeSizeSpan(.8f), title.length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }, key, onClick = onClick
    )

    /** BIOGRAF with a gold dot. */
    fun brand() = label(SpannableString("●  BIOGRAF").apply {
        setSpan(ForegroundColorSpan(GOLD), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        setSpan(RelativeSizeSpan(.6f), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }, 1f, bold = true).apply { letterSpacing = .45f }

    /** Rating badge: the source in gold, the value in white. "IMDb  8.3  805k". Gold border when the rating was fetched from the web. */
    fun rating(it: Ratings.Item) = chip(SpannableString("${it.source}  ${it.value}").apply {
        setSpan(ForegroundColorSpan(GOLD), 0, it.source.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }, if (it.online) GOLD else CHIP_EDGE)

    fun chip(text: CharSequence, edge: Int = CHIP_EDGE) = label(text, .9f, 0xFFDFE3E8.toInt(), bold = true).apply {
        letterSpacing = .06f
        setPadding(px(.7f), px(.32f), px(.7f), px(.32f))
        background = GradientDrawable().apply {
            cornerRadius = .3f * rem
            setStroke(px(.08f), edge)
        }
    }

    fun spinner() = ProgressBar(ctx).apply {
        isIndeterminate = true
        indeterminateTintList = ColorStateList.valueOf(GOLD)
    }

    fun at(left: Float, top: Float, width: Float = -1f, height: Float = -1f) = FrameLayout.LayoutParams(
        if (width < 0) ViewGroup.LayoutParams.WRAP_CONTENT else px(width),
        if (height < 0) ViewGroup.LayoutParams.WRAP_CONTENT else px(height)
    ).apply {
        leftMargin = px(left)
        topMargin = px(top)
    }

    fun atBottom(left: Float, bottom: Float, width: Float = -1f, height: Float = -1f) = at(left, 0f, width, height).apply {
        gravity = Gravity.BOTTOM or Gravity.START
        bottomMargin = px(bottom)
    }

    fun fill() = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    fun rounded(v: View, radius: Float) {
        val r = radius * rem
        v.clipToOutline = true
        v.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, r)
        }
    }

    companion object {
        const val BG = 0xFF07090D.toInt()
        const val PANEL = 0xFF111722.toInt()
        const val INK = 0xFFF3EEE5.toInt()
        const val MUTED = 0xFF9AA4B1.toInt()
        const val DIM = 0xFF828C99.toInt()
        const val GOLD = 0xFFE8B04B.toInt()
        const val BODY = 0xFFC9CFD7.toInt()
        const val CHIP_EDGE = 0x47FFFFFF

        fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

        fun nf(n: Int) = n.toString().reversed().chunked(3).joinToString(",").reversed()
        fun plural(n: Int, one: String, many: String) = nf(n) + " " + (if (n == 1) one else many)
    }
}

/**
 * The backdrop. Only drawn while it fades, after that it sits still and costs nothing.
 * Deliberately without a zoom animation: it moved the whole screen on every frame.
 */
class BackdropView(ctx: Context, private val images: Images) : View(ctx) {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val shadeA = Paint()
    private val shadeB = Paint()
    private val dst = RectF()
    private val crop = Rect()
    private var cur: Bitmap? = null
    private var old: Bitmap? = null
    private var mix = 1f
    private var fade: ValueAnimator? = null
    private var wantedPath: String? = null

    init {
        setBackgroundColor(Color.BLACK)
    }

    fun show(path: String) {
        if (path == wantedPath) return
        wantedPath = path
        images.load(path, { wantedPath == path }) { bmp ->
            if (wantedPath != path) return@load
            if (bmp == null) {
                // Keep the picture being shown, and let the next attempt through.
                wantedPath = null
            } else if (!isAttachedToWindow) {
                // The picture was already in memory: show it at once, without fading.
                cur = bmp
                mix = 1f
                invalidate()
            } else {
                old = cur
                cur = bmp
                mix = 0f
                fade?.cancel()
                fade = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 500
                    addUpdateListener { mix = it.animatedValue as Float; invalidate() }
                    start()
                }
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        dst.set(0f, 0f, w.toFloat(), h.toFloat())
        val black = Color.BLACK
        fun c(alpha: Float) = Color.argb((alpha * 255).toInt(), 0, 0, 0)
        val fw = w.toFloat()
        val fh = h.toFloat()
        shadeA.shader = LinearGradient(0f, 0f, fw, 0f, intArrayOf(c(.97f), c(.82f), c(.25f), c(.35f)), floatArrayOf(0f, .38f, .75f, 1f), Shader.TileMode.CLAMP)
        shadeB.shader = LinearGradient(0f, fh, 0f, fh * .25f, intArrayOf(black, c(.9f), c(0f)), floatArrayOf(0f, .6f, 1f), Shader.TileMode.CLAMP)
    }

    private fun draw(c: Canvas, bmp: Bitmap, alpha: Int) {
        // Crop to the shape of the screen instead of stretching the picture.
        val want = width / height.toFloat()
        val have = bmp.width / bmp.height.toFloat()
        if (have > want) {
            val w = (bmp.height * want).toInt()
            val x = (bmp.width - w) / 2
            crop.set(x, 0, x + w, bmp.height)
        } else {
            val h = (bmp.width / want).toInt()
            val y = (bmp.height - h) / 2
            crop.set(0, y, bmp.width, y + h)
        }
        paint.alpha = alpha
        c.drawBitmap(bmp, crop, dst, paint)
    }

    override fun onDraw(c: Canvas) {
        if (height == 0) return
        old?.let { if (mix < 1f) draw(c, it, (255 * (1 - mix)).toInt()) }
        cur?.let { draw(c, it, (255 * mix).toInt()) }
        c.drawRect(dst, shadeA)
        c.drawRect(dst, shadeB)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        fade?.cancel()
    }
}

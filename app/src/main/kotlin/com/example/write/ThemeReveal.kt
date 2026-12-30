package com.example.write

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.PixelCopy
import android.view.View
import android.view.Window
import android.view.animation.PathInterpolator
import androidx.compose.ui.geometry.Offset
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal const val THEME_REVEAL_DURATION_MS = 500L
private const val MAX_CAPTURE_PIXELS = 4_000_000.0

// 圆从按钮中心扩到最远的角，和网页的 clip-path 过渡一致。
internal fun themeRevealRadius(width: Int, height: Int, x: Float, y: Float): Float =
    hypot(maxOf(x, width - x), maxOf(y, height - y)) + 1f

internal class ThemeReveal(private val window: Window) {
    private val handler = Handler(Looper.getMainLooper())
    private var pending = false
    private var disposed = false
    private var animator: ValueAnimator? = null
    private var clearOverlay: (() -> Unit)? = null
    private var afterThemeCommit: Pair<Boolean, () -> Unit>? = null

    val isAnimating: Boolean get() = pending

    // A screenshot masks the old page; start revealing only when the new composition exists.
    fun themeCommitted(dark: Boolean) {
        val (target, start) = afterThemeCommit ?: return
        if (!disposed && dark == target) {
            afterThemeCommit = null
            start()
        }
    }

    fun run(
        originInWindow: Offset?, nextDark: Boolean, oldPageColor: Int,
        onFinished: () -> Unit, applyTheme: () -> Unit,
    ) {
        if (disposed || pending) return
        val host = window.findViewById<View>(android.R.id.content)
        val animationsEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            ValueAnimator.areAnimatorsEnabled()
        else Settings.Global.getFloat(window.context.contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        if (!animationsEnabled || host == null || !host.isAttachedToWindow || host.width <= 0 || host.height <= 0) {
            applyTheme()
            return
        }
        pending = true
        fun finish() {
            clearOverlay?.invoke()
            clearOverlay = null
            afterThemeCommit = null
            pending = false
            if (!disposed) onFinished()
        }
        fun install(drawable: Drawable) {
            host.overlay.add(drawable)
            clearOverlay = { host.overlay.remove(drawable) }
        }
        fun commitThen(start: () -> Unit) {
            afterThemeCommit = nextDark to start
            applyTheme()
        }
        fun fadeThrough() {
            if (disposed) return
            if (!host.isAttachedToWindow || host.width <= 0 || host.height <= 0) {
                applyTheme()
                finish()
                return
            }
            // No screenshot needed: the old content fades into its own page color;
            // switch it while fully covered, then show the new content.
            val veil = ColorDrawable(oldPageColor).apply {
                setBounds(0, 0, host.width, host.height)
                alpha = 0
            }
            install(veil)
            fun opacity(alpha: Float) {
                veil.setBounds(0, 0, host.width, host.height)
                veil.alpha = (255 * alpha).roundToInt().coerceIn(0, 255)
            }
            animate(125L, ::opacity) {
                commitThen { animate(250L, { opacity(1f - it) }, ::finish) }
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            fadeThrough()
            return
        }

        val width = host.width
        val height = host.height
        val location = IntArray(2)
        host.getLocationInWindow(location)
        val x = originInWindow?.x?.takeIf { it.isFinite() }
            ?.let { (it - location[0]).coerceIn(0f, width.toFloat()) } ?: width / 2f
        val y = originInWindow?.y?.takeIf { it.isFinite() }
            ?.let { (it - location[1]).coerceIn(0f, height.toFloat()) } ?: height / 2f
        val crop = Rect(location[0], location[1], location[0] + width, location[1] + height)
        val scale = sqrt((MAX_CAPTURE_PIXELS / (width.toDouble() * height)).coerceAtMost(1.0))
        val bitmap = try {
            Bitmap.createBitmap(
                (width * scale).toInt().coerceAtLeast(1),
                (height * scale).toInt().coerceAtLeast(1),
                Bitmap.Config.ARGB_8888,
            )
        } catch (_: OutOfMemoryError) {
            fadeThrough()
            return
        }
        try {
            PixelCopy.request(window, crop, bitmap, { result ->
                if (disposed || result != PixelCopy.SUCCESS || !host.isAttachedToWindow ||
                    host.width != width || host.height != height
                ) {
                    bitmap.recycle()
                    if (!disposed) fadeThrough()
                } else {
                    val mask = OldThemeMask(bitmap, width, height, x, y)
                    install(mask)
                    val radius = themeRevealRadius(width, height, x, y)
                    commitThen {
                        animate(THEME_REVEAL_DURATION_MS, {
                            if (host.width != width || host.height != height) animator?.cancel()
                            else mask.radius = radius * it
                        }, ::finish)
                    }
                }
            }, handler)
        } catch (_: IllegalArgumentException) {
            bitmap.recycle()
            fadeThrough()
        }
    }

    private fun animate(durationMs: Long, frame: (Float) -> Unit, end: () -> Unit) {
        val animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = durationMs
            interpolator = PathInterpolator(0.42f, 0f, 0.58f, 1f)
            addUpdateListener { frame(it.animatedValue as Float) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    animator = null
                    if (!disposed) end()
                }
            })
        }
        animator = animation
        animation.start()
    }

    fun dispose() {
        disposed = true
        afterThemeCommit = null
        animator?.cancel()
        clearOverlay?.invoke()
        clearOverlay = null
        pending = false
    }
}

private class OldThemeMask(bitmap: Bitmap, width: Int, height: Int, private val x: Float, private val y: Float) :
    Drawable() {
    private val cutout = Path()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        shader = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
            })
        }
    }

    var radius = 0f
        set(value) {
            field = value
            invalidateSelf()
        }

    init { setBounds(0, 0, width, height) }

    override fun draw(canvas: Canvas) {
        cutout.rewind()
        cutout.fillType = Path.FillType.EVEN_ODD
        cutout.addRect(0f, 0f, bounds.width().toFloat(), bounds.height().toFloat(), Path.Direction.CW)
        if (radius > 0f) cutout.addCircle(x, y, radius, Path.Direction.CW)
        canvas.save()
        // 圆大于屏幕时，偶奇填充会画到矩形外，明确把绘制限制在窗口内。
        canvas.clipRect(bounds)
        canvas.drawPath(cutout, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Deprecated("Drawable opacity is no longer used by Android")
    override fun getOpacity() = PixelFormat.TRANSLUCENT
}

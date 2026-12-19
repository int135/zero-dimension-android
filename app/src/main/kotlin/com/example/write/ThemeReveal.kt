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
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.Window
import android.view.animation.PathInterpolator
import androidx.compose.ui.geometry.Offset
import kotlin.math.hypot
import kotlin.math.sqrt

internal const val THEME_REVEAL_DURATION_MS = 400L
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

    val isAnimating: Boolean get() = animator != null

    fun run(originInWindow: Offset?, onFinished: () -> Unit, applyTheme: () -> Unit) {
        // 连点时等当前圆形过渡结束，不叠加截图，也不在中途闪回。
        if (disposed || pending || animator != null) return
        val host = window.findViewById<View>(android.R.id.content)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !ValueAnimator.areAnimatorsEnabled() ||
            originInWindow == null || !originInWindow.x.isFinite() || !originInWindow.y.isFinite() ||
            host == null || !host.isAttachedToWindow || host.width == 0 || host.height == 0
        ) {
            applyTheme()
            return
        }

        val width = host.width
        val height = host.height
        val location = IntArray(2)
        host.getLocationInWindow(location)
        val x = (originInWindow.x - location[0]).coerceIn(0f, width.toFloat())
        val y = (originInWindow.y - location[1]).coerceIn(0f, height.toFloat())
        val crop = Rect(location[0], location[1], location[0] + width, location[1] + height)
        val scale = sqrt((MAX_CAPTURE_PIXELS / (width.toDouble() * height)).coerceAtMost(1.0))
        val bitmap = try {
            Bitmap.createBitmap(
                (width * scale).toInt().coerceAtLeast(1),
                (height * scale).toInt().coerceAtLeast(1),
                Bitmap.Config.ARGB_8888,
            )
        } catch (_: OutOfMemoryError) {
            applyTheme()
            return
        }
        pending = true
        try {
            PixelCopy.request(window, crop, bitmap, { result ->
                pending = false
                if (disposed || result != PixelCopy.SUCCESS || !host.isAttachedToWindow ||
                    host.width != width || host.height != height
                ) {
                    bitmap.recycle()
                    if (!disposed) applyTheme()
                } else {
                    val mask = OldThemeMask(bitmap, width, height, x, y)
                    // 页面只重新着色一次；旧主题截图仅留在圆外，不创建第二份页面。
                    host.overlay.add(mask)
                    clearOverlay = { host.overlay.remove(mask) }
                    val radius = themeRevealRadius(width, height, x, y)
                    val reveal = ValueAnimator.ofFloat(0f, radius).apply {
                        duration = THEME_REVEAL_DURATION_MS
                        interpolator = PathInterpolator(0.42f, 0f, 0.58f, 1f)
                        addUpdateListener {
                            if (host.width != width || host.height != height) cancel()
                            else mask.radius = it.animatedValue as Float
                        }
                        addListener(object : AnimatorListenerAdapter() {
                            override fun onAnimationEnd(animation: Animator) {
                                clearOverlay?.invoke()
                                clearOverlay = null
                                animator = null
                                if (!disposed) onFinished()
                            }
                        })
                    }
                    animator = reveal
                    applyTheme()
                    reveal.start()
                }
            }, handler)
        } catch (_: IllegalArgumentException) {
            pending = false
            bitmap.recycle()
            applyTheme()
        }
    }

    fun dispose() {
        disposed = true
        animator?.cancel()
        clearOverlay?.invoke()
        clearOverlay = null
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

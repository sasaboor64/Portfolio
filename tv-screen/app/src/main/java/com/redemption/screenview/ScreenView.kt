package com.redemption.screenview

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import com.redemption.screenview.adb.TvScreen

/**
 * Shows the TV's latest screenshot, fitted to the view, with a box around the item the
 * remote's focus is on. Taps are converted to TV screen coordinates.
 */
@SuppressLint("ViewConstructor")
class ScreenView(
    context: Context,
    private val accent: Int,
    private val surface: Int,
    private val muted: Int,
    private val onTap: (x: Int, y: Int) -> Unit,
) : View(context) {

    private val density = resources.displayMetrics.density
    private var frame: Bitmap? = null
    private var focus: TvScreen.Box? = null
    private var tapAt: Pair<Float, Float>? = null
    var placeholder: String = "Connecting…"
        set(v) { field = v; invalidate() }

    private val bg = Paint().apply { color = surface }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val focusPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3 * density; color = accent
    }
    private val focusGlow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 9 * density; color = (accent and 0x00FFFFFF) or 0x55000000
    }
    private val tapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66FFFFFF }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = muted; textSize = 14 * density; textAlign = Paint.Align.CENTER
    }
    private val dst = RectF()
    private val src = Rect()

    fun showFrame(bitmap: Bitmap) {
        frame?.takeIf { it !== bitmap }?.recycle()
        frame = bitmap
        invalidate()
    }

    fun showFocus(box: TvScreen.Box?) { focus = box; invalidate() }

    fun clear(message: String) {
        frame?.recycle(); frame = null; focus = null; placeholder = message
    }

    /** Where the bitmap is drawn: fitted and centred, keeping its aspect ratio. */
    private fun layoutFrame(b: Bitmap) {
        val scale = minOf(width / b.width.toFloat(), height / b.height.toFloat())
        val w = b.width * scale; val h = b.height * scale
        dst.set((width - w) / 2, (height - h) / 2, (width + w) / 2, (height + h) / 2)
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        setMeasuredDimension(w, w * 9 / 16) // TV screens are 16:9
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawRoundRect(0f, 0f, width.toFloat(), height.toFloat(), 14 * density, 14 * density, bg)
        val b = frame
        if (b == null || b.isRecycled) {
            canvas.drawText(placeholder, width / 2f, height / 2f, textPaint)
            return
        }
        layoutFrame(b)
        src.set(0, 0, b.width, b.height)
        canvas.drawBitmap(b, src, dst, bitmapPaint)
        focus?.let { f ->
            val sx = dst.width() / b.width; val sy = dst.height() / b.height
            val r = RectF(dst.left + f.left * sx, dst.top + f.top * sy, dst.left + f.right * sx, dst.top + f.bottom * sy)
            canvas.drawRoundRect(r, 6 * density, 6 * density, focusGlow)
            canvas.drawRoundRect(r, 6 * density, 6 * density, focusPaint)
        }
        tapAt?.let { (x, y) -> canvas.drawCircle(x, y, 14 * density, tapPaint) }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        val b = frame ?: return true
        if (e.actionMasked != MotionEvent.ACTION_UP) return true
        layoutFrame(b)
        if (!dst.contains(e.x, e.y)) return true
        val x = ((e.x - dst.left) / dst.width() * b.width).toInt()
        val y = ((e.y - dst.top) / dst.height() * b.height).toInt()
        tapAt = e.x to e.y
        invalidate()
        postDelayed({ tapAt = null; invalidate() }, 350)
        performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
        onTap(x, y)
        return true
    }
}

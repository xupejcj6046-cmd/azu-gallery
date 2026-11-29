package org.fossify.gallery.azu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.scale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Azu 相簿：編輯器的「拉直」與「梯形校正」。
 * - 拉直：用滑桿轉 -45°～45°，自動裁掉轉出來的黑角，輸出不放大（保持原圖清晰度）。
 * - 梯形校正：拖四個角對準要拉正的範圍（例如斜拍的文件、招牌），輸出拉成長方形。
 */
class AzuGeometryView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    enum class Mode { STRAIGHTEN, PERSPECTIVE }

    companion object {
        private const val PREVIEW_MAX_SIDE = 2048
        private const val MAX_OUTPUT_PIXELS = 40_000_000.0
    }

    var mode = Mode.STRAIGHTEN
        set(value) {
            field = value
            invalidate()
        }

    /** 拉直角度（度） */
    var angle = 0f
        set(value) {
            field = value.coerceIn(-45f, 45f)
            invalidate()
        }

    private var full: Bitmap? = null
    private var preview: Bitmap? = null
    private var imgW = 0
    private var imgH = 0

    /** 梯形四個角（原圖座標）：左上、右上、右下、左下 */
    private val corners = FloatArray(8)

    private val density = resources.displayMetrics.density
    private val fit = Matrix()
    private val fitInverse = Matrix()
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.WHITE
    }
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(140, 0, 0, 0) }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private var dragging = -1

    var onChanged: (() -> Unit)? = null

    val hasImage get() = full != null

    val hasChanges: Boolean
        get() = when (mode) {
            Mode.STRAIGHTEN -> abs(angle) >= 0.05f
            Mode.PERSPECTIVE -> !cornersAreDefault()
        }

    fun setImage(bitmap: Bitmap) {
        full = bitmap
        imgW = bitmap.width
        imgH = bitmap.height
        val longSide = max(imgW, imgH)
        preview = if (longSide > PREVIEW_MAX_SIDE) {
            val f = PREVIEW_MAX_SIDE / longSide.toFloat()
            bitmap.scale(max(1, (imgW * f).roundToInt()), max(1, (imgH * f).roundToInt()))
        } else bitmap
        resetCorners()
        angle = 0f
        updateFit()
        invalidate()
    }

    /** 清掉圖（換成接力編輯的新圖之前用） */
    fun clear() {
        full = null
        preview = null
        imgW = 0
        imgH = 0
        angle = 0f
        invalidate()
    }

    fun reset() {
        if (mode == Mode.STRAIGHTEN) angle = 0f else resetCorners()
        onChanged?.invoke()
        invalidate()
    }

    private fun resetCorners() {
        val w = imgW.toFloat()
        val h = imgH.toFloat()
        val values = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h)
        System.arraycopy(values, 0, corners, 0, 8)
    }

    private fun cornersAreDefault(): Boolean {
        val w = imgW.toFloat()
        val h = imgH.toFloat()
        val d = floatArrayOf(0f, 0f, w, 0f, w, h, 0f, h)
        return d.indices.all { abs(d[it] - corners[it]) < 0.5f }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateFit()
    }

    private fun updateFit() {
        if (imgW == 0 || width == 0) return
        val pad = 28 * density
        val s = min((width - 2 * pad) / imgW, (height - 2 * pad) / imgH)
        fit.reset()
        fit.setScale(s, s)
        fit.postTranslate((width - imgW * s) / 2f, (height - imgH * s) / 2f)
        fit.invert(fitInverse)
    }

    /** 拉直時要放大多少倍，才能把轉出來的黑角擠出畫面 */
    private fun straightenZoom(): Float {
        val t = Math.toRadians(abs(angle).toDouble())
        val c = cos(t).toFloat()
        val s = sin(t).toFloat()
        return max(c + imgH / imgW.toFloat() * s, c + imgW / imgH.toFloat() * s)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = preview ?: return
        val pScale = imgW / bmp.width.toFloat()
        canvas.save()
        canvas.concat(fit)
        val frame = RectF(0f, 0f, imgW.toFloat(), imgH.toFloat())
        val strokeImg = 1.2f * density / scaleOf(fit)

        if (mode == Mode.STRAIGHTEN) {
            val z = straightenZoom()
            canvas.save()
            canvas.clipRect(frame)
            canvas.rotate(angle, imgW / 2f, imgH / 2f)
            canvas.scale(z, z, imgW / 2f, imgH / 2f)
            canvas.scale(pScale, pScale)
            canvas.drawBitmap(bmp, 0f, 0f, bitmapPaint)
            canvas.restore()
            // 格線方便對齊
            linePaint.strokeWidth = strokeImg
            linePaint.alpha = 150
            for (i in 1..2) {
                val x = imgW * i / 3f
                val y = imgH * i / 3f
                canvas.drawLine(x, 0f, x, imgH.toFloat(), linePaint)
                canvas.drawLine(0f, y, imgW.toFloat(), y, linePaint)
            }
            linePaint.alpha = 255
            canvas.drawRect(frame, linePaint)
        } else {
            canvas.save()
            canvas.scale(pScale, pScale)
            canvas.drawBitmap(bmp, 0f, 0f, bitmapPaint)
            canvas.restore()
            val quad = Path().apply {
                moveTo(corners[0], corners[1])
                lineTo(corners[2], corners[3])
                lineTo(corners[4], corners[5])
                lineTo(corners[6], corners[7])
                close()
            }
            val outside = Path().apply {
                addRect(frame, Path.Direction.CW)
                addPath(quad)
                fillType = Path.FillType.EVEN_ODD
            }
            canvas.drawPath(outside, dimPaint)
            linePaint.strokeWidth = strokeImg * 1.5f
            canvas.drawPath(quad, linePaint)
            val r = 11 * density / scaleOf(fit)
            for (i in 0 until 4) {
                handlePaint.style = Paint.Style.FILL
                handlePaint.color = Color.argb(110, 255, 255, 255)
                canvas.drawCircle(corners[i * 2], corners[i * 2 + 1], r, handlePaint)
                handlePaint.style = Paint.Style.STROKE
                handlePaint.strokeWidth = strokeImg * 1.5f
                handlePaint.color = Color.WHITE
                canvas.drawCircle(corners[i * 2], corners[i * 2 + 1], r, handlePaint)
            }
        }
        canvas.restore()
    }

    private fun scaleOf(m: Matrix): Float {
        val v = FloatArray(9)
        m.getValues(v)
        return v[Matrix.MSCALE_X]
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (full == null || mode != Mode.PERSPECTIVE) return true
        val pt = floatArrayOf(e.x, e.y)
        fitInverse.mapPoints(pt)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // 找手指附近的角（畫面上 40dp 內）
                val reach = 40 * density / scaleOf(fit)
                var best = -1
                var bestD = Float.MAX_VALUE
                for (i in 0 until 4) {
                    val d = hypot(corners[i * 2] - pt[0], corners[i * 2 + 1] - pt[1])
                    if (d < bestD) {
                        bestD = d; best = i
                    }
                }
                dragging = if (bestD <= reach) best else -1
            }

            MotionEvent.ACTION_MOVE -> if (dragging >= 0) {
                corners[dragging * 2] = pt[0].coerceIn(0f, imgW.toFloat())
                corners[dragging * 2 + 1] = pt[1].coerceIn(0f, imgH.toFloat())
                invalidate()
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (dragging >= 0) onChanged?.invoke()
                dragging = -1
            }
        }
        return true
    }

    /** 做出成品（可在背景執行緒呼叫） */
    fun render(): Bitmap? {
        val src = full ?: return null
        return if (mode == Mode.STRAIGHTEN) renderStraighten(src) else renderPerspective(src)
    }

    private fun renderStraighten(src: Bitmap): Bitmap {
        val z = straightenZoom()
        val outW = max(1, (imgW / z).roundToInt())
        val outH = max(1, (imgH / z).roundToInt())
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        if (!src.hasAlpha()) c.drawColor(Color.WHITE)   // 有透明背景的圖保留透明
        c.translate(outW / 2f, outH / 2f)
        c.rotate(angle)
        c.translate(-imgW / 2f, -imgH / 2f)
        c.drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }

    private fun renderPerspective(src: Bitmap): Bitmap {
        fun d(a: Int, b: Int) = hypot(corners[a * 2] - corners[b * 2], corners[a * 2 + 1] - corners[b * 2 + 1])
        var w = max(d(0, 1), d(3, 2))
        var h = max(d(0, 3), d(1, 2))
        if (w < 1f) w = 1f
        if (h < 1f) h = 1f
        val pixels = w.toDouble() * h
        if (pixels > MAX_OUTPUT_PIXELS) {
            val f = sqrt(MAX_OUTPUT_PIXELS / pixels).toFloat()
            w *= f; h *= f
        }
        val outW = max(1, w.roundToInt())
        val outH = max(1, h.roundToInt())
        val m = Matrix()
        m.setPolyToPoly(corners, 0, floatArrayOf(0f, 0f, outW.toFloat(), 0f, outW.toFloat(), outH.toFloat(), 0f, outH.toFloat()), 0, 4)
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        if (!src.hasAlpha()) c.drawColor(Color.WHITE)   // 有透明背景的圖保留透明
        c.drawBitmap(src, m, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        return out
    }
}

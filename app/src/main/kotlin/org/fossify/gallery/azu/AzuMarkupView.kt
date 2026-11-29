package org.fossify.gallery.azu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import androidx.core.graphics.scale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Azu 相簿：圖片編輯器的「畫圖／標記」畫布（取代原本的 EditorDrawCanvas）。
 *
 * - 所有筆畫、圖形、文字都用「原圖的像素座標」記錄，存檔時畫在原尺寸的圖上，
 *   不會像原本那樣被縮成螢幕大小。
 * - 工具：手繪、直線、箭頭、方框、圓框（可空心／實心）、馬賽克、文字。
 * - 兩指可以放大、移動畫面；單指畫。
 * - 復原／重做。
 */
class AzuMarkupView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    enum class Tool { PEN, LINE, ARROW, RECT, OVAL, MOSAIC, TEXT }

    /** 一筆標記；座標都是原圖像素 */
    class Mark(
        val tool: Tool,
        val color: Int,
        val width: Float,
        val filled: Boolean,
    ) {
        val path = Path()
        var x1 = 0f
        var y1 = 0f
        var x2 = 0f
        var y2 = 0f
        var text = ""
        var textSize = 0f
    }

    companion object {
        private const val MAX_ZOOM = 8f
        private const val PREVIEW_MAX_SIDE = 3072
        private const val MOSAIC_BLOCKS = 48
    }

    var tool = Tool.PEN
    var color = Color.RED
    var filled = false

    /** 粗細 0~100（跟原本的滑桿一樣） */
    var sizePercent = 50

    /** 文字工具：點一下要輸入文字時呼叫；existing 不是 null 代表要改既有的文字 */
    var onTextRequest: ((existing: String?, done: (String) -> Unit) -> Unit)? = null

    /** 復原／重做的狀態有變時呼叫（給按鈕變色用） */
    var onHistoryChanged: (() -> Unit)? = null

    private var full: Bitmap? = null
    private var preview: Bitmap? = null
    private var mosaicShader: BitmapShader? = null
    private var imgW = 0
    private var imgH = 0

    private val marks = ArrayList<Mark>()
    private val redoStack = ArrayList<Mark>()
    private var current: Mark? = null

    // 畫面轉換：原圖座標 → 畫面座標 = base（置中縮放）再加上使用者的放大與移動
    private val baseMatrix = Matrix()
    private val viewMatrix = Matrix()
    private val inverse = Matrix()
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f

    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT_BOLD
    }

    // 觸控狀態
    private var multiTouch = false
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var downViewX = 0f
    private var downViewY = 0f
    private var lastImgX = 0f
    private var lastImgY = 0f
    private var draggingText: Mark? = null
    private var textMoved = false

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val newZoom = (zoom * detector.scaleFactor).coerceIn(1f, MAX_ZOOM)
            val k = newZoom / zoom
            val fx = detector.focusX
            val fy = detector.focusY
            panX = fx - (fx - panX) * k
            panY = fy - (fy - panY) * k
            zoom = newZoom
            updateMatrix()
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    val hasImage get() = full != null
    val canUndo get() = marks.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()
    val hasChanges get() = marks.isNotEmpty()

    /** 放入要編輯的圖（建議是原尺寸）。會清掉之前的標記 */
    fun setImage(bitmap: Bitmap) {
        full = bitmap
        imgW = bitmap.width
        imgH = bitmap.height
        val longSide = max(imgW, imgH)
        preview = if (longSide > PREVIEW_MAX_SIDE) {
            val f = PREVIEW_MAX_SIDE / longSide.toFloat()
            bitmap.scale(max(1, (imgW * f).roundToInt()), max(1, (imgH * f).roundToInt()))
        } else {
            bitmap
        }

        // 馬賽克：先把圖縮到很小，再用「不平滑」的方式放大，就是一格一格的色塊
        val block = max(2f, longSide / MOSAIC_BLOCKS.toFloat())
        val smallW = max(1, (imgW / block).roundToInt())
        val smallH = max(1, (imgH / block).roundToInt())
        val small = bitmap.scale(smallW, smallH)
        mosaicShader = BitmapShader(small, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply { setScale(imgW / smallW.toFloat(), imgH / smallH.toFloat()) })
        }

        synchronized(marks) { marks.clear() }
        redoStack.clear()
        current = null
        zoom = 1f
        panX = 0f
        panY = 0f
        updateBase()
        onHistoryChanged?.invoke()
        invalidate()
    }

    /** 清掉圖和標記（換成接力編輯的新圖之前用） */
    fun clear() {
        full = null
        preview = null
        mosaicShader = null
        synchronized(marks) { marks.clear() }
        redoStack.clear()
        current = null
        onHistoryChanged?.invoke()
        invalidate()
    }

    fun undo() {
        if (marks.isEmpty()) return
        // 存檔時背景會複製這份清單，改動時鎖起來
        redoStack.add(synchronized(marks) { marks.removeAt(marks.lastIndex) })
        onHistoryChanged?.invoke()
        invalidate()
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        synchronized(marks) { marks.add(redoStack.removeAt(redoStack.lastIndex)) }
        onHistoryChanged?.invoke()
        invalidate()
    }

    /** 回到不放大 */
    fun resetZoom() {
        zoom = 1f
        panX = 0f
        panY = 0f
        updateMatrix()
    }

    /** 做出原尺寸的成品（在背景執行緒呼叫也可以） */
    fun render(): Bitmap? {
        val src = full ?: return null
        val out = Bitmap.createBitmap(imgW, imgH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        // 有透明背景的圖（貼圖、去背圖）要保留透明，不要墊白底
        if (!src.hasAlpha()) canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(src, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        val list = synchronized(marks) { ArrayList(marks) }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
        list.forEach { drawMark(canvas, it, p, tp) }
        return out
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateBase()
    }

    private fun updateBase() {
        if (imgW == 0 || width == 0 || height == 0) return
        val s = min(width / imgW.toFloat(), height / imgH.toFloat())
        baseMatrix.reset()
        baseMatrix.setScale(s, s)
        baseMatrix.postTranslate((width - imgW * s) / 2f, (height - imgH * s) / 2f)
        updateMatrix()
    }

    private fun updateMatrix() {
        // 先算出放大後圖片在畫面上的範圍，限制不能拖出畫面
        val m = Matrix(baseMatrix)
        m.postScale(zoom, zoom)
        m.postTranslate(panX, panY)
        val r = RectF(0f, 0f, imgW.toFloat(), imgH.toFloat())
        m.mapRect(r)
        var dx = 0f
        var dy = 0f
        if (r.width() <= width) dx = (width - r.width()) / 2f - r.left
        else if (r.left > 0) dx = -r.left
        else if (r.right < width) dx = width - r.right
        if (r.height() <= height) dy = (height - r.height()) / 2f - r.top
        else if (r.top > 0) dy = -r.top
        else if (r.bottom < height) dy = height - r.bottom
        panX += dx
        panY += dy
        viewMatrix.set(baseMatrix)
        viewMatrix.postScale(zoom, zoom)
        viewMatrix.postTranslate(panX, panY)
        viewMatrix.invert(inverse)
        invalidate()
    }

    /** 畫面上 1px 等於原圖幾 px */
    private fun imagePerScreenPx(): Float {
        val values = FloatArray(9)
        viewMatrix.getValues(values)
        val s = values[Matrix.MSCALE_X]
        return if (s > 0f) 1f / s else 1f
    }

    private fun strokeWidthForNewMark(): Float {
        val screenPx = max(1.5f * density, 40f * density * (sizePercent / 100f))
        return screenPx * imagePerScreenPx()
    }

    private fun textSizeForNewMark(): Float {
        val screenPx = (12f + 60f * (sizePercent / 100f)) * density
        return screenPx * imagePerScreenPx()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = preview ?: return
        canvas.save()
        canvas.concat(viewMatrix)
        canvas.save()
        canvas.scale(imgW / bmp.width.toFloat(), imgH / bmp.height.toFloat())
        canvas.drawBitmap(bmp, 0f, 0f, bitmapPaint)
        canvas.restore()
        canvas.clipRect(0f, 0f, imgW.toFloat(), imgH.toFloat())
        marks.forEach { drawMark(canvas, it, paint, textPaint) }
        current?.let { drawMark(canvas, it, paint, textPaint) }
        canvas.restore()
    }

    private fun drawMark(canvas: Canvas, m: Mark, p: Paint, tp: Paint) {
        p.reset()
        p.isAntiAlias = true
        p.color = m.color
        p.strokeWidth = m.width
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND
        p.style = Paint.Style.STROKE
        when (m.tool) {
            Tool.PEN -> canvas.drawPath(m.path, p)
            Tool.LINE -> canvas.drawLine(m.x1, m.y1, m.x2, m.y2, p)
            Tool.ARROW -> drawArrow(canvas, m, p)
            Tool.RECT -> {
                p.strokeJoin = Paint.Join.MITER
                if (m.filled) p.style = Paint.Style.FILL
                canvas.drawRect(min(m.x1, m.x2), min(m.y1, m.y2), max(m.x1, m.x2), max(m.y1, m.y2), p)
            }

            Tool.OVAL -> {
                if (m.filled) p.style = Paint.Style.FILL
                canvas.drawOval(min(m.x1, m.x2), min(m.y1, m.y2), max(m.x1, m.x2), max(m.y1, m.y2), p)
            }

            Tool.MOSAIC -> {
                p.color = Color.BLACK
                p.shader = mosaicShader
                p.isFilterBitmap = false
                p.isAntiAlias = false
                canvas.drawPath(m.path, p)
                p.shader = null
            }

            Tool.TEXT -> drawText(canvas, m, p, tp)
        }
    }

    private fun drawArrow(canvas: Canvas, m: Mark, p: Paint) {
        val dx = m.x2 - m.x1
        val dy = m.y2 - m.y1
        val len = hypot(dx, dy)
        if (len < 0.5f) return
        val angle = atan2(dy, dx)
        val head = min(len * 0.6f, max(m.width * 3.5f, len * 0.12f))
        val spread = Math.toRadians(28.0).toFloat()
        // 線畫到箭頭底部，箭頭用實心三角形
        val baseX = m.x2 - cos(angle) * head * 0.8f
        val baseY = m.y2 - sin(angle) * head * 0.8f
        canvas.drawLine(m.x1, m.y1, baseX, baseY, p)
        val tri = Path().apply {
            moveTo(m.x2, m.y2)
            lineTo(m.x2 - cos(angle - spread) * head, m.y2 - sin(angle - spread) * head)
            lineTo(m.x2 - cos(angle + spread) * head, m.y2 - sin(angle + spread) * head)
            close()
        }
        p.style = Paint.Style.FILL_AND_STROKE
        p.strokeWidth = m.width * 0.5f
        canvas.drawPath(tri, p)
    }

    /** 文字的範圍（原圖座標），x1/y1 是左上角 */
    private fun textBounds(m: Mark, tp: Paint = textPaint): RectF {
        tp.textSize = m.textSize
        val lines = m.text.split('\n')
        val lineH = tp.fontSpacing
        val w = lines.maxOf { tp.measureText(it) }
        val pad = if (m.filled) m.textSize * 0.3f else 0f
        return RectF(m.x1 - pad, m.y1 - pad, m.x1 + w + pad, m.y1 + lineH * lines.size + pad)
    }

    private fun drawText(canvas: Canvas, m: Mark, p: Paint, tp: Paint) {
        if (m.text.isEmpty()) return
        tp.textSize = m.textSize
        tp.style = Paint.Style.FILL
        val lines = m.text.split('\n')
        if (m.filled) {
            // 實心：底色是選的顏色，字用黑或白（看哪個比較清楚）
            p.style = Paint.Style.FILL
            p.color = m.color
            val r = textBounds(m, tp)
            canvas.drawRoundRect(r, m.textSize * 0.25f, m.textSize * 0.25f, p)
            tp.color = if (isLight(m.color)) Color.BLACK else Color.WHITE
        } else {
            tp.color = m.color
        }
        var y = m.y1 - tp.ascent()
        for (line in lines) {
            canvas.drawText(line, m.x1, y, tp)
            y += tp.fontSpacing
        }
    }

    private fun isLight(c: Int): Boolean {
        val l = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)
        return l > 160
    }

    private fun toImage(x: Float, y: Float): FloatArray {
        val pts = floatArrayOf(x, y)
        inverse.mapPoints(pts)
        return pts
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (full == null) return true
        scaleDetector.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouch = false
                downViewX = e.x
                downViewY = e.y
                val (ix, iy) = toImage(e.x, e.y).let { it[0] to it[1] }
                lastImgX = ix
                lastImgY = iy
                if (tool == Tool.TEXT) {
                    draggingText = marks.lastOrNull { it.tool == Tool.TEXT && textBounds(it).contains(ix, iy) }
                    textMoved = false
                } else {
                    startMark(ix, iy)
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                // 第二根手指放下：取消正在畫的那一筆，改成移動／放大畫面
                multiTouch = true
                current = null
                draggingText = null
                lastFocusX = focusX(e)
                lastFocusY = focusY(e)
            }

            MotionEvent.ACTION_POINTER_UP -> {
                // 剩下的手指繼續當平移的基準
                val skip = e.actionIndex
                lastFocusX = focusX(e, skip)
                lastFocusY = focusY(e, skip)
            }

            MotionEvent.ACTION_MOVE -> {
                if (multiTouch) {
                    val fx = focusX(e)
                    val fy = focusY(e)
                    panX += fx - lastFocusX
                    panY += fy - lastFocusY
                    lastFocusX = fx
                    lastFocusY = fy
                    updateMatrix()
                } else {
                    val (ix, iy) = toImage(e.x, e.y).let { it[0] to it[1] }
                    val text = draggingText
                    if (tool == Tool.TEXT) {
                        if (text != null && (textMoved || abs(e.x - downViewX) + abs(e.y - downViewY) > 12 * density)) {
                            textMoved = true
                            text.x1 += ix - lastImgX
                            text.y1 += iy - lastImgY
                            invalidate()
                        }
                    } else {
                        moveMark(ix, iy)
                    }
                    lastImgX = ix
                    lastImgY = iy
                }
            }

            MotionEvent.ACTION_UP -> {
                if (!multiTouch) {
                    if (tool == Tool.TEXT) {
                        if (!textMoved) handleTextTap(lastImgX, lastImgY)
                    } else {
                        finishMark()
                    }
                }
                draggingText = null
                current = null
                invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                current = null
                draggingText = null
                invalidate()
            }
        }
        return true
    }

    private fun focusX(e: MotionEvent, skip: Int = -1): Float {
        var sum = 0f
        var n = 0
        for (i in 0 until e.pointerCount) if (i != skip) {
            sum += e.getX(i); n++
        }
        return if (n > 0) sum / n else e.x
    }

    private fun focusY(e: MotionEvent, skip: Int = -1): Float {
        var sum = 0f
        var n = 0
        for (i in 0 until e.pointerCount) if (i != skip) {
            sum += e.getY(i); n++
        }
        return if (n > 0) sum / n else e.y
    }

    private fun startMark(x: Float, y: Float) {
        val width = if (tool == Tool.MOSAIC) strokeWidthForNewMark() * 1.5f else strokeWidthForNewMark()
        current = Mark(tool, color, width, filled).apply {
            x1 = x; y1 = y; x2 = x; y2 = y
            path.moveTo(x, y)
        }
        invalidate()
    }

    private fun moveMark(x: Float, y: Float) {
        val m = current ?: return
        if (m.tool == Tool.PEN || m.tool == Tool.MOSAIC) {
            m.path.quadTo(m.x2, m.y2, (x + m.x2) / 2f, (y + m.y2) / 2f)
        }
        m.x2 = x
        m.y2 = y
        invalidate()
    }

    private fun finishMark() {
        val m = current ?: return
        current = null
        val moved = hypot(m.x2 - m.x1, m.y2 - m.y1)
        when (m.tool) {
            Tool.PEN, Tool.MOSAIC -> {
                m.path.lineTo(m.x2, m.y2)
                if (moved < 0.5f) {
                    // 只點一下：畫一個點
                    m.path.lineTo(m.x2 + 0.5f, m.y2 + 0.5f)
                }
            }

            else -> {
                // 圖形只點一下沒拖，不算
                if (moved * (1f / imagePerScreenPx()) < 6 * density) {
                    invalidate()
                    return
                }
            }
        }
        addMark(m)
    }

    private fun addMark(m: Mark) {
        synchronized(marks) { marks.add(m) }
        redoStack.clear()
        onHistoryChanged?.invoke()
        invalidate()
    }

    private fun handleTextTap(x: Float, y: Float) {
        val request = onTextRequest ?: return
        val existing = draggingText
        if (existing != null) {
            request(existing.text) { newText ->
                if (newText.isBlank()) {
                    synchronized(marks) { marks.remove(existing) }
                    onHistoryChanged?.invoke()
                } else {
                    existing.text = newText
                }
                invalidate()
            }
            return
        }

        val size = textSizeForNewMark()
        val color = color
        val filled = filled
        request(null) { newText ->
            if (newText.isBlank()) return@request
            val m = Mark(Tool.TEXT, color, 0f, filled).apply {
                text = newText
                textSize = size
                x1 = x
                y1 = y - size / 2f
            }
            addMark(m)
        }
    }
}

package org.fossify.gallery.azu

import android.content.Context
import android.animation.ValueAnimator
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import androidx.core.content.ContextCompat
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
 * - 工具是開關式的（toolActive）：關著時單指移動畫面、兩指縮放；開著時單指畫，兩指照樣縮放、移動，不會畫出線。
 * - 文字放上去之後還能改：點一下選取（出現外框），拖曳移動、兩指縮放旋轉、
 *   拉右下角的圓鈕縮放旋轉、點兩下改內容、左上角的叉叉刪除；粗體、斜體、描邊、顏色、底色都能換。
 * - 復原／重做：新增、刪除、文字的每一次修改都算一步。
 */
class AzuMarkupView(context: Context, attrs: AttributeSet?) : View(context, attrs) {

    enum class Tool { PEN, LINE, ARROW, RECT, OVAL, MOSAIC, TEXT }

    /**
     * 一段文字的全部樣子（不會變的資料）。改文字時是整份換掉，
     * 所以復原只要記「改之前那份」，存檔在背景讀到的也一定是完整的一份。
     * cx／cy 是文字中心（原圖像素），size 是字的大小（原圖像素），rotation 是角度（順時針，度）。
     */
    data class TextData(
        val text: String,
        val cx: Float,
        val cy: Float,
        val size: Float,
        val rotation: Float,
        val color: Int,
        val filled: Boolean,
        val bold: Boolean,
        val italic: Boolean,
        val outline: Boolean,
    )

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

        /** 文字工具才有 */
        @Volatile
        var text: TextData? = null
    }

    /** 復原／重做的一步 */
    private sealed class Op {
        class Add(val mark: Mark) : Op()
        class Remove(val mark: Mark, val index: Int) : Op()
        class Change(val mark: Mark, val before: TextData, val after: TextData) : Op()
    }

    companion object {
        private const val MAX_ZOOM = 8f
        private const val PREVIEW_MAX_SIDE = 3072
        private const val MOSAIC_BLOCKS = 48
        private const val ITALIC_SKEW = -0.25f
        private const val OUTLINE_RATIO = 0.14f

        private const val HANDLE_NONE = 0
        private const val HANDLE_DELETE = 1
        private const val HANDLE_EDIT = 2
        private const val HANDLE_TRANSFORM = 3
    }

    var tool = Tool.PEN
        set(value) {
            field = value
            if (value != Tool.TEXT) select(null)
        }

    /** 工具開著才會畫；關著時單指是移動畫面（兩指不管開關都是縮放、移動） */
    var toolActive = true
        set(value) {
            field = value
            if (!value) {
                current = null
                select(null)
            }
            invalidate()
        }

    var color = Color.RED
    var filled = false

    /** 新加的文字要不要粗體／斜體／描邊（選了某段文字再按，會順便改那段） */
    var textBold = true
    var textItalic = false
    var textOutline = false

    /** 粗細 0~100（跟原本的滑桿一樣） */
    var sizePercent = 50

    /** 文字工具：點一下要輸入文字時呼叫；existing 不是 null 代表要改既有的文字 */
    var onTextRequest: ((existing: String?, done: (String) -> Unit) -> Unit)? = null

    /** 復原／重做的狀態有變時呼叫（給按鈕變色用） */
    var onHistoryChanged: (() -> Unit)? = null

    /** 選取的文字換了、或選取的文字樣子變了時呼叫（給粗體／斜體按鈕變色用） */
    var onSelectionChanged: (() -> Unit)? = null

    private var full: Bitmap? = null
    private var preview: Bitmap? = null
    private var mosaicShader: BitmapShader? = null
    private var imgW = 0
    private var imgH = 0

    private val marks = ArrayList<Mark>()
    private val undoStack = ArrayList<Op>()
    private val redoStack = ArrayList<Op>()
    private var current: Mark? = null

    /** 目前選取的文字 */
    private var selected: Mark? = null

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
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val measurePaint = Paint(Paint.ANTI_ALIAS_FLAG)

    // 選取外框和角落圓鈕
    private val handleRadius = 14f * density
    private val handleHitRadius = 26f * density
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * density
        color = Color.WHITE
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 4f * density), 0f)
    }
    private val boxShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3.5f * density
        color = 0x99000000.toInt()
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val iconEdit: Drawable? = ContextCompat.getDrawable(context, org.fossify.commons.R.drawable.ic_edit_vector)?.mutate()
    private val iconRotate: Drawable? = ContextCompat.getDrawable(context, org.fossify.gallery.R.drawable.ic_rotate_right_vector)?.mutate()
    private val iconDelete: Drawable? = ContextCompat.getDrawable(context, org.fossify.commons.R.drawable.ic_cross_vector)?.mutate()

    // 觸控狀態
    private var multiTouch = false
    private var lastFocusX = 0f
    private var lastFocusY = 0f
    private var downViewX = 0f
    private var downViewY = 0f
    private var lastImgX = 0f
    private var lastImgY = 0f

    // 文字工具的觸控狀態
    private var downHandle = HANDLE_NONE
    private var downText: Mark? = null
    private var downWasSelected = false
    private var textMoved = false
    private var textPinch = false
    private var gestureBefore: TextData? = null
    private var gestureStart: TextData? = null
    private var startDist = 1f
    private var startAngle = 0f
    private var startFocusImgX = 0f
    private var startFocusImgY = 0f
    private var lastTapTime = 0L
    private var lastTapMark: Mark? = null
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()

    // 拖粗細滑桿時畫面中央的預覽圓點（0 = 看不到）
    private var sizePreviewAlpha = 0f
    private var sizePreviewFade: ValueAnimator? = null
    private val sizePreviewHide = Runnable {
        sizePreviewFade?.cancel()
        sizePreviewFade = ValueAnimator.ofFloat(sizePreviewAlpha, 0f).apply {
            duration = 250
            addUpdateListener {
                sizePreviewAlpha = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }
    private val previewPaint = Paint(Paint.ANTI_ALIAS_FLAG)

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
    val canUndo get() = undoStack.isNotEmpty()
    val canRedo get() = redoStack.isNotEmpty()
    val hasChanges get() = marks.isNotEmpty()

    /** 目前選取的文字（沒選就是 null） */
    val selectedText: TextData? get() = selected?.text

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
        undoStack.clear()
        redoStack.clear()
        current = null
        select(null)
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
        undoStack.clear()
        redoStack.clear()
        current = null
        select(null)
        onHistoryChanged?.invoke()
        invalidate()
    }

    fun undo() {
        val op = undoStack.removeLastOrNull() ?: return
        // 存檔時背景會複製這份清單，改動時鎖起來
        synchronized(marks) {
            when (op) {
                is Op.Add -> marks.remove(op.mark)
                is Op.Remove -> marks.add(op.index.coerceIn(0, marks.size), op.mark)
                is Op.Change -> op.mark.text = op.before
            }
        }
        redoStack.add(op)
        afterHistoryStep(op)
    }

    fun redo() {
        val op = redoStack.removeLastOrNull() ?: return
        synchronized(marks) {
            when (op) {
                is Op.Add -> marks.add(op.mark)
                is Op.Remove -> marks.remove(op.mark)
                is Op.Change -> op.mark.text = op.after
            }
        }
        undoStack.add(op)
        afterHistoryStep(op)
    }

    private fun afterHistoryStep(op: Op) {
        // 選取的文字被復原掉了就取消選取；剛被改回來的文字順便選起來，看得出是哪一段變了
        val sel = selected
        if (sel != null && sel !in marks) select(null)
        // 工具關著時不重新選取（不然兩指縮放、換顏色會改到那段字）
        if (op is Op.Change && tool == Tool.TEXT && toolActive && op.mark in marks) select(op.mark)
        onSelectionChanged?.invoke()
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

    // ----- 粗細預覽 -----

    /** 拖粗細滑桿時呼叫：畫面中央顯示實際大小的圓點（文字工具是一個字） */
    fun showSizePreview() {
        removeCallbacks(sizePreviewHide)
        sizePreviewFade?.cancel()
        sizePreviewAlpha = 1f
        invalidate()
    }

    /** 放開滑桿時呼叫：0.5 秒後淡出 */
    fun hideSizePreviewSoon() {
        removeCallbacks(sizePreviewHide)
        postDelayed(sizePreviewHide, 500)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(sizePreviewHide)
        sizePreviewFade?.cancel()
        super.onDetachedFromWindow()
    }

    private fun drawSizePreview(canvas: Canvas) {
        if (sizePreviewAlpha <= 0f || width == 0) return
        val a = (sizePreviewAlpha * 255).roundToInt()
        val cx = width / 2f
        val cy = height / 2f
        val p = previewPaint
        p.reset()
        p.isAntiAlias = true
        if (tool == Tool.TEXT) {
            // 文字工具：用新字的實際大小畫一個「字」
            p.textSize = textSizeForNewMark() / imagePerScreenPx()
            p.typeface = Typeface.DEFAULT_BOLD
            p.textAlign = Paint.Align.CENTER
            val y = cy - (p.ascent() + p.descent()) / 2f
            p.style = Paint.Style.STROKE
            p.strokeWidth = max(2f * density, p.textSize * 0.12f)
            p.strokeJoin = Paint.Join.ROUND
            p.color = if (isLight(color)) Color.BLACK else Color.WHITE
            p.alpha = (a * 0.8f).roundToInt()
            canvas.drawText("字", cx, y, p)
            p.style = Paint.Style.FILL
            p.color = color
            p.alpha = a
            canvas.drawText("字", cx, y, p)
            return
        }
        // 圓點直徑＝新的一筆在螢幕上的粗細（馬賽克本來就粗 1.5 倍）
        val screenWidth = strokeWidthForNewMark() / imagePerScreenPx() * if (tool == Tool.MOSAIC) 1.5f else 1f
        val r = max(1f * density, screenWidth / 2f)
        p.style = Paint.Style.FILL
        p.color = if (tool == Tool.MOSAIC) 0xFF9E9E9E.toInt() else color
        p.alpha = a
        canvas.drawCircle(cx, cy, r, p)
        // 白邊＋外圈陰影：深色、淺色的圖上都看得到
        p.style = Paint.Style.STROKE
        p.strokeWidth = 2f * density
        p.color = 0x66000000
        p.alpha = (0x66 * sizePreviewAlpha).roundToInt()
        canvas.drawCircle(cx, cy, r + 2.5f * density, p)
        p.strokeWidth = 1.5f * density
        p.color = Color.WHITE
        p.alpha = a
        canvas.drawCircle(cx, cy, r + 1f * density, p)
    }

    // ----- 文字：給工具列用 -----

    fun toggleTextBold() {
        val v = !(selectedText?.bold ?: textBold)
        textBold = v
        changeSelected { it.copy(bold = v) }
        onSelectionChanged?.invoke()
    }

    fun toggleTextItalic() {
        val v = !(selectedText?.italic ?: textItalic)
        textItalic = v
        changeSelected { it.copy(italic = v) }
        onSelectionChanged?.invoke()
    }

    fun toggleTextOutline() {
        val v = !(selectedText?.outline ?: textOutline)
        textOutline = v
        changeSelected { it.copy(outline = v) }
        onSelectionChanged?.invoke()
    }

    /** 空心／實心：有選文字就改那段文字的底色 */
    fun toggleFilled() {
        val v = !(selectedText?.filled ?: filled)
        filled = v
        changeSelected { it.copy(filled = v) }
        onSelectionChanged?.invoke()
    }

    /** 換顏色時呼叫：有選文字就把那段文字也換成這個顏色 */
    fun applyColorToSelection(c: Int) {
        changeSelected { if (it.color == c) it else it.copy(color = c) }
    }

    /** 跳出對話框改選取文字的內容 */
    fun editSelectedText() {
        val m = selected ?: return
        val request = onTextRequest ?: return
        val old = m.text ?: return
        request(old.text) { newText ->
            if (m !in marks) return@request
            if (newText.isBlank()) {
                removeMark(m)
            } else {
                changeText(m) { it.copy(text = newText) }
            }
        }
    }

    fun deleteSelectedText() {
        selected?.let { removeMark(it) }
    }

    private fun changeSelected(transform: (TextData) -> TextData) {
        selected?.let { changeText(it, transform) }
    }

    private fun changeText(m: Mark, transform: (TextData) -> TextData) {
        val before = m.text ?: return
        val after = transform(before)
        if (after == before) return
        m.text = after
        pushOp(Op.Change(m, before, after))
    }

    private fun removeMark(m: Mark) {
        val index = marks.indexOf(m)
        if (index < 0) return
        synchronized(marks) { marks.removeAt(index) }
        if (selected === m) select(null)
        pushOp(Op.Remove(m, index))
    }

    private fun pushOp(op: Op) {
        undoStack.add(op)
        redoStack.clear()
        onHistoryChanged?.invoke()
        invalidate()
    }

    private fun select(m: Mark?) {
        if (selected === m) return
        selected = m
        onSelectionChanged?.invoke()
        invalidate()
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
        val tp = Paint(Paint.ANTI_ALIAS_FLAG)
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
        selected?.text?.let { drawSelection(canvas, it) }
        drawSizePreview(canvas)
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

            Tool.TEXT -> m.text?.let { drawText(canvas, it, p, tp) }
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

    /** 依文字樣子設定畫筆。畫面和存檔都走這裡，所以兩邊一定一樣 */
    private fun setupTextPaint(tp: Paint, d: TextData) {
        tp.reset()
        tp.isAntiAlias = true
        tp.textSize = d.size
        tp.typeface = if (d.bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        // 斜體用「斜切」做：中文字型大多沒有斜體字，系統的假斜體各手機不一定一樣，自己斜最穩
        tp.textSkewX = if (d.italic) ITALIC_SKEW else 0f
        tp.textAlign = Paint.Align.CENTER
    }

    /** 文字區塊在「自己的座標」裡的範圍：原點是文字中心、還沒旋轉 */
    private fun textLocalRect(d: TextData, tp: Paint): RectF {
        setupTextPaint(tp, d)
        val lines = d.text.split('\n')
        val w = lines.maxOf { tp.measureText(it) } + if (d.italic) d.size * abs(ITALIC_SKEW) else 0f
        val h = tp.fontSpacing * lines.size
        val pad = when {
            d.filled -> d.size * 0.3f
            d.outline -> d.size * OUTLINE_RATIO / 2f
            else -> 0f
        }
        return RectF(-w / 2f - pad, -h / 2f - pad, w / 2f + pad, h / 2f + pad)
    }

    private fun drawText(canvas: Canvas, d: TextData, p: Paint, tp: Paint) {
        if (d.text.isEmpty()) return
        val r = textLocalRect(d, tp)
        canvas.save()
        canvas.translate(d.cx, d.cy)
        canvas.rotate(d.rotation)
        val fillColor = if (d.filled) {
            // 實心：底色是選的顏色，字用黑或白（看哪個比較清楚）
            p.style = Paint.Style.FILL
            p.color = d.color
            canvas.drawRoundRect(r, d.size * 0.25f, d.size * 0.25f, p)
            if (isLight(d.color)) Color.BLACK else Color.WHITE
        } else {
            d.color
        }
        val lines = d.text.split('\n')
        val lineH = tp.fontSpacing
        val firstBaseline = -lineH * lines.size / 2f - tp.ascent()
        // 斜切是以字的底線為準往右上斜，整段往左挪一半，看起來才會在中間
        val skewShift = if (d.italic) -d.size * abs(ITALIC_SKEW) * 0.35f else 0f
        if (d.outline) {
            // 描邊（白字黑邊那種）：先全部畫粗邊，再把字蓋上去，邊才不會壓到上一行的字
            tp.style = Paint.Style.STROKE
            tp.strokeWidth = d.size * OUTLINE_RATIO
            tp.strokeJoin = Paint.Join.ROUND
            tp.strokeMiter = 2f
            tp.color = if (isLight(fillColor)) Color.BLACK else Color.WHITE
            var y = firstBaseline
            for (line in lines) {
                canvas.drawText(line, skewShift, y, tp)
                y += lineH
            }
        }
        tp.style = Paint.Style.FILL
        tp.color = fillColor
        var y = firstBaseline
        for (line in lines) {
            canvas.drawText(line, skewShift, y, tp)
            y += lineH
        }
        canvas.restore()
    }

    private fun isLight(c: Int): Boolean {
        val l = 0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)
        return l > 160
    }

    // ----- 選取外框 -----

    /** 選取外框四個角的畫面座標：左上、右上、右下、左下 */
    private fun selectionCorners(d: TextData): FloatArray {
        val r = textLocalRect(d, measurePaint)
        val margin = 8f * density * imagePerScreenPx()
        r.inset(-margin, -margin)
        val a = Math.toRadians(d.rotation.toDouble())
        val c = cos(a).toFloat()
        val s = sin(a).toFloat()
        val local = floatArrayOf(r.left, r.top, r.right, r.top, r.right, r.bottom, r.left, r.bottom)
        val pts = FloatArray(8)
        for (i in 0 until 4) {
            val lx = local[i * 2]
            val ly = local[i * 2 + 1]
            pts[i * 2] = d.cx + lx * c - ly * s
            pts[i * 2 + 1] = d.cy + lx * s + ly * c
        }
        viewMatrix.mapPoints(pts)
        return pts
    }

    private fun drawSelection(canvas: Canvas, d: TextData) {
        val p = selectionCorners(d)
        val box = Path().apply {
            moveTo(p[0], p[1])
            lineTo(p[2], p[3])
            lineTo(p[4], p[5])
            lineTo(p[6], p[7])
            close()
        }
        canvas.drawPath(box, boxShadowPaint)
        canvas.drawPath(box, boxPaint)
        drawHandle(canvas, p[0], p[1], 0xFFE53935.toInt(), iconDelete)
        drawHandle(canvas, p[2], p[3], 0xFF1E88E5.toInt(), iconEdit)
        drawHandle(canvas, p[4], p[5], 0xFF43A047.toInt(), iconRotate)
    }

    private fun drawHandle(canvas: Canvas, x: Float, y: Float, bg: Int, icon: Drawable?) {
        handlePaint.style = Paint.Style.FILL
        handlePaint.color = bg
        canvas.drawCircle(x, y, handleRadius, handlePaint)
        handlePaint.style = Paint.Style.STROKE
        handlePaint.strokeWidth = 1.5f * density
        handlePaint.color = Color.WHITE
        canvas.drawCircle(x, y, handleRadius, handlePaint)
        icon ?: return
        val half = (handleRadius * 0.62f).roundToInt()
        icon.setTint(Color.WHITE)
        icon.setBounds(x.roundToInt() - half, y.roundToInt() - half, x.roundToInt() + half, y.roundToInt() + half)
        icon.draw(canvas)
    }

    /** 手指按在選取文字的哪個圓鈕上 */
    private fun handleAt(vx: Float, vy: Float): Int {
        val d = selected?.text ?: return HANDLE_NONE
        val p = selectionCorners(d)
        val hits = listOf(HANDLE_DELETE to 0, HANDLE_EDIT to 2, HANDLE_TRANSFORM to 4)
            .map { (h, i) -> h to hypot(vx - p[i], vy - p[i + 1]) }
            .filter { it.second <= handleHitRadius }
        return hits.minByOrNull { it.second }?.first ?: HANDLE_NONE
    }

    /** 這一點（原圖座標）有沒有按在這段文字上 */
    private fun hitText(m: Mark, ix: Float, iy: Float): Boolean {
        val d = m.text ?: return false
        val r = textLocalRect(d, measurePaint)
        // 很小的字也要好按：至少留手指大小的範圍
        val slop = 12f * density * imagePerScreenPx()
        r.inset(-slop, -slop)
        val dx = ix - d.cx
        val dy = iy - d.cy
        val a = Math.toRadians(-d.rotation.toDouble())
        val lx = (dx * cos(a) - dy * sin(a)).toFloat()
        val ly = (dx * sin(a) + dy * cos(a)).toFloat()
        return r.contains(lx, ly)
    }

    private fun textAt(ix: Float, iy: Float): Mark? {
        // 已經選取的優先（疊在下面的字也能繼續拖），其他從最上面的找起
        selected?.let { if (hitText(it, ix, iy)) return it }
        return marks.lastOrNull { it.tool == Tool.TEXT && hitText(it, ix, iy) }
    }

    private fun toImage(x: Float, y: Float): FloatArray {
        val pts = floatArrayOf(x, y)
        inverse.mapPoints(pts)
        return pts
    }

    private fun toView(x: Float, y: Float): FloatArray {
        val pts = floatArrayOf(x, y)
        viewMatrix.mapPoints(pts)
        return pts
    }

    private fun clampTextSize(size: Float): Float {
        val longSide = max(imgW, imgH).toFloat()
        val min = max(4f, 8f * density * imagePerScreenPx())
        return size.coerceIn(min, max(min, longSide * 1.5f))
    }

    // ----- 觸控 -----

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (full == null) return true
        // 選了文字時，兩指是縮放／旋轉那段文字，不是放大畫面
        if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN && tool == Tool.TEXT && toolActive && selected != null) textPinch = true
        if (!textPinch) scaleDetector.onTouchEvent(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                multiTouch = false
                textPinch = false
                downViewX = e.x
                downViewY = e.y
                val (ix, iy) = toImage(e.x, e.y).let { it[0] to it[1] }
                lastImgX = ix
                lastImgY = iy
                when {
                    // 工具關著：單指是移動畫面
                    !toolActive -> {
                        lastFocusX = e.x
                        lastFocusY = e.y
                    }

                    tool == Tool.TEXT -> textDown(e.x, e.y, ix, iy)
                    else -> startMark(ix, iy)
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                if (textPinch) {
                    startTextPinch(e, -1)
                } else {
                    // 第二根手指放下：取消正在畫的那一筆，改成移動／放大畫面
                    current = null
                    lastFocusX = focusX(e)
                    lastFocusY = focusY(e)
                }
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val skip = e.actionIndex
                if (textPinch) {
                    // 還剩兩指以上就用剩下的手指重新當起點
                    if (e.pointerCount - 1 >= 2) startTextPinch(e, skip)
                } else {
                    // 剩下的手指繼續當平移的基準
                    lastFocusX = focusX(e, skip)
                    lastFocusY = focusY(e, skip)
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (textPinch) {
                    if (e.pointerCount >= 2) moveTextPinch(e)
                } else if (multiTouch || !toolActive) {
                    val fx = focusX(e)
                    val fy = focusY(e)
                    panX += fx - lastFocusX
                    panY += fy - lastFocusY
                    lastFocusX = fx
                    lastFocusY = fy
                    updateMatrix()
                } else {
                    val (ix, iy) = toImage(e.x, e.y).let { it[0] to it[1] }
                    if (tool == Tool.TEXT) textMove(e.x, e.y, ix, iy) else moveMark(ix, iy)
                    lastImgX = ix
                    lastImgY = iy
                }
            }

            MotionEvent.ACTION_UP -> {
                if (!toolActive) {
                    // 只是移動畫面，什麼都不加
                } else if (tool == Tool.TEXT) {
                    textUp()
                } else if (!multiTouch) {
                    finishMark()
                }
                resetTextGesture()
                current = null
                invalidate()
            }

            MotionEvent.ACTION_CANCEL -> {
                // 手勢被打斷：把文字改回按下去之前的樣子
                val m = downText ?: selected
                val before = gestureBefore
                if (m != null && before != null) m.text = before
                resetTextGesture()
                current = null
                invalidate()
            }
        }
        return true
    }

    private fun resetTextGesture() {
        downHandle = HANDLE_NONE
        downText = null
        textMoved = false
        textPinch = false
        gestureBefore = null
        gestureStart = null
    }

    private fun textDown(vx: Float, vy: Float, ix: Float, iy: Float) {
        textMoved = false
        downHandle = handleAt(vx, vy)
        if (downHandle != HANDLE_NONE) {
            downText = selected
            downWasSelected = true
            gestureBefore = selected?.text
            if (downHandle == HANDLE_TRANSFORM) startHandleTransform(vx, vy)
            return
        }
        val hit = textAt(ix, iy)
        downText = hit
        downWasSelected = hit != null && hit === selected
        if (hit != null) {
            select(hit)
            gestureBefore = hit.text
        }
    }

    private fun startHandleTransform(vx: Float, vy: Float) {
        val d = selected?.text ?: return
        val c = toView(d.cx, d.cy)
        startDist = max(1f, hypot(vx - c[0], vy - c[1]))
        startAngle = atan2(vy - c[1], vx - c[0])
        gestureStart = d
    }

    private fun textMove(vx: Float, vy: Float, ix: Float, iy: Float) {
        val m = downText ?: return
        if (!textMoved && abs(vx - downViewX) + abs(vy - downViewY) <= touchSlop) return
        textMoved = true
        val d = m.text ?: return
        if (downHandle == HANDLE_TRANSFORM) {
            // 拉右下角的圓鈕：離中心越遠字越大，繞著中心轉就跟著轉
            val start = gestureStart ?: return
            val c = toView(start.cx, start.cy)
            val dist = max(1f, hypot(vx - c[0], vy - c[1]))
            val angle = atan2(vy - c[1], vx - c[0])
            m.text = start.copy(
                size = clampTextSize(start.size * dist / startDist),
                rotation = normalizeAngle(start.rotation + Math.toDegrees((angle - startAngle).toDouble()).toFloat()),
            )
        } else if (downHandle == HANDLE_NONE) {
            m.text = d.copy(cx = d.cx + ix - lastImgX, cy = d.cy + iy - lastImgY)
        }
        invalidate()
    }

    private fun textUp() {
        val m = downText
        val before = gestureBefore
        if (textPinch || textMoved) {
            // 拖曳、縮放、旋轉做完：整個手勢算一步
            val after = m?.text
            if (m != null && before != null && after != null && after != before) pushOp(Op.Change(m, before, after))
            onSelectionChanged?.invoke()
            return
        }
        if (multiTouch) return // 兩指移動畫面，放開時不算點一下

        when (downHandle) {
            HANDLE_DELETE -> {
                deleteSelectedText(); return
            }

            HANDLE_EDIT -> {
                editSelectedText(); return
            }

            HANDLE_TRANSFORM -> return
        }

        val now = SystemClock.uptimeMillis()
        if (m != null) {
            // 點兩下同一段文字：改內容
            val isDoubleTap = m === lastTapMark && now - lastTapTime <= ViewConfiguration.getDoubleTapTimeout()
            if (isDoubleTap && downWasSelected) {
                lastTapMark = null
                editSelectedText()
            } else {
                lastTapMark = m
                lastTapTime = now
            }
            return
        }

        lastTapMark = null
        if (selected != null) {
            // 點空白處：先取消選取，再點一次才是加新的字（免得想取消卻多出一段字）
            select(null)
        } else {
            addNewText(lastImgX, lastImgY)
        }
    }

    private fun startTextPinch(e: MotionEvent, skip: Int) {
        val m = selected ?: return
        val d = m.text ?: return
        if (downText !== m) {
            downText = m
            gestureBefore = d
        }
        if (gestureBefore == null) gestureBefore = d
        downHandle = HANDLE_NONE
        val idx = (0 until e.pointerCount).filter { it != skip }.take(2)
        if (idx.size < 2) return
        val x0 = e.getX(idx[0])
        val y0 = e.getY(idx[0])
        val x1 = e.getX(idx[1])
        val y1 = e.getY(idx[1])
        startDist = max(1f, hypot(x1 - x0, y1 - y0))
        startAngle = atan2(y1 - y0, x1 - x0)
        val f = toImage((x0 + x1) / 2f, (y0 + y1) / 2f)
        startFocusImgX = f[0]
        startFocusImgY = f[1]
        gestureStart = d
    }

    private fun moveTextPinch(e: MotionEvent) {
        val m = selected ?: return
        val start = gestureStart ?: return
        val x0 = e.getX(0)
        val y0 = e.getY(0)
        val x1 = e.getX(1)
        val y1 = e.getY(1)
        val dist = max(1f, hypot(x1 - x0, y1 - y0))
        val angle = atan2(y1 - y0, x1 - x0)
        val f = toImage((x0 + x1) / 2f, (y0 + y1) / 2f)
        m.text = start.copy(
            cx = start.cx + f[0] - startFocusImgX,
            cy = start.cy + f[1] - startFocusImgY,
            size = clampTextSize(start.size * dist / startDist),
            rotation = normalizeAngle(start.rotation + Math.toDegrees((angle - startAngle).toDouble()).toFloat()),
        )
        textMoved = true
        invalidate()
    }

    /** 角度整理到 -180~180，而且接近水平／垂直時自動吸過去，比較好擺正 */
    private fun normalizeAngle(deg: Float): Float {
        var a = deg % 360f
        if (a > 180f) a -= 360f
        if (a < -180f) a += 360f
        for (snap in floatArrayOf(-180f, -90f, 0f, 90f, 180f)) {
            if (abs(a - snap) < 4f) return if (snap == -180f) 180f else snap
        }
        return a
    }

    private fun addNewText(x: Float, y: Float) {
        val request = onTextRequest ?: return
        val size = textSizeForNewMark()
        val color = color
        val filled = filled
        val bold = textBold
        val italic = textItalic
        val outline = textOutline
        request(null) { newText ->
            if (newText.isBlank()) return@request
            val m = Mark(Tool.TEXT, color, 0f, filled).apply {
                text = TextData(
                    text = newText,
                    cx = x,
                    cy = y,
                    size = size,
                    rotation = 0f,
                    color = color,
                    filled = filled,
                    bold = bold,
                    italic = italic,
                    outline = outline,
                )
            }
            addMark(m)
            if (tool == Tool.TEXT) select(m)
        }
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
        pushOp(Op.Add(m))
    }
}

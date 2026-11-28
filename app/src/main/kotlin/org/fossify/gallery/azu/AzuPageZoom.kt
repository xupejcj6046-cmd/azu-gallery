package org.fossify.gallery.azu

import android.animation.ValueAnimator
import android.graphics.RectF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/**
 * Azu 相簿：看本「翻頁模式」的雙指放大。
 * - 雙指縮放、點兩下放大／還原；放大後單指拖曳移動畫面。
 * - 放大後拖到圖片左右邊緣再往外拖，就交給列表翻頁（翻頁後自動還原）。
 * - 只動目前那一頁的 scale／translation，不影響列表本身。
 */
class AzuPageZoom(
    private val recycler: RecyclerView,
    private val isEnabled: () -> Boolean,
    private val onZoomEnd: () -> Unit,
) : RecyclerView.OnItemTouchListener {

    companion object {
        private const val MIN_SCALE = 1f
        private const val MAX_SCALE = 4f
        private const val DOUBLE_TAP_SCALE = 2.5f
        private const val ANIM_MS = 220L
    }

    private var target: ImageView? = null
    private var scale = 1f
    private var tx = 0f
    private var ty = 0f

    private var scaling = false
    private var multiTouch = false
    private var panning = false
    private var handedToList = false
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var animator: ValueAnimator? = null
    private val touchSlop = ViewConfiguration.get(recycler.context).scaledTouchSlop

    val isZoomed get() = target != null && scale > 1.01f

    private val scaleDetector = ScaleGestureDetector(recycler.context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var lastFocusX = 0f
        private var lastFocusY = 0f

        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            val view = pageUnder(detector.focusX, detector.focusY) ?: return false
            if (view !== target) {
                reset()
                target = view
            }
            animator?.cancel()
            scaling = true
            lastFocusX = detector.focusX
            lastFocusY = detector.focusY
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val newScale = (scale * detector.scaleFactor).coerceIn(MIN_SCALE * 0.7f, MAX_SCALE * 1.2f)
            val k = newScale / scale
            val left = target?.left ?: 0
            val top = target?.top ?: 0
            val fx = detector.focusX
            val fy = detector.focusY
            // 以手指中心為支點縮放，並跟著手指中心移動（換成這一頁自己的座標）
            tx = (fx - left) - (lastFocusX - left - tx) * k
            ty = (fy - top) - (lastFocusY - top - ty) * k
            scale = newScale
            lastFocusX = fx
            lastFocusY = fy
            apply()
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val gestureDetector = GestureDetector(recycler.context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            val view = pageUnder(e.x, e.y) ?: return false
            if (view !== target) {
                reset()
                target = view
            }
            if (isZoomed) {
                animateTo(1f, 0f, 0f)
            } else {
                val s = DOUBLE_TAP_SCALE
                val x = e.x - view.left
                val y = e.y - view.top
                val (cx, cy) = clamp(s, x - x * s, y - y * s)
                animateTo(s, cx, cy)
            }
            return true
        }
    })

    init {
        recycler.addOnItemTouchListener(this)
        recycler.addRecyclerListener { holder -> if (holder.itemView === target) reset() }
    }

    override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
        if (!isEnabled()) return false
        track(e)
        return when {
            scaling || multiTouch -> true
            panning -> true
            else -> false
        }
    }

    override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
        track(e)
    }

    override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}

    private fun track(e: MotionEvent) {
        // 手指按下先讓進行中的動畫直接跑完（不會停在超出範圍的大小）；
        // 要在偵測手勢之前，不然「點兩下」剛開始的放大動畫會被停掉
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            animator?.end()
            downX = e.x
            downY = e.y
            lastX = e.x
            lastY = e.y
            panning = false
            handedToList = false
            multiTouch = false
        }

        scaleDetector.onTouchEvent(e)
        gestureDetector.onTouchEvent(e)

        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                panning = false
                recycler.parent?.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_MOVE -> {
                if (scaling || multiTouch || handedToList) {
                    lastX = e.x
                    lastY = e.y
                    return
                }
                if (!panning && isZoomed) {
                    val dx = e.x - downX
                    val dy = e.y - downY
                    if (abs(dx) > touchSlop || abs(dy) > touchSlop) {
                        // 已經在左右邊緣、又往外拖：交給列表翻頁
                        if (abs(dx) > abs(dy) && atEdge(dx)) {
                            handedToList = true
                        } else {
                            panning = true
                            recycler.parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                }
                if (panning) {
                    val (cx, cy) = clamp(scale, tx + e.x - lastX, ty + e.y - lastY)
                    tx = cx
                    ty = cy
                    apply()
                }
                lastX = e.x
                lastY = e.y
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasZooming = scaling || multiTouch
                scaling = false
                multiTouch = false
                panning = false
                if (wasZooming) settle()
            }
        }
    }

    /** 縮放手勢結束：超出範圍就彈回，回到原大小時通知外面（讓翻頁對齊） */
    private fun settle() {
        val s = scale.coerceIn(MIN_SCALE, MAX_SCALE)
        val (cx, cy) = clamp(s, tx, ty)
        animateTo(s, cx, cy)
    }

    /** 目前這一頁（列表裡手指下方那個 child） */
    private fun pageUnder(x: Float, y: Float): ImageView? =
        (recycler.findChildViewUnder(x, y) ?: target) as? ImageView

    /** 圖片實際畫出來的範圍（扣掉上下或左右的黑邊），座標是那一頁自己的 */
    private fun imageRect(view: ImageView): RectF {
        val d = view.drawable ?: return RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
        val r = RectF(0f, 0f, d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
        if (r.width() <= 0 || r.height() <= 0) return RectF(0f, 0f, view.width.toFloat(), view.height.toFloat())
        view.imageMatrix.mapRect(r)
        return r
    }

    /** 讓圖片不會被拖出畫面：比畫面小就置中，比畫面大就不能露出黑邊 */
    private fun clamp(s: Float, x: Float, y: Float): Pair<Float, Float> {
        val view = target ?: return 0f to 0f
        val r = imageRect(view)
        fun axis(t: Float, start: Float, end: Float, size: Float): Float {
            val length = (end - start) * s
            return if (length <= size) {
                (size - (start + end) * s) / 2f
            } else {
                t.coerceIn(size - end * s, -start * s)
            }
        }
        return axis(x, r.left, r.right, view.width.toFloat()) to axis(y, r.top, r.bottom, view.height.toFloat())
    }

    /** 往 dx 方向拖時，圖片是不是已經貼到那一邊了 */
    private fun atEdge(dx: Float): Boolean {
        val view = target ?: return true
        val r = imageRect(view)
        val left = tx + r.left * scale
        val right = tx + r.right * scale
        return if (dx > 0) left >= -1f else right <= view.width + 1f
    }

    private fun apply() {
        val view = target ?: return
        view.pivotX = 0f
        view.pivotY = 0f
        view.scaleX = scale
        view.scaleY = scale
        view.translationX = tx
        view.translationY = ty
        // 放大的那一頁要畫在其他頁上面
        view.translationZ = if (scale > 1f) 1f else 0f
    }

    private fun animateTo(endScale: Float, endX: Float, endY: Float) {
        animator?.cancel()
        val startScale = scale
        val startX = tx
        val startY = ty
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = ANIM_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                scale = startScale + (endScale - startScale) * f
                tx = startX + (endX - startX) * f
                ty = startY + (endY - startY) * f
                apply()
            }
            start()
        }
        // 動畫結束後讓列表對齊到整頁（縮放途中列表可能停在兩頁中間）
        recycler.postDelayed({ if (animator?.isRunning != true) onZoomEnd() }, ANIM_MS + 20)
    }

    /** 換頁、換模式時把放大還原 */
    fun reset() {
        animator?.cancel()
        animator = null
        target?.let { resetView(it) }
        target = null
        scale = 1f
        tx = 0f
        ty = 0f
    }

    private fun resetView(view: View) {
        view.scaleX = 1f
        view.scaleY = 1f
        view.translationX = 0f
        view.translationY = 0f
        view.translationZ = 0f
    }

    /** 某一頁不是目前放大的那一頁時，確保它是原大小（重複利用的頁面可能還留著放大狀態） */
    fun ensureNormal(view: View) {
        if (view !== target) resetView(view)
    }
}

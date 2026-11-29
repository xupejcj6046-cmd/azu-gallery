package org.fossify.gallery.azu

import android.animation.ValueAnimator
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.RecyclerView

/**
 * Azu 相簿：看本「捲動模式」（條漫）的雙指放大。
 * - 整條長圖一起放大（1～3 倍），放大的方式是把列表本身放大，上下照樣用列表捲動（含甩動）。
 * - 放大後單指左右拖可以看左右兩邊；捲到最上面或最下面時，再往外拖可以看到被放大推出畫面的部分。
 * - 點兩下放大 2 倍／還原。換模式時自動還原。
 */
class AzuScrollZoom(
    private val recycler: RecyclerView,
    private val isEnabled: () -> Boolean,
) : RecyclerView.OnItemTouchListener {

    companion object {
        private const val MIN_SCALE = 1f
        private const val MAX_SCALE = 3f
        private const val DOUBLE_TAP_SCALE = 2f
        private const val ANIM_MS = 220L
    }

    private var scale = 1f
    private var tx = 0f
    private var ty = 0f

    private var scaling = false
    private var multiTouch = false
    private var lastRawX = 0f
    private var lastRawY = 0f
    private var animator: ValueAnimator? = null

    val isZoomed get() = scale > 1.01f

    private val scaleDetector = ScaleGestureDetector(recycler.context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var lastFocusX = 0f
        private var lastFocusY = 0f

        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            animator?.cancel()
            scaling = true
            recycler.stopScroll()
            lastFocusX = detector.focusX
            lastFocusY = detector.focusY
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val newScale = (scale * detector.scaleFactor).coerceIn(MIN_SCALE * 0.7f, MAX_SCALE * 1.2f)
            val k = newScale / scale
            // 以手指中心為支點縮放，並跟著手指中心移動（座標是列表外面那一層的）
            tx = detector.focusX - (lastFocusX - tx) * k
            ty = detector.focusY - (lastFocusY - ty) * k
            scale = newScale
            lastFocusX = detector.focusX
            lastFocusY = detector.focusY
            apply()
            return true
        }
    }).apply { isQuickScaleEnabled = false }

    private val gestureDetector = GestureDetector(recycler.context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (isZoomed) {
                animateTo(1f, 0f, 0f)
            } else {
                val s = DOUBLE_TAP_SCALE
                val (cx, cy) = clamp(s, e.x - e.x * s, e.y - e.y * s)
                animateTo(s, cx, cy)
            }
            return true
        }
    })

    init {
        recycler.addOnItemTouchListener(this)
    }

    override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
        if (!isEnabled()) return false
        track(e)
        // 兩指縮放時不要讓列表跟著捲
        return scaling || multiTouch
    }

    override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
        track(e)
    }

    override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}

    private fun track(e: MotionEvent) {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            animator?.end()
            multiTouch = false
            lastRawX = e.rawX
            lastRawY = e.rawY
        }

        // 列表本身被放大了，偵測手勢要用列表外面那一層的座標
        val outer = MotionEvent.obtain(e)
        outer.transform(recycler.matrix)
        scaleDetector.onTouchEvent(outer)
        gestureDetector.onTouchEvent(outer)
        outer.recycle()

        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> {
                multiTouch = true
                recycler.parent?.requestDisallowInterceptTouchEvent(true)
            }

            MotionEvent.ACTION_MOVE -> {
                val dx = e.rawX - lastRawX
                val dy = e.rawY - lastRawY
                lastRawX = e.rawX
                lastRawY = e.rawY
                if (scaling || multiTouch || !isZoomed || e.pointerCount > 1) return
                // 左右：移動放大後的畫面；上下：列表捲到底了才移動畫面，其他時候交給列表捲動
                var newTy = ty
                val atTop = !recycler.canScrollVertically(-1)
                val atBottom = !recycler.canScrollVertically(1)
                if ((dy > 0 && atTop) || (dy < 0 && atBottom)) newTy = ty + dy
                val (cx, cy) = clamp(scale, tx + dx, newTy)
                tx = cx
                ty = cy
                apply()
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val wasZooming = scaling || multiTouch
                scaling = false
                multiTouch = false
                if (wasZooming) settle()
            }
        }
    }

    private fun settle() {
        val s = scale.coerceIn(MIN_SCALE, MAX_SCALE)
        val (cx, cy) = clamp(s, tx, ty)
        animateTo(s, cx, cy)
    }

    /** 放大後的列表不能被拖出畫面（不露出黑邊） */
    private fun clamp(s: Float, x: Float, y: Float): Pair<Float, Float> {
        val w = recycler.width.toFloat()
        val h = recycler.height.toFloat()
        return x.coerceIn(w - w * s, 0f) to y.coerceIn(h - h * s, 0f)
    }

    private fun apply() {
        recycler.pivotX = 0f
        recycler.pivotY = 0f
        recycler.scaleX = scale
        recycler.scaleY = scale
        recycler.translationX = tx
        recycler.translationY = ty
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
    }

    /** 換模式時還原 */
    fun reset() {
        animator?.cancel()
        animator = null
        scale = 1f
        tx = 0f
        ty = 0f
        apply()
    }
}

package org.fossify.gallery.azu

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.RectF
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewTreeObserver
import android.view.animation.DecelerateInterpolator
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * Azu 相簿：像 Google 相簿那樣的雙指縮放欄位數。
 * - 縮放時整個格狀畫面跟著手指放大縮小。
 * - 縮放到一定程度就換欄位數，每張照片從原本的位置滑到新位置，手指底下那張盡量留在原位。
 * - 放開後平滑回到正常大小。
 *
 * 做法：欄位數 k 跟「手指想要的欄位數」c（小數）之間的差，用整個 RecyclerView 的 scale = k / c 補起來；
 * 換欄位時，用每張照片自己的 translation／scale 做滑動動畫。
 */
class AzuPinchColumns(
    private val recycler: RecyclerView,
    private val maxColumns: Int,
    /** 套用新的欄位數（存設定、改 spanCount、改間距），不要呼叫 notifyItemRangeChanged。 */
    private val applyColumns: (Int) -> Unit,
    /** 手勢結束、動畫跑完，而且欄位數有變時呼叫：startColumns 是手勢開始前的欄位數。 */
    private val onSettled: (startColumns: Int, endColumns: Int) -> Unit,
) : RecyclerView.OnItemTouchListener {

    companion object {
        /** 縮到頭時還能再多拉一點點的彈性（欄位數的小數） */
        private const val OVERSHOOT = 0.35f
        /** 欄位數超過 k + 0.3 就換成 k + 1（往多欄方向早一點換，畫面縮小的幅度就小，旁邊不會露出太多空白） */
        private const val SWITCH_UP = 0.3f
        /** 切換點前後留一點緩衝，避免手指停在切換點時來回跳 */
        private const val HYSTERESIS = 0.06f
        /** 換欄位時每張照片滑到新位置的時間 */
        private const val MOVE_MS = 180L
        /** 放開手指後回到正常大小的時間 */
        private const val SETTLE_MS = 220L
    }

    var enabled = false

    private val layoutManager get() = recycler.layoutManager as? GridLayoutManager
    private var scaling = false
    private var startColumns = 1
    private var currentColumns = 1
    private var totalScale = 1f
    private var pivotX = 0f
    private var pivotY = 0f
    private var settleAnimator: ValueAnimator? = null
    private var multiTouch = false
    private var refreshLayout: SwipeRefreshLayout? = null

    private val detector = ScaleGestureDetector(recycler.context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            val manager = layoutManager ?: return false
            if (!enabled || recycler.adapter == null) return false
            settleAnimator?.end()
            scaling = true
            startColumns = manager.spanCount
            currentColumns = startColumns
            totalScale = 1f
            // 畫面還沒縮放時，偵測器的座標扣掉 left/top 就是 RecyclerView 自己的座標
            pivotX = detector.focusX - recycler.left
            pivotY = detector.focusY - recycler.top
            recycler.pivotX = pivotX
            recycler.pivotY = pivotY
            recycler.parent?.requestDisallowInterceptTouchEvent(true)
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (!scaling) return false
            totalScale *= detector.scaleFactor
            // 限制範圍：最少 1 欄、最多 maxColumns 欄，兩端各留一點彈性
            totalScale = totalScale.coerceIn(startColumns / (maxColumns + OVERSHOOT), startColumns / (1 - OVERSHOOT))

            val wanted = startColumns / totalScale
            // 欄位數 k 負責 c 在 (k - 0.7, k + 0.3] 的範圍
            val upper = currentColumns + SWITCH_UP + HYSTERESIS
            val lower = currentColumns - (1 - SWITCH_UP) - HYSTERESIS
            if (wanted > upper || wanted < lower) {
                val target = ceil(wanted - SWITCH_UP).toInt().coerceIn(1, maxColumns)
                if (target != currentColumns) {
                    switchColumns(target, wanted)
                    return true
                }
            }
            setScale(currentColumns / wanted)
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) = finish()
    }).apply { isQuickScaleEnabled = false }

    init {
        recycler.addOnItemTouchListener(this)
        // 動畫還沒跑完就被回收的照片，要恢復原狀才能再拿來用
        recycler.addRecyclerListener { holder -> resetChild(holder.itemView) }
        // 上游的格子寬度是 wrap_content，大小跟著「已載入的縮圖」走，換欄位後格子不會長大。
        // 這裡讓格子在跟捲動方向垂直的那一邊一律撐滿欄寬。
        recycler.addOnChildAttachStateChangeListener(object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewAttachedToWindow(view: View) {
                if (!enabled) return
                val params = view.layoutParams ?: return
                if (layoutManager?.orientation == RecyclerView.HORIZONTAL) {
                    params.height = RecyclerView.LayoutParams.MATCH_PARENT
                } else {
                    params.width = RecyclerView.LayoutParams.MATCH_PARENT
                }
            }

            override fun onChildViewDetachedFromWindow(view: View) {}
        })
    }

    override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
        feed(e)
        trackFingers(e)
        // 第二根手指放上去就接手，不讓清單捲動（捲動到頂端會拉出下拉刷新）
        return scaling || multiTouch
    }

    override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
        feed(e)
        val action = e.actionMasked
        if (scaling && (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL)) {
            finish()
        }
        trackFingers(e)
    }

    /** 兩根手指以上時暫停下拉刷新，所有手指離開後恢復 */
    private fun trackFingers(e: MotionEvent) {
        if (!enabled) return
        when (e.actionMasked) {
            MotionEvent.ACTION_POINTER_DOWN -> if (!multiTouch) {
                multiTouch = true
                recycler.parent?.requestDisallowInterceptTouchEvent(true)
                refreshLayout = findRefreshLayout()?.takeIf { it.isEnabled }
                // 關掉時會順便收回已經拉出來一半的刷新圓圈，不會觸發刷新
                refreshLayout?.isEnabled = false
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (multiTouch) {
                multiTouch = false
                refreshLayout?.isEnabled = true
                refreshLayout = null
            }
        }
    }

    private fun findRefreshLayout(): SwipeRefreshLayout? {
        var parent = recycler.parent
        while (parent != null) {
            if (parent is SwipeRefreshLayout) return parent
            parent = parent.parent
        }
        return null
    }

    override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {}

    /** 換成「沒被縮放」的座標再交給偵測器，不然畫面放大後手指距離會被算小 */
    private fun feed(e: MotionEvent) {
        if (!enabled) return
        val copy = MotionEvent.obtain(e)
        copy.transform(recycler.matrix)
        copy.offsetLocation(recycler.left.toFloat(), recycler.top.toFloat())
        detector.onTouchEvent(copy)
        copy.recycle()
    }

    private fun setScale(scale: Float) {
        recycler.scaleX = scale
        recycler.scaleY = scale
    }

    /**
     * 換欄位數：手指底下那張照片盡量留在原位；
     * 其他照片從「換之前在螢幕上的位置和大小」滑到新位置，新出現的照片淡入。
     */
    private fun switchColumns(target: Int, wanted: Float) {
        val manager = layoutManager ?: return
        val oldScale = recycler.scaleX

        // 記下每張照片目前在螢幕上的位置（含還沒跑完的滑動動畫）
        val oldRects = HashMap<Int, RectF>()
        for (i in 0 until recycler.childCount) {
            val child = recycler.getChildAt(i)
            val pos = recycler.getChildAdapterPosition(child)
            if (pos == RecyclerView.NO_POSITION) continue
            val left = child.left + child.translationX
            val top = child.top + child.translationY
            oldRects[pos] = RectF(
                toScreenX(left, oldScale), toScreenY(top, oldScale),
                toScreenX(left + child.width * child.scaleX, oldScale), toScreenY(top + child.height * child.scaleY, oldScale)
            )
        }
        val anchor = recycler.findChildViewUnder(pivotX, pivotY)
        val anchorPos = anchor?.let { recycler.getChildAdapterPosition(it) } ?: RecyclerView.NO_POSITION

        currentColumns = target
        val newScale = target / wanted
        applyColumns(target)
        setScale(newScale)

        // 把錨點捲到它原本在螢幕上的高度（換成新比例下的座標）
        val anchorRect = oldRects[anchorPos]
        if (anchorRect != null) {
            val offset = if (manager.orientation == RecyclerView.VERTICAL) {
                fromScreenY(anchorRect.top, newScale) - recycler.paddingTop
            } else {
                fromScreenX(anchorRect.left, newScale) - recycler.paddingLeft
            }
            manager.scrollToPositionWithOffset(anchorPos, offset.roundToInt())
        }

        recycler.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                recycler.viewTreeObserver.removeOnPreDrawListener(this)
                val scale = recycler.scaleX
                for (i in 0 until recycler.childCount) {
                    val child = recycler.getChildAt(i)
                    val old = oldRects[recycler.getChildAdapterPosition(child)]
                    resetChild(child)
                    child.pivotX = 0f
                    child.pivotY = 0f
                    if (old != null && child.width > 0 && child.height > 0) {
                        // 先畫在舊位置，再滑到新位置
                        child.translationX = fromScreenX(old.left, scale) - child.left
                        child.translationY = fromScreenY(old.top, scale) - child.top
                        child.scaleX = old.width() / scale / child.width
                        child.scaleY = old.height() / scale / child.height
                    } else {
                        child.alpha = 0f
                    }
                    child.animate()
                        .translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                        .setDuration(MOVE_MS)
                        .setInterpolator(DecelerateInterpolator())
                        .start()
                }
                return true
            }
        })
    }

    // RecyclerView 自己的座標 ↔ 螢幕上看到的位置（以 pivot 為中心縮放）
    private fun toScreenX(x: Float, scale: Float) = pivotX + scale * (x - pivotX)
    private fun toScreenY(y: Float, scale: Float) = pivotY + scale * (y - pivotY)
    private fun fromScreenX(x: Float, scale: Float) = pivotX + (x - pivotX) / scale
    private fun fromScreenY(y: Float, scale: Float) = pivotY + (y - pivotY) / scale

    private fun resetChild(child: View) {
        child.animate().cancel()
        child.translationX = 0f
        child.translationY = 0f
        child.scaleX = 1f
        child.scaleY = 1f
        child.alpha = 1f
    }

    private fun finish() {
        if (!scaling) return
        scaling = false
        recycler.parent?.requestDisallowInterceptTouchEvent(false)

        val fromScale = recycler.scaleX
        val begin = startColumns
        val end = currentColumns
        settleAnimator = ValueAnimator.ofFloat(1f, 0f).apply {
            duration = SETTLE_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { setScale(1 + (fromScale - 1) * (it.animatedValue as Float)) }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    setScale(1f)
                    settleAnimator = null
                    if (begin != end) onSettled(begin, end)
                }
            })
            start()
        }
    }
}

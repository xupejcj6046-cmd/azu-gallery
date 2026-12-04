package org.fossify.gallery.views

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import org.fossify.commons.views.MyViewPager

/**
 * Azu：看圖畫面的 ViewPager。
 * 同一次手勢只要有第二根手指碰到畫面，就當成縮放，這次手勢不會被拿去換張；
 * 放開全部手指、下一次按下時才恢復。
 * 照片大圖檢視本身會擋住 ViewPager，這裡是補在照片還沒載好、或用一般檢視顯示時的情況。
 */
class AzuViewPager : MyViewPager {

    constructor(context: Context) : super(context)

    constructor(context: Context, attrs: AttributeSet) : super(context, attrs)

    private var multiTouchInThisGesture = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> multiTouchInThisGesture = false
            MotionEvent.ACTION_POINTER_DOWN -> multiTouchInThisGesture = true
        }

        if (multiTouchInThisGesture || ev.pointerCount > 1) {
            multiTouchInThisGesture = true
            return false
        }
        return super.onInterceptTouchEvent(ev)
    }
}

package org.fossify.gallery.azu

import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fossify.gallery.R

/**
 * Azu 相簿 12/30 走查：平板資料夾設 7 欄時，縮圖左上角的影片長度被截成「00...」。
 * 平板的播放圖示 38dp、字 18sp，一格只有約 85dp，「01:05」放不下。
 * 改成格子太窄時把長度的字縮小（最小 9sp）到放得下為止；放得下的時候跟原本一樣大。
 */
object AzuDurationFit {

    /**
     * 從 [normalPx] 開始每次縮 [stepPx]，找第一個讓 [widthAt] 不超過 [availablePx] 的字級；縮到 [minPx] 還放不下就用 [minPx]。
     * [availablePx] 是 0 或負的（還不知道格子多寬）就用原本的大小。
     */
    fun fitPx(normalPx: Float, minPx: Float, stepPx: Float, availablePx: Float, widthAt: (Float) -> Float): Float {
        if (availablePx <= 0f || stepPx <= 0f) return normalPx
        var size = normalPx
        while (size > minPx) {
            if (widthAt(size) <= availablePx) return size
            size -= stepPx
        }
        return minPx
    }

    /** 格狀檢視的一格：照格子寬度調影片長度的字級（每次綁定都要叫，回收的格子才會回到原本大小） */
    fun apply(duration: TextView, recyclerView: RecyclerView) {
        val res = duration.resources
        val normalPx = res.getDimension(org.fossify.commons.R.dimen.normal_text_size)
        val grid = recyclerView.layoutManager as? GridLayoutManager
        val columns = grid?.spanCount ?: 0
        val vertical = grid?.orientation != RecyclerView.HORIZONTAL
        val width = recyclerView.width - recyclerView.paddingLeft - recyclerView.paddingRight
        if (columns <= 1 || !vertical || width <= 0) {
            duration.setTextSize(TypedValue.COMPLEX_UNIT_PX, normalPx)
            return
        }
        val cell = width / columns
        // 長度那一條：左邊留白＋播放圖示＋字＋右邊留白（版面 video_item_grid.xml），再留一點空不要貼到格子右邊
        val holder = duration.parent as? View
        val holderMargin = ((holder?.layoutParams as? ViewGroup.MarginLayoutParams)?.marginStart ?: 0).toFloat()
        val icon = res.getDimension(R.dimen.selection_check_size)
        val textMargin = ((duration.layoutParams as? ViewGroup.MarginLayoutParams)?.marginEnd ?: 0).toFloat()
        val available = cell - holderMargin * 2 - icon - textMargin
        val sp = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, res.displayMetrics)
        val paint = android.text.TextPaint(duration.paint)
        val text = duration.text.toString()
        val size = fitPx(normalPx, 9 * sp, sp, available) { px ->
            paint.textSize = px
            paint.measureText(text)
        }
        duration.setTextSize(TypedValue.COMPLEX_UNIT_PX, size)
    }
}

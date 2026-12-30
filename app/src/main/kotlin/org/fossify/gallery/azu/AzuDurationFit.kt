package org.fossify.gallery.azu

import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fossify.gallery.R
import org.fossify.gallery.extensions.config

/**
 * Azu 相簿 12/30 走查：平板資料夾設 7 欄時，縮圖左上角的影片長度被截成「00...」。
 * 平板的播放圖示 38dp、字 18sp，一格只有約 85dp，「01:05」放不下。
 * 改成格子太窄時把長度的字縮小（最小 9sp）到放得下為止；放得下的時候跟原本一樣大。
 */
object AzuDurationFit {

    /** 雙指縮放變成更多欄（格子變窄）後，只重算影片長度字級用的 payload（不重載縮圖） */
    const val PAYLOAD_REFIT = "azu_duration_refit"

    /**
     * 12/30 審查（Codex 8、Opus 7）：縮放停下來之後要通知格子做什麼。
     * 欄數變少（格子變大）要重載縮圖（不然會糊），綁定時也會重算字級；欄數變多（格子變窄）只重算字級。
     */
    fun settledPayload(startColumns: Int, endColumns: Int): String? = when {
        endColumns < startColumns -> "azu_resize"
        endColumns > startColumns -> PAYLOAD_REFIT
        else -> null
    }

    /** 這次綁定是不是只要重算字級（payload 全部都是 [PAYLOAD_REFIT]） */
    fun onlyRefit(payloads: List<Any>): Boolean = payloads.isNotEmpty() && payloads.all { it == PAYLOAD_REFIT }

    /**
     * 一格裡面實際放得下東西的寬度：RecyclerView 寬度 ÷ 欄數，再扣掉縮圖間距。
     * 間距 ≤ 1 時是整格四邊的 padding（MediaAdapter.setupThumbnail）；大於 1 時是 GridSpacingItemDecoration 給的左右空白，
     * 最寬的那一格：有圓角（左右也留邊）是 間距＋間距÷欄數，沒有是 間距－間距÷欄數。
     */
    fun cellContentPx(widthPx: Int, columns: Int, spacingPx: Int, sideSpacing: Boolean): Float {
        if (widthPx <= 0 || columns <= 0) return 0f
        val cell = widthPx.toFloat() / columns
        val gap = when {
            spacingPx <= 0 -> 0f
            spacingPx <= 1 -> 2f * spacingPx
            sideSpacing -> spacingPx + spacingPx.toFloat() / columns
            else -> spacingPx - spacingPx.toFloat() / columns
        }
        return cell - gap
    }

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
        // 12/30 審查（Codex 8、Opus 7）：扣掉縮圖間距，間距設大、欄數又多時原本會多算幾 px
        val config = duration.context.config
        val cell = cellContentPx(width, columns, config.thumbnailSpacing, config.fileRoundedCorners)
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

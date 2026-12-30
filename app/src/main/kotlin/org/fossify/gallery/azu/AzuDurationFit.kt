package org.fossify.gallery.azu

import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fossify.gallery.R
import org.fossify.gallery.extensions.config
import kotlin.math.roundToInt

/**
 * Azu 相簿 12/30 走查：平板資料夾設 7 欄時，縮圖左上角的影片長度被截成「00...」。
 * 平板的播放圖示 38dp、字 18sp，一格只有約 85dp，「01:05」放不下。
 * 改成格子太窄時把長度的字縮小（最小 9sp）到放得下為止；放得下的時候跟原本一樣大。
 *
 * 12/31 回測：realme（360dp 寬）7 欄只剩「…」、6 欄「01:…」——一格約 50dp，播放圖示 26dp＋右邊留白 10dp 就佔掉大半，
 * 縮到 9sp 也放不下。改成：
 * 1. 長度用短寫法（[shortDuration]：0:42、1:05，1 小時以上 1:02:03），各種欄數都一樣
 * 2. 放不下時先把右邊留白縮小、字往播放圖示右邊的空白靠（三角形本身不動），再一級一級縮字，最小 12sp
 * 3. 還是放不下就不畫播放圖示，只留長度（暗色底＋長度本身就看得出是影片），字從原本大小往下找，最小 10sp
 */
object AzuDurationFit {
    /** 縮圖上影片長度的短寫法：不到 1 小時「m:ss」（0:42、1:05、10:00），1 小時以上「h:mm:ss」 */
    fun shortDuration(seconds: Int): String {
        val total = seconds.coerceAtLeast(0)
        val hours = total / 3600
        val minutes = total % 3600 / 60
        val secs = total % 60
        val locale = java.util.Locale.getDefault()
        return if (hours > 0) {
            String.format(locale, "%d:%02d:%02d", hours, minutes, secs)
        } else {
            String.format(locale, "%d:%02d", minutes, secs)
        }
    }

    /**
     * 影片長度那一條的擺法（單位都是 px）：
     * [iconPx] 播放圖示的寬（0＝不畫）、[textStartPx] 字的左邊距（負的＝往圖示右邊的空白靠）、[textEndPx] 字的右邊留白
     */
    data class Fit(val textPx: Float, val iconPx: Float, val textStartPx: Float, val textEndPx: Float)

    /**
     * 版面的尺寸（px）：[iconPx] 播放圖示、[iconBlankPx] 圖示右邊可以讓字靠過去的空白、
     * [normalEndPx]／[narrowEndPx] 字右邊的原本／窄的留白、[normalTextPx] 原本字級、
     * [minWithIconTextPx] 留著圖示時最小字級、[minTextPx] 不畫圖示時最小字級、[stepPx] 每次縮多少
     */
    data class Dims(
        val iconPx: Float,
        val iconBlankPx: Float,
        val normalEndPx: Float,
        val narrowEndPx: Float,
        val normalTextPx: Float,
        val minWithIconTextPx: Float,
        val minTextPx: Float,
        val stepPx: Float
    )

    /** 照 [fit] 擺，整條（圖示＋字＋左右邊距）要多寬 */
    fun neededPx(fit: Fit, widthAt: (Float) -> Float): Float = fit.iconPx + fit.textStartPx + widthAt(fit.textPx) + fit.textEndPx

    private fun sizes(from: Float, to: Float, step: Float): List<Float> {
        val list = ArrayList<Float>()
        var size = from
        while (size > to + 0.001f && step > 0f) {
            list.add(size)
            size -= step
        }
        list.add(to)
        return list
    }

    /**
     * 一格最多 [spacePx] 寬時，影片長度那一條怎麼擺（[widthAt]＝這個字級下長度文字的寬）。
     * [spacePx] 是 0 或負的（還不知道格子多寬）就照原本的擺。
     */
    fun fitCell(spacePx: Float, d: Dims, widthAt: (Float) -> Float): Fit {
        val normal = Fit(d.normalTextPx, d.iconPx, 0f, d.normalEndPx)
        if (spacePx <= 0f || neededPx(normal, widthAt) <= spacePx) return normal
        // 2. 右邊留白縮小、字靠進圖示右邊的空白，再一級一級縮字（留著圖示）
        for (size in sizes(d.normalTextPx, d.minWithIconTextPx, d.stepPx)) {
            val over = d.iconPx + widthAt(size) + d.narrowEndPx - spacePx
            if (over <= d.iconBlankPx) return Fit(size, d.iconPx, -over.coerceAtLeast(0f), d.narrowEndPx)
        }
        // 3. 不畫圖示，只留長度
        for (size in sizes(d.normalTextPx, d.minTextPx, d.stepPx)) {
            val fit = Fit(size, 0f, d.narrowEndPx, d.narrowEndPx)
            if (neededPx(fit, widthAt) <= spacePx) return fit
        }
        return Fit(d.minTextPx, 0f, d.narrowEndPx, d.narrowEndPx)
    }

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

    /** 這台裝置的版面尺寸（播放圖示、留白、字級；版面 video_item_grid.xml） */
    fun dims(res: android.content.res.Resources): Dims {
        val dp = res.displayMetrics.density
        val sp = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 1f, res.displayMetrics)
        val icon = res.getDimension(R.dimen.selection_check_size)
        return Dims(
            iconPx = icon,
            // ic_play_vector 的三角形右緣在 24 格寬的 16.5 格（右邊約 31% 是空白）；只借 20%，三角形和字之間還留一點空
            iconBlankPx = icon * ICON_BLANK_SHARE,
            normalEndPx = NORMAL_END_DP * dp,
            narrowEndPx = NARROW_END_DP * dp,
            normalTextPx = res.getDimension(org.fossify.commons.R.dimen.normal_text_size),
            minWithIconTextPx = MIN_WITH_ICON_SP * sp,
            minTextPx = MIN_SP * sp,
            stepPx = sp
        )
    }

    const val ICON_BLANK_SHARE = 0.2f
    const val NORMAL_END_DP = 10f
    const val NARROW_END_DP = 4f
    const val MIN_WITH_ICON_SP = 12f
    const val MIN_SP = 10f

    /** 回收的格子拿來放不是影片的（直式照片圖示）時，播放圖示的寬放回原本大小 */
    fun resetIcon(icon: View?) {
        icon ?: return
        setWidth(icon, icon.resources.getDimension(R.dimen.selection_check_size).roundToInt())
    }

    private fun setWidth(view: View, width: Int) {
        val lp = view.layoutParams ?: return
        if (lp.width != width) {
            lp.width = width
            view.layoutParams = lp
        }
    }

    private fun place(duration: TextView, fit: Fit) {
        (duration.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
            val start = fit.textStartPx.roundToInt()
            val end = fit.textEndPx.roundToInt()
            if (lp.marginStart != start || lp.marginEnd != end) {
                lp.marginStart = start
                lp.marginEnd = end
                duration.layoutParams = lp
            }
        }
        (duration.parent as? ViewGroup)?.findViewById<View>(R.id.play_portrait_outline)?.let { setWidth(it, fit.iconPx.roundToInt()) }
    }

    /** 格狀檢視的一格：照格子寬度擺影片長度（每次綁定都要叫，回收的格子才會回到原本大小） */
    fun apply(duration: TextView, recyclerView: RecyclerView) {
        val res = duration.resources
        val d = dims(res)
        val grid = recyclerView.layoutManager as? GridLayoutManager
        val columns = grid?.spanCount ?: 0
        val vertical = grid?.orientation != RecyclerView.HORIZONTAL
        val width = recyclerView.width - recyclerView.paddingLeft - recyclerView.paddingRight
        if (columns <= 1 || !vertical || width <= 0) {
            duration.setTextSize(TypedValue.COMPLEX_UNIT_PX, d.normalTextPx)
            place(duration, Fit(d.normalTextPx, d.iconPx, 0f, d.normalEndPx))
            return
        }
        // 12/30 審查（Codex 8、Opus 7）：扣掉縮圖間距，間距設大、欄數又多時原本會多算幾 px
        val config = duration.context.config
        val cell = cellContentPx(width, columns, config.thumbnailSpacing, config.fileRoundedCorners)
        // 長度那一條左邊有留白（版面 video_item_grid.xml），右邊也留一樣多，不要貼到格子右邊
        val holder = duration.parent as? View
        val holderMargin = ((holder?.layoutParams as? ViewGroup.MarginLayoutParams)?.marginStart ?: 0).toFloat()
        val paint = android.text.TextPaint(duration.paint)
        val text = duration.text.toString()
        val fit = fitCell(cell - holderMargin * 2, d) { px ->
            paint.textSize = px
            paint.measureText(text)
        }
        duration.setTextSize(TypedValue.COMPLEX_UNIT_PX, fit.textPx)
        place(duration, fit)
    }
}

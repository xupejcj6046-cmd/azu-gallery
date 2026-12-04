package org.fossify.gallery.azu

import android.app.Activity
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import org.fossify.commons.extensions.ensureBasePadding
import org.fossify.commons.extensions.getContrastColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.gallery.R

/**
 * 阿梓相簿：相簿格狀畫面多選時，畫面最下面的「分享 N 項」按鈕。
 * - 上方工具列原本就有分享小圖示，但跟刪除擺在一起、又小，不好找；選好後直接按下面這一條就能一次分享。
 * - 只加在畫面上，不改版面檔：掛在 Activity 的 content 底部，蓋住清單最下面那一段，所以同時把清單底部的留白加高，最後一排不會被擋住。
 * - 挑選照片給別的 App（GET_CONTENT）和回收桶不顯示。
 */
class AzuSelectionShareBar(
    private val activity: Activity,
    private val list: View,
    private val onShare: () -> Unit
) {
    private var bar: FrameLayout? = null
    private var label: TextView? = null

    fun update(count: Int) {
        if (count <= 0 || activity.isFinishing || activity.isDestroyed) {
            hide()
            return
        }

        val view = bar ?: create() ?: return
        view.setOnClickListener { onShare() }
        label?.text = activity.getString(R.string.azu_share_selected, count)
        view.contentDescription = label?.text
        if (view.visibility != View.VISIBLE) {
            view.visibility = View.VISIBLE
            view.translationY = view.height.toFloat().coerceAtLeast(dp(56).toFloat())
            view.animate().translationY(0f).setDuration(150).start()
            view.post { padList(view.height) }
        }
    }

    fun hide() {
        val view = bar ?: return
        if (view.visibility == View.VISIBLE) {
            view.animate().cancel()
            view.visibility = View.GONE
        }
        unpadList()
    }

    private fun create(): FrameLayout? {
        val parent = activity.findViewById<ViewGroup>(android.R.id.content) ?: return null
        // 清單重新載入時會換一個新的 adapter，沿用畫面上已經有的那條，不要疊兩條
        parent.findViewById<FrameLayout>(R.id.azu_selection_share_bar)?.let {
            bar = it
            label = it.getChildAt(0) as? TextView
            return it
        }

        val bg = activity.getProperPrimaryColor()
        val fg = bg.getContrastColor()
        val icon = ContextCompat.getDrawable(activity, org.fossify.commons.R.drawable.ic_share_vector)?.mutate()?.apply { setTint(fg) }
        val navInset = ViewCompat.getRootWindowInsets(parent)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        val ripple = TypedValue().also { activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }

        // 圖示和字一起置中（TextView 撐滿整條時，左邊的圖示會被推到最左邊）
        val text = TextView(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(fg)
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
            compoundDrawablePadding = dp(10)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val view = FrameLayout(activity).apply {
            id = R.id.azu_selection_share_bar
            setBackgroundColor(bg)
            if (ripple.resourceId != 0) {
                foreground = ContextCompat.getDrawable(activity, ripple.resourceId)
            }
            minimumHeight = dp(56) + navInset
            setPadding(dp(16), 0, dp(16), navInset)
            elevation = dp(4).toFloat()
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            addView(text, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(56), Gravity.CENTER_HORIZONTAL or Gravity.TOP))
        }

        parent.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        bar = view
        label = text
        return view
    }

    // 清單底部原本已經留了導覽列的高度，再加上按鈕本身（扣掉導覽列那段，免得重複）。
    // 要加在 Commons 記住的「基本留白」上：畫面一有變動（例如掛上這條按鈕）就會用基本留白＋導覽列重算一次，只改目前的留白會被蓋掉。
    // 加了多少記在清單本身，清單重新載入換了 adapter 也扣得回來。
    private fun padList(barHeight: Int) {
        if (addedPadding() > 0 || barHeight <= 0) {
            return
        }

        val navInset = ViewCompat.getRootWindowInsets(list)?.getInsets(WindowInsetsCompat.Type.navigationBars())?.bottom ?: 0
        val extra = (barHeight - navInset).coerceAtLeast(0)
        if (extra == 0) {
            return
        }

        list.ensureBasePadding()[3] += extra
        list.setTag(R.id.azu_selection_share_bar, extra)
        list.updatePadding(bottom = list.paddingBottom + extra)
    }

    private fun unpadList() {
        val extra = addedPadding()
        if (extra == 0) {
            return
        }

        val base = list.ensureBasePadding()
        base[3] = (base[3] - extra).coerceAtLeast(0)
        list.setTag(R.id.azu_selection_share_bar, null)
        list.updatePadding(bottom = (list.paddingBottom - extra).coerceAtLeast(0))
    }

    private fun addedPadding() = list.getTag(R.id.azu_selection_share_bar) as? Int ?: 0

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
}

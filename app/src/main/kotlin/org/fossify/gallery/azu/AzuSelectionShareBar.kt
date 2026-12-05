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
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.fossify.commons.extensions.ensureBasePadding
import org.fossify.commons.extensions.getContrastColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.toast
import org.fossify.gallery.R

/**
 * 阿梓相簿：相簿格狀畫面多選時，畫面最下面的「分享 N 項」按鈕。
 * - 上方工具列原本就有分享小圖示，但跟刪除擺在一起、又小，不好找；選好後直接按下面這一條就能一次分享。
 * - 只加在畫面上，不改版面檔：掛在 Activity 的 content 底部，蓋住清單最下面那一段，所以同時把清單底部的留白加高，最後一排不會被擋住。
 * - 鍵盤開著（搜尋畫面）時跟著鍵盤往上移，不會被蓋住。
 * - 挑選照片給別的 App（GET_CONTENT）、回收桶、橫向捲動的格子不顯示，由 MediaAdapter 改回上方的分享小圖示。
 */
class AzuSelectionShareBar(
    private val activity: Activity,
    private val list: View,
    private val onTags: (() -> Unit)? = null,
    private val onShare: () -> Unit
) {
    private var bar: FrameLayout? = null
    private var label: TextView? = null

    /** 阿梓相簿：右邊的「標籤」小鈕（學 Aves 把標籤從「⋮」裡拿出來） */
    private val tagsButton: android.widget.ImageView?
        get() = bar?.findViewWithTag(TAGS_BUTTON_TAG)

    /**
     * 橫向捲動的格子不能用：格子大小是照清單高度算的，清單底部一加留白，所有縮圖會一起縮小、位置往前擠，
     * 長按後手指底下換成別張，接著拖曳就選錯。又不能不加留白（最下面那列會被按鈕蓋住、也捲不出來）。
     */
    fun fitsList(): Boolean {
        val manager = (list as? RecyclerView)?.layoutManager as? LinearLayoutManager ?: return true
        return manager.orientation != RecyclerView.HORIZONTAL
    }

    fun update(count: Int) {
        if (count <= 0 || activity.isFinishing || activity.isDestroyed) {
            hide()
            return
        }

        val view = bar ?: create() ?: return
        view.setOnClickListener { onShare() }
        tagsButton?.apply {
            visibility = if (onTags != null) View.VISIBLE else View.GONE
            setOnClickListener { onTags?.invoke() }
        }
        label?.text = activity.getString(R.string.azu_share_selected, count)
        view.contentDescription = label?.text
        if (view.visibility != View.VISIBLE) {
            // 主題色可能在設定裡改過（回到相簿不會重開畫面，這條是沿用的），每次出現都重新上色
            applyColors(view)
            applyInsets(view, ViewCompat.getRootWindowInsets(view))
            view.visibility = View.VISIBLE
            view.translationY = dp(BAR_HEIGHT_DP).toFloat() + view.paddingBottom
            view.animate().translationY(0f).setDuration(150).start()
            padList()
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

        val ripple = TypedValue().also { activity.theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }

        // 圖示和字一起置中（TextView 撐滿整條時，左邊的圖示會被推到最左邊）
        val text = TextView(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            compoundDrawablePadding = dp(10)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        val view = FrameLayout(activity).apply {
            id = R.id.azu_selection_share_bar
            if (ripple.resourceId != 0) {
                foreground = ContextCompat.getDrawable(activity, ripple.resourceId)
            }
            elevation = dp(4).toFloat()
            isClickable = true
            isFocusable = true
            visibility = View.GONE
            addView(text, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(BAR_HEIGHT_DP), Gravity.CENTER_HORIZONTAL or Gravity.TOP))
            val borderless = TypedValue().also { activity.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true) }
            addView(android.widget.ImageView(activity).apply {
                tag = TAGS_BUTTON_TAG
                setImageResource(R.drawable.ic_azu_tag_vector)
                scaleType = android.widget.ImageView.ScaleType.CENTER
                contentDescription = activity.getString(R.string.azu_tags)
                if (borderless.resourceId != 0) background = ContextCompat.getDrawable(activity, borderless.resourceId)
                setOnLongClickListener { activity.toast(R.string.azu_tags); true }
            }, FrameLayout.LayoutParams(dp(BAR_HEIGHT_DP), dp(BAR_HEIGHT_DP), Gravity.END or Gravity.TOP))
        }

        // 底下墊的高度跟清單一樣（導覽列或鍵盤，取高的那個），鍵盤彈出時整條跟著往上移
        ViewCompat.setOnApplyWindowInsetsListener(view) { v, insets ->
            applyInsets(v, insets)
            insets
        }

        parent.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        bar = view
        label = text
        return view
    }

    private fun applyColors(view: FrameLayout) {
        val bg = activity.getProperPrimaryColor()
        val fg = bg.getContrastColor()
        view.setBackgroundColor(bg)
        label?.apply {
            setTextColor(fg)
            val icon = ContextCompat.getDrawable(activity, org.fossify.commons.R.drawable.ic_share_vector)?.mutate()?.apply { setTint(fg) }
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, null, null, null)
        }
        tagsButton?.setColorFilter(fg)
    }

    private fun applyInsets(view: View, insets: WindowInsetsCompat?) {
        val bottom = insets?.getInsets(WindowInsetsCompat.Type.ime() or WindowInsetsCompat.Type.systemBars())?.bottom ?: 0
        if (view.paddingBottom != bottom || view.minimumHeight != dp(BAR_HEIGHT_DP) + bottom) {
            view.minimumHeight = dp(BAR_HEIGHT_DP) + bottom
            view.setPadding(dp(16), 0, dp(16), bottom)
        }
    }

    // 清單底部原本已經留了導覽列／鍵盤的高度（Commons 的 padBottomImeAndSystem），這裡只要再加按鈕本身那一段。
    // 要加在 Commons 記住的「基本留白」上：畫面一有變動（例如掛上這條按鈕、鍵盤開關）就會用基本留白＋導覽列／鍵盤重算一次，只改目前的留白會被蓋掉。
    // 加了多少記在清單本身，清單重新載入換了 adapter 也扣得回來。
    private fun padList() {
        if (addedPadding() > 0) {
            return
        }

        val extra = dp(BAR_HEIGHT_DP)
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

    private companion object {
        const val BAR_HEIGHT_DP = 56
        const val TAGS_BUTTON_TAG = "azu_tags_button"
    }
}

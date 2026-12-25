package org.fossify.gallery.azu

import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.signature.ObjectKey
import org.fossify.commons.extensions.beGone
import org.fossify.commons.extensions.beVisible
import org.fossify.commons.extensions.beVisibleIf
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.R
import org.fossify.gallery.activities.ViewPagerActivity
import org.fossify.gallery.extensions.getCachedMedia
import org.fossify.gallery.helpers.PATH
import org.fossify.gallery.helpers.SHOW_ALL
import org.fossify.gallery.models.Medium
import java.util.concurrent.atomic.AtomicInteger

/**
 * Azu 相簿：主畫面搜尋框不用再按「搜尋所有檔案」——打字時資料夾清單上面直接列出符合的檔案（前 30 個），
 * 搜尋框空白時列出常用條件（影片、截圖、最愛…、常用標籤），點一下就填進去（學 Aves 搜尋框空白時的小卡）。
 *
 * 搜尋規則跟「搜尋所有檔案」一樣（AzuSearch），上鎖的資料夾不列（getCachedMedia 本來就排除）。
 * 只讀資料庫裡已經有的清單，不重新掃描檔案；打字停 250 毫秒才搜，在背景跑，只顯示最後一次的結果。
 */
class AzuMainSearch(
    private val activity: Activity,
    private val holder: View,
    private val hints: LinearLayout,
    private val hintsScroll: View,
    private val label: TextView,
    private val strip: RecyclerView,
    private val setQuery: (String) -> Unit,
    private val onCount: (Int) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val seq = AtomicInteger()
    @Volatile
    private var allMedia: List<Medium>? = null
    private var loading = false
    private var pendingText = ""
    private var open = false
    private var lastFoundText = ""
    private val adapter = StripAdapter()

    init {
        strip.layoutManager = LinearLayoutManager(activity, LinearLayoutManager.HORIZONTAL, false)
        strip.adapter = adapter
        label.setTextColor(activity.getProperTextColor())
    }

    /** 搜尋框打開了（空白）：顯示常用條件，順便在背景載入所有檔案 */
    fun onOpened() {
        open = true
        allMedia = null
        load()
        showHints()
        onTextChanged("")
    }

    fun onClosed() {
        // 點子 12/25 B5：搜到東西才記成「最近搜尋」（打字中途的半個字不記）
        if (lastFoundText.isNotBlank()) rememberSearch(lastFoundText)
        lastFoundText = ""
        open = false
        seq.incrementAndGet()
        handler.removeCallbacksAndMessages(null)
        holder.beGone()
        adapter.submit(emptyList(), emptyMap())
        allMedia = null
    }

    fun onTextChanged(text: String) {
        if (!open && text.isEmpty()) return
        open = true
        pendingText = text
        handler.removeCallbacksAndMessages(null)
        if (text.isBlank()) {
            seq.incrementAndGet()
            adapter.submit(emptyList(), emptyMap())
            label.beGone()
            strip.beGone()
            hintsScroll.beVisible()
            holder.beVisible()
            onCount(0)
            return
        }
        hintsScroll.beGone()
        handler.postDelayed({ search(text) }, 250)
    }

    private fun load() {
        if (loading || allMedia != null) return
        loading = true
        activity.applicationContext.getCachedMedia("") { items ->
            allMedia = items.filterIsInstance<Medium>()
            loading = false
            activity.runOnUiThread {
                if (open && pendingText.isNotBlank()) search(pendingText)
            }
        }
    }

    private fun search(text: String) {
        val media = allMedia
        if (media == null) {
            load()
            return
        }
        val mySeq = seq.incrementAndGet()
        val app = activity.applicationContext
        ensureBackgroundThread {
            var sources: Map<String, Int> = emptyMap()
            val found = try {
                val query = AzuSearch.parse(app, text)
                // 排序：檔名開頭的最前面，再來是圖上的字佔比較多的（梗圖的大字在前、一大堆小字的截圖在後）
                AzuSearch.rank(query, media.filter { AzuSearch.matches(query, it, includeFolder = true) })
                    .also { sources = AzuSearch.sourcesOf(query, it.take(LIMIT)) }
            } catch (e: Exception) {
                emptyList()
            }
            activity.runOnUiThread {
                if (mySeq != seq.get() || !open || activity.isFinishing) return@runOnUiThread
                adapter.submit(found.take(LIMIT), sources)
                lastFoundText = if (found.isNotEmpty()) text else ""
                label.text = if (found.isEmpty()) {
                    activity.getString(R.string.azu_main_search_no_files)
                } else {
                    activity.getString(R.string.azu_main_search_files, found.size)
                }
                label.beVisible()
                strip.beVisibleIf(found.isNotEmpty())
                holder.beVisible()
                onCount(found.size)
            }
        }
    }

    private fun showHints() {
        hints.removeAllViews()
        val words = arrayListOf(
            activity.getString(R.string.azu_hint_videos),
            activity.getString(R.string.azu_hint_screenshots),
            activity.getString(R.string.azu_hint_favorites),
            activity.getString(R.string.azu_hint_this_year),
            activity.getString(R.string.azu_hint_on_this_day),
            activity.getString(R.string.azu_hint_recent_edits),
        )
        val app = activity.applicationContext
        ensureBackgroundThread {
            val tags = try {
                AzuTags.allTags(app, includeLocked = false).take(8).map { "#${it.first}" }
            } catch (e: Exception) {
                emptyList()
            }
            activity.runOnUiThread {
                if (activity.isFinishing) return@runOnUiThread
                // 最近 5 次搜尋放最前面（只存在手機上），長按可以刪掉一筆
                recentSearches().forEach { hints.addView(chip(it, recent = true)) }
                (words + tags).forEach { hints.addView(chip(it)) }
            }
        }
    }

    private fun prefs() = activity.getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)

    private fun recentSearches(): List<String> = AzuRecentSearches.decode(prefs().getString(PREF_RECENT, null))

    private fun rememberSearch(text: String) {
        prefs().edit().putString(PREF_RECENT, AzuRecentSearches.encode(AzuRecentSearches.add(recentSearches(), text))).apply()
    }

    private fun forgetSearch(text: String) {
        prefs().edit().putString(PREF_RECENT, AzuRecentSearches.encode(AzuRecentSearches.remove(recentSearches(), text))).apply()
        showHints()
    }

    private fun chip(word: String, recent: Boolean = false): TextView {
        val density = activity.resources.displayMetrics.density
        val primary = if (recent) activity.getProperTextColor() else activity.getProperPrimaryColor()
        return TextView(activity).apply {
            text = word
            setTextColor(primary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            val h = (14 * density).toInt()
            val v = (8 * density).toInt()
            setPadding(h, v, h, v)
            background = GradientDrawable().apply {
                cornerRadius = 18 * density
                setStroke((1 * density).toInt().coerceAtLeast(1), primary)
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = (8 * density).toInt()
            }
            setOnClickListener { setQuery(word) }
            if (recent) {
                contentDescription = activity.getString(R.string.azu_recent_search_description, word)
                setOnLongClickListener {
                    androidx.appcompat.app.AlertDialog.Builder(activity)
                        .setMessage(activity.getString(R.string.azu_recent_search_remove, word))
                        .setPositiveButton(org.fossify.commons.R.string.ok) { _, _ -> forgetSearch(word) }
                        .setNegativeButton(org.fossify.commons.R.string.cancel, null)
                        .show()
                    true
                }
            }
        }
    }

    private fun openFile(path: String) {
        if (pendingText.isNotBlank()) rememberSearch(pendingText)
        Intent(activity, ViewPagerActivity::class.java).apply {
            putExtra(PATH, path)
            putExtra(SHOW_ALL, false)
            activity.startActivity(this)
        }
    }

    private inner class StripAdapter : RecyclerView.Adapter<StripAdapter.Holder>() {
        private var items: List<Medium> = emptyList()
        private var sources: Map<String, Int> = emptyMap()

        fun submit(list: List<Medium>, sources: Map<String, Int>) {
            items = list
            this.sources = sources
            notifyDataSetChanged()
        }

        inner class Holder(root: android.widget.FrameLayout, val image: ImageView, val badge: TextView) : RecyclerView.ViewHolder(root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val density = parent.resources.displayMetrics.density
            val size = (88 * density).toInt()
            val root = android.widget.FrameLayout(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(size, size).apply { marginEnd = (4 * density).toInt() }
            }
            val image = ImageView(parent.context).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(size, size)
                scaleType = ImageView.ScaleType.CENTER_CROP
                isFocusable = true
            }
            // 「圖上的字」「AI 看圖」小字標，樣式跟相簿格子裡的一樣
            val badge = TextView(parent.context).apply {
                layoutParams = android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    gravity = android.view.Gravity.BOTTOM or android.view.Gravity.START
                    val m = (3 * density).toInt()
                    setMargins(m, m, m, m)
                }
                setBackgroundResource(R.drawable.azu_source_badge_background)
                setTextColor(android.graphics.Color.WHITE)
                textSize = 10f
                val h = (4 * density).toInt()
                setPadding(h, density.toInt(), h, density.toInt())
                visibility = View.GONE
            }
            root.addView(image)
            root.addView(badge)
            return Holder(root, image, badge)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val medium = items[position]
            val label = AzuSearch.sourceLabel(activity, sources[medium.path] ?: 0)
            holder.badge.text = label
            holder.badge.visibility = if (label != null) View.VISIBLE else View.GONE
            holder.image.contentDescription = if (label != null) "${medium.name}，${label.replace('\n', '、')}" else medium.name
            holder.image.setOnClickListener { openFile(medium.path) }
            Glide.with(activity)
                .load(medium.path)
                .signature(ObjectKey("${medium.path}-${medium.modified}" + AzuThumbKeys.suffix(medium.path)))
                .diskCacheStrategy(DiskCacheStrategy.RESOURCE)
                .centerCrop()
                .into(holder.image)
        }

        override fun getItemCount() = items.size
    }

    private companion object {
        const val LIMIT = 30
        const val PREFS = "azu_main_search"
        const val PREF_RECENT = "recent"
    }
}

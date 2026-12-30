package org.fossify.gallery.azu

import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.provider.MediaStore
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.fossify.commons.extensions.formatSize
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.R
import org.fossify.gallery.activities.MediaActivity
import org.fossify.gallery.activities.SearchActivity
import org.fossify.gallery.activities.SimpleActivity
import org.fossify.gallery.extensions.getCachedMedia
import org.fossify.gallery.extensions.getFavoritePaths
import org.fossify.gallery.helpers.DIRECTORY
import org.fossify.gallery.helpers.TYPE_GIFS
import org.fossify.gallery.helpers.TYPE_VIDEOS
import org.fossify.gallery.models.Medium
import java.io.File
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/**
 * Azu 相簿：統計頁（學 Aves 的「統計」，但只用 App 已經有的資料）。
 * - 總數、佔用空間、影片總長度、檔案格式、每年幾張、最多照片的資料夾、最常用的標籤。
 * - 只算 App 裡看得到的照片：上鎖、隱藏、排除的資料夾不算（getCachedMedia 本來就排除）。
 * - 只讀 App 的資料庫，不重新掃描、不讀位置或相機型號、不改任何檔案。
 * - 點某一年 → 搜尋那一年；點資料夾 → 打開；點標籤 → 搜尋那個標籤。
 */
class AzuStatsActivity : SimpleActivity() {

    private class Stats(
        val photos: Int,
        val videos: Int,
        val gifs: Int,
        val favorites: Int,
        val totalSize: Long,
        val videoSeconds: Long,
        val oldest: Long,
        val newest: Long,
        val years: List<Pair<Int, Int>>,
        val formats: List<Pair<String, Int>>,
        val folders: List<Pair<String, Int>>,
        val tags: List<Pair<String, Int>>,
    )

    private lateinit var content: LinearLayout
    private val numbers = NumberFormat.getIntegerInstance()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val textColor = getProperTextColor()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(getProperBackgroundColor())
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
        }
        val back = ImageView(this).apply {
            setImageResource(org.fossify.commons.R.drawable.ic_arrow_left_vector)
            setColorFilter(textColor)
            setPadding(dp(16), dp(16), dp(16), dp(16))
            contentDescription = getString(org.fossify.commons.R.string.back)
            setOnClickListener { finish() }
        }
        val title = TextView(this).apply {
            setText(R.string.azu_stats)
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        }
        top.addView(back, LinearLayout.LayoutParams(dp(56), dp(56)))
        top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(4), dp(16), dp(24))
        }
        val scroll = ScrollView(this).apply {
            addView(content, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            clipToPadding = false
        }
        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        setupEdgeToEdge(padTopSystem = listOf(top), padBottomSystem = listOf(scroll))

        content.addView(text(getString(R.string.azu_stats_loading), 14f, textColor))
        load()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    // ===== 算 =====

    private fun load() {
        val app = applicationContext
        app.getCachedMedia("") { items ->
            val stats = try {
                compute(items.filterIsInstance<Medium>())
            } catch (e: Exception) {
                null
            }
            runOnUiThread {
                if (!isDestroyed && !isFinishing) show(stats)
            }
        }
    }

    private fun compute(media: List<Medium>): Stats {
        val app = applicationContext
        val favoritePaths = try {
            getFavoritePaths().toHashSet()
        } catch (e: Exception) {
            HashSet()
        }
        var photos = 0
        var videos = 0
        var gifs = 0
        var favorites = 0
        var totalSize = 0L
        var videoSeconds = 0L
        var oldest = Long.MAX_VALUE
        var newest = 0L
        val years = HashMap<Int, Int>()
        val formats = HashMap<String, Int>()
        val folders = HashMap<String, Int>()
        val tags = LinkedHashMap<String, Pair<String, Int>>()
        // 12/30 走查：資料庫裡的拍攝、修改時間會因為資料夾的排序、分組設定存成 0（或存成修改時間），
        // 年份不能照它算；跟「照拍攝日期排序」用同一套（AzuMediaYear）
        val timeOf = AzuMediaYear.resolver(app)
        // App 的資料庫只在某些設定下才記大小和影片長度：沒記的，大小看檔案本身，長度問一次系統媒體庫
        val durations by lazy { videoDurationsFromMediaStore() }

        media.forEach { m ->
            when {
                m.type and TYPE_VIDEOS != 0 -> {
                    videos++
                    val seconds = if (m.videoDuration > 0) m.videoDuration.toLong() else durations[m.path] ?: 0L
                    videoSeconds += seconds.coerceAtLeast(0)
                }

                m.type and TYPE_GIFS != 0 -> gifs++
                else -> photos++
            }
            if (m.path in favoritePaths) favorites++
            totalSize += if (m.size > 0) m.size else File(m.path).length()

            // 拍攝日期；沒有就用檔案時間（跟「照拍攝日期排序」同一套，不受這個資料夾的排序、分組設定影響）
            val time = timeOf(m)
            val year = AzuMediaYear.yearOf(time)
            if (year != null) {
                if (time < oldest) oldest = time
                if (time > newest) newest = time
                years[year] = (years[year] ?: 0) + 1
            }

            val ext = m.name.substringAfterLast('.', "").uppercase().ifEmpty { "?" }
            formats[ext] = (formats[ext] ?: 0) + 1
            folders[m.parentPath] = (folders[m.parentPath] ?: 0) + 1

            AzuTags.tagsOf(app, m.path).forEach { tag ->
                val key = tag.lowercase()
                val old = tags[key]
                tags[key] = (old?.first ?: tag) to ((old?.second ?: 0) + 1)
            }
        }

        return Stats(
            photos = photos,
            videos = videos,
            gifs = gifs,
            favorites = favorites,
            totalSize = totalSize,
            videoSeconds = videoSeconds,
            oldest = if (oldest == Long.MAX_VALUE) 0 else oldest,
            newest = newest,
            years = years.toList().sortedByDescending { it.first },
            formats = formats.toList().sortedByDescending { it.second },
            folders = folders.toList().sortedByDescending { it.second }.take(10),
            tags = tags.values.sortedByDescending { it.second }.take(10),
        )
    }

    /** 影片長度（秒），用路徑對照；只讀系統媒體庫已經有的欄位，不打開影片 */
    private fun videoDurationsFromMediaStore(): Map<String, Long> {
        val out = HashMap<String, Long>()
        try {
            val projection = arrayOf(MediaStore.Video.Media.DATA, MediaStore.Video.Media.DURATION)
            contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, projection, null, null, null)?.use { cursor ->
                val pathCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)
                val durationCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
                while (cursor.moveToNext()) {
                    val path = cursor.getString(pathCol) ?: continue
                    out[path] = cursor.getLong(durationCol) / 1000
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    // ===== 畫面 =====

    private fun show(stats: Stats?) {
        content.removeAllViews()
        val textColor = getProperTextColor()
        val primary = getProperPrimaryColor()
        if (stats == null || stats.photos + stats.videos + stats.gifs == 0) {
            content.addView(text(getString(R.string.azu_stats_empty), 16f, textColor))
            return
        }

        // 總覽
        section(R.string.azu_stats_overview)
        row(getString(R.string.azu_stats_photos), numbers.format(stats.photos))
        row(getString(R.string.azu_stats_videos), numbers.format(stats.videos))
        if (stats.gifs > 0) row(getString(R.string.azu_stats_gifs), numbers.format(stats.gifs))
        row(getString(R.string.azu_stats_favorites), numbers.format(stats.favorites))
        row(getString(R.string.azu_stats_total_size), stats.totalSize.formatSize())
        if (stats.videos > 0) row(getString(R.string.azu_stats_video_length), duration(stats.videoSeconds))
        if (stats.oldest > 0) {
            val df = DateFormat.getDateInstance(DateFormat.MEDIUM)
            row(getString(R.string.azu_stats_date_range), "${df.format(Date(stats.oldest))} ～ ${df.format(Date(stats.newest))}")
        }

        // 每年幾張
        if (stats.years.isNotEmpty()) {
            section(R.string.azu_stats_by_year)
            val max = stats.years.maxOf { it.second }
            stats.years.forEach { (year, count) ->
                bar(year.toString(), count, max, primary) {
                    // 12/30 走查：原本是文字搜尋「2020」，檔名有 2020、2024 年拍的也混進來；改成只列那一年拍的
                    startActivity(Intent(this, SearchActivity::class.java).putExtra(SearchActivity.AZU_EXTRA_YEAR, year))
                }
            }
        }

        // 檔案格式
        section(R.string.azu_stats_formats)
        val total = stats.formats.sumOf { it.second }.coerceAtLeast(1)
        val maxFormat = stats.formats.maxOf { it.second }
        stats.formats.take(8).forEach { (ext, count) ->
            val percent = count * 100 / total
            val percentText = if (percent == 0) "<1%" else "$percent%"
            bar(ext, count, maxFormat, primary, valueText = "${numbers.format(count)}（$percentText）", valueWidth = 112, onClick = null)
        }
        if (stats.formats.size > 8) {
            val rest = stats.formats.drop(8).sumOf { it.second }
            row(getString(R.string.azu_stats_other_formats), numbers.format(rest))
        }

        // 資料夾
        section(R.string.azu_stats_top_folders)
        val maxFolder = stats.folders.maxOfOrNull { it.second } ?: 1
        stats.folders.forEach { (path, count) ->
            bar(path.getFilenameFromPath(), count, maxFolder, primary, labelWidth = 120) {
                startActivity(Intent(this, MediaActivity::class.java).putExtra(DIRECTORY, path))
            }
        }

        // 標籤
        if (stats.tags.isNotEmpty()) {
            section(R.string.azu_stats_top_tags)
            val maxTag = stats.tags.maxOf { it.second }
            stats.tags.forEach { (tag, count) ->
                bar("#$tag", count, maxTag, primary, labelWidth = 120) {
                    startActivity(Intent(this, SearchActivity::class.java).putExtra(AzuTags.EXTRA_QUERY, "#$tag"))
                }
            }
        }

        content.addView(text(getString(R.string.azu_stats_note), 12f, textColor).apply {
            alpha = 0.7f
            setPadding(0, dp(20), 0, 0)
        })
    }

    private fun duration(seconds: Long): String {
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        return if (hours > 0) {
            getString(R.string.azu_stats_hours_minutes, hours.toInt(), minutes.toInt())
        } else {
            getString(R.string.azu_stats_minutes, minutes.toInt().coerceAtLeast(if (seconds > 0) 1 else 0))
        }
    }

    private fun text(value: String, sp: Float, color: Int) = TextView(this).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
    }

    private fun section(titleRes: Int) {
        content.addView(text(getString(titleRes), 15f, getProperPrimaryColor()).apply {
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, dp(20), 0, dp(6))
        })
    }

    private fun row(label: String, value: String) {
        val textColor = getProperTextColor()
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(4))
        }
        line.addView(text(label, 15f, textColor), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        line.addView(text(value, 15f, textColor).apply { gravity = Gravity.END })
        content.addView(line)
    }

    /** 一條長條：名稱、長條（照比例）、數字；可以點的會有點擊效果 */
    private fun bar(
        label: String,
        count: Int,
        max: Int,
        color: Int,
        valueText: String = numbers.format(count),
        labelWidth: Int = 72,
        valueWidth: Int = 64,
        onClick: (() -> Unit)? = null,
    ) {
        val textColor = getProperTextColor()
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (onClick != null) 44 else 32)
            if (onClick != null) {
                val attrs = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackground))
                background = attrs.getDrawable(0)
                attrs.recycle()
                setOnClickListener { onClick() }
                contentDescription = "$label $valueText"
            }
        }
        line.addView(text(label, 14f, textColor).apply {
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }, LinearLayout.LayoutParams(dp(labelWidth), ViewGroup.LayoutParams.WRAP_CONTENT))

        val fraction = if (max > 0) count.toFloat() / max else 0f
        val track = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val fill = View(this).apply {
            background = GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(3).toFloat()
            }
        }
        track.addView(fill, LinearLayout.LayoutParams(0, dp(12), fraction.coerceAtLeast(0.01f)))
        track.addView(View(this), LinearLayout.LayoutParams(0, dp(12), (1f - fraction).coerceAtLeast(0f)))
        line.addView(track, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(8)
            marginEnd = dp(8)
        })
        // 數字欄固定寬度，同一區的長條才會從同一個地方開始、到同一個地方結束
        line.addView(text(valueText, 14f, textColor).apply {
            gravity = Gravity.END
            maxLines = 1
        }, LinearLayout.LayoutParams(dp(valueWidth), ViewGroup.LayoutParams.WRAP_CONTENT))
        content.addView(line)
    }
}

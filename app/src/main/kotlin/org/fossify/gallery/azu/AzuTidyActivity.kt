package org.fossify.gallery.azu

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.provider.MediaStore
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.request.RequestOptions
import org.fossify.commons.dialogs.ConfirmationDialog
import org.fossify.commons.extensions.deleteFiles
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getParentPath
import org.fossify.commons.extensions.isGif
import org.fossify.commons.extensions.isRawFast
import org.fossify.commons.extensions.isSvg
import org.fossify.commons.extensions.recycleBinPath
import org.fossify.commons.extensions.getProperBackgroundColor
import org.fossify.commons.extensions.getProperPrimaryColor
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.models.FileDirItem
import org.fossify.gallery.R
import org.fossify.gallery.activities.SimpleActivity
import org.fossify.gallery.activities.ViewPagerActivity
import org.fossify.gallery.extensions.config
import org.fossify.gallery.extensions.getFavoritePaths
import org.fossify.gallery.extensions.mediaDB
import org.fossify.gallery.extensions.azuForgetAppDatesOfGone
import org.fossify.gallery.extensions.movePathsInRecycleBin
import org.fossify.gallery.helpers.PATH
import org.fossify.gallery.helpers.TYPE_GIFS
import org.fossify.gallery.helpers.TYPE_IMAGES
import org.fossify.gallery.helpers.TYPE_RAWS
import org.fossify.gallery.helpers.TYPE_SVGS
import org.fossify.gallery.models.Medium
import java.io.File
import kotlin.math.abs

/**
 * Azu 相簿：「整理」— 相似照片清理、截圖整理。
 * - 只在使用者自己打開時才開始算；不連網、不用 AI（相似照片用縮圖的明暗特徵比對）。
 * - 選起來的照片一律丟進回收桶（之後可以在回收桶還原），不會永久刪除；回收桶關著時不讓刪。
 * - 照片的日期不會動（丟進回收桶、還原都保留原本的時間）。
 */
class AzuTidyActivity : SimpleActivity() {

    companion object {
        const val MODE_SIMILAR = 0
        const val MODE_SCREENSHOTS = 1
        private const val EXTRA_MODE = "azu_tidy_mode"

        /** 相似照片最多比對最新的幾張（太多會算很久） */
        private const val MAX_SIMILAR = 3000

        /** 連拍：前後兩張相差幾毫秒內、明暗特徵（共 128 個位元）差幾個以內算同一組 */
        private const val BURST_GAP_MS = 15 * 60 * 1000L
        private const val BURST_BITS = 20

        /** 一組連拍從第一張到最後一張最多相隔多久（不然慢慢變化的一串照片會一路串成一大組） */
        private const val BURST_SPAN_MS = 30 * 60 * 1000L

        /** 一組連拍在這個時間內拍完才幫忙預先勾選；拍得比較久的（例如活動現場）讓使用者自己挑 */
        private const val PRESELECT_SPAN_MS = 5 * 60 * 1000L

        /** 不管拍攝時間，幾乎一模一樣（重複存的檔）算同一組 */
        private const val DUPLICATE_BITS = 6

        /** 整體亮度（0～255）差太多就不算相似 */
        private const val MAX_MEAN_DIFF = 20

        /** 明暗起伏（0～255 的標準差）比這小的圖（幾乎純色）特徵不可靠，不拿來比 */
        private const val MIN_CONTRAST = 6

        /** 截圖交給「截圖整理」，不放進相似照片（不同對話的截圖長得很像，容易誤判） */
        private val SCREENSHOT_WORDS = listOf("screenshot", "screen_shot", "截圖", "截屏")

        private const val PREFS = "azu_tidy"
        private const val PREF_SCREENSHOT_DAYS = "screenshot_days"
        private const val DAY_MS = 24L * 60 * 60 * 1000

        fun start(activity: Activity, mode: Int) {
            activity.startActivity(Intent(activity, AzuTidyActivity::class.java).putExtra(EXTRA_MODE, mode))
        }

        /** 主畫面選單「整理」：選要整理什麼 */
        fun showChooser(activity: Activity) {
            val items = arrayOf(activity.getString(R.string.azu_tidy_similar), activity.getString(R.string.azu_tidy_screenshots))
            androidx.appcompat.app.AlertDialog.Builder(activity)
                .setTitle(R.string.azu_tidy)
                .setItems(items) { _, which -> start(activity, if (which == 0) MODE_SIMILAR else MODE_SCREENSHOTS) }
                .setNegativeButton(org.fossify.commons.R.string.cancel, null)
                .show()
        }
    }

    /** storeDated：媒體庫有拍攝時間（沒有的話 time 是修改時間，不能拿來判斷連拍） */
    private class Photo(val path: String, val time: Long, val size: Long, val pixels: Long, val favorite: Boolean, val storeDated: Boolean = true)

    /** 縮圖特徵：左右相鄰比亮暗 64 位元、上下相鄰比亮暗 64 位元、平均亮度、明暗起伏 */
    private class Sig(val h: Long, val v: Long, val mean: Int, val contrast: Int) {
        fun distance(o: Sig): Int =
            if (abs(mean - o.mean) > MAX_MEAN_DIFF) Int.MAX_VALUE
            else java.lang.Long.bitCount(h xor o.h) + java.lang.Long.bitCount(v xor o.v)

        /**
         * 純色、只有橫條或直條的圖（漫畫空白頁、條紋圖）特徵幾乎都一樣，比了只會誤判，不拿來比。
         * 一般照片左右、上下都會有明暗變化。
         */
        fun reliable() = contrast >= MIN_CONTRAST && h != 0L && v != 0L

        fun encode() = "${h.toULong().toString(16)}|${v.toULong().toString(16)}|$mean|$contrast"

        companion object {
            fun decode(parts: List<String>): Sig? {
                if (parts.size != 4) return null
                return Sig(
                    parts[0].toULongOrNull(16)?.toLong() ?: return null,
                    parts[1].toULongOrNull(16)?.toLong() ?: return null,
                    parts[2].toIntOrNull() ?: return null,
                    parts[3].toIntOrNull() ?: return null
                )
            }
        }
    }

    /** 清單裡的一列：標題（一組的開頭）或一張照片 */
    private class Row(val title: String?, val photo: Photo?, val group: Int)

    private var mode = MODE_SIMILAR
    private val rows = ArrayList<Row>()
    private val groups = ArrayList<List<Photo>>()
    private val selected = LinkedHashSet<String>()

    /** 不預先勾選的組（拍了比較久的連拍）：用 identity 比，同內容的兩組也分得開 */
    private val manualGroups = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<List<Photo>, Boolean>())
    private var loading = true
    private var deleting = false

    private lateinit var status: TextView
    private lateinit var list: RecyclerView
    private lateinit var action: TextView
    private val adapter = TidyAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        mode = intent.getIntExtra(EXTRA_MODE, MODE_SIMILAR)
        val textColor = getProperTextColor()
        val primary = getProperPrimaryColor()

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
            setText(if (mode == MODE_SIMILAR) R.string.azu_tidy_similar else R.string.azu_tidy_screenshots)
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
        }
        top.addView(back, LinearLayout.LayoutParams(dp(56), dp(56)))
        top.addView(title, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (mode == MODE_SCREENSHOTS) {
            // 點子 12/25 B6：多久以前的截圖先勾起來，可以切 7／30／90 天，記住選擇
            val days = TextView(this).apply {
                setTextColor(primary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setPadding(dp(16), dp(16), dp(16), dp(16))
                text = getString(R.string.azu_tidy_days_button, screenshotDays())
                setOnClickListener { chooseScreenshotDays(this) }
            }
            top.addView(days, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        status = TextView(this).apply {
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(16), dp(4), dp(16), dp(12))
            setText(R.string.azu_tidy_loading)
        }

        list = RecyclerView(this).apply {
            val grid = GridLayoutManager(this@AzuTidyActivity, 4)
            grid.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                override fun getSpanSize(position: Int) = if (rows.getOrNull(position)?.photo == null) 4 else 1
            }
            layoutManager = grid
            adapter = this@AzuTidyActivity.adapter
            clipToPadding = false
        }

        action = TextView(this).apply {
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setBackgroundColor(primary)
            minHeight = dp(56)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            setOnClickListener { confirmDelete() }
        }
        val bottom = FrameLayout(this).apply { addView(action) }

        root.addView(top, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(status, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(bottom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        setContentView(root)
        setupEdgeToEdge(padTopSystem = listOf(top), padBottomSystem = listOf(bottom))

        updateAction()
        load()
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun screenshotDays(): Int =
        AzuTidyRules.screenshotDays(getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(PREF_SCREENSHOT_DAYS, AzuTidyRules.DEFAULT_SCREENSHOT_DAYS))

    private fun chooseScreenshotDays(button: TextView) {
        if (loading || deleting) return
        val options = AzuTidyRules.SCREENSHOT_DAY_CHOICES
        val current = options.indexOf(screenshotDays())
        val labels = options.map { getString(R.string.azu_tidy_days_button, it) }.toTypedArray()
        androidx.appcompat.app.AlertDialog.Builder(this)
            .setTitle(R.string.azu_tidy_days_title)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                dialog.dismiss()
                val days = options[which]
                if (days == screenshotDays()) return@setSingleChoiceItems
                getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(PREF_SCREENSHOT_DAYS, days).apply()
                button.text = getString(R.string.azu_tidy_days_button, days)
                status.setText(R.string.azu_tidy_loading)
                load()
            }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .show()
    }

    // ===== 載入 =====

    private fun load() {
        loading = true
        ensureBackgroundThread {
            val result = try {
                if (mode == MODE_SIMILAR) findSimilar() else findScreenshots()
            } catch (e: Exception) {
                emptyList()
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                loading = false
                showGroups(result)
            }
        }
    }

    private fun progress(done: Int, total: Int) {
        runOnUiThread { if (!isDestroyed) status.text = getString(R.string.azu_tidy_progress, done, total) }
    }

    /** 系統媒體庫裡的照片（不含上鎖、隱藏、排除的資料夾）。where 是額外條件 */
    private fun queryPhotos(where: String?, args: Array<String>?, limit: Int): List<Photo> {
        val photos = ArrayList<Photo>()
        val favorites = try {
            getFavoritePaths().map { it.lowercase() }.toHashSet()
        } catch (e: Exception) {
            HashSet()
        }
        val columns = arrayOf(
            MediaStore.Images.Media.DATA, MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_MODIFIED,
            MediaStore.Images.Media.SIZE, MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT
        )
        contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns, where, args, "${MediaStore.Images.Media.DATE_MODIFIED} DESC")?.use { c ->
            while (c.moveToNext() && photos.size < limit) {
                val path = c.getString(0) ?: continue
                if (!AzuVirtualFolders.isVisiblePath(this, path)) continue
                val file = File(path)
                if (!file.isFile) continue
                var time = if (c.isNull(1)) 0L else c.getLong(1)
                val storeDated = time > 0L
                if (time <= 0L) time = c.getLong(2) * 1000L
                val pixels = c.getLong(4) * c.getLong(5)
                photos.add(Photo(path, time, file.length(), pixels, path.lowercase() in favorites, storeDated))
            }
        }
        return photos
    }

    private fun findScreenshots(): List<List<Photo>> {
        val like = "LOWER(${MediaStore.Images.Media.DATA}) LIKE ?"
        val photos = queryPhotos(
            "$like OR $like OR $like OR $like",
            arrayOf("%screenshot%", "%screen_shot%", "%截圖%", "%截屏%"),
            Int.MAX_VALUE
        ).filterNot { AzuTidyRules.inMangaAppFolder(it.path) }.sortedByDescending { it.time }
        val limit = System.currentTimeMillis() - screenshotDays() * DAY_MS
        return listOf(photos.filter { it.time < limit }, photos.filter { it.time >= limit })
    }

    private fun findSimilar(): List<List<Photo>> {
        // 點子 12/25 A1：漫畫 App 的資料夾（Pictures/Mihon）、看本看過的資料夾、放漫畫壓縮檔的資料夾都不拿來比
        val readFolders = AzuTidyRules.readFolders(ComicReaderActivity.progressKeys(this))
        val archiveFolders = HashMap<String, Boolean>()
        val hasArchives: (String) -> Boolean = { folder ->
            archiveFolders.getOrPut(folder) {
                try {
                    File(folder).listFiles { file -> AzuBookArchive.isArchive(file) }?.isNotEmpty() == true
                } catch (e: Exception) {
                    false
                }
            }
        }
        val photos = queryPhotos(null, null, MAX_SIMILAR).filter { photo ->
            val lower = photo.path.lowercase()
            !lower.endsWith(".gif") && !lower.endsWith(".svg") && SCREENSHOT_WORDS.none { lower.contains(it) } &&
                !AzuTidyRules.excluded(photo.path, readFolders, hasArchives)
        }
        // 有沒有相機寫的拍攝日期：媒體庫沒有就沒有；媒體庫有的再看 EXIF（舊手機會拿修改時間填），只對可能成組的才讀
        val datedCache = HashMap<String, Boolean>()
        fun dated(photo: Photo): Boolean = photo.storeDated && datedCache.getOrPut(photo.path) { hasCameraDate(photo.path) }
        val cache = HashCache(this)
        val hashes = HashMap<String, Sig>()
        photos.forEachIndexed { index, photo ->
            if (isDestroyed) return emptyList()
            val file = File(photo.path)
            val sig = cache.get(photo.path, file) ?: signature(photo.path)?.also { cache.put(photo.path, file, it) }
            if (sig != null && sig.reliable()) hashes[photo.path] = sig
            if (index % 10 == 0) progress(index, photos.size)
        }
        cache.save()

        val sorted = photos.filter { hashes.containsKey(it.path) }.sortedBy { it.time }
        val result = ArrayList<List<Photo>>()
        val grouped = HashSet<String>()

        // 1. 連拍：照時間排，跟上一張時間接近、而且跟「這組第一張」樣子接近才放同一組，整組最多 30 分鐘。
        //    只跟上一張比的話，慢慢變化的一串照片會一路串下去，第一張和最後一張根本不像
        var current = ArrayList<Photo>()
        fun closeGroup() {
            if (current.size < 2) return
            result.add(current)
            if (!AzuTidyRules.canPreselect(current.all { dated(it) }, current.last().time - current.first().time, PRESELECT_SPAN_MS)) {
                manualGroups.add(current)
            }
        }
        for (photo in sorted) {
            val first = current.firstOrNull()
            val last = current.lastOrNull()
            if (first != null && last != null && abs(photo.time - last.time) <= BURST_GAP_MS &&
                abs(photo.time - first.time) <= BURST_SPAN_MS &&
                hashes[photo.path]!!.distance(hashes[first.path]!!) <= BURST_BITS &&
                AzuTidyRules.canBurst(dated(first), dated(photo))
            ) {
                current.add(photo)
            } else {
                closeGroup()
                current = arrayListOf(photo)
            }
        }
        closeGroup()
        result.forEach { g -> g.forEach { grouped.add(it.path) } }

        // 2. 重複的檔：不管時間，幾乎一模一樣的
        val rest = sorted.filter { it.path !in grouped }
        val used = BooleanArray(rest.size)
        for (i in rest.indices) {
            if (used[i]) continue
            val group = arrayListOf(rest[i])
            val hi = hashes[rest[i].path]!!
            for (j in i + 1 until rest.size) {
                if (!used[j] && hi.distance(hashes[rest[j].path]!!) <= DUPLICATE_BITS) {
                    used[j] = true
                    group.add(rest[j])
                }
            }
            if (group.size >= 2) {
                result.add(group)
                // 沒有拍攝日期的（下載、複製來的圖）只列出來，不先勾
                if (!group.all { dated(it) }) manualGroups.add(group)
            }
        }
        return result.sortedByDescending { g -> g.maxOf { it.time } }
    }

    /** EXIF 裡有相機寫的拍攝時間（DateTimeOriginal／DateTimeDigitized） */
    private fun hasCameraDate(path: String): Boolean = try {
        val exif = androidx.exifinterface.media.ExifInterface(path)
        !exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME_ORIGINAL).isNullOrBlank() ||
            !exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME_DIGITIZED).isNullOrBlank()
    } catch (e: Exception) {
        false
    }

    /**
     * 明暗特徵：縮成 9×9 灰階，左右相鄰、上下相鄰各比一次亮暗（各 64 位元），再加平均亮度和明暗起伏。
     * 只比左右的話，橫條紋的圖（漫畫頁、清單截圖）跟全黑的圖特徵會一樣，所以上下也要比。
     */
    private fun signature(path: String): Sig? = try {
        val target = Glide.with(applicationContext).asBitmap().load(File(path))
            .apply(RequestOptions().diskCacheStrategy(DiskCacheStrategy.NONE).skipMemoryCache(true))
            .submit(64, 64)
        val bitmap = target.get()
        val small = Bitmap.createScaledBitmap(bitmap, 9, 9, true)
        val g = Array(9) { y -> IntArray(9) { x -> gray(small.getPixel(x, y)) } }
        if (small != bitmap) small.recycle()
        Glide.with(applicationContext).clear(target)
        var h = 0L
        var v = 0L
        var bit = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                if (g[y][x] > g[y][x + 1]) h = h or (1L shl bit)
                if (g[y][x] > g[y + 1][x]) v = v or (1L shl bit)
                bit++
            }
        }
        val all = g.flatMap { it.asList() }
        val mean = all.average()
        val contrast = kotlin.math.sqrt(all.sumOf { (it - mean) * (it - mean) } / all.size)
        Sig(h, v, mean.toInt(), contrast.toInt())
    } catch (e: Exception) {
        null
    }

    /** 灰階 0～255 */
    private fun gray(c: Int) = (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000

    /** 算過的明暗特徵存起來，下次打開快很多（照片大小或修改時間變了就重算） */
    private class HashCache(context: Context) {
        private val file = File(context.filesDir, "azu_similar_hashes.tsv")
        private val map = HashMap<String, String>()
        private var changed = false

        init {
            try {
                if (file.isFile) file.forEachLine { line ->
                    val tab = line.indexOf('\t')
                    if (tab > 0) map[line.substring(0, tab)] = line.substring(tab + 1)
                }
            } catch (_: Exception) {
            }
        }

        private fun stamp(f: File) = "${f.length()}:${f.lastModified()}"

        // 一行：路徑 \t 大小:修改時間|特徵（舊格式的行會被當成沒算過，重新算）
        fun get(path: String, f: File): Sig? {
            val parts = (map[path] ?: return null).split('|')
            if (parts.size != 5 || parts[0] != stamp(f)) return null
            return Sig.decode(parts.drop(1))
        }

        fun put(path: String, f: File, sig: Sig) {
            map[path] = "${stamp(f)}|${sig.encode()}"
            changed = true
        }

        fun save() {
            if (!changed) return
            try {
                file.bufferedWriter().use { w ->
                    map.entries.filter { File(it.key).isFile }.forEach { w.write(it.key); w.write("\t"); w.write(it.value); w.newLine() }
                }
            } catch (_: Exception) {
            }
        }
    }

    // ===== 顯示 =====

    /**
     * keepSelection：不是 null 時保留使用者原本的勾選（丟完一批、照片在別處被刪掉之後重畫清單用），不重新預先勾選。
     */
    private fun showGroups(result: List<List<Photo>>, keepSelection: Set<String>? = null) {
        groups.clear()
        rows.clear()
        selected.clear()
        if (keepSelection != null) {
            val present = result.flatten().map { it.path }.toHashSet()
            selected.addAll(keepSelection.filter { it in present })
        }
        val preselect = keepSelection == null
        if (mode == MODE_SIMILAR) {
            result.forEachIndexed { index, group ->
                groups.add(group)
                // 每組留一張：「我的最愛」優先，再來是解析度最高的，一樣的話留檔案最大的；其他先勾起來。
                // 最愛一律不預先勾；拍了比較久的連拍整組都不預先勾，讓使用者自己挑
                val keep = group.maxWith(compareBy<Photo> { it.favorite }.thenBy { it.pixels }.thenBy { it.size })
                val auto = preselect && group !in manualGroups
                rows.add(Row(getString(R.string.azu_tidy_group_title, group.size), null, index))
                group.forEach { photo ->
                    rows.add(Row(null, photo, index))
                    if (auto && photo !== keep && !photo.favorite) selected.add(photo.path)
                }
            }
            status.text = if (groups.isEmpty()) getString(R.string.azu_tidy_similar_none) else getString(R.string.azu_tidy_similar_found, groups.size)
        } else {
            val old = result.getOrElse(0) { emptyList() }
            val recent = result.getOrElse(1) { emptyList() }
            groups.add(old)
            groups.add(recent)
            if (old.isNotEmpty()) {
                rows.add(Row(getString(R.string.azu_tidy_screenshots_old, screenshotDays(), old.size), null, 0))
                // 舊截圖先勾起來（我的最愛除外）
                old.forEach { rows.add(Row(null, it, 0)); if (preselect && !it.favorite) selected.add(it.path) }
            }
            if (recent.isNotEmpty()) {
                rows.add(Row(getString(R.string.azu_tidy_screenshots_recent, screenshotDays(), recent.size), null, 1))
                recent.forEach { rows.add(Row(null, it, 1)) }
            }
            status.text = if (old.isEmpty() && recent.isEmpty()) getString(R.string.azu_tidy_screenshots_none) else getString(R.string.azu_tidy_screenshots_hint, screenshotDays())
        }
        adapter.notifyDataSetChanged()
        updateAction()
    }

    private fun updateAction() {
        val count = selected.size
        action.text = if (loading) getString(R.string.azu_tidy_loading) else getString(R.string.azu_tidy_move_to_bin, count)
        action.isEnabled = !loading && !deleting && count > 0
        action.alpha = if (action.isEnabled) 1f else 0.4f
    }

    private fun toggle(path: String) {
        if (!selected.remove(path)) selected.add(path)
        updateAction()
    }

    /** 點標題：這一組全選／全不選 */
    private fun toggleGroup(group: Int) {
        val paths = groups.getOrNull(group)?.map { it.path } ?: return
        if (paths.all { it in selected }) selected.removeAll(paths.toSet()) else selected.addAll(paths)
        adapter.notifyDataSetChanged()
        updateAction()
    }

    private fun open(path: String) {
        startActivity(Intent(this, ViewPagerActivity::class.java).putExtra(PATH, path))
    }

    // ===== 丟進回收桶 =====

    private fun confirmDelete() {
        if (selected.isEmpty() || deleting) return
        if (!config.useRecycleBin) {
            // 整理只會丟進回收桶，回收桶關著就不刪（不會直接永久刪除）
            ConfirmationDialog(this, getString(R.string.azu_tidy_bin_off), 0, org.fossify.commons.R.string.ok, 0) {}
            return
        }
        // 每一組都全選的話，提醒一下（整組都會不見）
        val wholeGroup = mode == MODE_SIMILAR && groups.any { g -> g.isNotEmpty() && g.all { it.path in selected } }
        val message = getString(R.string.azu_tidy_confirm, selected.size) +
            if (wholeGroup) "\n\n" + getString(R.string.azu_tidy_confirm_whole_group) else ""
        ConfirmationDialog(this, message, 0, org.fossify.commons.R.string.yes, org.fossify.commons.R.string.no) { moveToBin() }
    }

    private fun moveToBin() {
        val chosen = ArrayList(selected)
        val photos = groups.flatten().associateBy { it.path }
        deleting = true
        updateAction()
        ensureBackgroundThread {
            // 清單載入之後，照片可能已經在別的地方被刪掉、改名：只處理還在的，其他從清單拿掉
            val paths = ArrayList(chosen.filter { File(it).isFile })
            val missing = chosen.filter { it !in paths }.toHashSet()
            // 回收桶畫面只列相簿資料庫裡有紀錄的照片。整理是直接從系統媒體庫抓的，沒有紀錄的先補一筆，丟進去之後才看得到、救得回來
            val known = HashMap<String, Set<String>>()
            paths.forEach { ensureMediaRecord(it, photos[it], known) }
            if (paths.isEmpty()) {
                runOnUiThread { finishMove(emptyList(), missing, false) }
                return@ensureBackgroundThread
            }
            movePathsInRecycleBin(paths) { allCopied ->
                // 只刪「回收桶裡已經有完整一份」的原檔；複製失敗的原檔不動，不會變成半刪
                val copied = paths.filter { inRecycleBin(it) }
                if (copied.isEmpty()) {
                    runOnUiThread { finishMove(emptyList(), missing, true) }
                    return@movePathsInRecycleBin
                }
                deleteFiles(copied.map { FileDirItem(it, it.getFilenameFromPath()) }) { ok ->
                    val moved = copied.filter { !File(it).exists() }
                    // azu27 審查（Claude 第 2 項）：原檔確定刪掉了才清 App 日期表那筆（刪除失敗、按取消的不清）
                    ensureBackgroundThread { azuForgetAppDatesOfGone(moved) }
                    runOnUiThread { finishMove(moved, missing, !allCopied || !ok || moved.size < copied.size) }
                }
            }
        }
    }

    private fun finishMove(moved: List<String>, missing: Set<String>, failed: Boolean) {
        if (isDestroyed) return
        deleting = false
        if (missing.isNotEmpty()) toast(getString(R.string.azu_tidy_missing, missing.size))
        if (failed) toast(org.fossify.commons.R.string.unknown_error_occurred)
        removeFromList(moved.toHashSet() + missing)
        // 點子 12/25 B3：丟完幾秒內可以按「復原」把這一批放回去（原本只跳「已移到回收桶」）
        if (moved.isNotEmpty()) {
            AzuUndoBin.offer(this, list, moved) {
                status.setText(R.string.azu_tidy_loading)
                load()
            }
        }
    }

    /** 把這些照片從清單拿掉，其他照片的勾選照舊 */
    private fun removeFromList(gone: Set<String>) {
        val left = groups.map { g -> g.filter { it.path !in gone } }
        showGroups(if (mode == MODE_SIMILAR) left.filter { it.size >= 2 } else left, selected - gone)
    }

    /** 回收桶裡已經有一份大小一樣的 */
    private fun inRecycleBin(path: String): Boolean {
        val copy = File(recycleBinPath, path)
        return copy.isFile && copy.length() == File(path).length()
    }

    /** 相簿資料庫沒有這張照片的紀錄就補一筆（known：每個資料夾已經有紀錄的路徑，查過就記著） */
    private fun ensureMediaRecord(path: String, photo: Photo?, known: HashMap<String, Set<String>>) {
        try {
            val parent = path.getParentPath()
            val inFolder = known.getOrPut(parent) { mediaDB.getMediaFromPath(parent).map { it.path.lowercase() }.toHashSet() }
            if (path.lowercase() in inFolder) return
            val file = File(path)
            val type = when {
                path.isRawFast() -> TYPE_RAWS
                path.isSvg() -> TYPE_SVGS
                path.isGif() -> TYPE_GIFS
                else -> TYPE_IMAGES
            }
            mediaDB.insert(
                Medium(
                    null, file.name, path, parent, file.lastModified(), photo?.time ?: file.lastModified(),
                    file.length(), type, 0, photo?.favorite == true, 0L, 0L
                )
            )
        } catch (ignored: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        // 從這裡點進看圖頁，可能在那邊刪掉、改名了：回來時把不在的照片從清單拿掉
        if (loading || deleting || groups.isEmpty()) return
        val paths = groups.flatten().map { it.path }
        ensureBackgroundThread {
            val gone = paths.filter { !File(it).isFile }.toHashSet()
            if (gone.isNotEmpty()) runOnUiThread { if (!isDestroyed && !deleting) removeFromList(gone) }
        }
    }

    // ===== 清單 =====

    /** 正方形的格子 */
    private class SquareFrame(context: Context) : FrameLayout(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) = super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }

    private inner class TidyAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = rows.size
        override fun getItemViewType(position: Int) = if (rows[position].photo == null) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            if (viewType == 0) {
                val header = TextView(parent.context).apply {
                    setTextColor(getProperPrimaryColor())
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setPadding(dp(16), dp(16), dp(16), dp(8))
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                return object : RecyclerView.ViewHolder(header) {}
            }
            val cell = SquareFrame(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setPadding(dp(1), dp(1), dp(1), dp(1))
            }
            val image = ImageView(parent.context).apply { scaleType = ImageView.ScaleType.CENTER_CROP; id = View.generateViewId() }
            val dim = View(parent.context).apply { setBackgroundColor(0x88000000.toInt()) }
            val check = ImageView(parent.context).apply {
                setImageResource(org.fossify.commons.R.drawable.ic_check_circle_vector)
                setColorFilter(getProperPrimaryColor())
                setBackgroundResource(org.fossify.commons.R.drawable.circle_background)
                background?.setTint(Color.WHITE)
            }
            val keep = TextView(parent.context).apply {
                setText(R.string.azu_tidy_keep)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setBackgroundColor(0xCC2E7D32.toInt())
                setPadding(dp(6), dp(2), dp(6), dp(2))
            }
            cell.addView(image, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            cell.addView(dim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            cell.addView(check, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.TOP or Gravity.END).apply { setMargins(dp(6), dp(6), dp(6), dp(6)) })
            cell.addView(keep, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
            return object : RecyclerView.ViewHolder(cell) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val row = rows[position]
            if (row.photo == null) {
                (holder.itemView as TextView).apply {
                    text = row.title
                    setOnClickListener { toggleGroup(row.group) }
                }
                return
            }
            val cell = holder.itemView as ViewGroup
            val image = cell.getChildAt(0) as ImageView
            val dim = cell.getChildAt(1)
            val check = cell.getChildAt(2)
            val keep = cell.getChildAt(3)
            val path = row.photo.path
            Glide.with(this@AzuTidyActivity).load(File(path)).centerCrop().into(image)
            fun bindState() {
                val on = path in selected
                dim.visibility = if (on) View.VISIBLE else View.GONE
                check.visibility = if (on) View.VISIBLE else View.GONE
                keep.visibility = if (!on && mode == MODE_SIMILAR) View.VISIBLE else View.GONE
            }
            bindState()
            cell.setOnClickListener {
                toggle(path)
                bindState()
            }
            cell.setOnLongClickListener {
                open(path)
                true
            }
        }
    }
}

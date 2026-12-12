package org.fossify.gallery.azu

import android.content.Context
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import org.fossify.gallery.R
import org.fossify.gallery.extensions.config
import java.io.File
import java.util.Calendar

/**
 * Azu 相簿：資料夾清單裡兩個「虛擬資料夾」（跟「我的最愛」一樣，不是真的資料夾）。
 * - 最近編輯：在阿梓相簿編輯器存過的照片，最新編輯的在最上面。
 *   編輯時間另外記在 App 自己的資料裡，照片檔本身和它的日期完全不動。
 * - 去年今天：往年同一天拍的照片（看拍攝日期）。
 *
 * 兩個都不列出上鎖、隱藏、排除的資料夾裡的照片。
 */
object AzuVirtualFolders {
    const val RECENT_EDITS = "azu_recent_edits"
    const val ON_THIS_DAY = "azu_on_this_day"

    /** 標籤：有標籤的照片都算在這格；點下去不是看照片，是列出每個標籤（見 MainActivity.itemClicked） */
    const val TAGS = "azu_tags"

    /** 看圖頁要知道是從哪個虛擬資料夾點進來的（左右滑才會照同一個清單） */
    const val EXTRA_DIRECTORY = "azu_virtual_directory"

    private const val MAX_RECENT = 500
    private const val MAX_ON_THIS_DAY = 1000
    private const val PREFS = "azu_recent_edits"
    private const val SETTINGS = "azu_settings"
    private const val SHOW_ON_THIS_DAY = "show_on_this_day"
    private const val PINNED_ONCE = "virtual_folders_pinned"
    private const val TAGS_PINNED_ONCE = "tags_folder_pinned"

    /** azu23：漫畫檔（手機裡的漫畫壓縮檔）。點下去是開「漫畫檔」畫面，格子裡的檔案是每本的封面小圖（只用來算本數、當格子封面） */
    const val COMICS = "azu_comics"

    fun isVirtual(path: String?) = path == RECENT_EDITS || path == ON_THIS_DAY || path == TAGS || path == COMICS

    fun name(context: Context, path: String): String? = when (path) {
        RECENT_EDITS -> context.getString(R.string.azu_recent_edits)
        ON_THIS_DAY -> context.getString(R.string.azu_on_this_day)
        TAGS -> context.getString(R.string.azu_tags)
        COMICS -> context.getString(R.string.azu_comics)
        else -> null
    }

    fun showOnThisDay(context: Context) =
        context.applicationContext.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).getBoolean(SHOW_ON_THIS_DAY, true)

    fun setShowOnThisDay(context: Context, show: Boolean) {
        context.applicationContext.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE).edit().putBoolean(SHOW_ON_THIS_DAY, show).apply()
    }

    /** 第一次有這兩個資料夾時，跟「我的最愛」一樣釘在最上面（之後使用者可以自己取消釘選） */
    fun pinOnce(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(SETTINGS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(PINNED_ONCE, false)) {
            context.config.addPinnedFolders(hashSetOf(RECENT_EDITS, ON_THIS_DAY))
            prefs.edit().putBoolean(PINNED_ONCE, true).apply()
        }
        // 「標籤」是 12/05 才加的，舊使用者另外釘一次
        if (!prefs.getBoolean(TAGS_PINNED_ONCE, false)) {
            context.config.addPinnedFolders(hashSetOf(TAGS))
            prefs.edit().putBoolean(TAGS_PINNED_ONCE, true).apply()
        }
    }

    /** 虛擬資料夾裡的檔案（給 MediaFetcher 用；還要再經過一般的類型篩選） */
    fun files(context: Context, path: String): ArrayList<File> = when (path) {
        RECENT_EDITS -> ArrayList(recentEdits(context).map { File(it.first) })
        ON_THIS_DAY -> if (showOnThisDay(context)) ArrayList(onThisDay(context).map { File(it) }) else ArrayList()
        TAGS -> ArrayList(AzuTags.taggedPaths(context).filter { visible(context, it) && File(it).isFile }.map { File(it) })
        COMICS -> AzuComics.coverFiles(context)
        else -> ArrayList()
    }

    // ===== 最近編輯 =====

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(path: String): String = try {
        File(path).canonicalPath
    } catch (e: Exception) {
        File(path).absolutePath
    }

    private fun print(file: File) = "${file.length()}:${file.lastModified() / 1000}"

    // 記錄格式：「編輯時間（毫秒）|大小:修改時間（秒）」，後半段是照片改名、搬走之後認回來用的
    private fun encode(time: Long, file: File) = "$time|${print(file)}"

    private fun editTime(value: String?): Long = value?.substringBefore('|')?.toLongOrNull() ?: 0L

    /** 編輯器存檔成功後呼叫（覆蓋存檔、儲存副本都算）。只記在手機上，不動照片 */
    @Synchronized
    fun recordEdit(context: Context, path: String) {
        val file = File(path)
        if (!file.isFile) return
        val p = prefs(context)
        val editor = p.edit().putString(key(path), encode(System.currentTimeMillis(), file))
        val all = p.all
        if (all.size >= MAX_RECENT) {
            // 太舊的清掉
            all.entries.sortedBy { editTime(it.value as? String) }.take(all.size - MAX_RECENT + 1).forEach { editor.remove(it.key) }
        }
        editor.apply()
    }

    /** 這張照片的編輯時間；沒編輯過回傳 0 */
    fun editTimeOf(context: Context, path: String): Long = editTime(prefs(context).getString(key(path), null))

    /**
     * 最近編輯的照片（新的在前）：[路徑, 編輯時間]。
     * 找不到的照片先用「大小＋修改時間」在系統媒體庫找找看是不是改名、搬走了；找不到就從清單移掉。
     */
    @Synchronized
    fun recentEdits(context: Context): List<Pair<String, Long>> {
        val p = prefs(context)
        val all = p.all
        if (all.isEmpty()) return emptyList()
        val result = ArrayList<Pair<String, Long>>()
        val editor = p.edit()
        var changed = false
        var missing: MutableMap<String, String>? = null
        for ((path, raw) in all) {
            val value = raw as? String ?: continue
            if (File(path).isFile) {
                result.add(path to editTime(value))
            } else if (!volumeMounted(path)) {
                // 記憶卡暫時拔掉、還沒掛上：紀錄留著，只是這次不列出來（插回去就會再出現）
                continue
            } else {
                (missing ?: HashMap<String, String>().also { missing = it })[path] = value
            }
        }
        missing?.let { gone ->
            val known = result.map { it.first }.toHashSet()
            for ((oldPath, value) in gone) {
                editor.remove(oldPath)
                changed = true
                val newPath = relink(context, value.substringAfter('|', ""), known) ?: continue
                known.add(newPath)
                editor.putString(newPath, value)
                result.add(newPath to editTime(value))
            }
        }
        if (changed) editor.apply()
        return result.filter { visible(context, it.first) }.sortedByDescending { it.second }
    }

    /** 照片所在的儲存空間（內部、記憶卡、隨身碟）現在有沒有掛上 */
    private fun volumeMounted(path: String): Boolean = try {
        val state = Environment.getExternalStorageState(File(path))
        state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY
    } catch (e: Exception) {
        false
    }

    /** 在系統媒體庫找大小和修改時間都一樣的檔（只有一個才算） */
    private fun relink(context: Context, print: String, known: Set<String>): String? {
        val size = print.substringBefore(':').toLongOrNull() ?: return null
        val modified = print.substringAfter(':', "").toLongOrNull() ?: return null
        return try {
            val found = ArrayList<String>()
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.MediaColumns.DATA),
                "${MediaStore.MediaColumns.SIZE} = ? AND ${MediaStore.MediaColumns.DATE_MODIFIED} = ?",
                arrayOf(size.toString(), modified.toString()),
                null
            )?.use { c ->
                while (c.moveToNext() && found.size < 2) {
                    val path = c.getString(0) ?: continue
                    val k = key(path)
                    if (k !in known && File(k).isFile && File(k).length() == size) found.add(k)
                }
            }
            found.singleOrNull()
        } catch (e: Exception) {
            null
        }
    }

    // ===== 去年今天 =====

    /** 往年的今天（同月同日、年份比今年早）拍的照片和影片 */
    fun onThisDay(context: Context, now: Long = System.currentTimeMillis()): List<String> {
        val today = Calendar.getInstance().apply { timeInMillis = now }
        val result = ArrayList<Pair<String, Long>>()
        val c = Calendar.getInstance()
        try {
            context.contentResolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.MediaColumns.DATA, MediaStore.Images.ImageColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED),
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?)",
                arrayOf(
                    MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(),
                    MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()
                ),
                null
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val path = cursor.getString(0) ?: continue
                    var taken = if (cursor.isNull(1)) 0L else cursor.getLong(1)
                    if (taken <= 0L) taken = cursor.getLong(2) * 1000L
                    if (taken <= 0L) continue
                    c.timeInMillis = taken
                    if (!isOnThisDay(c, today)) continue
                    result.add(path to taken)
                }
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return result.filter { visible(context, it.first) && File(it.first).isFile }
            .sortedByDescending { it.second }
            .take(MAX_ON_THIS_DAY)
            .map { it.first }
    }

    /**
     * 「去年今天」：同月同日、年份比今年早。
     * 2/29 拍的照片在不是閏年的 2/28 也算，不然要等四年才看得到。
     */
    fun isOnThisDay(taken: Calendar, today: Calendar): Boolean {
        if (taken.get(Calendar.YEAR) >= today.get(Calendar.YEAR)) return false
        val month = taken.get(Calendar.MONTH)
        val day = taken.get(Calendar.DAY_OF_MONTH)
        if (month == today.get(Calendar.MONTH) && day == today.get(Calendar.DAY_OF_MONTH)) return true
        return month == Calendar.FEBRUARY && day == 29 &&
            today.get(Calendar.MONTH) == Calendar.FEBRUARY && today.get(Calendar.DAY_OF_MONTH) == 28 &&
            today.getActualMaximum(Calendar.DAY_OF_MONTH) == 28
    }

    // ===== 共用 =====

    /** 「整理」也用：上鎖、隱藏、排除的資料夾裡的照片不列出 */
    fun isVisiblePath(context: Context, path: String) = visible(context, path)

    private val nomediaCache = HashMap<String, Boolean>()
    private var nomediaCacheTime = 0L

    /**
     * 這個資料夾或它上面任何一層有 .nomedia（被隱藏）。跟原本相簿的判斷一樣：
     * 自己或上層被「加入」的資料夾不算隱藏。結果記 10 秒，一次列很多張照片時不用重複看檔案。
     */
    @Synchronized
    private fun inNomediaFolder(dir: String, included: Set<String>): Boolean {
        if (included.any { dir == it || dir.startsWith("$it/") }) return false
        val now = SystemClock.elapsedRealtime()
        if (now - nomediaCacheTime > 10_000L) {
            nomediaCache.clear()
            nomediaCacheTime = now
        }
        return hasNomedia(dir)
    }

    private fun hasNomedia(dir: String): Boolean {
        nomediaCache[dir]?.let { return it }
        val parent = File(dir).parent
        val hidden = File(dir, ".nomedia").exists() || (parent != null && parent.length > 1 && hasNomedia(parent))
        nomediaCache[dir] = hidden
        return hidden
    }

    /** 上鎖、隱藏、排除的資料夾裡的照片不列出 */
    private fun visible(context: Context, path: String): Boolean {
        val config = context.config
        val parent = File(path).parent ?: return false
        if (!config.shouldShowHidden && (path.contains("/.") || inNomediaFolder(parent, config.includedFolders))) return false
        if (config.isFolderProtected(parent)) return false
        if (config.excludedFolders.any { parent == it || parent.startsWith("$it/") }) return false
        if (parent.startsWith(context.filesDir.parent ?: context.filesDir.path)) return false   // 回收桶、App 自己的資料
        return true
    }
}

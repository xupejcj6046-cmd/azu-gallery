package org.fossify.gallery.azu

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.bumptech.glide.Glide
import com.bumptech.glide.signature.ObjectKey
import org.fossify.commons.extensions.getProperTextColor
import org.fossify.commons.extensions.handleLockedFolderOpening
import org.fossify.commons.extensions.hasPermission
import org.fossify.commons.helpers.PERMISSION_READ_STORAGE
import org.fossify.gallery.R
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Azu 相簿：手機裡的漫畫壓縮檔（zip／cbz、rar／cbr、7z／cb7）。
 * - 找檔案：跟系統的媒體庫要一次清單（只看副檔名），不一個一個資料夾去翻，所以照片很多的資料夾不會變慢。
 *   Android 11 以上要有「全部檔案存取權」才看得到壓縮檔；沒有就什麼都不列。
 * - 上鎖、隱藏、排除的資料夾裡的不列（跟其他虛擬資料夾同一套判斷）。
 * - 裡面沒有圖片的（備份檔、程式的 zip）不列：判斷結果跟封面一起記在快取（AzuBookCovers）。
 * - 主畫面的「漫畫檔」格子只用已經做好的封面，開 App 的當下不讀壓縮檔；封面在背景一本一本做（[refreshInBackground]）。
 */
object AzuComics {
    private val EXTENSIONS = AzuBookArchive.ARCHIVE_EXTENSIONS

    class Book(val file: File, val cover: File?, val pending: Boolean, val stamp: String = "")

    /** 看不看得到壓縮檔（Android 11 以上要全部檔案存取權，以下要讀取儲存空間） */
    fun canSeeArchives(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Environment.isExternalStorageManager() else context.hasPermission(PERMISSION_READ_STORAGE)

    /** 開「全部檔案存取權」的設定畫面 */
    fun openAccessSettings(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return
        try {
            activity.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, android.net.Uri.parse("package:${activity.packageName}")))
        } catch (e: Exception) {
            try {
                activity.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            } catch (ignored: Exception) {
            }
        }
    }

    /** 媒體庫裡所有副檔名是壓縮檔的（還沒判斷裡面有沒有圖） */
    fun scan(context: Context): List<File> {
        if (!canSeeArchives(context)) return emptyList()
        val column = MediaStore.Files.FileColumns.DATA
        val selection = EXTENSIONS.joinToString(" OR ") { "$column LIKE ?" }
        val args = EXTENSIONS.map { "%.$it" }.toTypedArray()
        val result = LinkedHashMap<String, File>()
        try {
            context.contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(column), selection, args, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val path = cursor.getString(0) ?: continue
                    if (path.substringAfterLast('.', "").lowercase() !in EXTENSIONS) continue
                    val file = File(path)
                    if (!file.isFile || file.name.startsWith('.')) continue
                    if (!AzuVirtualFolders.isVisiblePath(context, path)) continue
                    result.putIfAbsent(path.lowercase(), file)
                }
            }
        } catch (ignored: Exception) {
        }
        return result.values.toList()
    }

    /** 某個資料夾裡（只看這一層）的漫畫壓縮檔：資料夾上方的封面橫列用 */
    fun inFolder(context: Context, folder: String): List<File> {
        if (!canSeeArchives(context)) return emptyList()
        return File(folder).listFiles { file -> AzuBookArchive.isArchive(file) }
            ?.filter { AzuVirtualFolders.isVisiblePath(context, it.path) }
            ?.sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
            .orEmpty()
    }

    /** 列出要顯示的書（已知不是漫畫的拿掉）。只看快取、不讀壓縮檔；還沒做封面的 pending = true */
    fun books(context: Context, files: List<File>): List<Book> = files.mapNotNull { file ->
        val stamp = AzuBookCovers.stampOf(file)
        when (val auto = AzuBookCovers.cachedForStamp(context, stamp)) {
            AzuBookCovers.Auto.NotBook -> null
            is AzuBookCovers.Auto.Ready -> Book(file, AzuBookCovers.customCover(context, file.path) ?: auto.file, false, stamp)
            AzuBookCovers.Auto.Failed -> Book(file, AzuBookCovers.customCover(context, file.path), false, stamp)
            null -> Book(file, AzuBookCovers.customCover(context, file.path), true, stamp)
        }
    }

    /** 掃過整支手機的書：記下它們的封面是「正在用的」，清快取時不刪（只能傳整支手機的清單，不能傳某個資料夾的） */
    private fun allBooks(context: Context): List<Book> =
        books(context, scan(context)).also { list -> AzuBookCovers.markInUse(list.map { it.stamp }) }

    /**
     * 主畫面「漫畫檔」格子裡的檔案：每本一個封面檔（做好的才算，還沒做的等背景做完下次重新整理再出現）。
     * 這些是 App 快取裡的小圖，只拿來算本數和顯示格子封面；點格子是開「漫畫檔」畫面，不是看這些圖。
     */
    fun coverFiles(context: Context): ArrayList<File> =
        ArrayList(allBooks(context).filter { !it.pending }.mapNotNull { it.cover ?: AzuBookCovers.placeholder(context, it.file) })

    private val running = AtomicBoolean(false)
    private const val NOTIFY_MS = 15_000L
    @Volatile
    private var lastRun = 0L

    /**
     * 背景把還沒做封面的書一本一本做好（一次一本、一本最多 10 秒）。做好新的就呼叫 onChanged（在背景執行緒）：
     * 一邊做最多每 [NOTIFY_MS] 通知一次（主畫面每次都要重新整理整個資料夾清單），做完再通知一次。
     * 已經在跑、或 1 分鐘內跑過就不再跑（force 例外）。
     */
    fun refreshInBackground(context: Context, force: Boolean = false, onChanged: () -> Unit) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (!force && now - lastRun < 60_000L) return
        if (!running.compareAndSet(false, true)) return
        lastRun = now
        Thread {
            try {
                val pending = allBooks(app).filter { it.pending }
                var made = 0
                var notified = 0
                var lastNotify = System.currentTimeMillis()
                for (book in pending) {
                    val result = AzuBookCovers.autoForArchive(app, book.file, trimAfter = false)
                    if (result !is AzuBookCovers.Auto.NotBook) made++
                    if (made > notified && System.currentTimeMillis() - lastNotify >= NOTIFY_MS) {
                        notified = made
                        lastNotify = System.currentTimeMillis()
                        onChanged()
                    }
                }
                // azu27 審查（Codex 第 22 項）：掃過整支手機之後一律清一次（原本沒有新封面要做就不清，刪掉的漫畫的封面一直留著）
                AzuBookCovers.trimNow(app)
                if (made > notified) onChanged()
            } catch (ignored: Exception) {
            } finally {
                running.set(false)
            }
        }.apply { priority = Thread.MIN_PRIORITY; name = "azu-comic-covers" }.start()
    }

    /** 打開一本壓縮檔 */
    fun open(activity: Activity, file: File) {
        activity.handleLockedFolderOpening(file.parent.orEmpty()) { success ->
            if (success) activity.startActivity(Intent(activity, ComicReaderActivity::class.java).putExtra(ComicReaderActivity.EXTRA_ARCHIVE, file.path))
        }
    }

    // ---------- 畫面上的一本（「漫畫檔」畫面和資料夾上方橫列共用） ----------

    class Cell(val root: LinearLayout, val cover: ImageView, val title: TextView, val progress: TextView)

    fun makeCell(context: Context, width: Int): Cell {
        val density = context.resources.displayMetrics.density
        val coverHeight = (width * 1.42f).toInt()
        val textColor = context.getProperTextColor()
        val cover = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(0x22888888)
        }
        val title = TextView(context).apply {
            setTextColor(textColor)
            textSize = 12f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val progress = TextView(context).apply {
            setTextColor(textColor)
            alpha = 0.7f
            textSize = 11f
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (4 * density).toInt()
            setPadding(pad, pad, pad, pad)
            isClickable = true
            isFocusable = true
            background = ContextCompat.getDrawable(context, org.fossify.commons.R.drawable.ripple_all_corners)
            addView(FrameLayout(context).apply { addView(cover, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, coverHeight))
            addView(title, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = pad })
            addView(progress, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        return Cell(root, cover, title, progress)
    }

    fun bindCover(view: ImageView, cover: File?, width: Int) {
        if (cover == null) {
            Glide.with(view).clear(view)
            view.scaleType = ImageView.ScaleType.CENTER_INSIDE
            view.setImageResource(R.drawable.azu_ic_book)
            return
        }
        view.scaleType = ImageView.ScaleType.CENTER_CROP
        Glide.with(view).load(cover).signature(ObjectKey("${cover.path}:${cover.lastModified()}"))
            .override(width, (width * 1.42f).toInt()).centerCrop()
            .placeholder(R.drawable.azu_ic_book).error(R.drawable.azu_ic_book).into(view)
    }

    /** 「看到第幾頁／共幾頁」：最近看過的清單裡有才顯示 */
    fun progressText(context: Context, recent: Map<String, AzuRecentBooks.Book>, file: File): String {
        val book = recent[file.path] ?: return ""
        if (book.total <= 0) return ""
        return context.getString(R.string.azu_recent_books_progress, (book.page + 1).coerceAtMost(book.total), book.total)
    }
}

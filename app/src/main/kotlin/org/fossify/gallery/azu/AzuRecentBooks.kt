package org.fossify.gallery.azu

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.view.Gravity
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import com.bumptech.glide.Glide
import com.bumptech.glide.signature.ObjectKey
import org.fossify.commons.extensions.baseConfig
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.handleLockedFolderOpening
import org.fossify.commons.extensions.setupDialogStuff
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.commons.views.MyTextView
import org.fossify.gallery.R
import org.fossify.gallery.extensions.config
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Azu 相簿：最近看過的漫畫（看本模式開過的資料夾和漫畫壓縮檔）。
 * - 主畫面選單「打開漫畫檔」會先列出這份清單，點一下接著看；沒有紀錄時直接開選檔畫面。
 * - 只存在 App 自己的設定裡，最多 30 本。記的是：位置、名字、看到第幾頁、總共幾頁、最後看的時間。
 * - 上鎖的資料夾、隱藏的資料夾（相簿沒開「顯示隱藏的項目」時）裡的書不列出來；檔案不見了的也不列。
 * - 從選檔畫面選的檔案如果對不回路徑，會跟系統要「之後還能讀」的權限，清單才點得開；
 *   從清單擠掉、移除的時候把權限還回去；打不開的、或其實對得回路徑（改用路徑記）的，開完就還。
 *   只還「這裡自己拿的」權限（記在 [TAKEN]）：App 為了 SD 卡、隨身碟拿的資料夾權限絕對不碰，
 *   不然別的 App 丟一個資料夾網址進來就能讓相簿把它放掉。
 *   從別的 App 直接開、沒拿到這種權限的，不記。
 */
object AzuRecentBooks {
    private const val PREFS = "azu_recent_books"
    private const val KEY = "list"
    /** keepAccess 拿到權限的網址（只有這些可以還） */
    private const val TAKEN = "taken"
    private const val MAX = 30

    const val KIND_FOLDER = "folder"
    const val KIND_FILE = "file"
    const val KIND_URI = "uri"

    class Book(
        val kind: String,
        val target: String,
        val title: String,
        val page: Int,
        val total: Int,
        val time: Long,
    ) {
        fun toJson(): JSONObject = JSONObject()
            .put("kind", kind).put("target", target).put("title", title)
            .put("page", page).put("total", total).put("time", time)
    }

    private val lock = Any()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun load(context: Context): MutableList<Book> = synchronized(lock) {
        val result = ArrayList<Book>()
        try {
            val array = JSONArray(prefs(context).getString(KEY, "[]"))
            for (i in 0 until array.length()) {
                val o = array.optJSONObject(i) ?: continue
                val target = o.optString("target")
                if (target.isEmpty()) continue
                result.add(
                    Book(
                        o.optString("kind", KIND_FOLDER), target, o.optString("title"),
                        o.optInt("page"), o.optInt("total"), o.optLong("time"),
                    )
                )
            }
        } catch (ignored: Exception) {
        }
        result
    }

    private fun save(context: Context, books: List<Book>) {
        val array = JSONArray()
        books.forEach { array.put(it.toJson()) }
        prefs(context).edit().putString(KEY, array.toString()).apply()
    }

    /** 看本模式離開時呼叫：放到最前面，超過上限的擠掉 */
    fun record(context: Context, book: Book) {
        val dropped = synchronized(lock) {
            val books = load(context)
            books.removeAll { it.kind == book.kind && it.target == book.target }
            books.add(0, book)
            val extra = if (books.size > MAX) books.subList(MAX, books.size).toList() else emptyList()
            save(context, books.take(MAX))
            extra
        }
        dropped.forEach { releaseIfUnused(context, it) }
    }

    fun remove(context: Context, book: Book) {
        synchronized(lock) {
            save(context, load(context).filterNot { it.kind == book.kind && it.target == book.target })
        }
        releaseIfUnused(context, book)
    }

    fun clear(context: Context) {
        val all = synchronized(lock) {
            val books = load(context)
            save(context, emptyList())
            books
        }
        all.forEach { releaseIfUnused(context, it) }
    }

    /** 資料夾改名：清單裡在那個資料夾（和底下）的書跟著換路徑 */
    fun moveFolder(context: Context, oldDir: String, newDir: String) {
        synchronized(lock) {
            val books = load(context)
            var changed = false
            val moved = books.map { book ->
                if (book.kind == KIND_URI) return@map book
                val t = book.target
                if (t != oldDir && !t.startsWith("$oldDir/")) return@map book
                changed = true
                val newTarget = newDir + t.substring(oldDir.length)
                val title = if (book.kind == KIND_FOLDER && t == oldDir) File(newTarget).name else book.title
                Book(book.kind, newTarget, title, book.page, book.total, book.time)
            }
            if (changed) save(context, moved)
        }
    }

    fun hasPersistedRead(context: Context, uri: Uri) = try {
        context.contentResolver.persistedUriPermissions.any { it.uri == uri && it.isReadPermission }
    } catch (e: Exception) {
        false
    }

    /** 從選檔畫面選的檔案：跟系統要「之後還能讀」的權限（拿不到也沒關係，只是清單點不開） */
    fun keepAccess(context: Context, uri: Uri) {
        if (DocumentsContract.isTreeUri(uri)) return
        try {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (ignored: Exception) {
            return
        }
        synchronized(lock) {
            val taken = prefs(context).getStringSet(TAKEN, emptySet()).orEmpty()
            prefs(context).edit().putStringSet(TAKEN, taken + uri.toString()).apply()
        }
    }

    private fun releaseIfUnused(context: Context, book: Book) {
        if (book.kind == KIND_URI) releaseUnlessListed(context, Uri.parse(book.target))
    }

    /**
     * 「之後還能讀」的權限用不到了就還給系統（清單裡還有這一本就留著）。
     * 選檔時先拿了權限，但後來對得回真正路徑（改用路徑記）、或打不開的，都要還。
     */
    fun releaseUnlessListed(context: Context, uri: Uri) {
        val target = uri.toString()
        synchronized(lock) {
            // 不是這裡拿的（例如 SD 卡的資料夾權限）一律不碰
            val taken = prefs(context).getStringSet(TAKEN, emptySet()).orEmpty()
            if (target !in taken) return
            if (load(context).any { it.kind == KIND_URI && it.target == target }) return
            prefs(context).edit().putStringSet(TAKEN, taken - target).apply()
        }
        if (DocumentsContract.isTreeUri(uri)) return
        try {
            if (context.contentResolver.persistedUriPermissions.none { it.uri == uri }) return
            context.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (ignored: Exception) {
        }
    }

    /** 這一本現在能不能列出來（在背景執行緒呼叫：會碰檔案） */
    private fun isShowable(activity: Activity, book: Book, showHidden: Boolean): Boolean {
        if (book.kind == KIND_URI) return hasPersistedRead(activity, Uri.parse(book.target))
        val file = File(book.target)
        if (!file.exists()) return false
        val folder = if (book.kind == KIND_FOLDER) file else file.parentFile ?: return false
        // 這本書所在的資料夾、或往上任何一層有上鎖的，不列
        var dir: File? = folder
        while (dir != null) {
            if (activity.baseConfig.isFolderProtected(dir.path)) return false
            if (!showHidden && dir.name.startsWith('.')) return false
            dir = dir.parentFile
        }
        if (!showHidden && File(folder, ".nomedia").exists()) return false
        return true
    }

    /** 主畫面選單「打開漫畫檔」：有紀錄就先列出來，沒有就直接開選檔畫面 */
    fun show(activity: Activity, pickFile: () -> Unit) {
        val showHidden = activity.config.shouldShowHidden
        ensureBackgroundThread {
            val books = load(activity).filter { isShowable(activity, it, showHidden) }
            activity.runOnUiThread {
                if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                if (books.isEmpty()) {
                    pickFile()
                    return@runOnUiThread
                }
                showDialog(activity, books, pickFile)
            }
        }
    }

    private fun showDialog(activity: Activity, books: List<Book>, pickFile: () -> Unit) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val pad = dp(24)
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, 0)
        }
        var dialog: androidx.appcompat.app.AlertDialog? = null
        val covers = ArrayList<Pair<Book, ImageView>>()
        books.forEach { book ->
            val progress = if (book.total > 0) {
                activity.getString(R.string.azu_recent_books_progress, (book.page + 1).coerceAtMost(book.total), book.total)
            } else {
                ""
            }
            // azu23：每一列左邊放封面（自訂 → 主畫面設的 → 第一頁），還沒讀到時先放書本圖示
            val cover = ImageView(activity).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageResource(R.drawable.azu_ic_book)
                contentDescription = null
            }
            covers.add(book to cover)
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(72)
                setPadding(0, dp(6), 0, dp(6))
                isClickable = true
                isFocusable = true
                addView(cover, LinearLayout.LayoutParams(dp(48), dp(68)).apply { marginEnd = dp(14) })
                addView(MyTextView(activity).apply {
                    text = if (progress.isEmpty()) book.title else "${book.title}\n$progress"
                    textSize = 16f
                    gravity = Gravity.CENTER_VERTICAL
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                setOnClickListener {
                    dialog?.dismiss()
                    open(activity, book)
                }
                setOnLongClickListener {
                    // azu23：長按選單（學 Mihon）：換封面、恢復預設封面、從清單移除
                    val row = this
                    val actions = ArrayList<Pair<String, () -> Unit>>()
                    if (book.kind == KIND_FOLDER || book.kind == KIND_FILE) {
                        actions.add(activity.getString(R.string.azu_recent_change_cover) to {
                            dialog?.dismiss()
                            open(activity, book, pickCover = true)
                        })
                    }
                    if (AzuBookCovers.hasCustom(activity, book.kind, book.target)) {
                        actions.add(activity.getString(R.string.azu_comic_reset_cover) to {
                            ensureBackgroundThread {
                                AzuBookCovers.clearCustom(activity, book.kind, book.target)
                                activity.runOnUiThread {
                                    activity.toast(R.string.azu_comic_cover_reset)
                                    loadCovers(activity, covers.filter { it.first == book }) { dialog?.isShowing == true }
                                }
                            }
                        })
                    }
                    actions.add(activity.getString(R.string.azu_recent_remove) to {
                        remove(activity, book)
                        row.visibility = android.view.View.GONE
                        activity.toast(R.string.azu_recent_books_removed)
                    })
                    activity.getAlertDialogBuilder()
                        .setTitle(book.title)
                        .setItems(actions.map { it.first }.toTypedArray()) { _, which -> actions[which].second() }
                        .setNegativeButton(org.fossify.commons.R.string.cancel, null)
                        .show()
                    true
                }
            }
            column.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        column.addView(MyTextView(activity).apply {
            text = activity.getString(R.string.azu_recent_books_hint)
            textSize = 13f
            alpha = 0.7f
            setPadding(0, dp(8), 0, dp(4))
        })
        val scroll = ScrollView(activity).apply { addView(column) }
        activity.getAlertDialogBuilder()
            .setPositiveButton(R.string.azu_recent_books_pick) { _, _ -> pickFile() }
            .setNeutralButton(R.string.azu_recent_books_clear) { _, _ ->
                clear(activity)
                activity.toast(R.string.azu_recent_books_cleared)
            }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            .apply {
                activity.setupDialogStuff(scroll, this, titleText = activity.getString(R.string.azu_recent_books)) {
                    dialog = it
                    loadCovers(activity, covers) { dialog?.isShowing == true }
                }
            }
    }

    /** 一本一本在背景找封面（壓縮檔第一次要讀一下），找到就換上去；對話框關掉就停 */
    private fun loadCovers(activity: Activity, covers: List<Pair<Book, ImageView>>, isOpen: () -> Boolean) {
        ensureBackgroundThread {
            for ((book, view) in covers) {
                if (activity.isDestroyed || activity.isFinishing || !isOpen()) break
                val file = try {
                    AzuBookCovers.coverFor(activity, book.kind, book.target)
                } catch (e: Exception) {
                    null
                } ?: continue
                activity.runOnUiThread {
                    if (activity.isDestroyed || activity.isFinishing) return@runOnUiThread
                    Glide.with(activity).load(file).signature(ObjectKey("${file.path}:${file.lastModified()}"))
                        .override(view.layoutParams.width, view.layoutParams.height).centerCrop()
                        .placeholder(R.drawable.azu_ic_book).error(R.drawable.azu_ic_book).into(view)
                }
            }
        }
    }

    private fun open(activity: Activity, book: Book, pickCover: Boolean = false) {
        when (book.kind) {
            KIND_FOLDER -> activity.openComicReader(book.target, pickCover)
            KIND_FILE -> {
                val parent = File(book.target).parent.orEmpty()
                activity.handleLockedFolderOpening(parent) { success ->
                    if (success) {
                        activity.startActivity(
                            Intent(activity, ComicReaderActivity::class.java).putExtra(ComicReaderActivity.EXTRA_ARCHIVE, book.target)
                                .putExtra(ComicReaderActivity.EXTRA_PICK_COVER, pickCover)
                        )
                    }
                }
            }

            else -> activity.openComicArchive(Uri.parse(book.target))
        }
    }
}

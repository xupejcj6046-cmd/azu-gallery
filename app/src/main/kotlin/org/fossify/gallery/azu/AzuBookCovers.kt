package org.fossify.gallery.azu

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.fossify.gallery.extensions.config
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * Azu 相簿：漫畫的封面（最近看過的清單、「漫畫檔」格子、資料夾上方的封面橫列都用這裡）。
 *
 * 挑封面的順序：自訂封面 → （資料夾）主畫面「更換封面」設的那張 → 自動封面（第一頁） → 沒有（畫面上用書本圖示）。
 * - 資料夾的自訂封面就是主畫面「更換封面」那份設定（config.albumCovers）：同一個資料夾只有一個封面，兩邊一致。
 * - 壓縮檔、從選檔畫面開的書：自訂封面縮成小圖存在 noBackup/azu_book_covers（系統清快取不會掉），用書的位置記。
 * - 自動封面：資料夾直接用第一頁那個檔；壓縮檔縮成小圖放快取 cache/azu_covers（超過 30 MB 從最久沒用的開始清）。
 * 原檔一律只讀不寫。
 */
object AzuBookCovers {
    const val WIDTH = 240
    private const val CACHE_DIR = "azu_covers"
    private const val CUSTOM_DIR = "azu_book_covers"
    private const val PREFS = "azu_book_covers"
    private const val KEY = "custom"
    private const val CACHE_LIMIT = 30L * 1024 * 1024
    private const val TIMEOUT_NANOS = 10_000_000_000L
    /** 打不開／不是漫畫的記號（避免每次都重試） */
    private const val NOT_BOOK = ".none"
    private const val FAILED = ".fail"

    private val lock = Any()

    class CacheEntry(val name: String, val size: Long, val lastUsed: Long)

    // ---------- 純規則（有單元測試） ----------

    /** 資料夾從 oldDir 改名／搬到 newDir 之後，key（書的位置）變成什麼；不在那個資料夾裡的回傳 null */
    fun movedKey(key: String, oldDir: String, newDir: String): String? = when {
        key == oldDir -> newDir
        key.startsWith("$oldDir/") -> newDir + key.substring(oldDir.length)
        else -> null
    }

    /** 快取總量超過 limit 時要刪的（最久沒用的先刪） */
    fun toTrim(entries: List<CacheEntry>, limit: Long): List<String> {
        var total = entries.sumOf { it.size }
        val result = ArrayList<String>()
        for (entry in entries.sortedBy { it.lastUsed }) {
            if (total <= limit) break
            result.add(entry.name)
            total -= entry.size
        }
        return result
    }

    private fun sha1(text: String) =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

    /** 自動封面在快取裡的名字：原檔換過（大小、修改時間）就是新的名字 */
    fun cacheName(target: String, size: Long, modified: Long) = sha1("$target|$size|$modified")

    // ---------- 自訂封面 ----------

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun customMap(context: Context): JSONObject = try {
        JSONObject(prefs(context).getString(KEY, null) ?: "{}")
    } catch (e: Exception) {
        JSONObject()
    }

    private fun customDir(context: Context) = File(context.noBackupFilesDir, CUSTOM_DIR)

    /** 壓縮檔（或從選檔畫面開的書）的自訂封面檔；沒有設、或檔案不見了回傳 null */
    fun customCover(context: Context, key: String): File? {
        val name = synchronized(lock) { customMap(context).optString(key, "") }
        if (name.isEmpty()) return null
        return File(customDir(context), name).takeIf { it.isFile }
    }

    /** 這本有沒有自訂封面（資料夾看主畫面的封面設定） */
    fun hasCustom(context: Context, kind: String, key: String): Boolean =
        if (kind == AzuRecentBooks.KIND_FOLDER) context.config.parseAlbumCovers().any { it.path == key } else customCover(context, key) != null

    /**
     * 把 page 設成這本的封面。要在背景執行緒呼叫。
     * 資料夾：寫進主畫面的封面設定（跟「更換封面」一樣）；壓縮檔：縮成小圖存起來。
     */
    fun setCustom(context: Context, kind: String, key: String, page: File): Boolean {
        if (kind == AzuRecentBooks.KIND_FOLDER) {
            val config = context.config
            val covers = config.parseAlbumCovers().filterNot { it.path == key } as ArrayList
            covers.add(org.fossify.gallery.models.AlbumCover(key, page.absolutePath))
            config.albumCovers = com.google.gson.Gson().toJson(covers)
            return true
        }
        val dir = customDir(context)
        dir.mkdirs()
        val name = sha1("$key|${System.nanoTime()}") + ".jpg"
        val out = File(dir, name)
        if (!writeThumb(page, null, out)) return false
        synchronized(lock) {
            val map = customMap(context)
            val old = map.optString(key, "")
            map.put(key, name)
            prefs(context).edit().putString(KEY, map.toString()).commit()
            if (old.isNotEmpty() && old != name) File(dir, old).delete()
        }
        return true
    }

    /** 恢復預設封面 */
    fun clearCustom(context: Context, kind: String, key: String) {
        if (kind == AzuRecentBooks.KIND_FOLDER) {
            val config = context.config
            val covers = config.parseAlbumCovers()
            if (covers.any { it.path == key }) config.albumCovers = com.google.gson.Gson().toJson(covers.filterNot { it.path == key })
            return
        }
        synchronized(lock) {
            val map = customMap(context)
            val old = map.optString(key, "")
            if (old.isEmpty()) return
            map.remove(key)
            prefs(context).edit().putString(KEY, map.toString()).commit()
            File(customDir(context), old).delete()
        }
    }

    /** 資料夾改名、搬移後，裡面壓縮檔的自訂封面跟著新路徑走（資料夾自己的封面由 azuFolderRenamed 處理） */
    fun moveFolder(context: Context, oldDir: String, newDir: String) = synchronized(lock) {
        val map = customMap(context)
        val moves = map.keys().asSequence().mapNotNull { key -> movedKey(key, oldDir, newDir)?.let { key to it } }.toList()
        if (moves.isEmpty()) return@synchronized
        moves.forEach { (old, new) ->
            val value = map.optString(old)
            map.remove(old)
            map.put(new, value)
        }
        prefs(context).edit().putString(KEY, map.toString()).commit()
    }

    /** 單一個壓縮檔改名或搬走 */
    fun movePath(context: Context, oldPath: String, newPath: String) = synchronized(lock) {
        val map = customMap(context)
        val value = map.optString(oldPath, "")
        if (value.isEmpty()) return@synchronized
        map.remove(oldPath)
        map.put(newPath, value)
        prefs(context).edit().putString(KEY, map.toString()).commit()
    }

    // ---------- 自動封面 ----------

    private fun cacheDir(context: Context) = File(context.cacheDir, CACHE_DIR)

    sealed class Auto {
        class Ready(val file: File) : Auto()
        object NotBook : Auto()
        object Failed : Auto()
    }

    private fun stampFor(file: File) = cacheName(file.path, file.length(), file.lastModified())

    /** 只看快取裡有沒有（不讀壓縮檔）；還沒做過回傳 null */
    fun cachedForArchive(context: Context, archive: File): Auto? {
        val dir = cacheDir(context)
        val name = stampFor(archive)
        File(dir, "$name.jpg").takeIf { it.isFile }?.let { return Auto.Ready(it) }
        if (File(dir, name + NOT_BOOK).exists()) return Auto.NotBook
        if (File(dir, name + FAILED).exists()) return Auto.Failed
        return null
    }

    /** 壓縮檔的自動封面：快取沒有就讀第一頁做一張。要在背景執行緒呼叫，一本最多 10 秒 */
    fun autoForArchive(context: Context, archive: File): Auto {
        cachedForArchive(context, archive)?.let { cached ->
            if (cached is Auto.Ready) cached.file.setLastModified(System.currentTimeMillis())
            return cached
        }
        val dir = cacheDir(context)
        dir.mkdirs()
        val name = stampFor(archive)
        val result = when (val page = AzuBookArchive.firstPage(archive, System.nanoTime() + TIMEOUT_NANOS)) {
            is AzuBookArchive.FirstPage.Found -> {
                val out = File(dir, "$name.jpg")
                if (writeThumb(null, page.bytes, out)) Auto.Ready(out) else Auto.Failed
            }
            AzuBookArchive.FirstPage.NoImages -> Auto.NotBook
            AzuBookArchive.FirstPage.Failed -> Auto.Failed
        }
        when (result) {
            Auto.NotBook -> File(dir, name + NOT_BOOK).createNewFile()
            Auto.Failed -> File(dir, name + FAILED).createNewFile()
            is Auto.Ready -> trim(context)
        }
        return result
    }

    /** 看本打開一本時，順便用已經解好的第一頁做自動封面（從選檔畫面開的書只有這個機會） */
    fun rememberFromPage(context: Context, key: String, archive: File?, firstPage: File) {
        try {
            val dir = cacheDir(context)
            dir.mkdirs()
            val name = if (archive != null) stampFor(archive) else cacheName(key, 0, 0)
            val out = File(dir, "$name.jpg")
            if (out.isFile) return
            if (writeThumb(firstPage, null, out)) {
                File(dir, name + FAILED).delete()
                trim(context)
            }
        } catch (ignored: Exception) {
        }
    }

    /**
     * 這本要顯示的封面檔（自訂 → 主畫面設的 → 自動）。要在背景執行緒呼叫：壓縮檔還沒有封面時會當場讀一次（最多 10 秒）。
     * 沒有封面回傳 null（畫面上用書本圖示）。
     */
    fun coverFor(context: Context, kind: String, target: String, generate: Boolean = true): File? {
        when (kind) {
            AzuRecentBooks.KIND_FOLDER -> {
                context.config.parseAlbumCovers().firstOrNull { it.path == target }?.tmb?.let { tmb ->
                    File(tmb).takeIf { it.isFile }?.let { return it }
                }
                return ComicReaderActivity.listPages(target).firstOrNull()
            }
            AzuRecentBooks.KIND_FILE -> {
                customCover(context, target)?.let { return it }
                val file = File(target)
                if (!file.isFile) return null
                val auto = if (generate) autoForArchive(context, file) else cachedForArchive(context, file)
                return (auto as? Auto.Ready)?.file
            }
            else -> {
                customCover(context, target)?.let { return it }
                return File(cacheDir(context), cacheName(target, 0, 0) + ".jpg").takeIf { it.isFile }
            }
        }
    }

    /**
     * 做不出封面的書（有密碼、壞檔、太慢）在「漫畫檔」格子裡也要算一本：每本一張書本圖示的小圖（不同書不同檔名）。
     */
    fun placeholder(context: Context, archive: File): File? = try {
        val dir = cacheDir(context)
        dir.mkdirs()
        val out = File(dir, stampFor(archive) + ".icon.jpg")
        if (!out.isFile) {
            val drawable = androidx.core.content.ContextCompat.getDrawable(context, org.fossify.gallery.R.drawable.azu_ic_book)!!
            val height = (WIDTH * 1.42f).toInt()
            val bitmap = Bitmap.createBitmap(WIDTH, height, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bitmap)
            canvas.drawColor(0xFFE0E0E0.toInt())
            val size = WIDTH / 2
            drawable.setBounds((WIDTH - size) / 2, (height - size) / 2, (WIDTH + size) / 2, (height + size) / 2)
            drawable.draw(canvas)
            val temp = File(dir, out.name + ".tmp")
            temp.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }
            bitmap.recycle()
            temp.renameTo(out)
        }
        out.takeIf { it.isFile }
    } catch (e: Exception) {
        null
    }

    private fun trim(context: Context) {
        try {
            val files = cacheDir(context).listFiles() ?: return
            val entries = files.filter { it.name.endsWith(".jpg") }.map { CacheEntry(it.name, it.length(), it.lastModified()) }
            toTrim(entries, CACHE_LIMIT).forEach { File(cacheDir(context), it).delete() }
        } catch (ignored: Exception) {
        }
    }

    /**
     * 縮成寬 [WIDTH] 的 JPEG。來源給檔案或位元組其中一個。
     * 很長的條漫只取最上面一段（不然縮完細得看不到）。解不開的格式（舊手機的 AVIF、HEIC）回傳 false。
     */
    fun writeThumb(source: File?, bytes: ByteArray?, out: File): Boolean {
        fun decode(options: BitmapFactory.Options): Bitmap? =
            if (source != null) BitmapFactory.decodeFile(source.path, options) else BitmapFactory.decodeByteArray(bytes, 0, bytes!!.size, options)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        decode(bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= WIDTH && bounds.outHeight / (sample * 2) >= WIDTH) sample *= 2
        val bitmap = decode(BitmapFactory.Options().apply { inSampleSize = sample }) ?: return false
        var result: Bitmap? = null
        try {
            val width = bitmap.width
            val height = minOf(bitmap.height, (width * 1.6f).toInt().coerceAtLeast(1))
            val cropped = if (height < bitmap.height) Bitmap.createBitmap(bitmap, 0, 0, width, height) else bitmap
            val targetW = minOf(WIDTH, width)
            val targetH = (height.toLong() * targetW / width).toInt().coerceAtLeast(1)
            result = if (targetW != width) Bitmap.createScaledBitmap(cropped, targetW, targetH, true) else cropped
            if (cropped !== bitmap && cropped !== result) cropped.recycle()
            val temp = File(out.parentFile, out.name + ".tmp")
            temp.outputStream().use { stream -> result.compress(Bitmap.CompressFormat.JPEG, 85, stream) }
            return temp.renameTo(out)
        } finally {
            if (result != null && result !== bitmap) result.recycle()
            bitmap.recycle()
        }
    }
}

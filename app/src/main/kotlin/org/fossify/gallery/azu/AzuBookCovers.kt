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
 *   手機裡現有的漫畫檔的封面（「漫畫檔」格子正在用的）不算進 30 MB、也不清（12/25：平板 1761 本約 48 MB，
 *   清掉最舊的 → 那幾本變成「還沒做封面」→ 背景重做 → 又清掉別本，一直循環：數字跳、多選被取消、CPU 一直跑）。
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
    /** 太慢做不出來（隔一天再試） */
    private const val SLOW = ".slow"
    private const val DAY = 86_400_000L
    /** 解碼後最多幾個像素（約 16 MB）：再大就多縮一倍 */
    private const val MAX_DECODE_PIXELS = 4_000_000L

    private val lock = Any()

    class CacheEntry(val name: String, val size: Long, val lastUsed: Long)

    // ---------- 純規則（有單元測試） ----------

    /** 資料夾從 oldDir 改名／搬到 newDir 之後，key（書的位置）變成什麼；不在那個資料夾裡的回傳 null */
    fun movedKey(key: String, oldDir: String, newDir: String): String? = when {
        key == oldDir -> newDir
        key.startsWith("$oldDir/") -> newDir + key.substring(oldDir.length)
        else -> null
    }

    /**
     * 快取總量超過 limit 時要刪的（最久沒用的先刪）。
     * [keep] 是正在用的（手機裡現有漫畫檔的封面）：不刪、也不算進總量，不然刪了又要重做。
     */
    fun toTrim(entries: List<CacheEntry>, limit: Long, keep: Set<String> = emptySet()): List<String> {
        val candidates = entries.filter { it.name !in keep }
        var total = candidates.sumOf { it.size }
        val result = ArrayList<String>()
        for (entry in candidates.sortedBy { it.lastUsed }) {
            if (total <= limit) break
            result.add(entry.name)
            total -= entry.size
        }
        return result
    }

    /** 一本壓縮檔在快取裡可能有的封面檔名（自動封面、做不出來時的書本圖示） */
    fun coverNames(stamp: String) = listOf("$stamp.jpg", "$stamp.icon.jpg")

    class ThumbPlan(val sample: Int, val cropHeight: Int)

    /**
     * 原圖 width×height 要怎麼解：只解最上面 [cropHeight]（不超過寬的 1.6 倍，長條漫只取開頭一段），
     * 照寬度縮到不小於 [WIDTH]（[sample] 是 2 的次方），解出來超過 [MAX_DECODE_PIXELS] 再多縮。
     */
    fun thumbPlan(width: Int, height: Int): ThumbPlan {
        val cropHeight = minOf(height.toLong(), (width * 1.6f).toLong().coerceAtLeast(1)).toInt()
        var sample = 1
        while (width / (sample * 2) >= WIDTH) sample *= 2
        while ((width.toLong() / sample) * (cropHeight.toLong() / sample) > MAX_DECODE_PIXELS) sample *= 2
        return ThumbPlan(sample, cropHeight)
    }

    /** 快取裡的記號過期了沒：太慢的隔一天重試；打不開、不是漫畫的 30 天後清掉（原檔還在就會再判斷一次） */
    fun markerExpired(name: String, modified: Long, now: Long): Boolean = when {
        name.endsWith(SLOW) -> now - modified > DAY
        name.endsWith(FAILED) || name.endsWith(NOT_BOOK) -> now - modified > 30 * DAY
        else -> false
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

    /**
     * 「漫畫檔」格子正在用的封面檔名（掃過整支手機的漫畫檔後記下來，見 AzuComics）。
     * null 表示這次開 App 還沒掃過：那時候照 [keepWhenUnknown] 留這次用過的，其他照 30 MB 規則清。
     */
    @Volatile
    private var inUse: Set<String>? = null

    /** 這次開 App 的時間：還沒掃過漫畫檔時，這之後用過（讀封面會更新修改時間）的封面當成正在用的 */
    private val sessionStart = System.currentTimeMillis()

    /**
     * azu27 審查第 14 項：還沒掃過漫畫檔（[inUse] 是 null）時也照 30 MB 規則清，不然沒開過「漫畫檔」的人快取會一直長；
     * 只留這次開 App 之後用過的（格子正在顯示的），免得刪了又重做。
     */
    fun keepWhenUnknown(entries: List<CacheEntry>, sessionStart: Long): Set<String> =
        entries.filter { it.lastUsed >= sessionStart }.mapTo(HashSet()) { it.name }

    /** 記下手機裡現有漫畫檔（[stamps] 是 [stampOf] 的結果）：它們的封面清快取時留著 */
    fun markInUse(stamps: Collection<String>) {
        inUse = stamps.flatMapTo(HashSet()) { coverNames(it) }
    }

    sealed class Auto {
        class Ready(val file: File) : Auto()
        object NotBook : Auto()
        object Failed : Auto()
    }

    private fun stampFor(file: File) = cacheName(file.path, file.length(), file.lastModified())

    /** 這本壓縮檔在快取裡的名字（原檔換過就不一樣） */
    fun stampOf(archive: File) = stampFor(archive)

    /**
     * azu27 審查（Codex 第 23 項）：真的拿來顯示時才更新「最近用過」（檔案修改時間），掃描整支手機的書不更新（不然每次都寫幾千個檔）。
     * 這次開 App 已經更新過的不再寫（還沒掃過漫畫檔時，「這次開 App 之後用過的」要留著，見 [keepWhenUnknown]）
     */
    fun shouldTouch(lastUsed: Long, now: Long, sessionStart: Long): Boolean = lastUsed < sessionStart || lastUsed > now

    private fun touch(file: File) {
        try {
            val now = System.currentTimeMillis()
            if (shouldTouch(file.lastModified(), now, sessionStart)) file.setLastModified(now)
        } catch (ignored: Exception) {
        }
    }

    /** 只看快取裡有沒有（不讀壓縮檔）；還沒做過回傳 null */
    fun cachedForArchive(context: Context, archive: File): Auto? = cachedForStamp(context, stampFor(archive))

    /** 同 [cachedForArchive]，名字已經算好（[stampOf]） */
    fun cachedForStamp(context: Context, name: String): Auto? {
        val dir = cacheDir(context)
        File(dir, "$name.jpg").takeIf { it.isFile }?.let { return Auto.Ready(it) }
        if (File(dir, name + NOT_BOOK).exists()) return Auto.NotBook
        if (File(dir, name + FAILED).exists()) return Auto.Failed
        val slow = File(dir, name + SLOW)
        if (slow.exists()) {
            if (!markerExpired(slow.name, slow.lastModified(), System.currentTimeMillis())) return Auto.Failed
            slow.delete() // 隔一天了，再試一次
        }
        return null
    }

    /**
     * 壓縮檔的自動封面：快取沒有就讀第一頁做一張。要在背景執行緒呼叫，一本最多 10 秒。
     * [trimAfter] = false：一次做很多本時，做完再呼叫 [trimNow] 清一次就好（每本都清要列一次整個資料夾）
     */
    fun autoForArchive(context: Context, archive: File, trimAfter: Boolean = true): Auto {
        cachedForArchive(context, archive)?.let { cached ->
            if (cached is Auto.Ready) touch(cached.file)
            return cached
        }
        val dir = cacheDir(context)
        dir.mkdirs()
        val name = stampFor(archive)
        var slow = false
        val result = when (val page = AzuBookArchive.firstPage(archive, System.nanoTime() + TIMEOUT_NANOS)) {
            is AzuBookArchive.FirstPage.Found -> {
                val out = File(dir, "$name.jpg")
                if (writeThumb(null, page.bytes, out)) Auto.Ready(out) else Auto.Failed
            }
            AzuBookArchive.FirstPage.NoImages -> Auto.NotBook
            AzuBookArchive.FirstPage.Failed -> Auto.Failed
            AzuBookArchive.FirstPage.TooSlow -> {
                slow = true
                Auto.Failed
            }
        }
        when (result) {
            Auto.NotBook -> File(dir, name + NOT_BOOK).createNewFile()
            Auto.Failed -> File(dir, name + if (slow) SLOW else FAILED).createNewFile()
            is Auto.Ready -> if (trimAfter) trim(context)
        }
        return result
    }

    /** 清一次快取（過期的記號、超過 30 MB 的舊封面；正在用的留著） */
    fun trimNow(context: Context) = trim(context)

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
                File(dir, name + SLOW).delete()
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
                val auto = if (generate) autoForArchive(context, file) else cachedForArchive(context, file)?.also { if (it is Auto.Ready) touch(it.file) }
                return (auto as? Auto.Ready)?.file
            }
            else -> {
                customCover(context, target)?.let { return it }
                return File(cacheDir(context), cacheName(target, 0, 0) + ".jpg").takeIf { it.isFile }?.also { touch(it) }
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
            val now = System.currentTimeMillis()
            files.filter { markerExpired(it.name, it.lastModified(), now) }.forEach { it.delete() }
            val entries = files.filter { it.name.endsWith(".jpg") }.map { CacheEntry(it.name, it.length(), it.lastModified()) }
            // 還不知道哪些封面正在用（這次開 App 還沒掃過漫畫檔）：一樣照 30 MB 清，這次開 App 之後用過的留著
            val keep = inUse ?: keepWhenUnknown(entries, sessionStart)
            toTrim(entries, CACHE_LIMIT, keep).forEach { File(cacheDir(context), it).delete() }
        } catch (ignored: Exception) {
        }
    }

    /**
     * 縮成寬 [WIDTH] 的 JPEG。來源給檔案或位元組其中一個。
     * 很長的條漫只取最上面一段（不然縮完細得看不到）。解不開的格式（舊手機的 AVIF、HEIC）回傳 false。
     */
    fun writeThumb(source: File?, bytes: ByteArray?, out: File): Boolean {
        var bitmap: Bitmap? = null
        var result: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (source != null) BitmapFactory.decodeFile(source.path, bounds) else BitmapFactory.decodeByteArray(bytes, 0, bytes!!.size, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w <= 0 || h <= 0) return false
            val plan = thumbPlan(w, h)
            val options = BitmapFactory.Options().apply { inSampleSize = plan.sample }
            bitmap = if (plan.cropHeight < h) {
                // 長條：只解最上面一段（整張解會記憶體不足）
                val decoder = if (source != null) {
                    android.graphics.BitmapRegionDecoder.newInstance(source.path, false)
                } else {
                    android.graphics.BitmapRegionDecoder.newInstance(bytes!!, 0, bytes.size, false)
                }
                try {
                    decoder?.decodeRegion(android.graphics.Rect(0, 0, w, plan.cropHeight), options)
                } finally {
                    decoder?.recycle()
                }
            } else {
                if (source != null) BitmapFactory.decodeFile(source.path, options) else BitmapFactory.decodeByteArray(bytes, 0, bytes!!.size, options)
            }
            val decoded = bitmap ?: return false
            val width = decoded.width
            val targetW = minOf(WIDTH, width)
            val targetH = (decoded.height.toLong() * targetW / width).toInt().coerceAtLeast(1)
            result = if (targetW != width) Bitmap.createScaledBitmap(decoded, targetW, targetH, true) else decoded
            val temp = File(out.parentFile, out.name + ".tmp")
            temp.outputStream().use { stream -> result!!.compress(Bitmap.CompressFormat.JPEG, 85, stream) }
            temp.renameTo(out)
        } catch (e: OutOfMemoryError) {
            false
        } catch (e: Exception) {
            false
        } finally {
            if (result != null && result !== bitmap) result?.recycle()
            bitmap?.recycle()
        }
    }
}

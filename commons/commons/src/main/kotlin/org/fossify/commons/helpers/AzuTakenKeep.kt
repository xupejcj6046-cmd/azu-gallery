package org.fossify.commons.helpers

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore

/**
 * Azu 相簿（12/25）：任何會讓系統重新掃描照片的動作（複製、搬移、改名、旋轉、調整尺寸、從回收桶還原、
 * 復原成原始照片…），掃描完都把媒體庫的拍攝時間（datetaken）放回動作前的值。
 *
 * 原因：EXIF 拍攝時間沒寫時區時，Android 9 的系統掃描會照「檔案修改時間跟拍攝時間差多少」決定當 UTC 還是當地時間算，
 * 原本 Fossify 掃描完再跑 fixDateTaken 照手機時區重算，Fire 平板上照片的拍攝時間就少了 8 小時。
 * 規則：
 * - 動作前記下媒體庫原本的值（[remember]，或 [Context.rescanPaths] 掃描前自動查一次）；
 *   用 [remember] 記的優先（Android 11 以上寫檔當下系統就自己掃描過了，掃描前再查已經不是原本的值）。
 * - 掃描完，原本有值、而且跟掃描後不一樣才寫回去；原本沒有值（null）就不寫，讓系統照 EXIF 決定。
 * - 複製、搬移到新路徑：新路徑記的是來源原本的值（[remember] 的 source）。
 * - 記的值第一次用掉後再留 1 分鐘（[usable]）：同一個檔常被掃兩次（CopyMoveTask 自己掃一次、相簿複製完又掃一次），
 *   第二次掃描前查到的可能是第一次掃描剛算出、還沒放回去的值，要照記的值放回才不會錯。
 * - 使用者手動「修正拍攝日期」會先 [forget]，免得之後的掃描把修好的值又放回舊的。
 * 寫成不碰 Android 的函式（[toRestore]、[pick]、[expired]）的部分有單元測試（AzuTakenKeepTest）。
 */
object AzuTakenKeep {
    private const val KEEP_MS = 10 * 60 * 1000L
    private const val MAX_ENTRIES = 5000
    private const val CHUNK = 400
    private const val GRACE_MS = 60 * 1000L

    private class Before(val taken: Long?, val source: String?, val at: Long, val usedAt: Long? = null)

    private val lock = Any()
    private val before = LinkedHashMap<String, Before>()
    private val sources = LinkedHashMap<String, Before>()

    /** 掃描後要寫回的值：原本有值、而且跟掃描後不一樣才寫；不用寫回傳 null */
    fun toRestore(before: Long?, afterRescan: Long?): Long? =
        if (before != null && before > 0L && before != afterRescan) before else null

    /**
     * 要以哪個值當「原本的」：動作前用 [remember] 記過的優先（就算記的是 null＝原本沒有值，也照它不寫），
     * 沒記過才用掃描前查到的（[snapshotHas]：掃描前媒體庫有沒有這一筆）。
     */
    fun pick(hasRemembered: Boolean, remembered: Long?, snapshotHas: Boolean, snapshot: Long?): Long? = when {
        hasRemembered -> remembered
        snapshotHas -> snapshot
        else -> null
    }

    fun expired(at: Long, now: Long) = now - at > KEEP_MS || now < at

    /** 記的值還能不能用：記下後 10 分鐘內，而且第一次用掉（[usedAt]）後 1 分鐘內 */
    fun usable(at: Long, usedAt: Long?, now: Long): Boolean =
        !expired(at, now) && (usedAt == null || (now >= usedAt && now - usedAt <= GRACE_MS))

    /** 不要再放回這些路徑記的值（使用者手動修正拍攝日期前呼叫） */
    fun forget(paths: Collection<String>) {
        synchronized(lock) {
            paths.forEach {
                before.remove(it)
                sources.remove(it)
            }
        }
    }

    /** 動作前記下 [path] 原本的拍攝時間（[taken] null＝媒體庫原本沒有值）；[source] 是複製、搬移的來源 */
    fun remember(path: String, taken: Long?, source: String? = null, now: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val entry = Before(taken, source, now)
            before.remove(path)
            before[path] = entry
            if (source != null) {
                sources.remove(path)
                sources[path] = entry
            }
            trim(before, now)
            trim(sources, now)
        }
    }

    /** 查 [from]（沒給就是 [path] 自己）現在媒體庫的值，記成 [path] 原本的值 */
    fun rememberNow(context: Context, path: String, from: String = path) {
        val found = query(context, listOf(from))
        remember(path, found[from], source = if (from == path) null else from)
    }

    /** 複製、搬移出來的檔案的來源路徑（App 自己的日期表要跟著抄），10 分鐘內有效 */
    fun sourceOf(path: String, now: Long = System.currentTimeMillis()): String? = synchronized(lock) {
        sources[path]?.takeIf { !expired(it.at, now) }?.source
    }

    private fun takeRemembered(path: String, consume: Boolean, now: Long): Before? = synchronized(lock) {
        val entry = before[path] ?: return@synchronized null
        if (!usable(entry.at, entry.usedAt, now)) {
            before.remove(path)
            return@synchronized null
        }
        // 用掉不馬上刪：再留 1 分鐘給同一個檔的第二次掃描（見類別說明）
        if (consume && entry.usedAt == null) before[path] = Before(entry.taken, entry.source, entry.at, now)
        entry
    }

    private fun trim(map: LinkedHashMap<String, Before>, now: Long) {
        val it = map.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (map.size > MAX_ENTRIES || expired(e.value.at, now)) it.remove() else break
        }
    }

    /** 媒體庫裡這些路徑的拍攝時間：有這一筆就有 key（值 null＝沒有拍攝時間）；查不到的路徑不在結果裡 */
    fun query(context: Context, paths: Collection<String>): Map<String, Long?> {
        val result = HashMap<String, Long?>()
        if (paths.isEmpty()) return result
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.Images.ImageColumns.DATE_TAKEN)
        paths.distinct().chunked(CHUNK).forEach { chunk ->
            try {
                val where = "${MediaStore.MediaColumns.DATA} IN (${chunk.joinToString(",") { "?" }})"
                context.contentResolver.query(uri, projection, where, chunk.toTypedArray(), null)?.use { c ->
                    while (c.moveToNext()) {
                        val path = c.getString(0) ?: continue
                        result[path] = if (c.isNull(1)) null else c.getLong(1)
                    }
                }
            } catch (ignored: Exception) {
            }
        }
        return result
    }

    /** [Context.rescanPaths] 掃描前呼叫 */
    fun beforeScan(context: Context, paths: List<String>): Map<String, Long?> = try {
        query(context, paths)
    } catch (e: Exception) {
        emptyMap()
    }

    /** 掃描完呼叫：把拍攝時間放回原本的值（見 [pick]、[toRestore]） */
    fun afterScan(context: Context, paths: List<String>, snapshot: Map<String, Long?>) {
        try {
            val now = System.currentTimeMillis()
            val after = query(context, paths)
            val uri = MediaStore.Files.getContentUri("external")
            for (path in paths.distinct()) {
                if (!after.containsKey(path)) continue // 媒體庫還沒有這一筆：記的值留著給下一次掃描
                val remembered = takeRemembered(path, consume = true, now = now)
                val wanted = pick(remembered != null, remembered?.taken, snapshot.containsKey(path), snapshot[path])
                val value = toRestore(wanted, after[path]) ?: continue
                try {
                    val values = ContentValues().apply { put(MediaStore.Images.ImageColumns.DATE_TAKEN, value) }
                    context.contentResolver.update(uri, values, "${MediaStore.MediaColumns.DATA} = ?", arrayOf(path))
                } catch (ignored: Exception) {
                }
            }
        } catch (ignored: Exception) {
        }
    }

    /**
     * 直接叫系統掃描（不發廣播），掃描前後跟 [Context.rescanPaths] 一樣保留拍攝時間；
     * 全部掃完、拍攝時間放回去之後，每個路徑呼叫一次 [afterEach]（在掃描的執行緒上）。
     */
    fun scanFiles(context: Context, paths: List<String>, afterEach: ((String) -> Unit)? = null) {
        if (paths.isEmpty()) return
        val app = context.applicationContext
        val snapshot = beforeScan(app, paths)
        val left = java.util.concurrent.atomic.AtomicInteger(paths.size)
        android.media.MediaScannerConnection.scanFile(app, paths.toTypedArray(), null) { _, _ ->
            if (left.decrementAndGet() == 0) {
                afterScan(app, paths, snapshot)
                if (afterEach != null) paths.forEach { p ->
                    try {
                        afterEach(p)
                    } catch (ignored: Exception) {
                    }
                }
            }
        }
    }

    internal fun clearForTest() = synchronized(lock) {
        before.clear()
        sources.clear()
    }

    internal fun rememberedForTest(path: String, now: Long): Pair<Boolean, Long?> {
        val e = takeRemembered(path, consume = false, now = now)
        return (e != null) to e?.taken
    }

    /** 跟 [afterScan] 一樣「用掉」記的值 */
    internal fun takeForTest(path: String, now: Long): Pair<Boolean, Long?> {
        val e = takeRemembered(path, consume = true, now = now)
        return (e != null) to e?.taken
    }
}

package org.fossify.gallery.azu

import android.content.Context
import android.os.Environment
import android.util.LruCache
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.fossify.gallery.extensions.dateTakensDB
import java.io.File
import java.util.UUID
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Azu 相簿：編輯後「儲存」會覆蓋照片，但先把原圖留一份在 App 自己的空間，
 * 之後在看圖頁選單可以「復原成原始照片」（像 Google 相簿那樣）。
 * - 同一張照片編輯很多次，只保留最早的原圖。
 * - 照片改名、搬到別的資料夾之後，打開那張照片時會用「檔案大小＋修改時間」認出來，把原圖接過去。
 * - 照片不見（刪除、丟進回收桶）超過 30 天，留著的原圖才會清掉；這段時間內還原回來照樣可以復原。
 * - 解除安裝 App 時，留著的原圖會一起被刪除。
 * - azu27 審查（Codex 第 3 項）：第一次備份時一起記下原圖當時的拍攝日期（媒體庫的、App 日期表的，[Dates]），
 *   key 是備份檔名；復原時放回這組值（原本用的是復原前那張的值：別張另存蓋過來的，復原後日期會是別張的）。
 */
object AzuOriginals {
    private const val PREFS = "azu_originals"

    private const val DAY_MS = 24L * 60 * 60 * 1000

    /**
     * 照片不見多久之後，才把留著的原圖清掉：跟回收桶保留的天數一樣，最少 30 天。
     * 回收桶設成「不自動清除」時留一年。
     */
    private fun goneKeepMs(context: Context): Long {
        val binDays = AzuPrefs.binDays(context)
        return (if (binDays == 0) 365 else maxOf(30, binDays)) * DAY_MS
    }

    // 整理、備份、接紀錄一次只做一件。背景的整理要寫好幾個檔，
    // 看圖頁（主執行緒）問的時候如果剛好在整理，就先不等（tryLock），下次再接。
    private val lock = ReentrantLock()

    private fun dir(context: Context) = File(context.filesDir, "azu_originals")
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 「儲存副本」存出來的照片（沒有原圖可復原，但縮圖一樣標成編輯過） */
    private fun copies(context: Context) = context.getSharedPreferences("azu_edited_copies", Context.MODE_PRIVATE)

    /** 每張編輯過的照片最後一次看到時的「大小:修改時間（秒）」，改名或搬走之後靠它認回來 */
    private fun prints(context: Context) = context.getSharedPreferences("azu_edited_prints", Context.MODE_PRIVATE)

    /** 照片不見了：第一次發現的時間 */
    private fun goneSince(context: Context) = context.getSharedPreferences("azu_edited_gone", Context.MODE_PRIVATE)

    /** 備份當下記的拍攝日期，key 是備份檔名（改名、搬走接紀錄時不用跟著改） */
    private fun datesPrefs(context: Context) = context.getSharedPreferences("azu_original_dates", Context.MODE_PRIVATE)

    /**
     * 備份當下原圖的拍攝日期：[store] 媒體庫的（azu27 第五輪 Codex 第 7 項：查詢失敗、沒有這一筆、NULL、0、有值五種分開記；
     * null = 舊版記的「-」，不知道是哪一種），[app] App 日期表的值（null = 沒有紀錄），[appKnown] App 日期表有沒有查成功（查失敗就不動它）
     */
    data class Dates(val store: Taken?, val app: Long?, val appKnown: Boolean)

    /**
     * 存成字串：`s:<媒體庫>|<App 表>`，媒體庫是 `v:<毫秒>`、`null`、`zero`、`absent`（沒有這一筆）、`failed`（查詢失敗）、
     * `-`（舊版的「不知道」），App 表是 `a:<毫秒>`、`none`、`-`（不知道）
     */
    internal fun encodeDates(d: Dates): String {
        val store = when (val t = d.store) {
            is Taken.Value -> "v:${t.millis}"
            Taken.Null -> "null"
            Taken.Zero -> "zero"
            Taken.Absent -> "absent"
            Taken.Failed -> "failed"
            null -> "-"
        }
        val app = when {
            !d.appKnown -> "-"
            d.app != null && d.app > 0L -> "a:${d.app}"
            else -> "none"
        }
        return "s:$store|$app"
    }

    /** 讀不懂（舊版備份沒有記）回傳 null */
    internal fun decodeDates(raw: Any?): Dates? {
        if (raw !is String || !raw.startsWith("s:")) return null
        val parts = raw.removePrefix("s:").split('|')
        if (parts.size != 2) return null
        val store: Taken? = when {
            parts[0] == "null" -> Taken.Null
            parts[0] == "zero" -> Taken.Zero
            parts[0] == "absent" -> Taken.Absent
            parts[0] == "failed" -> Taken.Failed
            parts[0].startsWith("v:") -> parts[0].removePrefix("v:").toLongOrNull()?.takeIf { it > 0L }?.let { Taken.Value(it) }
            else -> null
        }
        return when {
            parts[1] == "-" -> Dates(store, null, appKnown = false)
            parts[1] == "none" -> Dates(store, null, appKnown = true)
            parts[1].startsWith("a:") -> parts[1].removePrefix("a:").toLongOrNull()?.takeIf { it > 0L }
                ?.let { Dates(store, it, appKnown = true) } ?: Dates(store, null, appKnown = false)
            else -> Dates(store, null, appKnown = false)
        }
    }

    /** 現在（還沒覆蓋）這張照片的拍攝日期（背景執行緒）；媒體庫的照查到的樣子記（Codex 第 7 項：原本查詢失敗、沒有這一筆、0 都併成「不知道」） */
    private fun currentDates(context: Context, path: String): Dates {
        val store = AzuTakenKeep.before(context, path)
        return try {
            Dates(store, context.dateTakensDB.getDateTakenOf(path)?.taken?.takeIf { it > 0L }, appKnown = true)
        } catch (e: Exception) {
            Dates(store, null, appKnown = false)
        }
    }

    /** 這份備份記的拍攝日期；舊版備份沒有記回傳 null */
    fun datesFor(context: Context, backup: File): Dates? = try {
        decodeDates(datesPrefs(context).getString(backup.name, null))
    } catch (e: Exception) {
        null
    }

    /**
     * 復原前呼叫（背景執行緒，寫回之前）：媒體庫的拍攝時間要放回哪個值，登記成這次操作（寫完要 commit），回傳操作編號。
     * - 備份時記到有值或 NULL：放回記的值。
     * - azu27 第六輪（原則 6；Codex 第 11 項）：備份時記到 0（1970 年的壞資料）或媒體庫沒有這一筆：原圖本來就沒有能用的
     *   拍攝日期。0 不寫成 1970（第五輪的規則），改放回 NULL（一樣是「沒有日期」）；不再借用現在這張的值
     *   （原本照舊保留現在的值：被別張蓋過的話，復原後的原圖會拿到別張的日期）。
     * - 不知道原本是什麼（舊版備份沒有記、舊版的「-」、查詢失敗）：Android 8～10 先查現在的值（[current]，查不到停手），
     *   再核對它是這張原圖自己的（[identity]，見 [sameAsBackup]），對得上才保留，對不上就回傳 null（呼叫的地方停手、原圖留著）。
     *   Android 11 以上本來就不寫，照做。
     */
    fun keepForRevert(
        path: String, dates: Dates?, sdk: Int = android.os.Build.VERSION.SDK_INT,
        identity: (Taken) -> Boolean = { false }, current: () -> Taken,
    ): Long? {
        val recorded: Taken? = when (val store = dates?.store) {
            is Taken.Value, Taken.Null -> store
            Taken.Zero, Taken.Absent -> Taken.Null
            else -> null
        }
        if (recorded != null) return AzuTakenKeep.newOp().also { AzuTakenKeep.keep(path, recorded, it) }
        val now = current()
        if (AzuTakenKeep.mustStop(now, sdk)) return null
        if (AzuTakenKeep.mayWriteTaken(sdk) && !identity(now)) return null
        return AzuTakenKeep.newOp().also { AzuTakenKeep.keep(path, now, it) }
    }

    /** 系統掃描、手動修正算出來的拍攝時間，跟 EXIF 寫的時間最多差多少（時區 ±14 小時、掃描改用檔案時間的 1 天，再留一點餘裕） */
    internal const val SAME_PHOTO_WINDOW_MS = 2 * 24 * 60 * 60 * 1000L

    /** EXIF 讀得到嗎、拍攝時間是多少（沒寫是 null） */
    data class ExifTaken(val readable: Boolean, val millis: Long?)

    /**
     * 舊版備份（沒記拍攝日期）復原前的核對：媒體庫現在的值 [now] 是不是這張原圖自己的。
     * - 原圖的 EXIF 讀不到：沒辦法確定，不算。
     * - 原圖有拍攝時間：現在的值要在它前後 [SAME_PHOTO_WINDOW_MS] 內（系統照 GPS、UTC、檔案時間算的都在這範圍裡；
     *   別張照片的日期通常差更遠）。
     * - 原圖沒有拍攝時間（截圖這類）：現在（編輯後）這張也要沒有；現在這張有的話，多半是別張蓋過來的，不算。
     */
    internal fun sameAsBackup(backup: ExifTaken, current: ExifTaken, now: Taken): Boolean = when {
        !backup.readable -> false
        backup.millis != null -> now is Taken.Value && kotlin.math.abs(now.millis - backup.millis) <= SAME_PHOTO_WINDOW_MS
        else -> current.readable && current.millis == null
    }

    /** 讀 EXIF 的拍攝時間（原始拍攝時間優先，照 EXIF 寫的時區算） */
    fun exifTaken(file: File): ExifTaken = try {
        val exif = androidx.exifinterface.media.ExifInterface(file.absolutePath)
        val original = exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME_ORIGINAL)
        val dateTime = original ?: exif.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME)
        val offset = exif.getAttribute(
            if (original != null) androidx.exifinterface.media.ExifInterface.TAG_OFFSET_TIME_ORIGINAL else androidx.exifinterface.media.ExifInterface.TAG_OFFSET_TIME
        )
        ExifTaken(true, dateTime?.let { AzuDateTaken.parse(it, offset) })
    } catch (e: Exception) {
        ExifTaken(false, null)
    }

    /** 給 [keepForRevert] 用的核對（只有要核對時才讀 EXIF） */
    fun identityForRevert(backup: File, current: File): (Taken) -> Boolean = { now -> sameAsBackup(exifTaken(backup), exifTaken(current), now) }

    /** 復原寫好之後呼叫（背景執行緒）：App 日期表放回備份時的樣子（備份時沒有紀錄就刪掉；沒查成功、舊版備份不動） */
    fun restoreAppDate(context: Context, path: String, dates: Dates?) {
        if (dates == null || !dates.appKnown) return
        AzuDateTakenKeep.applyAppEntry(
            context, path, dates.app?.let { AzuDateTakenKeep.AppEntry.Put(it) } ?: AzuDateTakenKeep.AppEntry.Delete
        )
    }

    /**
     * 使用者手動「修正拍攝日期」真的修好之後呼叫，只給修好的那幾張：備份時記的日期作廢（之後復原不會把修好的日期改回去）。
     * azu27 第六輪（Codex 第 12 項）：原本一開始就對全部選到的作廢，讀不到 EXIF、沒修成的也丟了原圖的日期快照
     */
    fun forgetDates(context: Context, paths: Collection<String>) = lock.withLock {
        val prefs = prefs(context)
        val editor = datesPrefs(context).edit()
        paths.forEach { p -> prefs.getString(key(p), null)?.let { editor.remove(it) } }
        editor.commit()
    }

    /** 同一個檔案可能寫成 /sdcard/... 或 /storage/emulated/0/...，統一成真正的路徑 */
    private fun key(path: String): String = try {
        File(path).canonicalPath
    } catch (e: Exception) {
        File(path).absolutePath
    }

    private fun print(file: File): String? = if (file.isFile) "${file.length()}:${file.lastModified() / 1000}" else null

    // 相簿每一格縮圖都會問「這張編輯過嗎」。清單和路徑換算記在記憶體裡，
    // 不然每畫一格都要複製一次整份紀錄、再問一次檔案系統，照片多、捲得快時會卡。
    @Volatile
    private var editedKeys: Set<String>? = null

    /** 紀錄裡的路徑用字串正規化過的版本（/sdcard 換成 /storage/emulated/0、不分大小寫），大部分格子靠它就答得出來 */
    @Volatile
    private var quickKeys: Set<String>? = null
    private val keyCache = LruCache<String, String>(4000)

    private fun cachedKey(path: String): String = keyCache.get(path) ?: key(path).also { keyCache.put(path, it) }

    /** 紀錄有變動之後呼叫，下次再重新讀 */
    private fun changed() {
        editedKeys = null
        quickKeys = null
    }

    /** 這張照片有沒有留著原圖（看圖頁選單用，一次只問一張） */
    fun has(context: Context, path: String): Boolean {
        if (backupFile(context, path) != null) {
            remember(context, path)
            return true
        }
        return relink(context, path) && backupFile(context, path) != null
    }

    /** 相簿縮圖用：這張是不是用 Azu 相簿編輯過（只查記憶體裡的清單，夠快） */
    fun isEdited(context: Context, path: String): Boolean {
        val keys = editedKeys ?: HashSet<String>().apply {
            addAll(prefs(context).all.keys)
            addAll(copies(context).all.keys)
        }.also { editedKeys = it }
        if (keys.isEmpty()) return false
        // 點子 12/25 A7：原本每格第一次都在畫面執行緒做 canonicalPath（問檔案系統）。
        // 先用字串比；媒體庫給的一般路徑（/storage/… 沒有 ./、../、//）字串比不到就是沒編輯過，不用再問檔案系統
        val quick = quickKeys ?: keys.mapTo(HashSet()) { org.fossify.commons.helpers.AzuPathKey.of(it) }.also { quickKeys = it }
        if (org.fossify.commons.helpers.AzuPathKey.of(path) in quick) return true
        if (AzuEditedLookup.isPlainStoragePath(path)) return false
        return cachedKey(path) in keys
    }

    /** 「儲存副本」之後呼叫 */
    fun markEdited(context: Context, path: String) {
        copies(context).edit().putBoolean(key(path), true).apply()
        changed()
        cleanupInBackground(context)
    }

    /** App 啟動、存完副本之後：背景整理一次（順便把每張照片現在的大小和時間記下來） */
    fun cleanupInBackground(context: Context) {
        val app = context.applicationContext
        Thread { try { cleanup(app) } catch (_: Exception) {} }.start()
    }

    private fun backupFile(context: Context, path: String): File? {
        val name = prefs(context).getString(key(path), null) ?: return null
        return File(dir(context), name).takeIf { it.isFile }
    }

    /** 復原時用：這張照片留著的原圖（照片剛改名、搬過來的話，會先把紀錄接過來） */
    fun originalFor(context: Context, path: String): File? = if (has(context, path)) backupFile(context, path) else null

    /** [backupOrWhy] 的結果：[DATE_UNKNOWN] = Android 8～10 查不到這張現在的拍攝時間（重試過），沒備份 */
    enum class Backup { DONE, FAILED, DATE_UNKNOWN }

    /**
     * azu27 第五輪（Codex 第 7 項）：備份時記的拍攝時間是「查詢失敗」，而且是 Android 8～10（掃描後要靠記的值放回去）：
     * 日後復原放不回原本的值，不備份，呼叫的地方也不覆蓋
     */
    fun mayBackup(dates: Dates, sdk: Int = android.os.Build.VERSION.SDK_INT): Boolean = !AzuTakenKeep.mustStop(dates.store ?: Taken.Failed, sdk)

    /** 同 [backupOrWhy]，只回傳有沒有保留好原圖 */
    fun backup(context: Context, path: String, readDates: () -> Dates = { currentDates(context, path) }): Boolean =
        backupOrWhy(context, path, readDates) == Backup.DONE

    /**
     * 覆蓋之前呼叫（背景執行緒）。已經有原圖就不再存。回傳 DONE 表示原圖已保留。
     * 第一次備份時一起記下原圖現在的拍攝日期（[readDates]，Codex 第 3 項），復原時放回。
     * azu27 第五輪（Codex 第 7 項）：Android 8～10 查不到這張現在的拍攝時間就不備份（[mayBackup]）；
     * 記日期、記備份檔名任何一個沒寫成功（commit 回傳 false）都算備份失敗，兩筆都拿掉、備份檔刪掉
     */
    fun backupOrWhy(context: Context, path: String, readDates: () -> Dates = { currentDates(context, path) }, sdk: Int = android.os.Build.VERSION.SDK_INT): Backup = lock.withLock {
        cleanup(context)
        if (has(context, path)) return Backup.DONE
        val dates = try {
            readDates()
        } catch (e: Exception) {
            Dates(Taken.Failed, null, appKnown = false)
        }
        if (!mayBackup(dates, sdk)) return Backup.DATE_UNKNOWN
        val dst = copyOriginal(File(path), dir(context)) ?: return Backup.FAILED
        val ok = recordBoth(
            putDates = { datesPrefs(context).edit().putString(dst.name, encodeDates(dates)).commit() },
            putName = { prefs(context).edit().putString(key(path), dst.name).commit() },
            removeName = { prefs(context).edit().remove(key(path)).commit() },
            removeDates = { datesPrefs(context).edit().remove(dst.name).commit() },
        )
        if (!ok) {
            dst.delete()
            return Backup.FAILED
        }
        changed()
        Backup.DONE
    }

    /**
     * 備份的兩筆紀錄（記日期、記備份檔名）都要寫成功才算數：任何一筆失敗（commit 回傳 false 或出錯）兩筆都拿掉、回傳 false
     * （原本不看 commit 的結果，日期沒記到也當備份成功，之後復原放不回原本的日期）
     */
    internal fun recordBoth(putDates: () -> Boolean, putName: () -> Boolean, removeName: () -> Unit, removeDates: () -> Unit): Boolean {
        val ok = try {
            putDates() && putName()
        } catch (e: Exception) {
            false
        }
        if (!ok) {
            try {
                removeName()
            } catch (e: Exception) {
            }
            try {
                removeDates()
            } catch (e: Exception) {
            }
        }
        return ok
    }

    /**
     * 把原圖複製一份到 [folder]（隨機檔名、副檔名照舊），大小要對得上，修改時間設成跟原圖一樣。
     * 失敗回傳 null，不留半份檔案。
     */
    internal fun copyOriginal(src: File, folder: File): File? {
        if (!src.isFile || !src.canRead()) return null
        folder.mkdirs()
        val dst = File(folder, UUID.randomUUID().toString() + if (src.extension.isNotEmpty()) "." + src.extension else "")
        return try {
            src.copyTo(dst, overwrite = true)
            if (dst.length() != src.length()) throw IllegalStateException("copy size mismatch")
            dst.setLastModified(src.lastModified())
            dst
        } catch (e: Exception) {
            dst.delete()
            null
        }
    }

    /**
     * 看圖頁「復原成原始照片」：把留著的原圖寫回 [target]。先寫暫存檔、大小對得上才一次換上（中途閃退照片不會壞）。
     * 回傳 NO_DIRECT_ACCESS 表示這個位置要走 SAF（呼叫的地方另外處理）。
     * 換上後的修改時間：不是原封不動改回原圖的，而是復原前這個檔的時間再加 1 秒。時間只往後走：改回原圖的時間的話，
     * 之後再編輯一次又會是「原圖 + 1 秒」，跟第一次編輯撞時間，Google 相簿會拿出第一次編輯時快取的圖（見 AzuMediaDates.afterContentChange）。
     * azu27 第五輪（Codex 第 10 項）：這個時間由 AzuSafeWrite 在寫入鎖裡讀、算、改，實際用的記到 [stamp]
     * （原本在鎖外先算、換上之後再改一次，跟別的寫入撞在一起會把舊的時間寫回去）。
     */
    fun writeBack(backup: File, target: File, stamp: AzuSafeWrite.Stamp? = null): AzuSafeWrite.Result = try {
        AzuSafeWrite.replace(target, verify = { it.length() == backup.length() }, stamp = stamp) { o ->
            backup.inputStream().use { it.copyTo(o) }
            true
        }
    } catch (e: Exception) {
        AzuSafeWrite.Result.FAILED
    }

    /** 復原完成後呼叫：刪掉留著的原圖 */
    fun forget(context: Context, path: String) = lock.withLock {
        val k = key(path)
        backupFile(context, path)?.let { b ->
            b.delete()
            datesPrefs(context).edit().remove(b.name).commit()
        }
        prefs(context).edit().remove(k).commit()
        if (!copies(context).contains(k)) {
            prints(context).edit().remove(k).apply()
            goneSince(context).edit().remove(k).apply()
        }
        changed()
    }

    /** 把這張照片現在的大小和修改時間記下來（有變才寫） */
    private fun remember(context: Context, path: String) {
        val k = key(path)
        val now = print(File(k)) ?: return
        val p = prints(context)
        if (p.getString(k, null) != now) p.edit().putString(k, now).apply()
    }

    /**
     * 這個路徑沒有紀錄時：看是不是某張「編輯過、現在原本的位置已經沒有」的照片改名或搬過來的
     * （檔案大小和修改時間一樣），是的話把紀錄接到新的路徑。回傳 true 表示有接到。
     */
    private fun relink(context: Context, path: String): Boolean {
        val p = prints(context)
        val all = p.all
        if (all.isEmpty()) return false
        if (!lock.tryLock()) return false
        try {
            return relinkLocked(context, path, all)
        } finally {
            lock.unlock()
        }
    }

    /**
     * 相簿載入一個資料夾之後呼叫（背景執行緒）：裡面如果有改名、搬過來的「編輯過」照片，把紀錄接上。
     * 平常沒有「不見的照片」時馬上就結束（不會去碰每個檔案）。回傳有沒有接到。
     */
    fun relinkAll(context: Context, paths: List<String>): Boolean {
        if (paths.isEmpty()) return false
        val all = prints(context).all
        if (all.isEmpty()) return false
        val prefs = prefs(context)
        val copies = copies(context)
        // 編輯過、原本的位置現在沒有的那些照片的檔案大小
        val goneSizes = HashSet<String>()
        for ((oldKey, value) in all) {
            if ((prefs.contains(oldKey) || copies.contains(oldKey)) && isGone(oldKey)) {
                (value as? String)?.substringBefore(':')?.let { goneSizes.add(it) }
            }
        }
        if (goneSizes.isEmpty()) return false
        var any = false
        for (path in paths) {
            // 回收桶裡的（路徑不是 / 開頭）不接；檔案大小對得上的才去確認修改時間
            // （相簿清單裡的大小平常是空的，所以直接問檔案）
            if (!path.startsWith("/") || File(path).length().toString() !in goneSizes) continue
            val linked = lock.withLock { relinkLocked(context, path, prints(context).all) }
            if (linked) any = true
        }
        return any
    }

    private fun relinkLocked(context: Context, path: String, all: Map<String, *>): Boolean {
        val p = prints(context)
        val k = key(path)
        val prefs = prefs(context)
        val copies = copies(context)
        if (prefs.contains(k) || copies.contains(k)) return false
        val now = print(File(k)) ?: return false
        val old = all.entries.firstOrNull { (oldKey, value) ->
            value == now && oldKey != k && (prefs.contains(oldKey) || copies.contains(oldKey)) && isGone(oldKey)
        }?.key ?: return false

        prefs.getString(old, null)?.let { prefs.edit().remove(old).putString(k, it).commit() }
        if (copies.contains(old)) copies.edit().remove(old).putBoolean(k, true).commit()
        p.edit().remove(old).putString(k, now).commit()
        goneSince(context).edit().remove(old).apply()
        changed()
        return true
    }

    /**
     * 整理紀錄：
     * - 原圖檔案不見的紀錄直接清掉。
     * - 照片還在：把現在的大小和修改時間記下來。
     * - 照片不見：先記下發現的時間，超過 30 天還沒回來（也沒被接到新路徑）才清掉。
     */
    fun cleanup(context: Context) = lock.withLock {
        val now = System.currentTimeMillis()
        val prefs = prefs(context)
        val copies = copies(context)
        val prints = prints(context)
        val gone = goneSince(context)
        val folder = dir(context)
        val editor = prefs.edit()
        val copyEditor = copies.edit()
        val printEditor = prints.edit()
        val goneEditor = gone.edit()
        val keepMs = goneKeepMs(context)

        /** 照片不見超過期限了嗎（順便更新「大小:時間」和「不見多久」的紀錄） */
        fun expired(path: String): Boolean {
            if (!isGone(path)) {
                if (gone.contains(path)) goneEditor.remove(path)
                print(File(path))?.let { if (prints.getString(path, null) != it) printEditor.putString(path, it) }
                return false
            }
            val since = gone.getLong(path, 0L)
            if (since == 0L || since > now) {
                goneEditor.putLong(path, now)
                return false
            }
            return now - since > keepMs
        }

        val kept = HashSet<String>()
        val alive = HashSet<String>()
        for ((path, value) in prefs.all) {
            val name = value as? String
            val backup = name?.let { File(folder, it) }
            if (backup == null || !backup.isFile || expired(path)) {
                backup?.delete()
                editor.remove(path)
            } else {
                kept.add(name)
                alive.add(path)
            }
        }
        for (path in copies.all.keys) {
            if (expired(path)) copyEditor.remove(path) else alive.add(path)
        }
        // 已經沒有對應紀錄的「大小:時間」和「不見多久」
        prints.all.keys.forEach { if (it !in alive) printEditor.remove(it) }
        gone.all.keys.forEach { if (it !in alive) goneEditor.remove(it) }

        editor.commit()
        copyEditor.commit()
        printEditor.commit()
        goneEditor.commit()
        changed()
        // 沒有紀錄的孤兒檔案
        folder.listFiles()?.forEach { if (it.name !in kept) it.delete() }
        // 備份已經不在的日期紀錄
        val dates = datesPrefs(context)
        val datesEditor = dates.edit()
        var datesChanged = false
        dates.all.keys.forEach { if (it !in kept) { datesEditor.remove(it); datesChanged = true } }
        if (datesChanged) datesEditor.commit()
    }

    /**
     * 照片確定不在了：檔案不存在，而且它所在的儲存空間是接著的。
     * 記憶卡、隨身碟拔掉時上面的照片也「不存在」，那種不算，等插回來再說
     * （不然拔掉記憶卡後，卡上照片的原圖會被當成沒用的清掉）。
     */
    private fun isGone(path: String): Boolean {
        val file = File(path)
        if (file.exists()) return false
        return when (Environment.getExternalStorageState(file)) {
            Environment.MEDIA_MOUNTED -> true
            // 不在任何已知的儲存空間裡：/storage 底下的就是拔掉的記憶卡或隨身碟
            else -> !path.startsWith("/storage/") && !path.startsWith("/mnt/")
        }
    }

    /** 設定頁用：留著的原圖有幾張、總共多大 */
    fun usage(context: Context): Pair<Int, Long> {
        val files = dir(context).listFiles()?.filter { it.isFile }.orEmpty()
        return files.size to files.sumOf { it.length() }
    }

    /**
     * 設定頁「清除保留的原圖」：刪掉所有留著的原圖。
     * 編輯過的照片本身不動，縮圖上的「編輯過」小筆也保留（改記到 azu_edited_copies）。
     */
    fun clearAll(context: Context) = lock.withLock {
        val prefs = prefs(context)
        val copyEditor = copies(context).edit()
        for (path in prefs.all.keys) {
            if (File(path).exists()) copyEditor.putBoolean(path, true)
        }
        copyEditor.commit()
        prefs.edit().clear().commit()
        datesPrefs(context).edit().clear().commit()
        changed()
        dir(context).listFiles()?.forEach { it.delete() }
    }
}

package org.fossify.gallery.azu

import android.content.Context
import android.os.Environment
import android.util.LruCache
import org.fossify.commons.helpers.AzuHash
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
 * - azu27 第七輪（Codex 第 11 項）：備份時一起記下原圖的內容雜湊，之後 App 每次寫這張照片都記「最後寫進去的是哪一份」（[Marks]）。
 *   復原前要證明現在這張就是那一份（[planRevert]）：證明得了才把原圖寫回原位、放回備份時記的日期；
 *   證明不了（舊版留下的備份沒有記、之後被別的程式改過、被別張蓋過）就不碰現在這張、不動任何日期，原圖另存一份並告訴使用者。
 *   原本靠拍攝日期接不接近來猜是不是同一張（同一天拍的兩張分不出來），而且備份有記日期的根本不核對。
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

    /** 備份的身分紀錄（[Marks]），key 是備份檔名 */
    private fun marksPrefs(context: Context) = context.getSharedPreferences("azu_original_marks", Context.MODE_PRIVATE)

    /**
     * azu27 第七輪（Codex 第 11 項）：一份原圖備份的身分紀錄。
     * [original]：備份檔本身的大小和雜湊（備份時邊抄邊算、讀回確認過）。
     * [last]：App 最後寫進那張照片的內容；剛備份、還沒寫的時候就是原圖。null = 接不上了——那張照片在 App 兩次寫入之間
     * 被別的程式改過（或 App 寫的時候沒看到寫入前的內容），現在那個位置的內容不保證是照這份原圖編輯出來的。
     */
    data class Marks(val original: AzuHash.Copied, val last: AzuHash.Copied?)

    /** 存成字串：`o:<大小>:<雜湊>|l:<大小>:<雜湊>`，接不上了是 `l:-` */
    internal fun encodeMarks(m: Marks): String =
        "o:${m.original.size}:${m.original.sha}|l:" + (m.last?.let { "${it.size}:${it.sha}" } ?: "-")

    /** 沒有記（舊版留下的備份）、讀不懂回傳 null */
    internal fun decodeMarks(raw: Any?): Marks? {
        if (raw !is String) return null
        val parts = raw.split('|')
        if (parts.size != 2 || !parts[0].startsWith("o:") || !parts[1].startsWith("l:")) return null
        fun hash(s: String): AzuHash.Copied? {
            val size = s.substringBefore(':', "").toLongOrNull() ?: return null
            val sha = s.substringAfter(':', "")
            return if (size >= 0L && sha.length == 64 && sha.all { it in '0'..'9' || it in 'a'..'f' }) AzuHash.Copied(size, sha) else null
        }
        val original = hash(parts[0].removePrefix("o:")) ?: return null
        val last = parts[1].removePrefix("l:")
        return if (last == "-") Marks(original, null) else Marks(original, hash(last) ?: return null)
    }

    /** 這份備份的身分紀錄；舊版留下的備份沒有記回傳 null */
    fun marksFor(context: Context, backup: File): Marks? = try {
        decodeMarks(marksPrefs(context).getString(backup.name, null))
    } catch (e: Exception) {
        null
    }

    /** 這個檔現在的大小和雜湊（背景執行緒；不在、讀不到是 null） */
    fun hashOf(file: File): AzuHash.Copied? = AzuSafeWrite.hashOf(file)

    /** 這個路徑有沒有留著原圖（只查紀錄，夠快）：AzuSafeWrite 靠它決定換上之前要不要先算一次寫入前的雜湊 */
    fun tracks(context: Context, path: String): Boolean = try {
        prefs(context).contains(key(path))
    } catch (e: Exception) {
        false
    }

    /**
     * App 又寫了這張照片一次：寫入前是 [before]、寫進去的是 [wrote]（不知道是 null）。
     * 寫入前就是上次記的那一份（[Marks.last]）才接得下去，改記成這次寫的；對不上、不知道就記成接不上了。
     */
    internal fun nextMarks(marks: Marks, before: AzuHash.Copied?, wrote: AzuHash.Copied?): Marks =
        if (marks.last != null && before != null && before == marks.last && wrote != null) marks.copy(last = wrote) else marks.copy(last = null)

    /**
     * AzuSafeWrite 把 [path] 的內容換好之後叫（還在那張的寫入鎖裡，見 AzuSafeWrite.onWritten）：
     * 這張有留原圖、而且有身分紀錄的，更新「App 最後寫進去的是哪一份」。寫不進去就留著舊的（之後復原時對不上，只會另存、不會蓋錯）。
     * 不拿 [lock]（備份、整理的時候不會反過來等寫入鎖，這裡也不等它們）：一次只改一筆紀錄。
     */
    fun noteWritten(context: Context, path: String, before: AzuHash.Copied?, wrote: AzuHash.Copied?) {
        try {
            // azu27 第九輪：內容寫進去了，這張的備份就不是「新建、沒人用過」的了（見 dropFresh）
            noLongerFresh(key(path))
            val name = prefs(context).getString(key(path), null) ?: return
            val store = marksPrefs(context)
            val next = notedMarks(store.getString(name, null), before, wrote) { hashOf(File(path)) } ?: return
            store.edit().putString(name, next).commit()
        } catch (e: Exception) {
        }
    }

    /**
     * [noteWritten] 的判斷（不碰偏好設定）：[raw] 現在存的身分紀錄 → 要改存成什麼；沒有紀錄（舊版備份）、不用改回傳 null。
     * [wrote] 不知道（改名換上的那條不另外算）就用 [current] 讀照片現在的內容
     */
    internal fun notedMarks(raw: String?, before: AzuHash.Copied?, wrote: AzuHash.Copied?, current: () -> AzuHash.Copied?): String? {
        val marks = decodeMarks(raw) ?: return null
        val next = nextMarks(marks, before, wrote ?: current())
        return if (next != marks) encodeMarks(next) else null
    }

    /** 復原時證明不了的原因 */
    enum class Unproven {
        /** 舊版留下的備份：沒有記原圖的雜湊，也沒有記 App 最後寫進去的是哪一份 */
        OLD_BACKUP,

        /** 現在這張不是 App 最後寫進去的那一份（被別的程式改過、被別張蓋過、被接到別張上） */
        CHANGED,
    }

    /** 復原要怎麼做（[planRevert]） */
    sealed class Revert {
        /** 證明得了現在這張就是 App 照這份原圖編輯、最後寫進去的那一份：原圖寫回原位、放回備份時記的日期 */
        object InPlace : Revert()

        /** 證明不了：現在這張不動、不動任何日期，原圖另存一份 */
        data class SaveCopy(val why: Unproven) : Revert()

        /** 留著的原圖讀不到、或跟備份時記的不一樣（壞了）：不復原，什麼都不動 */
        object BackupDamaged : Revert()

        /** 現在這張的內容跟留著的原圖一模一樣：不用寫，把留著的那份拿掉就好（照片和日期都不動） */
        object AlreadyOriginal : Revert()
    }

    /**
     * 復原前的核對（azu27 第七輪，Codex 第 11 項）。[marks] 這份備份的身分紀錄，[backup] 備份檔現在的雜湊，
     * [current] 照片現在的雜湊（讀不到是 null）。只認內容：日期接近、大小一樣、修改時間對得上都不算證明。
     */
    fun planRevert(marks: Marks?, backup: AzuHash.Copied?, current: AzuHash.Copied?): Revert = when {
        backup == null || (marks != null && backup != marks.original) -> Revert.BackupDamaged
        current != null && current == backup -> Revert.AlreadyOriginal
        marks == null -> Revert.SaveCopy(Unproven.OLD_BACKUP)
        marks.last != null && current != null && current == marks.last -> Revert.InPlace
        else -> Revert.SaveCopy(Unproven.CHANGED)
    }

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
     * - 不知道原本是什麼（舊版的「-」、查詢失敗）：Android 8～10 先查現在的值（[current]，查不到停手），
     *   而且要已經證明現在這張就是這份原圖編輯出來的（[identity]；azu27 第七輪起由內容雜湊證明，見 [planRevert]，
     *   呼叫的地方證明過才進得來）才保留，不然回傳 null（呼叫的地方停手、原圖留著）。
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
     * azu27 第九輪（實測發現的舊問題①）：[backupOrWhy] 這一次是不是新建了一份備份，而且之後還沒有人用過它（[made]）。
     * 一次操作（旋轉、縮小、編輯存檔）自己拿一個；之後沒存成，交給 [dropFresh] 把這次留的東西撤掉。
     * 本來就有的備份不算；別的操作靠著這份備份要動手了、或 App 已經把內容寫進那張照片，就不再算（[noLongerFresh]）
     */
    class Fresh {
        @Volatile
        var made = false
            internal set
    }

    /** 新建之後還沒有人用過的備份，是哪一次操作建的（照片路徑的鍵 → 那次操作）。只在記憶體裡：重開 App 就沒有「這次操作」了 */
    private val freshOwners = java.util.concurrent.ConcurrentHashMap<String, Fresh>()

    /** [backupOrWhy] 新建了一份備份：記下是 [fresh] 這次操作建的（呼叫的人沒有要記就是 null）。同一張之前記的作廢 */
    internal fun madeFresh(key: String, fresh: Fresh?) {
        if (fresh == null) {
            noLongerFresh(key)
            return
        }
        fresh.made = true
        freshOwners.put(key, fresh)?.let { if (it !== fresh) it.made = false }
    }

    /**
     * 這份備份不再是「新建、沒人用過」的了：別的操作發現已經有原圖、靠著它要動手（[backupOrWhy]），App 把內容寫進了那張照片
     * （[noteWritten]），或備份已經拿掉（[forget]）。建它的那次操作之後就算沒存成，也不能再把它撤掉——
     * 不然另一個操作以為原圖留著、動手改了照片，原圖卻已經被撤掉
     */
    internal fun noLongerFresh(key: String) {
        freshOwners.remove(key)?.made = false
    }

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
     * 記日期、記備份檔名任何一個沒寫成功（commit 回傳 false）都算備份失敗，兩筆都拿掉、備份檔刪掉。
     * azu27 第九輪：[fresh] 有給的話，這次真的新建了一份（兩筆紀錄都寫成了）才記上去；本來就有的、沒備份成的都不記
     */
    fun backupOrWhy(context: Context, path: String, readDates: () -> Dates = { currentDates(context, path) }, sdk: Int = android.os.Build.VERSION.SDK_INT, fresh: Fresh? = null): Backup = lock.withLock {
        cleanup(context)
        if (has(context, path)) {
            // azu27 第九輪：本來就有原圖，這次操作要靠著它動手了：建它的那次操作不能再把它撤掉（見 noLongerFresh）
            noLongerFresh(key(path))
            return Backup.DONE
        }
        val dates = try {
            readDates()
        } catch (e: Exception) {
            Dates(Taken.Failed, null, appKnown = false)
        }
        if (!mayBackup(dates, sdk)) return Backup.DATE_UNKNOWN
        var hash: AzuHash.Copied? = null
        val dst = copyOriginal(File(path), dir(context)) { hash = it } ?: return Backup.FAILED
        val ok = recordBoth(
            // azu27 第七輪（Codex 第 11 項）：原圖的雜湊跟日期一起記（剛備份：App 最後看到那個位置的內容就是原圖）；
            // 任何一筆沒寫成都算備份失敗
            putDates = {
                val mark = hash
                mark != null && datesPrefs(context).edit().putString(dst.name, encodeDates(dates)).commit() &&
                    marksPrefs(context).edit().putString(dst.name, encodeMarks(Marks(mark, mark))).commit()
            },
            putName = { prefs(context).edit().putString(key(path), dst.name).commit() },
            removeName = { prefs(context).edit().remove(key(path)).commit() },
            removeDates = {
                datesPrefs(context).edit().remove(dst.name).commit()
                marksPrefs(context).edit().remove(dst.name).commit()
            },
        )
        if (!ok) {
            dst.delete()
            return Backup.FAILED
        }
        changed()
        madeFresh(key(path), fresh)
        Backup.DONE
    }

    /**
     * azu27 第九輪（實測發現的舊問題①）：這次操作才新建的備份，後來沒存成——把它撤掉，等於這次沒按過。
     * 多選旋轉寫不進去的時候，原本每一張都留下一份原圖備份、在縮圖上標成「編輯過」，照片其實一個位元組都沒變。
     *
     * 只在證明得了的時候撤：這份備份是這次操作新建的、之後沒有人用過（[Fresh.made]）；照片現在的內容（整份讀過算雜湊，背景執行緒）
     * 就是備份的那一份，而且 App 沒有再寫進別的內容（[mayDropFresh]）。這時把備份、它的日期和身分紀錄、「編輯過」的紀錄一起拿掉
     * （[forget]）。回傳有沒有拿掉。
     * 其他情況都留著：不是這次新建的（原本就編輯過）、照片讀不到、內容已經不一樣（寫到一半、寫壞了放不回去——這時備份正好用得上）。
     */
    fun dropFresh(context: Context, path: String, fresh: Fresh?): Boolean = try {
        dropFreshIf(
            fresh,
            current = { hashOf(File(path)) },
            marks = { backupFile(context, path)?.let { marksFor(context, it) } },
            drop = { forget(context, path) },
        )
    } catch (e: Exception) {
        false
    }

    /**
     * [dropFresh] 的流程（不碰偏好設定）：不是這次新建的不讀也不查。照片在鎖外面讀（要讀整份）；讀的期間別的操作可能已經
     * 靠著這份備份動手，所以進了鎖再看一次 [Fresh.made]，再查身分紀錄，證明得了才叫 [drop]
     */
    internal fun dropFreshIf(fresh: Fresh?, current: () -> AzuHash.Copied?, marks: () -> Marks?, drop: () -> Unit): Boolean {
        if (fresh == null || !fresh.made) return false
        val now = current() ?: return false
        return lock.withLock {
            if (!fresh.made || !mayDropFresh(marks(), now)) return false
            drop()
            fresh.made = false
            true
        }
    }

    /**
     * 這次新建的備份可不可以撤掉。[marks] 那份備份的身分紀錄，[current] 照片現在的雜湊（讀不到是 null）。
     * 要三件事都成立：有身分紀錄；App 最後寫進那個位置的就是原圖（剛備份、還沒寫成任何東西）；照片現在的內容就是那份原圖。
     * 只認內容（大小＋雜湊），修改時間、檔案大小一樣都不算證明。
     */
    internal fun mayDropFresh(marks: Marks?, current: AzuHash.Copied?): Boolean =
        marks != null && current != null && marks.last == marks.original && current == marks.original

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
     * 把原圖複製一份到 [folder]（隨機檔名、副檔名照舊），修改時間設成跟原圖一樣。失敗回傳 null，不留半份檔案。
     * azu27 第七輪（Codex 第 11 項，原則 7）：邊抄邊算雜湊（一塊一塊讀），存下來的那份讀回來再算一次，大小、雜湊都一樣才算數
     * （原本整份抄完只比大小）；抄到的大小和雜湊交給 [hashOut]。
     */
    internal fun copyOriginal(src: File, folder: File, hashOut: ((AzuHash.Copied) -> Unit)? = null): File? {
        if (!src.isFile || !src.canRead()) return null
        folder.mkdirs()
        val dst = File(folder, UUID.randomUUID().toString() + if (src.extension.isNotEmpty()) "." + src.extension else "")
        return try {
            val copied = src.inputStream().use { i ->
                java.io.FileOutputStream(dst).use { o ->
                    AzuHash.copy(i, o).also {
                        try {
                            o.fd.sync()
                        } catch (e: Exception) {
                        }
                    }
                }
            }
            var back = -1L
            if (copied.size != src.length() || AzuHash.sha256({ dst.inputStream() }) { back = it } != copied.sha || back != copied.size) {
                throw IllegalStateException("copy mismatch")
            }
            dst.setLastModified(src.lastModified())
            hashOut?.invoke(copied)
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
    fun writeBack(backup: File, target: File, stamp: AzuSafeWrite.Stamp? = null, expect: AzuHash.Copied? = null): AzuSafeWrite.Result = try {
        AzuSafeWrite.replace(target, verify = { it.length() == backup.length() }, stamp = stamp, expect = expect) { o ->
            backup.inputStream().use { it.copyTo(o) }
            true
        }
    } catch (e: Exception) {
        AzuSafeWrite.Result.FAILED
    }

    // ---------------------------------------------------------------- 復原的流程（azu27 第七輪）

    /**
     * [revert] 要碰的 App 外面的東西：畫面給真的（偏好設定、媒體庫、匯出、記憶卡），單元測試給假的。
     * 每一個都只在 [revert] 裡、這張照片的操作鎖裡叫
     */
    class RevertIo(
        /** 這份備份的身分紀錄（[marksFor]） */
        val marks: () -> Marks?,
        /** 備份時記的拍攝日期（[datesFor]） */
        val dates: () -> Dates?,
        /** 媒體庫現在記的這張的拍攝時間（[AzuTakenKeep.before]）；只有備份時沒記到日期才會問 */
        val takenNow: () -> Taken,
        /** 把 App 裡的檔另存到看得到的資料夾，確定存好（讀回雜湊相同）才回傳結果（[AzuRescueExport.export]） */
        val export: (AzuRescueCopy.Request) -> AzuRescueCopy.Result?,
        /** 改名換不上、要走記憶卡那條路（[AzuSafeWrite.replaceViaSaf]）；沒有這條路回傳 NO_DIRECT_ACCESS */
        val viaSaf: (AzuSafeWrite.Stamp, AzuHash.Copied?) -> AzuSafeWrite.Result = { _, _ -> AzuSafeWrite.Result.NO_DIRECT_ACCESS },
        /** 寫回之後：App 日期表放回備份時的樣子（[restoreAppDate]） */
        val restoreAppDate: (Dates?) -> Unit = {},
        /** 原圖已經另存出去：App 裡那一份和它的紀錄拿掉（[settleExported]） */
        val settleExported: () -> Unit = {},
        /** 照片已經是原圖：留著的那一份拿掉（[forget]） */
        val forgetBackup: () -> Unit = {},
        val sdk: Int = android.os.Build.VERSION.SDK_INT,
        /** 把留著的原圖寫回原位（[writeBack]；單元測試拿來模擬「這個位置不能直接寫」） */
        val write: (File, File, AzuSafeWrite.Stamp, AzuHash.Copied?) -> AzuSafeWrite.Result = { b, target, stamp, expect -> writeBack(b, target, stamp, expect) },
    )

    /** [revert] 做了什麼（畫面照它提示、收尾） */
    sealed class Reverted {
        /** 原圖寫回原位了。拍攝時間登記好、提交了（掃描完放回），App 日期表也放回了；留著的原圖還在，畫面收尾時才拿掉 */
        class Restored(val stamp: AzuSafeWrite.Stamp) : Reverted()

        /**
         * 只剩「直接打開照片寫」這條路，要先問使用者授權：畫面接手（azuDirectWrite）。
         * 拍攝時間登記了（[takenOp]）還沒提交：寫成功才提交，沒寫成要拿掉
         */
        class NeedsDirect(
            val stamp: AzuSafeWrite.Stamp, val takenOp: Long, val dates: Dates?,
            val seen: AzuPhotoOp.Version, val expect: AzuHash.Copied?,
        ) : Reverted()

        /** 沒寫成，照片還是原樣（原因在 [stamp] 的 direct）；登記的拍攝時間已經拿掉 */
        class WriteFailed(val stamp: AzuSafeWrite.Stamp) : Reverted()

        /** Android 8～10 查不到現在的拍攝時間：沒寫 */
        object DateUnsure : Reverted()

        /** 照片的內容已經跟原圖一模一樣：什麼都沒寫，留著的那一份拿掉了 */
        object Already : Reverted()

        /** 證明不了：照片沒動，原圖另存好了（App 裡那一份拿掉了） */
        class CopySaved(val saved: AzuRescueCopy.Result) : Reverted()

        /** 證明不了，原圖也存不出去：照片沒動，App 裡那一份留著 */
        object CopyFailed : Reverted()

        /** 留著的原圖跟備份時記的不一樣：什麼都沒做 */
        object BackupDamaged : Reverted()

        /** 該怎麼做跟使用者確認時看到的不一樣了（確認之後照片又變了）：什麼都沒做，請使用者再按一次 */
        object Changed : Reverted()
    }

    /**
     * 復原（背景執行緒）。整段在這張照片的操作鎖裡（Codex 第 16 項）：進了鎖重新核對一次（[planRevert]），
     * 做法跟使用者確認時看到的（[confirmed]）一樣才動手。
     * - 證明得了（[Revert.InPlace]）：登記媒體庫的拍攝時間（備份時記的，見 [keepForRevert]）→ 把原圖寫回原位
     *   （先暫存檔再換上；換上、打開之前再比一次要蓋掉的就是證明過的那一份）→ 寫好了才提交拍攝時間、放回 App 日期表。
     * - 證明不了（[Revert.SaveCopy]）：照片、媒體庫、App 日期表都不碰（不登記任何拍攝時間），原圖另存到看得到的資料夾
     *   （檔名結尾「-原圖」，修改時間照原圖的、拍攝時間照備份時記的），確認存好才把 App 裡那一份拿掉；存不出去就留著。
     * 原本這一段寫在看圖頁裡（測不到），而且靠拍攝日期接不接近來認照片（Codex 第 11 項）。
     */
    fun revert(path: String, backup: File, confirmed: Revert, io: RevertIo): Reverted = AzuPhotoOp.run(path) {
        val seen = AzuPhotoOp.versionOf(path)
        val marks = io.marks()
        val plan = planRevert(marks, hashOf(backup), hashOf(File(path)))
        if (plan != confirmed) return@run Reverted.Changed
        when (plan) {
            Revert.BackupDamaged -> Reverted.BackupDamaged
            Revert.AlreadyOriginal -> {
                // 內容已經跟原圖一模一樣：照片、修改時間、拍攝時間都不動，只把留著的那一份拿掉
                io.forgetBackup()
                Reverted.Already
            }

            is Revert.SaveCopy -> {
                val taken = io.dates()?.store?.let { AzuDirectJournal.takenCode(it) } ?: AzuDirectJournal.NO_TAKEN
                val request = AzuRescueCopy.Request(backup, AzuRescueCopy.originalName(File(path).name), backup.lastModified(), taken)
                val saved = try {
                    io.export(request)
                } catch (e: Exception) {
                    null
                } ?: return@run Reverted.CopyFailed
                io.settleExported()
                Reverted.CopySaved(saved)
            }

            Revert.InPlace -> {
                // 進得了這裡：marks.last 就是照片現在的內容（剛剛在鎖裡比過）
                val expect = marks?.last
                val dates = io.dates()
                val stamp = AzuSafeWrite.Stamp()
                // 寫回原圖前登記拍攝時間，寫好了才 commit，掃描完放回（見 AzuTakenKeep）。放回的是「備份原圖當下」記的值；
                // 備份時沒查到的保留現在的值——這張已經用內容雜湊證明是照這份原圖編輯出來的（identity 一律成立）
                val takenOp = keepForRevert(path, dates, io.sdk, identity = { true }, current = io.takenNow) ?: return@run Reverted.DateUnsure
                val safe = io.write(backup, File(path), stamp, expect).let { r ->
                    if (r != AzuSafeWrite.Result.NO_DIRECT_ACCESS) r else try {
                        io.viaSaf(stamp, expect)
                    } catch (e: Exception) {
                        AzuSafeWrite.Result.NO_DIRECT_ACCESS
                    }
                }
                when (safe) {
                    AzuSafeWrite.Result.OK -> {
                        AzuTakenKeep.commit(path, takenOp)
                        io.restoreAppDate(dates)
                        Reverted.Restored(stamp)
                    }
                    // 只拿掉這次登記的（Codex 第 16 項）；原因記在 stamp.direct（Codex 第 17 項）
                    AzuSafeWrite.Result.FAILED -> {
                        AzuTakenKeep.forget(path, takenOp)
                        Reverted.WriteFailed(stamp)
                    }
                    AzuSafeWrite.Result.NO_DIRECT_ACCESS -> Reverted.NeedsDirect(stamp, takenOp, dates, seen, expect)
                }
            }
        }
    }

    /** 復原完成後呼叫：刪掉留著的原圖 */
    fun forget(context: Context, path: String) = lock.withLock {
        val k = key(path)
        noLongerFresh(k)
        backupFile(context, path)?.let { b ->
            b.delete()
            datesPrefs(context).edit().remove(b.name).commit()
            marksPrefs(context).edit().remove(b.name).commit()
        }
        prefs(context).edit().remove(k).commit()
        if (!copies(context).contains(k)) {
            prints(context).edit().remove(k).apply()
            goneSince(context).edit().remove(k).apply()
        }
        changed()
    }

    /**
     * 證明不了、原圖已經另存出去（確認存好了）之後呼叫（azu27 第七輪，Codex 第 11 項）：App 裡留著的那份和它的日期、身分紀錄拿掉
     * （看得到的資料夾裡已經有一份了；留著的話每按一次就再另存一份）。照片本身不動，縮圖上的「編輯過」小筆留著
     * （改記到 azu_edited_copies，跟 [clearAll] 一樣）。
     */
    fun settleExported(context: Context, path: String) = lock.withLock {
        val k = key(path)
        copies(context).edit().putBoolean(k, true).commit()
        backupFile(context, path)?.let { b ->
            b.delete()
            datesPrefs(context).edit().remove(b.name).commit()
            marksPrefs(context).edit().remove(b.name).commit()
        }
        prefs(context).edit().remove(k).commit()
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
        // 備份已經不在的身分紀錄
        val marks = marksPrefs(context)
        val marksEditor = marks.edit()
        var marksChanged = false
        marks.all.keys.forEach { if (it !in kept) { marksEditor.remove(it); marksChanged = true } }
        if (marksChanged) marksEditor.commit()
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
        marksPrefs(context).edit().clear().commit()
        changed()
        dir(context).listFiles()?.forEach { it.delete() }
    }
}

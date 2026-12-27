package org.fossify.commons.helpers

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * Azu 相簿（12/25）：任何會讓系統重新掃描照片的動作（複製、搬移、改名、旋轉、調整尺寸、從回收桶還原、
 * 復原成原始照片、編輯器存檔…），掃描完都把媒體庫的拍攝時間（datetaken）放回動作前的值。
 *
 * 原因：EXIF 拍攝時間沒寫時區時，Android 9 的系統掃描會照「檔案修改時間跟拍攝時間差多少」決定當 UTC 還是當地時間算，
 * Android 10 以上推不出時區就給 NULL；原本 Fossify 掃描完再跑 fixDateTaken 照手機時區重算，Fire 平板上就少了 8 小時。
 *
 * 規則（azu27 審查後，第三版）：
 * - 記的值綁「當次操作＋實際檔案」：動作前 [keep] 記下（[newOp] 拿操作編號），動作真的寫完才 [commit]，
 *   commit 時記下檔案身分（[FileId]：裝置＋inode＋大小）。沒 commit 的（失敗、取消）永遠不用。
 *   之後掃描時檔案身分變了（刪掉 A 再放 B 到同一個路徑）立刻作廢；拿不到身分時只在 commit 後 1 分鐘內有效。
 *   第一次用掉後再留 1 分鐘，給同一次操作的第二次掃描（CopyMoveTask 一次、相簿複製完又一次）。
 * - 值分五種（[Taken]）：查詢失敗、媒體庫沒有這一筆、有這一筆但是空的、0（壞資料）、有效值。
 *   原本有效值 → 放回；原本空的 → 掃描後被系統補值就寫回空的；查詢失敗、沒有這一筆、0 → 不知道原本是什麼，不動（[decide]）。
 * - 寫回用那一筆的 item URI、檢查更新筆數、讀回確認 _ID 和值，失敗記 log（[write]）；3 秒後再檢查一次，
 *   被晚到的掃描蓋掉就補寫（[RECHECK_MS]）。絕不用「刪掉再新增」補救。
 * - 沒有記錄的一般重新掃描：用掃描前查到的值，但只在媒體庫那筆的大小跟檔案一樣（那筆描述的就是這個檔）時才用。
 * - 使用者手動「修正拍攝日期」先 [forget]，之後的掃描、延遲檢查都不會把修好的值改回去。
 * - azu27 審查（第四版）：Android 11（API 30）以上連寫入請求都不送，只讀、比對、記 log（[mayWriteTaken]）；
 *   查詢失敗先重試（[QUERY_TRIES]），Android 8～10 仍失敗的話會覆蓋、搬走、刪掉原檔的動作要停手（[mustStop]）；
 *   一般掃描的快照也記檔案身分，掃描後、寫入前、延遲檢查都核對，換過檔就不寫（[sameFile]）。
 * 寫成不碰 Android 的函式（[decide]、[usable]、[trustSnapshot]、[sameFile]、[mayWriteTaken]、[mustStop]、[Taken.of]、[retry]）
 * 有單元測試（AzuTakenKeepTest）。
 */
object AzuTakenKeep {
    private const val TAG = "AzuTakenKeep"
    private const val KEEP_MS = 10 * 60 * 1000L
    private const val GRACE_MS = 60 * 1000L
    private const val NO_ID_MS = 60 * 1000L
    private const val MAX_ENTRIES = 5000
    private const val CHUNK = 400
    const val RECHECK_MS = 3000L
    /** 查詢媒體庫失敗時一共試幾次（azu27 審查 Codex 第 7 項：媒體庫忙的時候第一次常失敗） */
    const val QUERY_TRIES = 3

    /** 媒體庫裡一張照片的拍攝時間 */
    sealed class Taken {
        /** 查詢失敗：不知道（不能當成「原本沒有」） */
        object Failed : Taken() { override fun toString() = "查詢失敗" }
        /** 媒體庫沒有這一筆 */
        object Absent : Taken() { override fun toString() = "沒有這一筆" }
        /** 有這一筆，拍攝時間是空的（NULL） */
        object Null : Taken() { override fun toString() = "NULL" }
        /** 0 或負數（1970 年，壞資料） */
        object Zero : Taken() { override fun toString() = "0" }
        data class Value(val millis: Long) : Taken() { override fun toString() = millis.toString() }

        companion object {
            fun of(isNull: Boolean, value: Long): Taken = when {
                isNull -> Null
                value > 0L -> Value(value)
                else -> Zero
            }
        }
    }

    sealed class Action {
        object None : Action() { override fun toString() = "不用寫" }
        object WriteNull : Action() { override fun toString() = "寫回 NULL" }
        data class Write(val millis: Long) : Action()
    }

    /** 動作前是 [before]、掃描後是 [after]，要怎麼寫回 */
    fun decide(before: Taken, after: Taken): Action = when {
        after is Taken.Failed || after is Taken.Absent -> Action.None // 掃描後還查不到：不動，記的值留給下一次
        before is Taken.Value -> if (after == before) Action.None else Action.Write(before.millis)
        before is Taken.Null -> if (after is Taken.Null) Action.None else Action.WriteNull
        else -> Action.None // 查詢失敗、沒有這一筆、0：不知道原本是什麼
    }

    /** 檔案身分：同一個路徑換了別的檔（刪掉再放、換上別張）就不一樣 */
    data class FileId(val dev: Long, val ino: Long, val size: Long)

    fun fileId(path: String): FileId? = try {
        val st = android.system.Os.stat(path)
        FileId(st.st_dev, st.st_ino, st.st_size)
    } catch (e: Throwable) {
        null
    }

    /**
     * 記的值現在能不能用：有 commit、記下後 10 分鐘內、第一次用掉（[usedAt]）後 1 分鐘內，
     * 而且檔案還是 commit 時那一個（拿不到身分的只在 commit 後 1 分鐘內）。
     */
    fun usable(at: Long, committedAt: Long?, savedId: FileId?, currentId: FileId?, usedAt: Long?, now: Long): Boolean {
        if (committedAt == null) return false
        if (now < at || now - at > KEEP_MS) return false
        if (usedAt != null && (now < usedAt || now - usedAt > GRACE_MS)) return false
        return if (savedId != null) savedId == currentId else now >= committedAt && now - committedAt <= NO_ID_MS
    }

    /** 沒有記錄的掃描能不能信掃描前查到的值：那一筆的大小要跟檔案一樣（不然那筆描述的是換上之前的舊檔） */
    fun trustSnapshot(rowSize: Long?, fileSize: Long?): Boolean =
        rowSize != null && fileSize != null && rowSize > 0L && rowSize == fileSize

    /**
     * azu27 審查（Codex 第 8 項）：掃描前記的檔案身分 [before] 跟現在 [now] 是同一個檔嗎。
     * 外部的檔案管理員換檔（同一路徑換上一樣大小的另一張）不會經過本 App，只看大小擋不住；拿不到身分就當作不能確認。
     */
    fun sameFile(before: FileId?, now: FileId?): Boolean = before != null && before == now

    /**
     * azu27 第五輪（Codex 第 9 項）：送出寫入前的最後一次核對。查媒體庫會重試好幾次（中間會等），這段時間檔案可能被
     * 外部的檔案管理員換掉、或刪掉重放：查到的那一筆要是掃描後看到的那一筆（[expectRowId]），檔案身分也要還是掃描前記的那個
     * （[expectId]，現在拿不到身分也算不是）。呼叫的地方沒有預期值的那一項不比。
     */
    fun stillSame(expectId: FileId?, idNow: FileId?, expectRowId: Long?, rowId: Long): Boolean =
        (expectRowId == null || expectRowId == rowId) && (expectId == null || sameFile(expectId, idNow))

    /**
     * azu27 審查（Codex 第 2 項）：使用者規定 Android 11（API 30）以上不准改媒體庫的 datetaken，連寫入請求都不送；
     * 只讀、驗證、記 log。Android 8～10 才寫回（而且只寫「保住原值」，見 [decide]）。
     */
    fun mayWriteTaken(sdk: Int = android.os.Build.VERSION.SDK_INT): Boolean = sdk < 30

    /**
     * azu27 第九輪（Android 8.0 模擬器、記憶卡實測）：只改修改時間的媒體庫更新，要不要走「檔案」網址（content://media/external/file）。
     * Android 8 的媒體庫用「圖片／影片」網址更新、有帶修改時間卻沒帶拍攝時間時，會自己把拍攝時間改成「修改時間 × 1000」；
     * 同樣的更新走「檔案」網址（同一張表）拍攝時間不動。記憶卡上的照片檔案時間改不了，掃描完還要再補一次媒體庫的修改時間
     * （AzuKeepDates.afterRescan），那一次之後沒有人再把拍攝時間放回去，所以每存一次拍攝時間就變成修改時間。
     * 跟 [mayWriteTaken] 同一條線：Android 8～10 走「檔案」網址（9、10 沒有機器驗過會不會也這樣改；走「檔案」網址沒有壞處，
     * 複製搬移、回收桶還原本來就這樣寫）。Android 11 以上照舊照類型選（實測沒有這個行為）
     */
    fun modifiedOnlyViaFiles(sdk: Int = android.os.Build.VERSION.SDK_INT): Boolean = sdk < 30

    /**
     * azu27 審查（Codex 第 7 項）：會覆蓋、搬走、刪掉原檔的動作，動作前查不到原本的拍攝時間（查詢失敗，重試過了）要不要停手。
     * Android 8～10 掃描完要靠記的值放回去，不知道原本的值就做不到，停手；
     * Android 11 以上本來就不寫（[mayWriteTaken]），拍攝時間交給系統照 EXIF 算，查不到也不影響結果，照做並記 log。
     */
    fun mustStop(taken: Taken, sdk: Int = android.os.Build.VERSION.SDK_INT): Boolean = taken is Taken.Failed && mayWriteTaken(sdk)

    private class Entry(
        val op: Long, val taken: Taken, val source: String?, val at: Long,
        val committedAt: Long? = null, val id: FileId? = null, val usedAt: Long? = null,
        /**
         * 這次要寫進去的內容是不是照這個路徑自己編輯出來的（[plannedOwn]；azu27 第十輪）。
         * 只在寫完之前（還沒 [commit]）有人看；commit、用掉之後重建的那一筆不帶（回到 false）
         */
        val own: Boolean = false,
        /**
         * 登記的人附的條件（azu27 第十一輪，Codex 抽查 A-4）：每次要用這一筆之前都再問一次，不成立就作廢（[live]、[holds]）。
         * 開 App 的救回用：登記的值只屬於救回當下那一份檔（身分、版本），之後這個路徑又被存進別的內容就不能再拿來放回
         */
        val still: (() -> Boolean)? = null,
    )

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>()
    private val ops = AtomicLong(0)
    private val generations = HashMap<String, Long>()

    fun newOp(): Long = ops.incrementAndGet()

    /**
     * 動作前記下 [path] 原本的拍攝時間（[source] 是複製、搬移、另存的來源）；動作寫完要 [commit] 才會用。
     * [own]（azu27 第十輪）：這次要寫進 [path] 的內容是照 [path] 自己編輯出來的（原地旋轉、縮小、編輯器覆蓋原檔、
     * 把留著的原圖寫回去）。另存時蓋到別張上、來源不明、沒特別說的都是 false（見 [plannedOwn]）
     */
    fun keep(path: String, taken: Taken, op: Long, source: String? = null, now: Long = System.currentTimeMillis(), own: Boolean = false) {
        synchronized(lock) {
            entries.remove(path)
            entries[path] = Entry(op, taken, source, now, own = own)
            bump(path)
            trim(now)
        }
    }

    /**
     * 動作真的寫完了：記下檔案現在的身分。不是同一次操作記的不算。
     * [still]（azu27 第十一輪，Codex 抽查 A-4）：這一筆之後每次要用之前都要再成立的條件（見 [holds]）；沒有就不多問
     */
    fun commit(
        path: String, op: Long, id: FileId? = fileId(path), now: Long = System.currentTimeMillis(), still: (() -> Boolean)? = null,
    ): Boolean = synchronized(lock) {
        val e = entries[path] ?: return@synchronized false
        if (e.op != op) return@synchronized false
        entries[path] = Entry(e.op, e.taken, e.source, e.at, now, id, still = still)
        true
    }

    /** 動作已經做完才查到原本的值（複製、搬移、改名、還原）：記下並馬上 commit。[still] 見 [commit] */
    fun keepCommitted(
        path: String, taken: Taken, source: String? = null, op: Long = newOp(), id: FileId? = fileId(path),
        now: Long = System.currentTimeMillis(), still: (() -> Boolean)? = null,
    ) {
        keep(path, taken, op, source, now)
        commit(path, op, id, now, still)
    }

    /** 登記時附的條件 [still] 現在還成立嗎：沒附就是成立；問的時候出錯算不成立（azu27 第十一輪，Codex 抽查 A-4） */
    fun holds(still: (() -> Boolean)?): Boolean = still == null || try {
        still()
    } catch (e: Throwable) {
        false
    }

    /** 不要再放回這些路徑記的值（使用者手動修正拍攝日期）。動作失敗要拿掉自己登記的用 [forget]（帶操作編號的那個） */
    fun forget(paths: Collection<String>) {
        synchronized(lock) {
            paths.forEach {
                entries.remove(it)
                bump(it)
            }
        }
    }

    /**
     * 動作失敗：只拿掉 [op] 這次操作自己登記的那一筆，回傳有沒有拿掉（azu27 第七輪，Codex 第 16 項）。
     * 原本失敗一律用上面那個（不看是誰登記的）：同一張照片有兩個操作時，先登記、後失敗的那個會把另一個剛登記的也清掉，
     * 另一個寫完之後掃描就放不回原本的拍攝時間
     */
    fun forget(path: String, op: Long): Boolean = synchronized(lock) {
        val e = entries[path] ?: return@synchronized false
        if (e.op != op) return@synchronized false
        entries.remove(path)
        bump(path)
        true
    }

    /**
     * 等使用者授權等了很久才回來、正要寫之前叫（azu27 第七輪，Codex 第 16 項）：[op] 登記、還沒 commit 的那一筆還在的話，
     * 登記時間改成現在（[usable] 從登記那一刻起算 10 分鐘：不重新起算的話，等超過 10 分鐘才寫完的，commit 了掃描也不會放回）。
     * 那一筆已經不在（過期被清掉、被別的動作換掉）回傳 false：呼叫的地方不能照舊寫（寫了放不回原本的值），請使用者再做一次
     */
    fun renew(path: String, op: Long, now: Long = System.currentTimeMillis()): Boolean = synchronized(lock) {
        val e = entries[path] ?: return@synchronized false
        if (e.op != op || e.committedAt != null) return@synchronized false
        entries.remove(path) // 排到最後面（清過期的從最前面清起）
        entries[path] = Entry(e.op, e.taken, e.source, now, own = e.own)
        true
    }

    /**
     * [path] 上一個動作登記、已經寫完（commit）的「原本的拍攝時間」：還在保留時間內、檔案還是 commit 時那一個、
     * 而且是知道的值（有值或 NULL）才回傳，不然 null。只看不動（不算用掉）。見 [before]
     */
    fun pendingOriginal(path: String, now: Long = System.currentTimeMillis(), currentId: FileId? = fileId(path)): Taken? {
        val e = synchronized(lock) {
            entries[path]?.takeIf { it.committedAt != null && it.id != null && it.id == currentId && now >= it.at && now - it.at <= KEEP_MS }
        } ?: return null
        // azu27 第十一輪（Codex 抽查 A-4）：登記時附了條件的，現在不成立就不算（那一筆說的已經不是現在這份檔）。條件在鎖外面問
        if (!holds(e.still)) return null
        return if (e.taken is Taken.Value || e.taken is Taken.Null) e.taken else null
    }

    /**
     * [path] 這次動作登記、還沒寫完（還沒 [commit]）的值（azu27 第九輪，Codex 抽查第 5 項）：這次寫進去的內容「該有的」拍攝時間——
     * 另存蓋到別張上時登記的是來源那張的，不是被蓋掉那張的。寫壞了、要把「這次編輯的結果」另存出去時帶這個值。
     * 沒登記、已經 commit（那是上一個動作的）、過期的回傳 null。只看不動
     */
    fun planned(path: String, now: Long = System.currentTimeMillis()): Taken? = synchronized(lock) {
        val e = entries[path] ?: return@synchronized null
        if (e.committedAt != null || now < e.at || now - e.at > KEEP_MS) return@synchronized null
        e.taken
    }

    /**
     * [path] 這次動作登記、還沒寫完（還沒 [commit]）的那一筆：這次要寫進去的內容是不是照 [path] 自己編輯出來的
     * （azu27 第十輪，Codex 抽查 (a)）。true＝原地旋轉、縮小、編輯器覆蓋原檔、把留著的原圖寫回去；
     * false＝另存時蓋到別張上、來源不明（登記時沒說是自己的都算）。沒登記、已經 commit（那是上一個動作的）、過期的回傳 null（不知道）。
     * 只看不動。原圖備份用它記「App 有沒有把別張的內容寫進過這個路徑」：有的話，這個路徑現在在媒體庫裡的拍攝時間就不是這份原圖的
     */
    fun plannedOwn(path: String, now: Long = System.currentTimeMillis()): Boolean? = synchronized(lock) {
        val e = entries[path] ?: return@synchronized null
        if (e.committedAt != null || now < e.at || now - e.at > KEEP_MS) return@synchronized null
        e.own
    }

    /** 複製、搬移出來的檔的來源（App 自己的日期表要跟著抄）；檔案換過就查不到 */
    fun sourceOf(path: String, now: Long = System.currentTimeMillis(), currentId: FileId? = fileId(path)): String? {
        val e = synchronized(lock) {
            entries[path]?.takeIf { usable(it.at, it.committedAt, it.id, currentId, it.usedAt, now) }
        } ?: return null
        return if (holds(e.still)) e.source else null
    }

    private fun bump(path: String) {
        generations[path] = (generations[path] ?: 0L) + 1L
    }

    private fun generation(path: String): Long = synchronized(lock) { generations[path] ?: 0L }

    /**
     * 找 [path] 登記的那一筆的結果（azu27 第十二輪，Codex 抽查 B）。原本只分「有」和「沒有」，登記過但已經失效的也算「沒有」，
     * 掃描完就照沒登記的走（退回去看掃描前查到的值）。可是登記會失效，正是因為這個路徑的檔已經不是登記時那一份了，
     * 掃描前查到的值是之前那份內容的——見 [wantedAfterScan]
     */
    private sealed class Found {
        /** 沒有登記；或有登記但現在不能用、也沒有理由懷疑檔案：動作還在做（還沒 commit）、放太久 */
        object None : Found()

        /** 登記過、寫完了、還在保留時間內，可是現在這份檔已經不是登記時那一份（檔案身分變了、登記時附的條件不成立了） */
        object Stale : Found()

        class Live(val entry: Entry) : Found()
    }

    private fun take(path: String, consume: Boolean, now: Long, currentId: FileId?): Found = synchronized(lock) {
        val e = entries[path] ?: return@synchronized Found.None
        if (!usable(e.at, e.committedAt, e.id, currentId, e.usedAt, now)) {
            // 沒 commit 的（動作還在做）留著；其他（過期、檔案換了）作廢
            if (e.committedAt != null || now - e.at > KEEP_MS || now < e.at) entries.remove(path)
            // 檔案換了＝只差檔案身分這一項（當成檔案沒換來問就能用）；其他的（還沒 commit、放太久）都不是檔案的事
            return@synchronized if (usable(e.at, e.committedAt, e.id, e.id, e.usedAt, now)) Found.Stale else Found.None
        }
        if (consume && e.usedAt == null) entries[path] = Entry(e.op, e.taken, e.source, e.at, e.committedAt, e.id, now, still = e.still)
        Found.Live(e)
    }

    /**
     * [take]，再看這一筆登記時附的條件（azu27 第十一輪，Codex 抽查 A-4）：不成立就作廢這一筆、回傳「已經失效」（第十二輪；原本回傳 null）。
     * 條件在鎖外面問（它會去看檔案）；作廢時只拿掉問的那一筆（帶操作編號的 [forget]）——這段時間別的操作新登記的不受影響
     */
    private fun live(path: String, consume: Boolean, now: Long, currentId: FileId?): Found {
        val found = take(path, consume, now, currentId)
        if (found !is Found.Live || holds(found.entry.still)) return found
        forget(path, found.entry.op)
        return Found.Stale
    }

    private fun trim(now: Long) {
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            if (entries.size > MAX_ENTRIES || now - e.value.at > KEEP_MS || now < e.value.at) it.remove() else break
        }
        if (generations.size > MAX_ENTRIES * 2) generations.clear()
    }

    /** 媒體庫的一筆 */
    data class Row(val id: Long, val taken: Taken, val size: Long, val mediaType: Int)

    /** 查詢結果：[rows] 有這一筆的，[failed] 查詢出錯的路徑 */
    class Rows(val rows: Map<String, Row>, val failed: Set<String>) {
        /** 媒體庫現在的值（動作後讀回、比對用）。要當成「這張原本的值」記下來、之後放回去的，用 [original] */
        fun taken(path: String): Taken = when {
            path in failed -> Taken.Failed
            else -> rows[path]?.taken ?: Taken.Absent
        }

        /**
         * 「這張原本的拍攝時間」（動作前記下來、掃描後照 [decide] 放回用）。跟 [taken] 只差一種：
         * 那一筆不是圖片／影片、拍攝時間又是空的（[saysNothing]），當成「沒有這一筆」（不知道原本是什麼，掃描後不寫回）。
         * azu27 第九輪補修三（Android 8.0 模擬器實測）：隱藏資料夾（.nomedia）裡的照片、檔名用 . 開頭的檔，系統登記成
         * 「非媒體」的一筆，那種的拍攝時間欄位本來就是空的。原本把這個空值當成「這張照片原本沒有拍攝時間」：
         * 複製／搬出隱藏資料夾、取消隱藏、記憶卡存檔換到一半被系統重掃過再救回之後，系統算好的拍攝時間被 App 自己寫回空值。
         * 非媒體的那一筆有值的（有日期的照片放進隱藏資料夾時 App 寫進去的）照樣是那個值，之後帶得出來。
         */
        fun original(path: String): Taken {
            val row = rows[path]
            return if (path !in failed && row != null && saysNothing(row)) Taken.Absent else taken(path)
        }
    }

    /** 這一筆是圖片或影片嗎（媒體庫的 media_type）。其他的（非媒體、音樂、播放清單……）系統不替它算拍攝時間 */
    fun isPhotoOrVideo(mediaType: Int): Boolean =
        mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE || mediaType == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO

    /** 這一筆的拍攝時間說不出「原本是什麼」：不是圖片／影片，欄位又是空的（見 [Rows.original]） */
    fun saysNothing(row: Row): Boolean = row.taken is Taken.Null && !isPhotoOrVideo(row.mediaType)

    /**
     * 試 [tries] 次 [block]（回傳 null 或丟例外都算失敗），每次失敗後叫 [pause]（傳入第幾次）；都失敗回傳 null。
     * 記憶體不足不重試。
     */
    fun <T> retry(
        tries: Int,
        pause: (Int) -> Unit = ::pauseBeforeRetry,
        log: (Int, Exception) -> Unit = { attempt, e -> Log.w(TAG, "查詢媒體庫失敗（第 $attempt 次）", e) },
        block: () -> T?,
    ): T? {
        for (attempt in 1..tries) {
            try {
                val v = block()
                if (v != null) return v
            } catch (e: OutOfMemoryError) {
                throw e
            } catch (e: Exception) {
                log(attempt, e)
            }
            if (attempt < tries) pause(attempt)
        }
        return null
    }

    /** 重試前等一下；主執行緒不等（不能卡畫面） */
    private fun pauseBeforeRetry(attempt: Int) {
        try {
            if (Looper.myLooper() != Looper.getMainLooper()) Thread.sleep(150L * attempt)
        } catch (ignored: Throwable) {
        }
    }

    fun queryRows(context: Context, paths: Collection<String>): Rows {
        val rows = HashMap<String, Row>()
        val failed = HashSet<String>()
        if (paths.isEmpty()) return Rows(rows, failed)
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(
            MediaStore.Files.FileColumns._ID, MediaStore.MediaColumns.DATA, MediaStore.Images.ImageColumns.DATE_TAKEN,
            MediaStore.MediaColumns.SIZE, MediaStore.Files.FileColumns.MEDIA_TYPE,
        )
        paths.distinct().chunked(CHUNK).forEach { chunk ->
            val where = "${MediaStore.MediaColumns.DATA} IN (${chunk.joinToString(",") { "?" }})"
            // azu27 審查（Codex 第 7 項）：查詢失敗（例外、拿不到 cursor）先重試，還是失敗才算「查詢失敗」
            val got = retry(QUERY_TRIES) {
                context.contentResolver.query(uri, projection, where, chunk.toTypedArray(), null)?.use { c ->
                    val part = HashMap<String, Row>()
                    while (c.moveToNext()) {
                        val path = c.getString(1) ?: continue
                        part[path] = Row(c.getLong(0), Taken.of(c.isNull(2), c.getLong(2)), c.getLong(3), c.getInt(4))
                    }
                    part
                }
            }
            if (got == null) {
                Log.w(TAG, "查詢媒體庫失敗（${chunk.size} 個路徑，試了 $QUERY_TRIES 次）")
                failed.addAll(chunk)
            } else {
                rows.putAll(got)
            }
        }
        return Rows(rows, failed)
    }

    /** 查一個路徑現在媒體庫裡的值（要在背景執行緒）。要「這張原本的值」（動作前記下來、之後放回）用 [before] */
    fun stored(context: Context, path: String): Taken = queryRows(context, listOf(path)).taken(path)

    /** 查一個路徑「原本的值」（[Rows.original]：非媒體那一筆的空值不算數；背景執行緒）。動作前用 [before]，它會先看上一個動作記的 */
    fun original(context: Context, path: String): Taken = queryRows(context, listOf(path)).original(path)

    /**
     * 動作前「這張原本的拍攝時間」（背景執行緒）。平常就是媒體庫現在的值（[original]；azu27 第九輪補修三起
     * 非媒體那一筆的空值當成沒有這一筆，原本直接拿 [stored]）。
     * azu27 第七輪：Android 8～10 上一個動作剛寫完、掃描完還沒把記的值放回去的那一小段時間，媒體庫裡是系統重算的值
     * （EXIF 沒寫時區的可能差 8 小時）。連著對同一張做兩次（連按兩次旋轉、旋轉完馬上複製、縮小時順便備份原圖），
     * 第二次剛好在這時候查，重算的值就被當成「原本的」記下來，之後放回、帶到複本、記進原圖備份的都是它。
     * 所以上一個動作登記、已經 commit、檔案還是那一個的值還在（[pendingOriginal]）就用它，不查媒體庫。
     * Android 11 以上不放回（[mayWriteTaken]），媒體庫的值就是準的，照舊只查媒體庫。
     */
    fun before(context: Context, path: String): Taken = (if (mayWriteTaken()) pendingOriginal(path) else null) ?: original(context, path)

    /** 動作前呼叫（背景執行緒）：記 [path] 原本的值，從 [from] 查（另存、縮小成別的檔時是原圖），回傳操作編號，寫完要 [commit] */
    fun start(context: Context, path: String, from: String = path): Long {
        val op = newOp()
        keep(path, before(context, from), op, source = if (from == path) null else from, own = from == path)
        return op
    }

    /**
     * 同 [start]，但 Android 8～10 重試過還是查不到原本的值（[mustStop]）就不登記、回傳 null：
     * 呼叫的地方不寫（原檔不動），跳提示（azu27 審查 Codex 第 7 項）
     */
    fun startOrNull(context: Context, path: String, from: String = path): Long? {
        val taken = before(context, from)
        if (mustStop(taken)) {
            Log.w(TAG, "停手：查不到 $from 原本的拍攝時間（Android ${android.os.Build.VERSION.SDK_INT}），$path 不寫")
            return null
        }
        val op = newOp()
        keep(path, taken, op, source = if (from == path) null else from, own = from == path)
        return op
    }

    private fun itemUri(row: Row) = when (row.mediaType) {
        MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE -> ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, row.id)
        MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO -> ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, row.id)
        else -> ContentUris.withAppendedId(MediaStore.Files.getContentUri("external"), row.id)
    }

    /**
     * 寫回並讀回確認（背景執行緒）；成功回傳 true，失敗記 log。
     * azu27 審查：Android 11 以上不送出寫入請求（[mayWriteTaken]，Codex 第 2 項）；
     * [expectId] 是掃描前記的檔案身分，寫之前再核對一次，換過檔就不寫（Codex 第 8 項）。
     * azu27 第五輪（Codex 第 9 項）：[expectRowId] 是掃描後查到的那一筆的 _ID；查完、送出之前再核對一次（見 [stillSame]）。
     * azu27 第十一輪（Codex 抽查 A-4）：[still] 是登記時附的條件（[commit]），送出之前也再問一次。
     */
    fun write(
        context: Context, path: String, action: Action, expectId: FileId? = null, expectRowId: Long? = null, still: (() -> Boolean)? = null,
    ): Boolean {
        if (action is Action.None) return true
        if (!mayWriteTaken()) {
            Log.i(TAG, "不寫：Android ${android.os.Build.VERSION.SDK_INT} 不改媒體庫的拍攝時間，$path 維持系統的值（只記錄，想要 $action）")
            return false
        }
        if (expectId != null && !sameFile(expectId, fileId(path))) {
            Log.w(TAG, "不寫：$path 已經換成別的檔（$action）")
            return false
        }
        val row = queryRows(context, listOf(path)).rows[path]
        if (row == null) {
            Log.w(TAG, "寫回失敗：媒體庫找不到 $path（$action）")
            return false
        }
        if (!stillSame(expectId, fileId(path), expectRowId, row.id)) {
            Log.w(TAG, "不寫：$path 查詢期間換了檔或換了那一筆（_ID ${row.id}，預期 $expectRowId；$action）")
            return false
        }
        if (!holds(still)) {
            Log.w(TAG, "不寫：$path 已經不是登記時那一份（$action）")
            return false
        }
        val values = ContentValues().apply {
            if (action is Action.Write) put(MediaStore.Images.ImageColumns.DATE_TAKEN, action.millis)
            else putNull(MediaStore.Images.ImageColumns.DATE_TAKEN)
        }
        val count = try {
            context.contentResolver.update(itemUri(row), values, null, null)
        } catch (e: Exception) {
            Log.w(TAG, "寫回失敗：$path（$action，_ID ${row.id}）", e)
            return false
        }
        if (count != 1) {
            Log.w(TAG, "寫回失敗：$path 更新了 $count 筆（$action，_ID ${row.id}）")
            return false
        }
        val wanted = if (action is Action.Write) Taken.Value(action.millis) else Taken.Null
        val back = queryRows(context, listOf(path)).rows[path]
        val ok = back != null && back.id == row.id && back.taken == wanted
        if (ok) Log.i(TAG, "寫回成功：$path → $wanted（_ID ${row.id}）")
        else Log.w(TAG, "寫回後讀回不符：$path 想要 $wanted，讀到 ${back?.taken}（_ID ${row.id} → ${back?.id}）")
        return ok
    }

    /**
     * Android 11 以上 MediaProvider 不讓一般 App 改 datetaken（12/25 realme Android 16 實測「Ignoring mutation of datetaken」，
     * 更新 0 筆）；使用者也規定這些版本不送寫入請求，見 [mayWriteTaken]
     */
    fun platformRefusesWrites(sdk: Int = android.os.Build.VERSION.SDK_INT): Boolean = !mayWriteTaken(sdk)

    /** 讀回確認現在的值已經是 [expected]（或不用動）：回收桶還原後要確認了才刪記錄 */
    fun settled(context: Context, path: String, expected: Taken): Boolean {
        val now = stored(context, path)
        return now !is Taken.Failed && now !is Taken.Absent && decide(expected, now) is Action.None
    }

    /**
     * 掃描前查到的值：[rows] 媒體庫的，[sizes] 那時候檔案的大小，[ids] 那時候的檔案身分。
     * azu27 審查（Codex 第 8 項）：只看大小擋不住「同一路徑換上一樣大小的別張」，掃描後的檔案身分要跟掃描前一樣才信
     */
    class Snapshot(val rows: Rows, val sizes: Map<String, Long>, val ids: Map<String, FileId?> = emptyMap()) {
        fun taken(path: String, currentId: FileId?): Taken {
            // azu27 第九輪補修三：掃描前的值是要當「原本的值」放回去的，非媒體那一筆的空值不算數（[Rows.original]）
            val t = rows.original(path)
            if (t is Taken.Failed || t is Taken.Absent) return t
            if (!sameFile(ids[path], currentId)) return Taken.Failed
            return if (trustSnapshot(rows.rows[path]?.size, sizes[path])) t else Taken.Failed
        }
    }

    /** [Context.rescanPaths] 掃描前呼叫（背景執行緒） */
    fun beforeScan(context: Context, paths: List<String>): Snapshot = try {
        val ids = paths.associateWith { fileId(it) }
        Snapshot(queryRows(context, paths), paths.associateWith { File(it).let { f -> if (f.isFile) f.length() else -1L } }, ids)
    } catch (e: Exception) {
        Snapshot(Rows(emptyMap(), paths.toSet()), emptyMap())
    }

    /** 掃描完要放回 [taken]；[still] 是登記時附的條件（值是掃描前查到的、登記時沒附條件的都是 null） */
    class Wanted(val taken: Taken, val still: (() -> Boolean)?)

    /**
     * 掃描完 [path] 要放回什麼（[afterScan] 用；azu27 第十二輪，Codex 抽查 B）：
     * - 有能用的登記：登記的值，連登記時附的條件
     * - 沒有登記：掃描前查到的（[snapshot]，它自己還會看檔案身分和大小）
     * - 登記已經失效（寫完之後檔案換過、登記時附的條件不成立了）：null，這次什麼都不放回。
     *   原本這種也退回去看掃描前查到的值。那個值是失效之前那份內容的；同一個檔原地改寫成一樣大小的，
     *   掃描前後檔案身分、大小都沒變，快照自己的檢查看不出來，就把舊內容的拍攝時間寫到新內容上
     */
    internal fun wantedAfterScan(path: String, snapshot: Snapshot, now: Long, id: FileId?): Wanted? =
        when (val found = live(path, consume = true, now = now, currentId = id)) {
            is Found.Live -> Wanted(found.entry.taken, found.entry.still)
            Found.Stale -> null
            Found.None -> Wanted(snapshot.taken(path, id), null)
        }

    /** 掃描完呼叫：把拍攝時間放回原本的值（見 [decide]），回傳每個有寫的路徑成功沒有 */
    fun afterScan(context: Context, paths: List<String>, snapshot: Snapshot): Map<String, Boolean> {
        val result = HashMap<String, Boolean>()
        try {
            val now = System.currentTimeMillis()
            val after = queryRows(context, paths)
            for (path in paths.distinct()) {
                if (File(path).isDirectory) continue
                val afterTaken = after.taken(path)
                if (afterTaken is Taken.Failed || afterTaken is Taken.Absent) continue // 記的值留著給下一次掃描
                val id = fileId(path)
                // azu27 第十一輪（Codex 抽查 A-4）：登記時附了條件的（開 App 的救回），先問條件還成不成立，不成立的那一筆作廢、不放回。
                // azu27 第十二輪（Codex 抽查 B）：登記已經失效的，這次什麼都不放回，也不退回去看掃描前查到的值（[wantedAfterScan]）
                val wanted = wantedAfterScan(path, snapshot, now, id)
                if (wanted == null) {
                    Log.i(TAG, "不放回：$path 登記的拍攝時間已經不是這份檔的，掃描前查到的值也不能用")
                    continue
                }
                val action = decide(wanted.taken, afterTaken)
                if (action is Action.None) continue
                if (!mayWriteTaken()) {
                    // azu27 審查（Codex 第 2 項）：Android 11 以上只讀、比對、記 log，不送出寫入請求
                    Log.i(TAG, "只記錄：$path 動作前 ${wanted.taken}、掃描後 $afterTaken（Android ${android.os.Build.VERSION.SDK_INT} 不改媒體庫的拍攝時間）")
                    result[path] = false
                    continue
                }
                val rowId = after.rows[path]?.id
                val ok = write(context, path, action, expectId = id, expectRowId = rowId, still = wanted.still)
                result[path] = ok
                // 防晚到的掃描蓋掉：3 秒後再看一次（檔案身分、媒體庫那一筆都要還是同一個；登記時附的條件也要還成立）
                scheduleRecheck(context, path, wanted.taken, id, rowId, wanted.still)
            }
        } catch (e: Exception) {
            Log.w(TAG, "掃描後寫回出錯", e)
        }
        return result
    }

    /** 晚到的掃描（例如 Android 11 以上寫檔當下系統自己的掃描）可能蓋掉剛寫回的值：3 秒後再看一次 */
    private fun scheduleRecheck(context: Context, path: String, wanted: Taken, id: FileId?, rowId: Long?, still: (() -> Boolean)? = null) {
        // azu27 審查（Codex 第 8 項）：拿不到檔案身分就不排（3 秒後沒辦法確認還是同一個檔）
        if (id == null) return
        val app = context.applicationContext
        val gen = generation(path)
        try {
            Handler(Looper.getMainLooper()).postDelayed({
                ensureBackgroundThread {
                    if (generation(path) != gen) return@ensureBackgroundThread // 之後又記了新的、或使用者手動修正過
                    if (!sameFile(id, fileId(path))) return@ensureBackgroundThread // 檔案換過了（外部檔案管理員換檔也算）
                    if (!holds(still)) return@ensureBackgroundThread // 已經不是登記時那一份（azu27 第十一輪 A-4）
                    val action = decide(wanted, stored(app, path))
                    if (action is Action.None) return@ensureBackgroundThread
                    Log.i(TAG, "延遲檢查：$path 又被改掉，補寫（$action）")
                    write(app, path, action, expectId = id, expectRowId = rowId, still = still)
                }
            }, RECHECK_MS)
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
        val list = paths.toList()
        ensureBackgroundThread {
            val snapshot = beforeScan(app, list)
            val left = java.util.concurrent.atomic.AtomicInteger(list.size)
            android.media.MediaScannerConnection.scanFile(app, list.toTypedArray(), null) { _, _ ->
                if (left.decrementAndGet() == 0) {
                    afterScan(app, list, snapshot)
                    if (afterEach != null) list.forEach { p ->
                        try {
                            afterEach(p)
                        } catch (ignored: Exception) {
                        }
                    }
                }
            }
        }
    }

    fun clearForTest() = synchronized(lock) {
        entries.clear()
        generations.clear()
    }

    /** 跟 [afterScan] 一樣「用掉」記的值；回傳（有沒有可用的記錄, 記的值） */
    fun takeForTest(path: String, now: Long, currentId: FileId?): Pair<Boolean, Taken?> {
        val e = (live(path, consume = true, now = now, currentId = currentId) as? Found.Live)?.entry
        return (e != null) to e?.taken
    }

    fun peekForTest(path: String, now: Long, currentId: FileId?): Pair<Boolean, Taken?> {
        val e = (live(path, consume = false, now = now, currentId = currentId) as? Found.Live)?.entry
        return (e != null) to e?.taken
    }

    /**
     * 單元測試用：這個路徑現在登記的那一筆，不管提交了沒、過期了沒——（操作編號, 記的值, 提交了沒）；沒有登記是 null。
     * [peekForTest] 只看得到提交過、還能用的；要證明「完全沒登記」（還沒提交的也沒有）用這個
     */
    fun entryForTest(path: String): Triple<Long, Taken, Boolean>? = synchronized(lock) {
        entries[path]?.let { Triple(it.op, it.taken, it.committedAt != null) }
    }
}

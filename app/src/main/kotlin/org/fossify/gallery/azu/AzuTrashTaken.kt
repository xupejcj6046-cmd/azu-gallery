package org.fossify.gallery.azu

import android.content.Context
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import java.io.File

/**
 * Azu 相簿（12/25）：丟進回收桶時記下照片的拍攝時間，還原時放回同一個值。
 *
 * 丟進回收桶後原檔那一筆會從媒體庫刪掉，還原時是一個新檔、系統重新掃描；
 * EXIF 沒寫時區時 Android 9 的掃描會照檔案修改時間決定當 UTC 還是當地時間，原本再跑 fixDateTaken 就差了 8 小時。
 * 還原可能是幾天後、App 重開過，所以記在 App 的設定檔（azu_trash_taken.xml），key 是回收桶裡那份檔案的路徑。
 *
 * azu27 審查後（第 7、9 項）：
 * - 媒體庫原本是 NULL 也記（還原後要維持 NULL）；查詢失敗、沒有這一筆、0 不記（不知道原本是什麼）。
 * - App 自己日期表的值一起記（[Saved.app]），還原時寫到實際放回的路徑；原路徑那筆等原檔確定刪掉了才清
 *   （azu27 審查 Claude 第 2 項，見 azuForgetAppDatesOfGone）。
 * - Android 8～10 丟進來之前重試過還是查不到原本的值，那一張不丟（azu27 審查 Codex 第 7 項）。
 * - 還原時先 [peek] 不刪，確認整份放回去、掃描完讀回確認了才 [remove]。
 * 清空回收桶時一起清掉；回收桶裡已經沒有的檔順手清。舊版存的 Long 值照樣讀得到。
 *
 * azu27 第七輪（原則 5；Codex 第 13 項）：
 * - 丟進去時的紀錄要「確實寫到儲存裝置上」才算數（[put] 改成等寫完、回報成敗）；寫不進去那一張就不丟（原檔不動）。
 *   原本排到背景慢慢寫、出錯也不管：原檔刪掉之後 App 剛好被砍，記的拍攝時間就沒了。
 * - 媒體庫原本是 0（1970 年的壞資料）、沒有這一筆，也照實記下來（原本這兩種不記，跟「沒記到」分不出來）。
 *   還原時要放回什麼看 [toPutBack]。
 *
 * azu27 第十輪（Codex 抽查 (c)）：紀錄加版本記號（[REV]）。第九輪補修三之前，放在隱藏資料夾的照片（媒體庫那一筆不是圖片／影片、
 * 拍攝時間是空的——系統根本沒替它算）會被記成 NULL；還原之後系統掃出日期，App 再照紀錄把它寫成空的。
 * 修好之前就丟進回收桶的照片，紀錄還是舊的：沒有版本記號的 NULL 證明不了「原本就是空的」，還原時不強制寫空（[Saved.trusted]）。
 */
object AzuTrashTaken {
    private const val PREFS = "azu_trash_taken"
    private const val TRIM_OVER = 3000

    /** 紀錄的版本（azu27 第十輪）：2 = 記的 NULL 確定是「圖片／影片那一筆、拍攝時間是空的」。沒有記號的是更早記的 */
    const val REV = 2

    /**
     * 記下的值：[store] 媒體庫的（Value、Null、Zero、Absent；null = 沒記到），[app] App 日期表的（沒有是 null），
     * [op] 這次丟的操作編號（azu27 第五輪 Codex 第 4 項：清紀錄時比對，只清自己那一次記的；舊版記的沒有編號），
     * [trusted]（azu27 第十輪）：這一筆是第十輪起記的（有版本記號，[REV]）；讀進來的舊紀錄是 false——
     * 它記的 NULL 來源不明，還原時不放回（[toPutBack]）
     */
    data class Saved(val store: Taken?, val app: Long?, val op: String? = null, val trusted: Boolean = true)

    fun key(trashPath: String): String = File(trashPath).path

    /**
     * 存成字串：`v:<毫秒>`（有效值）或 `null`（原本 NULL），後面可接 `|a:<毫秒>`（App 表的值）、`|o:<編號>`（操作編號）、
     * `|r:<版本>`（azu27 第十輪：第十輪起記的才有，[Saved.trusted]）；
     * 兩種值都沒有回傳 null（不記）。讀的時候不認得的部分略過（舊版讀新版的也不會壞）
     */
    fun encode(saved: Saved): String? {
        val store = when (val s = saved.store) {
            is Taken.Value -> "v:${s.millis}"
            Taken.Null -> "null"
            Taken.Zero -> "zero"
            Taken.Absent -> "absent"
            else -> null
        }
        val app = saved.app?.takeIf { it > 0L }?.let { "a:$it" }
        if (store == null && app == null) return null
        val op = saved.op?.takeIf { it.isNotEmpty() && '|' !in it }?.let { "o:$it" }
        // 舊紀錄改名搬家（movedValue）時照舊不帶記號：它還是舊紀錄
        val rev = if (saved.trusted) "r:$REV" else null
        return listOfNotNull(store ?: "-", app, op, rev).joinToString("|")
    }

    fun decode(raw: Any?): Saved? {
        if (raw is Long) return if (raw > 0L) Saved(Taken.Value(raw), null, trusted = false) else null // 舊版
        if (raw !is String) return null
        var store: Taken? = null
        var app: Long? = null
        var op: String? = null
        var rev = 0
        raw.split('|').forEach { part ->
            when {
                part.startsWith("r:") -> rev = part.removePrefix("r:").toIntOrNull() ?: 0
                part == "null" -> store = Taken.Null
                part == "zero" -> store = Taken.Zero
                part == "absent" -> store = Taken.Absent
                part.startsWith("v:") -> part.removePrefix("v:").toLongOrNull()?.takeIf { it > 0L }?.let { store = Taken.Value(it) }
                part.startsWith("a:") -> app = part.removePrefix("a:").toLongOrNull()?.takeIf { it > 0L }
                part.startsWith("o:") -> op = part.removePrefix("o:").takeIf { it.isNotEmpty() }
            }
        }
        return if (store == null && app == null) null else Saved(store, app, op, trusted = rev >= REV)
    }

    /**
     * 丟進回收桶前查到的媒體庫拍攝時間，要記成什麼：有值、NULL、0、沒有這一筆都照實記；查詢失敗不記（不知道原本是什麼）。
     * azu27 第七輪（Codex 第 13 項）：原本只記有值、NULL 兩種，0 和沒有這一筆跟「沒記到」分不出來。
     */
    fun storeToSave(queried: Taken?): Taken? = queried.takeIf { it !is Taken.Failed }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * azu27 第五輪（Codex 第 4 項）：丟進回收桶時每一張在回收桶的鎖裡馬上記（原本整批最後才一起寫、已經在鎖外面，
     * 前一批晚寫的會蓋掉後一批同一路徑剛記好的）。[saved] 兩種值都沒有就清掉這個路徑上的舊紀錄（以前別張的）
     */
    fun put(context: Context, trashPath: String, saved: Saved): Boolean = try {
        val p = prefs(context)
        val v = encode(saved)
        val editor = p.edit()
        if (v != null) editor.putString(key(trashPath), v) else editor.remove(key(trashPath))
        // azu27 第七輪（Codex 第 13 項）：等它真的寫到儲存裝置上（背景執行緒呼叫）；寫不進去回傳 false，呼叫的地方就不刪原檔
        val written = editor.commit()
        if (written && p.all.size > TRIM_OVER) trimMissing(context)
        written
    } catch (e: Exception) {
        false
    }

    /**
     * 還原時媒體庫的拍攝時間要放回什麼（Android 8～10 才會真的寫；null = 不放回任何值，照系統掃描）：
     * - 有值：放回同一個。
     * - NULL：第十輪起記的（[Saved.trusted]）才放回 NULL。azu27 第十輪（Codex 抽查 (c)）：更早記的 NULL 證明不了原本就是空的
     *   （可能只是那時放在隱藏資料夾、系統沒替它算），不強制寫空，保留還原後系統掃描的結果。
     * - 0（1970 年的壞資料）：原本就沒有能用的拍攝日期，放回 NULL（一樣是「沒有日期」，不寫成 1970；跟原圖備份同一條規則）。
     * - 沒有這一筆（放在隱藏資料夾、系統還沒掃到）：原本媒體庫裡根本沒有這張，沒有值可以放回；還原後照系統掃描
     *   （跟「沒丟過、系統後來自己掃到」的結果一樣）。
     * 要整筆紀錄（不是只給 [Saved.store]）：新舊紀錄的 NULL 要分開看。
     */
    fun toPutBack(saved: Saved): Taken? = when (val store = saved.store) {
        is Taken.Value -> store
        Taken.Null -> if (saved.trusted) store else null
        Taken.Zero -> Taken.Null
        else -> null
    }

    /**
     * 只在現在記的那一筆是 [op] 那一次的才刪（azu27 第五輪 Codex 第 4 項）：還原的掃描回呼晚到、撤回丟入的時候，
     * 同一路徑可能已經是後來又丟進來的另一張的紀錄，不能刪到它。[op] 是 null 只刪也沒有編號的（舊版記的）。要在回收桶的鎖裡呼叫
     */
    fun removeIf(context: Context, trashPath: String, op: String?) {
        try {
            val p = prefs(context)
            if (shouldRemove(p.all[key(trashPath)], op)) p.edit().remove(key(trashPath)).apply()
        } catch (ignored: Exception) {
        }
    }

    /** 現在記的 [raw] 是不是 [op] 那一次記的（沒記錄、壞掉的記錄不算） */
    fun shouldRemove(raw: Any?, op: String?): Boolean {
        val now = decode(raw) ?: return false
        return now.op == op
    }

    /**
     * 回收桶裡舊的那份要改名字（同一路徑又丟了一張進來）：記的值跟著搬。[rename] 是真的改檔名的那一步。
     * azu27 實機測試發現：新名字上可能還留著一張已經永久刪掉的照片的記錄；舊的那份自己沒記錄時，
     * 原本直接 return，那筆舊記錄就會被當成這張的，還原時套上別張照片的拍攝日期。改成新名字一律換成這份的（沒有就清掉）
     *
     * azu27 第八輪（Codex 第 30 項）：分三步，每一步都等真的寫到儲存裝置上（commit）——
     * 1. 先把值寫到新名字上（舊名字那筆先留著）；寫不進去就不改名、新名字上不留值，回傳 false（呼叫的地方就不放新的那一張進來）。
     * 2. 改名。沒改成就把剛寫到新名字上的拿掉，回傳 false（舊的那份原封不動）。
     * 3. 改名成功才拿掉舊名字那筆。
     * 原本是先改名、再排到背景慢慢寫（apply）：這中間 App 被砍掉，舊的那份就沒有記到拍攝時間了
     * （Android 8～10 還原之後日期會被系統重算）。現在中途被砍掉頂多多留一筆（兩個名字都有），不會少。
     */
    fun move(context: Context, oldTrashPath: String, newTrashPath: String, rename: () -> Boolean): Boolean = try {
        move(prefs(context), oldTrashPath, newTrashPath, rename)
    } catch (e: Exception) {
        false
    }

    /** [move] 的本體（單元測試拿假的設定檔跑同一個） */
    internal fun move(p: android.content.SharedPreferences, oldTrashPath: String, newTrashPath: String, rename: () -> Boolean): Boolean {
        val v = movedValue(p.all[key(oldTrashPath)])
        val editor = p.edit()
        if (v != null) editor.putString(key(newTrashPath), v) else editor.remove(key(newTrashPath))
        if (!editor.commit()) {
            // 寫不進去：系統的設定檔是先改記憶體、再寫檔，記憶體那份可能已經改了——拿掉，新名字上不留沒寫進檔案的值
            try {
                p.edit().remove(key(newTrashPath)).commit()
            } catch (ignored: Exception) {
            }
            return false
        }
        val renamed = try {
            rename()
        } catch (e: Exception) {
            false
        }
        if (!renamed) {
            p.edit().remove(key(newTrashPath)).commit()
            return false
        }
        // 拿不掉也沒關係（多留一筆）：那個名字上之後放進新照片時，整筆會被換掉
        p.edit().remove(key(oldTrashPath)).commit()
        return true
    }

    /** 搬到新名字時新名字該放的值；null = 新名字上原有的記錄要清掉 */
    fun movedValue(oldRaw: Any?): String? = decode(oldRaw)?.let { encode(it) }

    /**
     * azu27 第八輪（Codex 第 30 項）：整批丟進回收桶時，每一張原本的拍攝時間是開始時一次查好的（一張查一次太慢）。
     * 輪到某一張時，它如果已經不是開始時看到的那個檔（別的 App 在這段時間換過：大小或修改時間不一樣），
     * 整批查到的值講的就不是它了：只重查那一張（[refresh]）；沒變的不重查。
     * [seen]：整批查**之前**每一張的大小、修改時間（比查的時間早拿，「跟那時一樣」才代表查的時候也是這個檔）。
     * 只給丟的那一條執行緒用。
     */
    class Batch(private val rows: org.fossify.commons.helpers.AzuTakenKeep.Rows, private val seen: Map<String, AzuTrashBatch.Stat?>) {
        private val fresh = HashMap<String, Taken>()
        private val version = HashMap<String, AzuTrashBatch.Stat?>()

        /**
         * [path] 原本的拍攝時間（重查過的用重查的）。
         * azu27 第九輪補修三：讀的是「原本的值」（Rows.original）：隱藏資料夾裡的照片在媒體庫是「非媒體」的一筆、拍攝時間本來就是空的，
         * 那不是這張照片原本的值，照「沒有這一筆」記（還原時不放回任何值，照系統掃描，見 [toPutBack]）；原本記成 NULL，還原後會被寫回空值
         */
        fun taken(path: String): Taken = fresh[path] ?: rows.original(path)

        /** 記的值是照哪一個版本的檔查的（大小、修改時間；不知道是 null） */
        fun versionOf(path: String): AzuTrashBatch.Stat? = if (version.containsKey(path)) version[path] else seen[path]

        /** [now]（這個檔現在的大小、修改時間）還是查拍攝時間時的那個版本嗎。讀不到的不算 */
        fun about(path: String, now: AzuTrashBatch.Stat?): Boolean = now != null && now == versionOf(path)

        /** 輪到 [path]：已經不是查的時候的那個版本，就用 [requery] 只重查這一張。回傳有沒有重查 */
        fun refresh(path: String, now: AzuTrashBatch.Stat?, requery: (String) -> Taken): Boolean {
            if (about(path, now)) return false
            fresh[path] = requery(path)
            version[path] = now
            return true
        }
    }

    /** 還原時呼叫：只讀不刪（沒記過回傳 null） */
    fun peek(context: Context, trashPath: String): Saved? = try {
        decode(prefs(context).all[key(trashPath)])
    } catch (e: Exception) {
        null
    }

    /** 確認還原完成、拍攝時間讀回確認了才刪 */
    fun remove(context: Context, trashPath: String) {
        try {
            prefs(context).edit().remove(key(trashPath)).apply()
        } catch (ignored: Exception) {
        }
    }

    fun clear(context: Context) {
        try {
            prefs(context).edit().clear().apply()
        } catch (ignored: Exception) {
        }
    }

    /** 回收桶裡已經沒有那份檔的記錄清掉（清空回收桶有刪不掉的時候，只清刪掉的那些） */
    fun removeMissing(context: Context) {
        try {
            trimMissing(context)
        } catch (ignored: Exception) {
        }
    }

    private fun trimMissing(context: Context) {
        val p = prefs(context)
        val gone = p.all.keys.filter { !File(it).exists() }
        if (gone.isEmpty()) return
        val editor = p.edit()
        gone.forEach { editor.remove(it) }
        editor.apply()
    }
}

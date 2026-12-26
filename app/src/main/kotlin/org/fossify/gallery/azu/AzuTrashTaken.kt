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
 */
object AzuTrashTaken {
    private const val PREFS = "azu_trash_taken"
    private const val TRIM_OVER = 3000

    /**
     * 記下的值：[store] 媒體庫的（Value、Null、Zero、Absent；null = 沒記到），[app] App 日期表的（沒有是 null），
     * [op] 這次丟的操作編號（azu27 第五輪 Codex 第 4 項：清紀錄時比對，只清自己那一次記的；舊版記的沒有編號）
     */
    data class Saved(val store: Taken?, val app: Long?, val op: String? = null)

    fun key(trashPath: String): String = File(trashPath).path

    /**
     * 存成字串：`v:<毫秒>`（有效值）或 `null`（原本 NULL），後面可接 `|a:<毫秒>`（App 表的值）、`|o:<編號>`（操作編號）；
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
        return listOfNotNull(store ?: "-", app, op).joinToString("|")
    }

    fun decode(raw: Any?): Saved? {
        if (raw is Long) return if (raw > 0L) Saved(Taken.Value(raw), null) else null // 舊版
        if (raw !is String) return null
        var store: Taken? = null
        var app: Long? = null
        var op: String? = null
        raw.split('|').forEach { part ->
            when {
                part == "null" -> store = Taken.Null
                part == "zero" -> store = Taken.Zero
                part == "absent" -> store = Taken.Absent
                part.startsWith("v:") -> part.removePrefix("v:").toLongOrNull()?.takeIf { it > 0L }?.let { store = Taken.Value(it) }
                part.startsWith("a:") -> app = part.removePrefix("a:").toLongOrNull()?.takeIf { it > 0L }
                part.startsWith("o:") -> op = part.removePrefix("o:").takeIf { it.isNotEmpty() }
            }
        }
        return if (store == null && app == null) null else Saved(store, app, op)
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
     * - 有值、NULL：放回同一個。
     * - 0（1970 年的壞資料）：原本就沒有能用的拍攝日期，放回 NULL（一樣是「沒有日期」，不寫成 1970；跟原圖備份同一條規則）。
     * - 沒有這一筆（放在隱藏資料夾、系統還沒掃到）：原本媒體庫裡根本沒有這張，沒有值可以放回；還原後照系統掃描
     *   （跟「沒丟過、系統後來自己掃到」的結果一樣）。
     */
    fun toPutBack(store: Taken?): Taken? = when (store) {
        is Taken.Value, Taken.Null -> store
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
     * 回收桶裡舊的那份改了名字（同一路徑又丟了一張進來）：記的值跟著搬。
     * azu27 實機測試發現：新名字上可能還留著一張已經永久刪掉的照片的記錄；舊的那份自己沒記錄時，
     * 原本直接 return，那筆舊記錄就會被當成這張的，還原時套上別張照片的拍攝日期。改成新名字一律換成這份的（沒有就清掉）
     */
    fun move(context: Context, oldTrashPath: String, newTrashPath: String) {
        try {
            val p = prefs(context)
            val v = movedValue(p.all[key(oldTrashPath)])
            val editor = p.edit().remove(key(oldTrashPath))
            if (v != null) editor.putString(key(newTrashPath), v) else editor.remove(key(newTrashPath))
            editor.apply()
        } catch (ignored: Exception) {
        }
    }

    /** 搬到新名字時新名字該放的值；null = 新名字上原有的記錄要清掉 */
    fun movedValue(oldRaw: Any?): String? = decode(oldRaw)?.let { encode(it) }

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

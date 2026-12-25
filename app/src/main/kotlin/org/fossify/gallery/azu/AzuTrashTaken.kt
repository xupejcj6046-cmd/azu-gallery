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
 */
object AzuTrashTaken {
    private const val PREFS = "azu_trash_taken"
    private const val TRIM_OVER = 3000

    /** 記下的值：[store] 媒體庫的（只會是 Value 或 Null），[app] App 日期表的（沒有是 null） */
    data class Saved(val store: Taken?, val app: Long?)

    fun key(trashPath: String): String = File(trashPath).path

    /** 存成字串：`v:<毫秒>`（有效值）或 `null`（原本 NULL），後面可接 `|a:<毫秒>`（App 表的值）；都沒有回傳 null（不記） */
    fun encode(saved: Saved): String? {
        val store = when (val s = saved.store) {
            is Taken.Value -> "v:${s.millis}"
            Taken.Null -> "null"
            else -> null
        }
        val app = saved.app?.takeIf { it > 0L }?.let { "a:$it" }
        if (store == null && app == null) return null
        return listOfNotNull(store ?: "-", app).joinToString("|")
    }

    fun decode(raw: Any?): Saved? {
        if (raw is Long) return if (raw > 0L) Saved(Taken.Value(raw), null) else null // 舊版
        if (raw !is String) return null
        var store: Taken? = null
        var app: Long? = null
        raw.split('|').forEach { part ->
            when {
                part == "null" -> store = Taken.Null
                part.startsWith("v:") -> part.removePrefix("v:").toLongOrNull()?.takeIf { it > 0L }?.let { store = Taken.Value(it) }
                part.startsWith("a:") -> app = part.removePrefix("a:").toLongOrNull()?.takeIf { it > 0L }
            }
        }
        return if (store == null && app == null) null else Saved(store, app)
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 丟進回收桶時呼叫，一批一次寫（key 回收桶裡的路徑） */
    fun saveAll(context: Context, entries: Map<String, Saved>) {
        if (entries.isEmpty()) return
        try {
            val p = prefs(context)
            val editor = p.edit()
            entries.forEach { (trashPath, saved) ->
                val v = encode(saved)
                if (v != null) editor.putString(key(trashPath), v) else editor.remove(key(trashPath))
            }
            editor.apply()
            if (p.all.size > TRIM_OVER) trimMissing(context)
        } catch (ignored: Exception) {
        }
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

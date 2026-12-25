package org.fossify.gallery.azu

import android.content.Context
import java.io.File

/**
 * Azu 相簿（12/25）：丟進回收桶時記下照片在媒體庫的拍攝時間（datetaken），還原時放回同一個值。
 *
 * 丟進回收桶後原檔那一筆會從媒體庫刪掉，還原時是一個新檔、系統重新掃描；
 * EXIF 沒寫時區時 Android 9 的掃描會照檔案修改時間決定當 UTC 還是當地時間，原本再跑 fixDateTaken 就差了 8 小時。
 * 還原可能是幾天後、App 重開過，所以記在 App 的設定檔（azu_trash_taken.xml），key 是回收桶裡那份檔案的路徑。
 * 原本沒有值的不記（還原時就不寫，讓系統照 EXIF 決定）。清空回收桶時一起清掉；回收桶裡已經沒有的檔順手清。
 */
object AzuTrashTaken {
    private const val PREFS = "azu_trash_taken"
    private const val TRIM_OVER = 3000

    fun key(trashPath: String): String = File(trashPath).path

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 丟進回收桶時呼叫，一批一次寫（key 回收桶裡的路徑，值 null＝媒體庫原本沒有值，不記） */
    fun saveAll(context: Context, entries: Map<String, Long?>) {
        if (entries.isEmpty()) return
        try {
            val p = prefs(context)
            val editor = p.edit()
            entries.forEach { (trashPath, taken) ->
                if (taken != null && taken > 0L) editor.putLong(key(trashPath), taken) else editor.remove(key(trashPath))
            }
            editor.apply()
            if (p.all.size > TRIM_OVER) trimMissing(context)
        } catch (ignored: Exception) {
        }
    }

    /** 回收桶裡舊的那份改了名字（同一路徑又丟了一張進來）：記的值跟著搬 */
    fun move(context: Context, oldTrashPath: String, newTrashPath: String) {
        try {
            val p = prefs(context)
            if (!p.contains(key(oldTrashPath))) return
            val value = p.getLong(key(oldTrashPath), 0L)
            p.edit().remove(key(oldTrashPath)).putLong(key(newTrashPath), value).apply()
        } catch (ignored: Exception) {
        }
    }

    /** 還原時呼叫：回傳記的值並刪掉（沒記過回傳 null，第二個值 false） */
    fun take(context: Context, trashPath: String): Pair<Boolean, Long?> = try {
        val p = prefs(context)
        val k = key(trashPath)
        if (!p.contains(k)) false to null else {
            val value = p.getLong(k, 0L)
            p.edit().remove(k).apply()
            true to value.takeIf { it > 0L }
        }
    } catch (e: Exception) {
        false to null
    }

    fun clear(context: Context) {
        try {
            prefs(context).edit().clear().apply()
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

package org.fossify.gallery.azu

import android.content.Context
import org.fossify.gallery.helpers.MediaFetcher
import org.fossify.gallery.models.Medium
import java.io.File
import java.util.Calendar
import java.util.TimeZone

/**
 * Azu 相簿：統計頁「每年幾張」和「點年份看那一年」共用的「這張算哪一年」。
 *
 * 12/30 走查：資料夾改成名稱排序＋關閉分組之後，統計的 2020 只剩 1 張，改回拍照日期排序變 5。
 * 原因：App 資料庫（getCachedMedia）裡的拍攝時間、修改時間只在那個資料夾的排序或分組用得到時才讀，
 * 用不到就存 0（上游的省時間做法，MediaFetcher.getMediaInFolder）；照修改時間排的資料夾，拍攝時間存的又是修改時間。
 * 所以不能拿資料庫裡的值算年份。改成跟「照拍攝日期排序」同一套：
 * 系統媒體庫的拍攝日期（App 的「修復拍攝日期」記的優先，MediaFetcher.getDateTakens）→ 檔案的修改時間 → 資料庫裡的值。
 */
object AzuMediaYear {

    /** 拍攝時間（毫秒）；都沒有回傳 0 */
    fun timeOf(
        path: String,
        cachedTaken: Long,
        cachedModified: Long,
        dateTakens: Map<String, Long>,
        fileModified: (String) -> Long,
    ): Long {
        val taken = dateTakens[path] ?: 0L
        if (taken > 0L) return taken
        val file = try {
            fileModified(path)
        } catch (e: Exception) {
            0L
        }
        if (file > 0L) return file
        return if (cachedTaken > 0L) cachedTaken else cachedModified.coerceAtLeast(0L)
    }

    /** 給統計頁、搜尋頁用：查一次系統媒體庫（在背景執行緒叫），之後每張照片只看一次檔案時間 */
    fun resolver(context: Context): (Medium) -> Long {
        val dateTakens = try {
            MediaFetcher(context.applicationContext).getDateTakens()
        } catch (e: Exception) {
            HashMap()
        }
        return { m -> timeOf(m.path, m.taken, m.modified, dateTakens) { File(it).lastModified() } }
    }

    /** 這個時間是哪一年；0 或負的回傳 null */
    fun yearOf(time: Long, zone: TimeZone = TimeZone.getDefault()): Int? {
        if (time <= 0L) return null
        return Calendar.getInstance(zone).apply { timeInMillis = time }.get(Calendar.YEAR)
    }

    /** 每年幾張 */
    fun countYears(media: List<Medium>, timeOf: (Medium) -> Long, zone: TimeZone = TimeZone.getDefault()): Map<Int, Int> {
        val out = HashMap<Int, Int>()
        media.forEach { m ->
            val year = yearOf(timeOf(m), zone) ?: return@forEach
            out[year] = (out[year] ?: 0) + 1
        }
        return out
    }

    /**
     * 12/30 走查第 7 項：搜尋頁（點標籤、打日期）用的是同一份資料庫，名稱排序的資料夾裡的照片拍攝時間是 0，
     * 照拍攝日期分組時標題變成「未知的」，打「2020」也找不到。搜尋前把時間補成真的：
     * 拍攝時間一律照 [timeOf]（跟統計同一套）；修改時間是 0 的才去看檔案。讀不到的維持原樣。
     */
    fun fixTimes(media: List<Medium>, timeOf: (Medium) -> Long, fileModified: (String) -> Long): Boolean {
        // 回傳有沒有改到任何一張（有改到，照日期排的清單就要重排）
        var changed = false
        media.forEach { m ->
            val taken = timeOf(m)
            val modified = if (m.modified > 0L) m.modified else try {
                fileModified(m.path)
            } catch (e: Exception) {
                0L
            }
            if (taken > 0L && taken != m.taken) {
                m.taken = taken
                changed = true
            }
            if (modified > 0L && modified != m.modified) {
                m.modified = modified
                changed = true
            }
        }
        return changed
    }

    /** 只留那一年拍的（不看檔名、資料夾名稱） */
    fun inYear(media: List<Medium>, year: Int, timeOf: (Medium) -> Long, zone: TimeZone = TimeZone.getDefault()): List<Medium> =
        media.filter { yearOf(timeOf(it), zone) == year }
}

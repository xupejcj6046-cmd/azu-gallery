package org.fossify.gallery.azu

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Azu 相簿：把 EXIF 的拍攝時間字串換成媒體庫要的毫秒（「修正拍攝日期」、編輯存檔後重新掃描都會用到）。
 * 原本一律用手機現在的時區解讀：在日本拍（EXIF 寫 10:00、時區 +09:00）、回台灣編輯，媒體庫的拍攝時間會差 1 小時，
 * 違反「不能動照片日期」。EXIF 有寫時區（OffsetTimeOriginal／OffsetTime）就照那個時區算，沒寫才照舊用手機時區。
 */
object AzuDateTaken {
    private val OFFSET = Regex("^[+-]\\d{2}:\\d{2}$")

    /** [dateTime] 例如 2018:09:05 15:09:05 或 2015-07-26T14:55:23；[offset] 例如 +09:00，沒有或看不懂就用 [fallback] 時區。解不出來回傳 null */
    fun parse(dateTime: String, offset: String?, fallback: TimeZone = TimeZone.getDefault()): Long? = try {
        // some formats contain a "T" in the middle, some don't
        val t = if (dateTime.substring(10, 11) == "T") "'T'" else " "
        val separator = dateTime.substring(4, 5)
        val formatter = SimpleDateFormat("yyyy${separator}MM${separator}dd${t}kk:mm:ss", Locale.getDefault())
        val off = offset?.trim()
        // 時區要在 -12:00～+14:00、分鐘 0～59 才算數（+99:99 這種 TimeZone 會當成 GMT，台灣的照片會差 8 小時）
        val valid = off != null && OFFSET.matches(off) && off.substring(1, 3).toInt() <= 14 && off.substring(4, 6).toInt() < 60
        formatter.timeZone = if (valid) TimeZone.getTimeZone("GMT$off") else fallback
        formatter.parse(dateTime)?.time
    } catch (_: Exception) {
        null
    }
}

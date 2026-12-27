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

    /**
     * 手動「修復拍攝日期」修好的一張。[taken]：修成的拍攝時間（毫秒）；
     * [missing]：改之前媒體庫沒有這張的拍攝時間（呼叫的人要請系統重新掃描、掃完再修一次）
     */
    class Fixed(val taken: Long, val missing: Boolean)

    /**
     * 手動「修復拍攝日期」修一張照片的順序（azu27 第十二輪，Codex 抽查 A4；不碰 Android，單元測試直接跑）。
     * 呼叫的人拿著這張照片的操作鎖。回傳 null＝這一張沒有修（照片裡沒有日期、算不出來）。
     * - [stamp]：照 EXIF 算出來的拍攝時間。算不出來就什麼都不動：媒體庫、App 自己的表都不寫，之前動作登記的拍攝時間
     *   （AzuTakenKeep）也照舊有效。原本一開始就把選到的每一張都作廢——那時候一張都還沒改成，沒有日期的那幾張
     *   之後的掃描也就放不回原本的拍攝時間。
     * - [missing]：改之前先看媒體庫原本有沒有這張的拍攝時間。
     * - [writeStore]：把媒體庫那一筆改成這個值，回傳真的改到了沒有（沒有那一筆是 false）；
     *   null＝這個 Android 版本 App 不寫媒體庫（11 以上）。
     * - [replace]：媒體庫那一筆真的改成了——之前登記的值換成修好的這個值（緊接在改成之後做）：之後晚到的掃描放回去的
     *   是使用者修好的，不是舊的值，也不會退回掃描前的快照。
     * - [writeApp]：改 App 自己的表。
     * - [forget]：媒體庫沒改到（只改了 App 自己的表）——之前登記的值作廢（跟原本一樣），App 的表改好之後才做。
     * 中途出錯就丟出去（這一張算沒修）：出錯之前媒體庫那一筆要是已經改成，登記的值也已經跟著換好了
     */
    fun fixOne(
        stamp: () -> Long?,
        missing: () -> Boolean,
        writeStore: ((Long) -> Boolean)?,
        writeApp: (Long) -> Unit,
        replace: (Long) -> Unit,
        forget: () -> Unit,
    ): Fixed? {
        val taken = stamp() ?: return null
        val wasMissing = missing()
        val stored = writeStore != null && writeStore(taken)
        if (stored) replace(taken)
        writeApp(taken)
        if (!stored) forget()
        return Fixed(taken, wasMissing)
    }
}

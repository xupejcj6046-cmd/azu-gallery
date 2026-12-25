package org.fossify.gallery.azu

import android.content.Context

/** Azu 相簿：自己加的幾個設定（跟原本的設定分開存，不會被「匯出／匯入設定」帶走）。 */
object AzuPrefs {
    private const val FILE = "azu_settings"
    private const val SHARE_STRIP_LOCATION = "share_strip_location"
    private const val SHARE_STRIP_PRIVATE = "share_strip_private"
    private const val BIN_DAYS = "bin_days"
    private const val HIGH_REFRESH_RATE = "high_refresh_rate"

    /** 回收桶保留天數可以選的值；0 = 不自動清除 */
    val BIN_DAYS_OPTIONS = listOf(7, 14, 30, 60, 90, 0)
    const val BIN_DAYS_DEFAULT = 30

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** 分享照片時去掉位置資訊（預設開） */
    fun stripLocationOnShare(context: Context) = prefs(context).getBoolean(SHARE_STRIP_LOCATION, true)

    fun setStripLocationOnShare(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(SHARE_STRIP_LOCATION, enabled).apply()
    }

    /** 分享時也去掉相機序號、擁有者名字等個資（預設關；要「去掉位置」開著才有作用） */
    fun stripPrivateOnShare(context: Context) =
        stripLocationOnShare(context) && prefs(context).getBoolean(SHARE_STRIP_PRIVATE, false)

    fun setStripPrivateOnShare(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(SHARE_STRIP_PRIVATE, enabled).apply()
    }

    /** 畫面用螢幕最高的更新率（預設開） */
    fun highRefreshRate(context: Context) = prefs(context).getBoolean(HIGH_REFRESH_RATE, true)

    fun setHighRefreshRate(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(HIGH_REFRESH_RATE, enabled).apply()
    }

    /** 回收桶裡的檔案放幾天後自動清除；0 = 不自動清除 */
    fun binDays(context: Context): Int {
        val days = prefs(context).getInt(BIN_DAYS, BIN_DAYS_DEFAULT)
        return if (days in BIN_DAYS_OPTIONS) days else BIN_DAYS_DEFAULT
    }

    fun setBinDays(context: Context, days: Int) {
        prefs(context).edit().putInt(BIN_DAYS, days).apply()
    }

    // ---- azu24：圖床上傳（azu-cat.com）。金鑰不放這裡（這個檔會被備份），放在 AzuImgbedKey ----
    private const val IMGBED_ENABLED = "imgbed_enabled"
    private const val IMGBED_HOLD = "imgbed_hold"
    private const val IMGBED_COPY_BBCODE = "imgbed_copy_bbcode"
    private const val IMGBED_WIFI_ONLY = "imgbed_wifi_only"

    /** 啟用圖床上傳（預設關：沒開的話上傳選單不出現，App 不會連圖床） */
    fun imgbedEnabled(context: Context) = prefs(context).getBoolean(IMGBED_ENABLED, false)

    fun setImgbedEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(IMGBED_ENABLED, enabled).apply()
    }

    /** 保存時間（圖床的代號：1d、7d、30d、90d、365d、keep），預設永久 */
    fun imgbedHold(context: Context): String {
        val v = prefs(context).getString(IMGBED_HOLD, AzuImgbedPolicy.HOLD_DEFAULT)
        return if (v in AzuImgbedPolicy.HOLDS) v!! else AzuImgbedPolicy.HOLD_DEFAULT
    }

    fun setImgbedHold(context: Context, hold: String) {
        if (hold in AzuImgbedPolicy.HOLDS) prefs(context).edit().putString(IMGBED_HOLD, hold).apply()
    }

    /** 傳完複製巴哈語法（預設關＝複製圖片網址；影片一律複製檔案頁網址） */
    fun imgbedCopyBbcode(context: Context) = prefs(context).getBoolean(IMGBED_COPY_BBCODE, false)

    fun setImgbedCopyBbcode(context: Context, bbcode: Boolean) {
        prefs(context).edit().putBoolean(IMGBED_COPY_BBCODE, bbcode).apply()
    }

    /** 只用 Wi-Fi 上傳（預設關：什麼網路都傳，影片在手機網路下先問） */
    fun imgbedWifiOnly(context: Context) = prefs(context).getBoolean(IMGBED_WIFI_ONLY, false)

    fun setImgbedWifiOnly(context: Context, wifiOnly: Boolean) {
        prefs(context).edit().putBoolean(IMGBED_WIFI_ONLY, wifiOnly).apply()
    }
}

package org.fossify.gallery.azu

import android.content.Context

/** Azu 相簿：自己加的幾個設定（跟原本的設定分開存，不會被「匯出／匯入設定」帶走）。 */
object AzuPrefs {
    private const val FILE = "azu_settings"
    private const val SHARE_STRIP_LOCATION = "share_strip_location"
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
}

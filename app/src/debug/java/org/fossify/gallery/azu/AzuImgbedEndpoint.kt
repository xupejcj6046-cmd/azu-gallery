package org.fossify.gallery.azu

import android.content.Context

/**
 * Azu 相簿 azu24：只有 debug 版有的「圖床網址覆寫」，給假伺服器（tools/fake-imgbed）和本機圖床的契約測試用。
 * 網址用 AzuImgbedDebugActivity 設（adb 指令，見 tools/fake-imgbed/README.md）；
 * AzuImgbedClient 只接受下面 DEBUG_HOSTS 這幾台本機主機，其他一律退回正式網址。
 * 正式版（src/release）的同名檔案一律回傳 null，這份程式不會被編進正式版。
 */
object AzuImgbedEndpoint {
    const val DEBUG_ALLOWED = true

    /** 本機測試伺服器（模擬器連電腦是 10.0.2.2，真手機用 adb reverse 連 localhost）；只有 debug 版有這份清單 */
    val DEBUG_HOSTS: Set<String> = setOf("10.0.2.2", "localhost", "127.0.0.1")
    private const val PREFS = "azu_imgbed_debug"

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun override(context: Context): String? = prefs(context).getString("url", null)

    /** 每個檔最多傳多久（測「超慢串流」時縮短，正式是 50 分鐘） */
    fun fileTimeoutMs(context: Context): Long? = prefs(context).getLong("timeout_ms", 0L).takeIf { it > 0 }

    fun set(context: Context, url: String?, timeoutMs: Long?) {
        prefs(context).edit().apply {
            if (url.isNullOrEmpty()) remove("url") else putString("url", url)
            if (timeoutMs == null || timeoutMs <= 0) remove("timeout_ms") else putLong("timeout_ms", timeoutMs)
        }.apply()
    }
}

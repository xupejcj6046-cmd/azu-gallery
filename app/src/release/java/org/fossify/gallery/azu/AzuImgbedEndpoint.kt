package org.fossify.gallery.azu

import android.content.Context

/**
 * Azu 相簿 azu24：正式版（release）的圖床網址設定——沒有任何可以改的地方。
 * 一律送到寫死的 https://azu-cat.com/api/upload（AzuImgbedClient.RELEASE_URL），不接受 http、不接受別的主機。
 * debug 版在 src/debug 有另一份同名的，能改成本機測試伺服器；那份程式不會被編進正式版。
 */
object AzuImgbedEndpoint {
    const val DEBUG_ALLOWED = false

    /** 正式版沒有本機測試主機 */
    val DEBUG_HOSTS: Set<String> = emptySet()

    @Suppress("UNUSED_PARAMETER")
    fun override(context: Context): String? = null

    @Suppress("UNUSED_PARAMETER")
    fun fileTimeoutMs(context: Context): Long? = null
}

package org.fossify.gallery.azu

import android.content.Context
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * 縮圖快取的鍵是「路徑-修改時間-大小」。批次改名互換兩個名字時，如果兩張圖大小和修改時間剛好一模一樣，
 * 換完鍵還是一樣，格子會一直顯示舊的縮圖（清 Glide 快取也沒用：同一格同一個鍵，Glide 直接拿手上那張）。
 * 這種檔記一個「第幾版」接在鍵後面，只有它們的縮圖重做；平常這張表是空的。
 */
object AzuThumbKeys {
    private const val PREFS = "azu_settings"
    private const val KEY = "thumb_key_versions"
    private val versions = ConcurrentHashMap<String, Int>()

    private fun key(path: String) = path.lowercase()

    fun suffix(path: String): String = versions[key(path)]?.let { "-r$it" } ?: ""

    /**
     * 每換一次鍵就加一。格子清單比對「清單內容有沒有變」決定要不要重畫；內容換掉但路徑、時間、大小都沒變時，
     * 清單看起來一模一樣、不會重畫，格子會一直掛著舊圖。清單另外比這個數字。
     */
    @Volatile
    var generation = 0
        private set

    fun bump(paths: Collection<String>) {
        paths.forEach { path -> versions.merge(key(path), 1) { old, _ -> old + 1 } }
        synchronized(this) { generation++ }
    }

    fun encode(): String = versions.entries.joinToString("\n") { "${it.key}\t${it.value}" }

    fun load(saved: String) {
        versions.clear()
        saved.lineSequence().forEach { line ->
            val tab = line.lastIndexOf('\t')
            if (tab <= 0) return@forEach
            val number = line.substring(tab + 1).toIntOrNull() ?: return@forEach
            versions[line.substring(0, tab)] = number
        }
    }

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        load(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty())
    }

    /**
     * 已經存在的照片「內容換掉了」（編輯覆蓋、復原原圖、旋轉重存、同檔名縮小）時呼叫。
     * 硬規則要把修改時間改回原本的，而 App 快取裡的大小常是 0（不照大小排序就不量），
     * 鍵「路徑-修改時間-大小」前後一模一樣，Glide／Picasso 會一直拿舊圖給格子和看圖頁，看起來像沒存到。
     * 同一張可能寫成 /sdcard/… 或 /storage/emulated/0/…，兩種都換。
     */
    fun contentChanged(path: String) {
        val paths = linkedSetOf(path)
        try {
            paths.add(File(path).canonicalPath)
        } catch (_: Exception) {
        }
        val context = appContext
        if (context == null) bump(paths) else bump(context, paths)
    }

    /** 換鍵並存起來（重開 App 也記得，不然又會拿到舊的縮圖） */
    fun bump(context: Context, paths: Collection<String>) {
        if (paths.isEmpty()) return
        // 換鍵、整理成文字、交給存檔放在同一把鎖裡：兩個執行緒同時存不同照片時，後交出去的一定是比較新的那份
        synchronized(this) {
            bump(paths)
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, encode()).apply()
        }
    }
}

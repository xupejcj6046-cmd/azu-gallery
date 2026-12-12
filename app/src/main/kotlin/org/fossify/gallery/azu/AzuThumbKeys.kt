package org.fossify.gallery.azu

import android.content.Context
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

    fun bump(paths: Collection<String>) {
        paths.forEach { path -> versions.merge(key(path), 1) { old, _ -> old + 1 } }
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

    fun init(context: Context) {
        load(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, "").orEmpty())
    }

    /** 換鍵並存起來（重開 App 也記得，不然又會拿到舊的縮圖） */
    fun bump(context: Context, paths: Collection<String>) {
        if (paths.isEmpty()) return
        bump(paths)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, encode()).apply()
    }
}

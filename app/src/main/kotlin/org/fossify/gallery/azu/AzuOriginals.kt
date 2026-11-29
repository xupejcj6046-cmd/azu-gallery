package org.fossify.gallery.azu

import android.content.Context
import java.io.File
import java.util.UUID

/**
 * Azu 相簿：編輯後「儲存」會覆蓋照片，但先把原圖留一份在 App 自己的空間，
 * 之後在看圖頁選單可以「復原成原始照片」（像 Google 相簿那樣）。
 * - 同一張照片編輯很多次，只保留最早的原圖。
 * - 照片被刪除、改名或搬走之後，留著的原圖會自動清掉（找不到對應的照片）。
 * - 解除安裝 App 時，留著的原圖會一起被刪除。
 */
object AzuOriginals {
    private const val PREFS = "azu_originals"

    private fun dir(context: Context) = File(context.filesDir, "azu_originals")
    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 「儲存副本」存出來的照片（沒有原圖可復原，但縮圖一樣標成編輯過） */
    private fun copies(context: Context) = context.getSharedPreferences("azu_edited_copies", Context.MODE_PRIVATE)

    /** 同一個檔案可能寫成 /sdcard/... 或 /storage/emulated/0/...，統一成真正的路徑 */
    private fun key(path: String): String = try {
        File(path).canonicalPath
    } catch (e: Exception) {
        File(path).absolutePath
    }

    /** 這張照片有沒有留著原圖 */
    fun has(context: Context, path: String): Boolean = backupFile(context, path) != null

    /** 相簿縮圖用：這張是不是用 Azu 相簿編輯過（只查記錄，不碰檔案，夠快） */
    fun isEdited(context: Context, path: String): Boolean {
        val p = prefs(context)
        val c = copies(context)
        if (p.all.isEmpty() && c.all.isEmpty()) return false
        val k = key(path)
        return p.contains(k) || c.contains(k)
    }

    /** 「儲存副本」之後呼叫 */
    fun markEdited(context: Context, path: String) {
        copies(context).edit().putBoolean(key(path), true).apply()
        val app = context.applicationContext
        Thread { try { cleanup(app) } catch (_: Exception) {} }.start()
    }

    fun backupFile(context: Context, path: String): File? {
        val name = prefs(context).getString(key(path), null) ?: return null
        return File(dir(context), name).takeIf { it.isFile }
    }

    /** 覆蓋之前呼叫（背景執行緒）。已經有原圖就不再存。回傳 true 表示原圖已保留 */
    fun backup(context: Context, path: String): Boolean {
        cleanup(context)
        if (has(context, path)) return true
        val src = File(path)
        if (!src.isFile || !src.canRead()) return false
        val folder = dir(context).apply { mkdirs() }
        val dst = File(folder, UUID.randomUUID().toString() + if (src.extension.isNotEmpty()) "." + src.extension else "")
        return try {
            src.copyTo(dst, overwrite = true)
            if (dst.length() != src.length()) throw IllegalStateException("copy size mismatch")
            dst.setLastModified(src.lastModified())
            prefs(context).edit().putString(key(path), dst.name).commit()
        } catch (e: Exception) {
            dst.delete()
            false
        }
    }

    /** 復原完成後呼叫：刪掉留著的原圖 */
    fun forget(context: Context, path: String) {
        backupFile(context, path)?.delete()
        prefs(context).edit().remove(key(path)).commit()
    }

    /** 清掉找不到照片、或原圖檔案不見的紀錄 */
    fun cleanup(context: Context) {
        val prefs = prefs(context)
        val folder = dir(context)
        val editor = prefs.edit()
        val kept = HashSet<String>()
        for ((path, value) in prefs.all) {
            val name = value as? String
            val backup = name?.let { File(folder, it) }
            if (backup == null || !backup.isFile || isGone(path)) {
                backup?.delete()
                editor.remove(path)
            } else {
                kept.add(name)
            }
        }
        editor.commit()
        val copies = copies(context)
        val copyEditor = copies.edit()
        copies.all.keys.forEach { if (isGone(it)) copyEditor.remove(it) }
        copyEditor.apply()
        // 沒有紀錄的孤兒檔案
        folder.listFiles()?.forEach { if (it.name !in kept) it.delete() }
    }

    /**
     * 照片確定不在了。整個資料夾都找不到時不算（可能是記憶卡、隨身碟暫時拔掉），
     * 不然拔掉記憶卡後編輯別張照片，記憶卡上照片的原圖會被當成沒用的刪掉。
     */
    private fun isGone(path: String): Boolean {
        val file = File(path)
        if (file.exists()) return false
        return file.parentFile?.exists() == true
    }

    /** 設定頁用：留著的原圖有幾張、總共多大 */
    fun usage(context: Context): Pair<Int, Long> {
        val files = dir(context).listFiles()?.filter { it.isFile }.orEmpty()
        return files.size to files.sumOf { it.length() }
    }

    /**
     * 設定頁「清除保留的原圖」：刪掉所有留著的原圖。
     * 編輯過的照片本身不動，縮圖上的「編輯過」小筆也保留（改記到 azu_edited_copies）。
     */
    fun clearAll(context: Context) {
        val prefs = prefs(context)
        val copyEditor = copies(context).edit()
        for (path in prefs.all.keys) {
            if (File(path).exists()) copyEditor.putBoolean(path, true)
        }
        copyEditor.commit()
        prefs.edit().clear().commit()
        dir(context).listFiles()?.forEach { it.delete() }
    }
}

package org.fossify.gallery.azu

import android.content.Context
import android.provider.MediaStore

/**
 * 媒體庫裡照路徑看一批檔案的修改時間（azu27 第十一輪加、第十二輪縮小）。
 * 給 [AzuDirectRecover] 看「只差修改時間」的照片：媒體庫那一筆的修改時間是不是已經不是 App 存檔時設的值。
 * 只在 Android 8～10 用（呼叫的人把關）。
 * azu27 第十二輪（Codex 抽查 A2、A3）：這裡只查、不寫。第十一輪還有「照路徑把那一筆的修改時間、拍攝時間補回去」的寫法——
 * 光看修改時間分不出是系統重掃還是別的 App 改的，核對內容和寫入之間也綁不住檔案身分，整段拿掉
 */
object AzuMediaRow {
    /** 媒體庫那一筆現在的樣子：[modified] 修改時間（秒，媒體庫存的單位） */
    data class Now(val modified: Long)

    /** 一個查詢最多帶幾個路徑 */
    const val CHUNK = 200

    /**
     * 一次查很多個路徑（每 [CHUNK] 個一個查詢；背景執行緒）。沒有那一筆的、修改時間是空的或 0 的（看不出來）、
     * 那一批查詢出錯的都不在回傳的表裡
     */
    fun query(context: Context, paths: Collection<String>): Map<String, Now> {
        val out = HashMap<String, Now>()
        if (paths.isEmpty()) return out
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DATE_MODIFIED)
        paths.distinct().chunked(CHUNK).forEach { chunk ->
            try {
                val where = "${MediaStore.MediaColumns.DATA} IN (${chunk.joinToString(",") { "?" }})"
                context.contentResolver.query(uri, projection, where, chunk.toTypedArray(), null)?.use { c ->
                    while (c.moveToNext()) {
                        val path = c.getString(0) ?: continue
                        known(c.isNull(1), c.getLong(1))?.let { out[path] = it }
                    }
                }
            } catch (ignored: Exception) {
            }
        }
        return out
    }

    /** 查到的一筆算不算數：修改時間是空的、0、負數＝看不出來（null，當成沒有那一筆） */
    fun known(isNull: Boolean, modified: Long): Now? = if (isNull || modified <= 0L) null else Now(modified)
}

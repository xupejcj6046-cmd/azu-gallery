package org.fossify.gallery.azu

import android.content.Context
import android.provider.MediaStore
import org.fossify.commons.extensions.updateLastModified
import org.fossify.commons.helpers.AzuTakenKeep

/**
 * azu27 第十一輪（Codex 抽查 (i)）：媒體庫裡照路徑看一筆的修改時間和拍攝時間、把它補回該有的值。
 * 給 [AzuDirectRecover] 補「被系統整卷重掃改掉」的那幾筆用；只在 App 可以改媒體庫的 Android 8～10 用（呼叫的人把關）。
 */
object AzuMediaRow {
    /** 媒體庫那一筆現在的樣子：[modified] 修改時間（秒，媒體庫存的單位）、[taken] 拍攝時間 */
    data class Now(val modified: Long, val taken: AzuTakenKeep.Taken)

    /** [fix] 的結果：沒有東西要補（沒有那一筆、修改時間本來就對）／補好了、讀回來是對的／沒補成 */
    enum class Fix { NOT_NEEDED, DONE, FAILED }

    /** 一個查詢最多帶幾個路徑 */
    const val CHUNK = 200

    /** 一次查很多個路徑（每 [CHUNK] 個一個查詢；背景執行緒）。沒有那一筆的、那一批查詢出錯的都不在回傳的表裡 */
    fun query(context: Context, paths: Collection<String>): Map<String, Now> {
        val out = HashMap<String, Now>()
        if (paths.isEmpty()) return out
        val uri = MediaStore.Files.getContentUri("external")
        val projection = arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.Images.ImageColumns.DATE_TAKEN)
        paths.distinct().chunked(CHUNK).forEach { chunk ->
            try {
                val where = "${MediaStore.MediaColumns.DATA} IN (${chunk.joinToString(",") { "?" }})"
                context.contentResolver.query(uri, projection, where, chunk.toTypedArray(), null)?.use { c ->
                    while (c.moveToNext()) {
                        val path = c.getString(0) ?: continue
                        out[path] = Now(c.getLong(1), AzuTakenKeep.Taken.of(c.isNull(2), c.getLong(2)))
                    }
                }
            } catch (ignored: Exception) {
            }
        }
        return out
    }

    /**
     * 把媒體庫那一筆補成：修改時間＝[wantMs]（毫秒；媒體庫存秒）、拍攝時間＝[taken]（null＝不動）。不碰 Android，單元測試直接跑：
     * [read] 查那一筆現在的樣子（沒有是 null）、[writeTaken] 寫拍攝時間（回傳寫成了沒有）、[setModified] 改修改時間。
     * - 沒有那一筆、修改時間本來就是要的值：不動（拍攝時間也不看——沒被重掃過的話，跟記的不一樣是使用者自己改的）。
     * - 先放拍攝時間（照 [AzuTakenKeep.decide]，本來就對的不寫），**最後**才改修改時間：修改時間對了＝整筆補好了的記號。
     *   拍攝時間沒寫成就不改修改時間（下次還看得出這一筆沒補好，會再試）。
     * - 最後讀回，兩個都對才算補好。
     */
    fun fix(
        wantMs: Long,
        taken: AzuTakenKeep.Taken?,
        read: () -> Now?,
        setModified: (Long) -> Unit,
        writeTaken: (AzuTakenKeep.Action) -> Boolean,
    ): Fix {
        val seconds = wantMs / 1000L
        val before = read() ?: return Fix.NOT_NEEDED
        if (before.modified == seconds) return Fix.NOT_NEEDED
        if (taken != null) {
            val action = AzuTakenKeep.decide(taken, before.taken)
            if (action !is AzuTakenKeep.Action.None && !writeTaken(action)) return Fix.FAILED
        }
        setModified(wantMs)
        val after = read() ?: return Fix.FAILED
        return if (after.modified == seconds && (taken == null || after.taken == taken)) Fix.DONE else Fix.FAILED
    }

    /**
     * 正式的 [fix]：照路徑改媒體庫（背景執行緒；呼叫的人拿著這張照片的操作鎖和寫入鎖，內容也核對過是記下的那一份）。
     * 檔案身分在開始之前量一次，寫拍攝時間之前再對（中途被換成別的檔就不寫）
     */
    fun fix(context: Context, path: String, wantMs: Long, taken: AzuTakenKeep.Taken?): Fix {
        val id = AzuTakenKeep.fileId(path)
        return fix(
            wantMs, taken,
            read = { query(context, listOf(path))[path] },
            setModified = { context.updateLastModified(path, it) },
            writeTaken = { action -> AzuTakenKeep.write(context, path, action, expectId = id) },
        )
    }
}

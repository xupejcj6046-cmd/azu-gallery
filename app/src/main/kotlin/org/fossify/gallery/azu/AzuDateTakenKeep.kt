package org.fossify.gallery.azu

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getParentPath
import org.fossify.commons.extensions.rescanPaths
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.extensions.dateTakensDB
import org.fossify.gallery.extensions.mediaDB
import org.fossify.gallery.models.DateTaken

/**
 * Azu 相簿：編輯器存檔（覆蓋、另存新檔）後，系統媒體庫的拍攝時間（datetaken）保持存檔前的值。
 *
 * 12/25 實機（Fire 平板，Android 9）：EXIF 拍攝時間沒寫時區（沒有 OffsetTimeOriginal）時，
 * Android 9 的系統掃描把它當 UTC 算，存檔後原本會再跑 Fossify 的 fixDateTaken 照手機時區（UTC+8）算一次寫回，
 * 媒體庫的拍攝時間就少了 8 小時，違反「不能動照片拍攝日期」。
 * 現在存檔前先記下媒體庫（和 App 自己記的）拍攝時間，重新掃描後寫回同一個值，不再跑 fixDateTaken。
 * - 覆蓋（或另存時蓋掉一個已經存在的檔）：記那個檔自己的值。
 * - 另存成新檔：記原圖的值，新檔跟原圖一樣。
 * - 存檔前查不到（媒體庫沒有值）：什麼都不寫，讓系統掃描照 EXIF 決定（跟存檔前同一份 EXIF）。
 * EXIF 一律不動；檔案修改時間的「+1 秒」由 AzuMediaDates 管，這裡不碰。
 */
object AzuDateTakenKeep {
    /** 存檔前記下來的拍攝時間：[store] 媒體庫的（沒有值是 null），[app] App 自己表裡記的（沒有是 null） */
    data class Snapshot(val store: Long?, val app: Long?)

    /** 重新掃描後要寫回媒體庫的值：存檔前有值、而且跟掃描後不一樣才寫；不用寫回傳 null */
    fun toRestore(before: Long?, afterRescan: Long?): Long? = org.fossify.commons.helpers.AzuTakenKeep.toRestore(before, afterRescan)

    /** 另存成新檔時要不要把原圖在 App 表裡的拍攝時間抄給新檔（覆蓋時同一個路徑，本來就留著） */
    fun copyAppEntry(snapshot: Snapshot, sourcePath: String?, targetPath: String): Long? =
        snapshot.app?.takeIf { it > 0L && sourcePath != null && !sourcePath.equals(targetPath, ignoreCase = true) }

    /** 存檔前呼叫（要在寫檔之前：Android 11 以上寫完檔系統就會自己重新掃描） */
    fun snapshot(context: Context, path: String?, uri: Uri?): Snapshot {
        val store = path?.let { queryStore(context, it) } ?: uri?.takeIf { it.authority == MediaStore.AUTHORITY }?.let { queryUri(context, it) }
        val app = path?.let {
            try {
                context.dateTakensDB.getDateTakenOf(it)?.taken
            } catch (e: Exception) {
                null
            }
        }
        return Snapshot(store, app)
    }

    /** 重新掃描之後呼叫（背景執行緒） */
    fun restore(context: Context, targetPath: String, sourcePath: String?, snapshot: Snapshot) {
        toRestore(snapshot.store, queryStore(context, targetPath))?.let { value ->
            try {
                val values = ContentValues().apply { put(MediaStore.Images.ImageColumns.DATE_TAKEN, value) }
                context.contentResolver.update(
                    MediaStore.Files.getContentUri("external"), values,
                    "${MediaStore.MediaColumns.DATA} = ?", arrayOf(targetPath)
                )
            } catch (ignored: Exception) {
            }
        }
        copyAppEntry(snapshot, sourcePath, targetPath)?.let { taken ->
            try {
                context.dateTakensDB.insertAll(
                    listOf(
                        DateTaken(
                            null, targetPath, targetPath.getFilenameFromPath(), targetPath.getParentPath(), taken,
                            (System.currentTimeMillis() / 1000).toInt(), java.io.File(targetPath).lastModified()
                        )
                    )
                )
            } catch (ignored: Exception) {
            }
        }
    }

    /**
     * 複製、搬移完成後呼叫（12/25）：掃描新路徑，媒體庫的拍攝時間由 rescanPaths 放回來源原本的值（commons 的 AzuTakenKeep，
     * 複製／搬移前就記好了）；App 自己表裡記的拍攝時間也從來源抄給新路徑（新路徑已經有的不動）。
     * 只抄真的是這次複製、搬移出來的檔（[AzuTakenKeep.sourceOf] 查得到來源）：目的地原本就有的同名照片不碰。
     */
    fun afterCopyMove(context: Context, newPaths: ArrayList<String>) {
        context.rescanPaths(newPaths) {
            ensureBackgroundThread {
                val ours = newPaths.filter { org.fossify.commons.helpers.AzuTakenKeep.sourceOf(it) != null }
                if (ours.isEmpty()) return@ensureBackgroundThread
                val store = org.fossify.commons.helpers.AzuTakenKeep.query(context, ours)
                for (path in ours) {
                    val source = org.fossify.commons.helpers.AzuTakenKeep.sourceOf(path) ?: continue
                    try {
                        var appTaken = context.dateTakensDB.getDateTakenOf(path)?.taken
                        if (appTaken == null) {
                            val taken = context.dateTakensDB.getDateTakenOf(source)?.taken
                            if (taken != null && copyAppEntry(Snapshot(null, taken), source, path) != null) {
                                context.dateTakensDB.insertAll(
                                    listOf(
                                        DateTaken(
                                            null, path, path.getFilenameFromPath(), path.getParentPath(), taken,
                                            (System.currentTimeMillis() / 1000).toInt(), java.io.File(path).lastModified()
                                        )
                                    )
                                )
                                appTaken = taken
                            }
                        }
                        // App 的照片快取可能在放回去之前就讀了掃描算的值（複製時 MediaAdapter 馬上重讀資料夾）：改成跟原圖一樣
                        val cacheTaken = appTaken ?: store[path]
                        if (cacheTaken != null && cacheTaken > 0L) context.mediaDB.updateFavoriteDateTaken(path, cacheTaken)
                    } catch (ignored: Exception) {
                    }
                }
            }
        }
    }

    fun queryStore(context: Context, path: String): Long? = try {
        context.contentResolver.query(
            MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.Images.ImageColumns.DATE_TAKEN),
            "${MediaStore.MediaColumns.DATA} = ?", arrayOf(path), null
        )?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
    } catch (e: Exception) {
        null
    }

    private fun queryUri(context: Context, uri: Uri): Long? = try {
        context.contentResolver.query(uri, arrayOf(MediaStore.Images.ImageColumns.DATE_TAKEN), null, null, null)
            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
    } catch (e: Exception) {
        null
    }
}

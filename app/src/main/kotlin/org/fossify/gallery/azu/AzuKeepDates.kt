package org.fossify.gallery.azu

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import org.fossify.commons.extensions.createDocumentUriUsingFirstParentTreeUri
import org.fossify.commons.extensions.getAndroidSAFUri
import org.fossify.commons.extensions.getDocumentFile
import org.fossify.commons.extensions.getRealPathFromURI
import org.fossify.commons.extensions.isAccessibleWithSAFSdk30
import org.fossify.commons.extensions.isRestrictedSAFOnlyRoot
import org.fossify.commons.extensions.needsStupidWritePermissions
import org.fossify.commons.extensions.updateLastModified
import org.fossify.gallery.extensions.copyNonDimensionAttributesTo
import org.fossify.gallery.extensions.mediaDB
import java.io.File

/**
 * Azu 相簿：硬規則「絕對不能破壞照片原日期」的共用小工具。
 * 記憶卡、隨身碟（Android 8～10）和 Android/data 這類資料夾不能直接用檔案路徑寫，要走系統的 SAF（DocumentFile）。
 * 走 SAF 時用路徑寫 EXIF、改修改時間都會失敗，以前是悄悄吞掉，這裡改成：
 * - EXIF：路徑寫不進去就改用 SAF 的文件網址寫。
 * - 修改時間：SAF 沒有辦法改檔案本身的修改時間，就把系統媒體庫的日期改回去（相簿排序看的是媒體庫）。
 */
object AzuKeepDates {

    /** 這個路徑走 SAF 時的文件網址；不用走 SAF 或拿不到就回傳 null */
    fun documentUri(context: Context, path: String): Uri? = try {
        when {
            context.isRestrictedSAFOnlyRoot(path) -> context.getAndroidSAFUri(path)
            context.needsStupidWritePermissions(path) -> context.getDocumentFile(path)?.uri
            context.isAccessibleWithSAFSdk30(path) -> context.createDocumentUriUsingFirstParentTreeUri(path)
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    /** 把舊的 EXIF（拍攝日期、時區…）抄到 path；路徑寫不進去就改走 SAF。回傳有沒有寫成功 */
    fun writeExif(context: Context, exif: ExifInterface?, path: String): Boolean {
        if (copyExifDates(exif, path)) return true
        if (exif == null) return true
        val uri = documentUri(context, path) ?: return false
        try {
            context.contentResolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                exif.copyNonDimensionAttributesTo(ExifInterface(pfd.fileDescriptor))
            }
        } catch (ignored: Exception) {
        }
        return sameDates(exif, path)
    }

    /**
     * 用檔案路徑把舊的 EXIF 抄到 path，讀回來確認日期（拍攝日期、時區）真的寫進去了。
     * 沒有舊 EXIF 回傳 true（沒東西要抄）。寫不進去回傳 false（呼叫的地方可以改走 SAF）。
     */
    fun copyExifDates(exif: ExifInterface?, path: String): Boolean {
        if (exif == null) return true
        try {
            exif.copyNonDimensionAttributesTo(ExifInterface(path))
        } catch (ignored: Exception) {
        }
        // copyNonDimensionAttributesTo 存檔失敗不會丟出來，所以讀回來看日期有沒有真的寫進去
        return sameDates(exif, path)
    }

    private val DATE_TAGS = arrayOf(
        ExifInterface.TAG_DATETIME_ORIGINAL,
        ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_DATETIME,
        ExifInterface.TAG_OFFSET_TIME_ORIGINAL,
        ExifInterface.TAG_OFFSET_TIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME,
        // Codex 審查 12/25 第 5 項：次秒（同一秒連拍的先後）也要一樣
        ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_SUBSEC_TIME_DIGITIZED,
        ExifInterface.TAG_SUBSEC_TIME
    )

    private fun sameDates(exif: ExifInterface, path: String): Boolean = try {
        val written = ExifInterface(path)
        DATE_TAGS.all { exif.getAttribute(it) == null || exif.getAttribute(it) == written.getAttribute(it) }
    } catch (e: Exception) {
        false
    }

    /**
     * azu27 審查（Codex 第 5 項）：讀原圖 EXIF 的結果，分清楚「讀到了」和「讀的時候出錯」。
     * 出錯不能當成「本來就沒有 EXIF」（不然存回去拍攝日期就不見了），呼叫的地方要停手、原檔不動。
     */
    sealed class ExifRead {
        class Ok(val exif: ExifInterface) : ExifRead()
        object Failed : ExifRead()
    }

    /** 先用檔案路徑讀，讀不到（記憶卡這類要走 SAF 的）再用文件網址讀；都讀不到回傳 [ExifRead.Failed] */
    fun readExif(context: Context, path: String): ExifRead = readExif(path) {
        context.contentResolver.openInputStream(documentUri(context, path) ?: Uri.fromFile(File(path)))
    }

    /** [readExif] 的本體：[fallback] 是路徑讀不到時改開的輸入（單元測試直接給） */
    internal fun readExif(path: String, fallback: () -> java.io.InputStream?): ExifRead {
        try {
            return ExifRead.Ok(ExifInterface(path))
        } catch (ignored: Exception) {
        }
        try {
            fallback()?.use { return ExifRead.Ok(ExifInterface(it)) }
        } catch (ignored: Exception) {
        }
        return ExifRead.Failed
    }

    /** 這個檔現在的 EXIF 日期欄位（拍攝日期、時區、次秒）；讀不到丟例外 */
    fun datesOf(path: String): Map<String, String?> = ExifInterface(path).let { e -> DATE_TAGS.associateWith { e.getAttribute(it) } }

    /** 改完方向標記（整份 EXIF 重寫）之後，日期欄位還跟 [before] 一樣嗎；讀不到算不一樣 */
    fun datesKept(before: Map<String, String?>, path: String): Boolean = try {
        val now = ExifInterface(path)
        before.all { (tag, value) -> value == null || value == now.getAttribute(tag) }
    } catch (e: Exception) {
        false
    }

    /** 在 [path]（暫存檔）上改方向標記（[rotate] 回傳 false 當失敗），改完確認拍攝日期沒被動到（Codex 第 5 項：旋轉也要驗證日期） */
    fun rotateKeepingDates(path: String, rotate: (String) -> Boolean): Boolean = try {
        val before = datesOf(path)
        rotate(path) && datesKept(before, path)
    } catch (e: Exception) {
        false
    }

    /**
     * 把 path 的修改時間改回 time。檔案本身改不了（走 SAF 的資料夾）就把媒體庫的日期改回去，回傳 false：
     * 呼叫的地方在重新掃描之後要再呼叫一次 [afterRescan]，不然掃描會把媒體庫的日期又蓋成今天。
     */
    fun restore(context: Context, path: String, time: Long): Boolean {
        if (time <= 0L) return true
        val ok = restoreFileTime(File(path), time)
        context.updateLastModified(path, time)
        return ok
    }

    /** 只改檔案本身的修改時間（不碰媒體庫）。time 不知道（0）就不動、回傳 true；改不了回傳 false */
    fun restoreFileTime(file: File, time: Long): Boolean {
        if (time <= 0L) return true
        return try {
            file.setLastModified(time) && AzuMediaDates.sameTime(file.lastModified(), time)
        } catch (e: Exception) {
            false
        }
    }

    /**
     * 從回收桶還原、重新掃描完之後呼叫：檔案時間改不回去（Android 8～10）就把媒體庫的修改時間改回去，App 自己的快取也一起改。
     * azu27 審查（Codex 第 1 項）：只改修改時間；拍攝時間不推算、不寫（媒體庫的由 AzuTakenKeep 放回丟進來時記的原值，
     * Android 11 以上連請求都不送）。
     */
    fun afterRestoreRescan(context: Context, path: String, time: Long) {
        if (time <= 0L) return
        val modified = AzuMediaDates.afterRestore(time, File(path).lastModified()) ?: return
        try {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.DATE_MODIFIED, modified / 1000) }
            context.contentResolver.update(MediaStore.Files.getContentUri("external"), values, "${MediaStore.MediaColumns.DATA} = ?", arrayOf(path))
        } catch (ignored: Exception) {
        }
        try {
            context.mediaDB.getMediaFromPath(path).firstOrNull()?.let { m ->
                m.modified = modified
                context.mediaDB.insert(m)
            }
        } catch (ignored: Exception) {
        }
    }

    /** 重新掃描完之後呼叫：檔案本身的時間不對（SAF 改不了）就再把媒體庫的日期改回去 */
    fun afterRescan(context: Context, path: String, time: Long) {
        if (time <= 0L) return
        if (!AzuMediaDates.sameTime(File(path).lastModified(), time)) context.updateLastModified(path, time)
    }

    /**
     * content:// 網址（別的 App 丟進來、找不到實際路徑）的原修改時間（毫秒）：
     * 先看能不能對回實際路徑，再看文件提供者的 COLUMN_LAST_MODIFIED，最後看媒體庫的 DATE_MODIFIED。查不到回傳 0。
     */
    fun sourceTime(context: Context, uri: Uri?): Long {
        uri ?: return 0L
        if (uri.scheme == "file") return uri.path?.let { File(it).lastModified() } ?: 0L
        if (uri.scheme != "content") return 0L
        try {
            context.getRealPathFromURI(uri)?.let { File(it) }?.takeIf { it.isFile }?.let { return it.lastModified() }
        } catch (ignored: Exception) {
        }
        if (DocumentsContract.isDocumentUri(context, uri)) {
            query(context, uri, DocumentsContract.Document.COLUMN_LAST_MODIFIED)?.let { if (it > 0L) return it }
        }
        query(context, uri, MediaStore.MediaColumns.DATE_MODIFIED)?.let { if (it > 0L) return it * 1000L }
        return 0L
    }

    private fun query(context: Context, uri: Uri, column: String): Long? = try {
        context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
        }
    } catch (e: Exception) {
        null
    }

    /**
     * 覆蓋存回 content:// 網址之後：對得回實際路徑就改檔案時間；是媒體庫的網址就改媒體庫日期。
     * 文件提供者（例如檔案管理員給的）沒有辦法改時間，只能放著（EXIF 照留）。
     */
    fun restoreContentUri(context: Context, uri: Uri, time: Long) {
        if (time <= 0L) return
        try {
            val path = context.getRealPathFromURI(uri)
            if (path != null && File(path).isFile) {
                restore(context, path, time)
                return
            }
        } catch (ignored: Exception) {
        }
        if (uri.authority == MediaStore.AUTHORITY) {
            try {
                val values = ContentValues().apply { put(MediaStore.MediaColumns.DATE_MODIFIED, time / 1000) }
                context.contentResolver.update(modifiedOnlyUri(uri), values, null, null)
            } catch (ignored: Exception) {
            }
        }
    }

    /**
     * azu27 第九輪（Android 8 模擬器實測）：只改修改時間時要用的媒體庫網址。Android 8～10 把「圖片／影片」的那一筆
     * 換成「檔案」的同一筆（編號是同一個），不然 Android 8 的媒體庫會連帶把拍攝時間改成修改時間
     * （見 AzuTakenKeep.modifiedOnlyViaFiles）。認不得的樣子、Android 11 以上原樣回傳
     */
    fun modifiedOnlyUri(uri: Uri): Uri {
        val segments = filesItemSegments(uri.pathSegments) ?: return uri
        return uri.buildUpon().path(segments.joinToString("/", prefix = "/")).build()
    }

    /**
     * [modifiedOnlyUri] 的判斷（不碰系統，測試直接跑）：[segments] 是媒體庫網址的路徑分段，
     * `<儲存區>/images|video/media/<編號>` → `<儲存區>/file/<編號>`；其他樣子（已經是「檔案」的、沒有編號的整張表、音樂）回傳 null＝不換
     */
    fun filesItemSegments(segments: List<String>, sdk: Int = android.os.Build.VERSION.SDK_INT): List<String>? {
        if (!org.fossify.commons.helpers.AzuTakenKeep.modifiedOnlyViaFiles(sdk)) return null
        if (segments.size != 4 || segments[2] != "media") return null
        if (segments[1] != "images" && segments[1] != "video") return null
        val id = segments[3].toLongOrNull() ?: return null
        if (id <= 0L) return null
        return listOf(segments[0], "file", id.toString())
    }
}

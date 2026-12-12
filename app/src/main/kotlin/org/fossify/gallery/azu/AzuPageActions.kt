package org.fossify.gallery.azu

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/**
 * 看本時長按頁面的「儲存這頁」：把這頁另存一份到「圖片/阿梓相簿」。
 * 只用在壓縮檔的書（頁面在 App 的暫存區，關掉就沒了）；資料夾的書每一頁本來就是手機裡的照片，不用再存。
 */
object AzuPageActions {
    private const val FOLDER = "阿梓相簿"
    private const val MAX_NAME_BYTES = 200
    private val BAD = Regex("""[\\/:*?"<>|\p{Cntrl}]""")

    /** 存出去的檔名：書名_p頁碼.副檔名。頁碼從 1 開始，至少 3 位，總頁數更多就補更多位 */
    fun savedName(bookTitle: String, pageIndex: Int, total: Int, extension: String): String {
        val ext = extension.lowercase().ifBlank { "jpg" }
        val digits = maxOf(3, total.toString().length)
        val suffix = "_p" + (pageIndex + 1).toString().padStart(digits, '0') + ".$ext"
        var title = BAD.replace(bookTitle, "_").trim()
        if (title.isEmpty() || title.all { it == '.' }) title = "page"
        val limit = MAX_NAME_BYTES - suffix.toByteArray(Charsets.UTF_8).size
        while (title.toByteArray(Charsets.UTF_8).size > limit) title = title.dropLast(1)
        return title + suffix
    }

    fun mimeType(extension: String): String = when (extension.lowercase()) {
        "png" -> "image/png"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "bmp" -> "image/bmp"
        "avif" -> "image/avif"
        "heic", "heif" -> "image/heif"
        else -> "image/jpeg"
    }

    /** 存好回傳給使用者看的位置（例如「Pictures/阿梓相簿/書名_p005.jpg」），失敗回傳 null。要在背景執行緒呼叫 */
    fun savePage(context: Context, page: File, bookTitle: String, pageIndex: Int, total: Int): String? {
        val ext = page.extension
        val name = savedName(bookTitle, pageIndex, total, ext)
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val relative = "${Environment.DIRECTORY_PICTURES}/$FOLDER"
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mimeType(ext))
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
                try {
                    resolver.openOutputStream(uri)?.use { out -> page.inputStream().use { it.copyTo(out) } } ?: throw java.io.IOException()
                    // 沒改回 0 的話這張會一直「處理中」，相簿和別的 App 都看不到：當成失敗，刪掉那筆
                    val published = resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                    if (published < 1) throw java.io.IOException("IS_PENDING not cleared")
                } catch (e: Exception) {
                    resolver.delete(uri, null, null)
                    throw e
                }
                // 撞名時系統會自己改成「名字 (1)」，回報實際的名字
                val actual = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                } ?: name
                "$relative/$actual"
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), FOLDER)
                dir.mkdirs()
                var out = File(dir, name)
                var n = 2
                while (out.exists()) out = File(dir, "${name.substringBeforeLast('.')} ($n).${name.substringAfterLast('.')}").also { n++ }
                page.copyTo(out)
                android.media.MediaScannerConnection.scanFile(context, arrayOf(out.path), null, null)
                "${Environment.DIRECTORY_PICTURES}/$FOLDER/${out.name}"
            }
        } catch (e: Exception) {
            null
        }
    }
}

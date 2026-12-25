package org.fossify.gallery.azu

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException

/**
 * azu27 第六輪（原則 4；Codex 第 7 項，Claude 建議 1）：直接寫壞了、放不回去，或上次被砍掉看不出照片現在是哪一份時，
 * 把「寫入前的版本」抄一份到看得到的「Pictures/阿梓相簿救回」（相簿、檔案管理員都找得到），讀回逐位元組比對過才算數。
 * 匯出的是原本的檔案內容（EXIF 拍攝日期原封不動）；App 不寫它的媒體庫拍攝時間（Android 11 以上本來就不准寫）。
 */
object AzuRescueExport {
    const val FOLDER = "阿梓相簿救回"

    /** 給使用者看的位置 */
    val shownPath: String get() = Environment.DIRECTORY_PICTURES + "/" + FOLDER

    fun export(context: Context, file: File, name: String): String? {
        if (!file.isFile || file.length() <= 0L) return null
        val clean = name.substringAfterLast('/').replace(Regex("[\\\\:*?\"<>|\\n]"), "_").ifBlank { file.name }
        val ext = clean.substringAfterLast('.', "").lowercase()
        val mime = when (ext) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "heic", "heif" -> "image/heif"
            else -> "image/jpeg"
        }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) exportQ(context, file, clean, mime) else exportLegacy(context, file, clean, mime)
        } catch (e: Exception) {
            null
        }
    }

    private fun exportQ(context: Context, file: File, name: String, mime: String): String? {
        val cr = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, shownPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            val out = cr.openOutputStream(uri, "w") ?: throw IOException("打不開")
            out.use { o ->
                file.inputStream().use { it.copyTo(o) }
                o.flush()
            }
            if (!AzuSameBytes.same({ cr.openInputStream(uri) }, { file.inputStream() })) throw IOException("讀回對不上")
            cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return shownPath
        } catch (e: Exception) {
            try {
                cr.delete(uri, null, null)
            } catch (ignored: Exception) {
            }
            return null
        }
    }

    @Suppress("DEPRECATION")
    private fun exportLegacy(context: Context, file: File, name: String, mime: String): String? {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), FOLDER)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var dst = File(dir, name)
        var i = 1
        while (dst.exists()) dst = File(dir, "$stem($i)$ext").also { i++ }
        try {
            if (!dst.createNewFile()) return null
            dst.outputStream().use { o ->
                file.inputStream().use { it.copyTo(o) }
                o.flush()
                o.fd.sync()
            }
            if (!AzuSameBytes.same(dst, file)) throw IOException("讀回對不上")
        } catch (e: Exception) {
            dst.delete()
            return null
        }
        try {
            MediaScannerConnection.scanFile(context.applicationContext, arrayOf(dst.absolutePath), arrayOf(mime), null)
        } catch (ignored: Exception) {
        }
        return shownPath
    }
}

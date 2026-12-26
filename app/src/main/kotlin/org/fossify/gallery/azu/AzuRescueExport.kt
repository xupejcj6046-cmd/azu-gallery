package org.fossify.gallery.azu

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import org.fossify.commons.helpers.AzuTakenKeep
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream

/**
 * azu27 第六輪（原則 4；Codex 第 7 項，Claude 建議 1）：直接寫壞了、放不回去，或上次被砍掉看不出照片現在是哪一份時，
 * 把「寫入前的版本」抄一份到看得到的「Pictures/阿梓相簿救回」（相簿、檔案管理員都找得到）。
 * 匯出的是原本的檔案內容（EXIF 拍攝日期原封不動）。
 *
 * azu27 第七輪（原則 4；Codex 第 8、26 項，Claude 建議 2）：步驟搬到 [AzuRescueCopy.run]（確認公開了、讀回雜湊相同才算成功），
 * 這裡只負責真的建檔和公開：
 * - 帶原本的修改時間（公開之前設好）。原本沒設，匯出那份的修改時間是「現在」，相簿裡就排到今天。
 * - 媒體庫的拍攝時間：Android 8～10 掃描完放回寫入前記下的值；Android 11 以上 App 不能寫，只比對，對不上回報給呼叫的地方。
 * - 類型照副檔名、認不得再照內容認（見 [AzuRescueCopy.mimeFor]）；回報實際存成的檔名。
 */
object AzuRescueExport {
    const val FOLDER = "阿梓相簿救回"

    /** 給使用者看的位置 */
    val shownPath: String get() = Environment.DIRECTORY_PICTURES + "/" + FOLDER

    fun export(context: Context, request: AzuRescueCopy.Request): AzuRescueCopy.Result? {
        val app = context.applicationContext
        var path: String? = null
        val result = try {
            AzuRescueCopy.run(request, shownPath) { name, head ->
                val ext = name.substringAfterLast('.', "").lowercase()
                val mime = AzuRescueCopy.mimeFor(if (ext.isEmpty()) null else MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext), head)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) storeSlot(app, name, mime) { path = it } else fileSlot(name) { path = it }
            }
        } catch (e: Exception) {
            null
        } ?: return null
        val takenKept = settleTaken(app, path, request.taken, scanAlways = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
        return AzuRescueCopy.Result(result.to, result.name, result.timeKept, takenKept)
    }

    /** Android 10 以上：用媒體庫新增（先標成等待中，抄好、確認好才公開） */
    private fun storeSlot(app: Context, name: String, mime: String, pathOut: (String?) -> Unit): AzuRescueCopy.Slot? {
        val cr = app.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, shownPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = cr.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null

        fun column(column: String): String? = cr.query(uri, arrayOf(column), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }

        fun file(): File? = try {
            column(MediaStore.MediaColumns.DATA)?.let { File(it) }?.takeIf { it.isFile }
        } catch (e: Exception) {
            null
        }

        return object : AzuRescueCopy.Slot {
            private var published = false

            override fun open(): OutputStream? = cr.openOutputStream(uri, "w")

            override fun read(): InputStream? = cr.openInputStream(uri)

            override fun setTime(time: Long): Boolean {
                val f = file() ?: return false
                val ok = AzuSafeWrite.setTimeChecked(f, time)
                // 公開之後才改得上去的：媒體庫已經照舊的時間登記了，請它重新量一次
                if (ok && published) {
                    try {
                        MediaScannerConnection.scanFile(app, arrayOf(f.path), null, null)
                    } catch (ignored: Exception) {
                    }
                }
                return ok
            }

            override fun timeOf(): Long = file()?.lastModified() ?: 0L

            override fun publish(): Int {
                val n = cr.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                published = true
                return n
            }

            override fun pending(): Boolean? = cr.query(uri, arrayOf(MediaStore.MediaColumns.IS_PENDING), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getInt(0) != 0 else null
            }

            override fun name(): String? {
                pathOut(file()?.path)
                return column(MediaStore.MediaColumns.DISPLAY_NAME)
            }

            override fun discard() {
                cr.delete(uri, null, null)
            }
        }
    }

    /** Android 8～9：直接在公開的圖片資料夾建檔（只建新的，撞名就換名字），抄好再請系統掃描 */
    @Suppress("DEPRECATION")
    private fun fileSlot(name: String, pathOut: (String?) -> Unit): AzuRescueCopy.Slot? {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), FOLDER)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val stem = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "").let { if (it.isEmpty()) "" else ".$it" }
        var dst = File(dir, name)
        var i = 1
        while (dst.exists()) dst = File(dir, "$stem($i)$ext").also { i++ }
        if (!dst.createNewFile()) return null
        val made = dst
        return object : AzuRescueCopy.Slot {
            // 關檔之前確定寫到儲存裝置上（寫不上去會丟例外，這次匯出就不算）
            override fun open(): OutputStream? = object : FileOutputStream(made) {
                private var synced = false

                override fun close() {
                    try {
                        if (!synced) {
                            synced = true
                            flush()
                            fd.sync()
                        }
                    } finally {
                        super.close()
                    }
                }
            }

            override fun read(): InputStream? = made.inputStream()

            override fun setTime(time: Long): Boolean = AzuSafeWrite.setTimeChecked(made, time)

            override fun timeOf(): Long = made.lastModified()

            // 這個版本沒有「等待中」：檔案建好就是公開的。請系統掃描放在全部確認完之後（[settleTaken]，順便保住拍攝時間）
            override fun publish(): Int = 1

            override fun pending(): Boolean? = if (made.isFile) false else null

            override fun name(): String? {
                pathOut(made.path)
                return made.name
            }

            override fun discard() {
                made.delete()
            }
        }
    }

    /**
     * 匯出那份在媒體庫的拍攝時間要跟寫入前記的一樣（Codex 第 14、26 項）。
     * Android 8～10：登記起來、請系統掃描，掃完放回記下的值（只寫「保住原值」，見 [AzuTakenKeep]）。
     * [scanAlways]（Android 8～9 直接建檔的）：沒記拍攝時間也要掃，相簿才看得到這個檔。
     * Android 11 以上：App 不能寫，只比對；對不上回傳 false（呼叫的地方告訴使用者）。沒記、路徑查不到就沒得比，回傳 true。
     */
    private fun settleTaken(app: Context, path: String?, code: String, scanAlways: Boolean): Boolean {
        if (path == null) return true
        val taken = AzuDirectJournal.takenOf(code)?.takeIf { it is AzuTakenKeep.Taken.Value || it is AzuTakenKeep.Taken.Null }
        return try {
            if (AzuTakenKeep.mayWriteTaken()) {
                if (taken != null) AzuTakenKeep.keepCommitted(path, taken)
                if (taken != null || scanAlways) AzuTakenKeep.scanFiles(app, listOf(path))
                true
            } else if (taken == null) {
                true
            } else {
                var same = false
                for (attempt in 0 until 3) {
                    if (AzuTakenKeep.settled(app, path, taken)) {
                        same = true
                        break
                    }
                    Thread.sleep(300L)
                }
                same
            }
        } catch (e: Exception) {
            true
        }
    }
}

package org.fossify.gallery.azu

import android.content.Context
import androidx.exifinterface.media.ExifInterface
import org.fossify.commons.helpers.ensureBackgroundThread
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

/**
 * Azu 相簿：動態相片（Motion Photo／Live Photo）。
 * 有些手機拍照時會順便錄一小段影片，接在同一個 JPG 檔的最後面。
 * 這裡負責認出這種照片、找到影片從哪裡開始，播放時把那一段另外存成暫存的 MP4。
 * - 不動原本的照片。
 * - 只看 JPG。先用便宜的方式判斷「可能是」（檔名、照片裡的說明文字、Samsung 的檔尾記號），
 *   可能是的才把整個檔案掃一次，找 MP4 的開頭。
 */
object AzuMotionPhoto {
    private const val DIR = "azu_motion"
    private const val KEEP_MS = 24L * 60 * 60 * 1000
    private const val MAX_SCAN_BYTES = 48L * 1024 * 1024
    private const val SKIP_HEAD = 1024
    private val NEXT_BOXES = setOf("moov", "mdat", "free", "skip", "wide", "uuid", "moof", "meta")

    /** 路徑 → 「大小:修改時間」＋影片開頭的位置（-1 = 不是動態相片） */
    private class Entry(val print: String, val offset: Long)

    private val cache = ConcurrentHashMap<String, Entry>()

    private fun print(file: File) = "${file.length()}:${file.lastModified()}"

    /** 只有 JPG 才可能是（看副檔名而已） */
    fun mayBe(path: String) = path.endsWith(".jpg", true) || path.endsWith(".jpeg", true)

    /** 已經查過的話回傳結果，還沒查過回傳 null（不讀檔，可以在畫面執行緒呼叫） */
    fun known(path: String): Boolean? {
        val entry = cache[path] ?: return null
        return entry.offset >= 0
    }

    /** 背景查這張是不是動態相片；查完在背景執行緒呼叫 callback */
    fun check(path: String, callback: (Boolean) -> Unit) {
        ensureBackgroundThread {
            callback(videoOffset(path) >= 0)
        }
    }

    /** 影片在檔案裡從哪裡開始；不是動態相片回傳 -1 */
    fun videoOffset(path: String): Long {
        val file = File(path)
        val extension = file.extension.lowercase()
        if (extension != "jpg" && extension != "jpeg") return -1
        if (!file.isFile) return -1
        val print = print(file)
        cache[path]?.let { if (it.print == print) return it.offset }
        val offset = try {
            if (looksLikeMotionPhoto(file)) findVideo(file) else -1L
        } catch (e: Exception) {
            -1L
        } catch (e: OutOfMemoryError) {
            -1L
        }
        cache[path] = Entry(print, offset)
        return offset
    }

    /** 便宜的初步判斷，不掃整個檔案 */
    private fun looksLikeMotionPhoto(file: File): Boolean {
        val length = file.length()
        if (length < 4096 || length > MAX_SCAN_BYTES) return false
        val name = file.name.uppercase()
        if (name.startsWith("MVIMG") || name.contains(".MP.")) return true

        // Samsung：檔案最後面有 SEFT 記號
        RandomAccessFile(file, "r").use { raf ->
            val tail = ByteArray(4)
            raf.seek(length - 4)
            raf.readFully(tail)
            if (String(tail, Charsets.ISO_8859_1) == "SEFT") return true
        }

        // Google 等：照片的說明文字（XMP）裡有寫
        val xmp = ExifInterface(file.path).getAttributeBytes(ExifInterface.TAG_XMP) ?: return false
        val text = String(xmp, Charsets.ISO_8859_1)
        return text.contains("MotionPhoto") || text.contains("MicroVideo")
    }

    /**
     * 找接在照片後面的 MP4：MP4 的開頭是一個叫 ftyp 的小區塊，後面緊接著 moov、mdat 這類區塊。
     * 兩個條件都符合才算，避免照片的資料裡剛好出現 ftyp 四個字。
     */
    private fun findVideo(file: File): Long {
        val data = file.readBytes()
        var i = SKIP_HEAD
        val end = data.size - 16
        while (i < end) {
            if (data[i] == 'f'.code.toByte() && data[i + 1] == 't'.code.toByte() &&
                data[i + 2] == 'y'.code.toByte() && data[i + 3] == 'p'.code.toByte()
            ) {
                val start = i - 4
                val size = readInt(data, start)
                if (size in 16..512 && isBrand(data, i + 4)) {
                    val next = start + size
                    if (next + 8 <= data.size && String(data, next + 4, 4, Charsets.ISO_8859_1) in NEXT_BOXES) {
                        return start.toLong()
                    }
                }
            }
            i++
        }
        return -1
    }

    private fun readInt(data: ByteArray, at: Int): Int =
        ((data[at].toInt() and 0xFF) shl 24) or ((data[at + 1].toInt() and 0xFF) shl 16) or
            ((data[at + 2].toInt() and 0xFF) shl 8) or (data[at + 3].toInt() and 0xFF)

    private fun isBrand(data: ByteArray, at: Int): Boolean {
        for (k in 0 until 4) {
            val c = data[at + k].toInt().toChar()
            if (!(c.isLetterOrDigit() || c == ' ')) return false
        }
        return true
    }

    /** 把影片那一段存成暫存檔，回傳檔案；不是動態相片或失敗回傳 null（要在背景執行緒呼叫） */
    fun extract(context: Context, path: String): File? {
        val offset = videoOffset(path)
        if (offset < 0) return null
        return try {
            val source = File(path)
            val dir = File(context.cacheDir, DIR)
            dir.mkdirs()
            val now = System.currentTimeMillis()
            dir.listFiles()?.forEach { if (now - it.lastModified() > KEEP_MS) it.deleteRecursively() }

            // 每張照片一個資料夾，檔名才能跟照片一樣（播放器標題顯示的是檔名）
            val length = source.length() - offset
            val folder = File(dir, "${source.length()}_${source.lastModified()}_${source.path.hashCode()}")
            folder.mkdirs()
            val target = File(folder, "${source.nameWithoutExtension}.mp4")
            if (target.length() != length) {
                RandomAccessFile(source, "r").use { raf ->
                    raf.seek(offset)
                    target.outputStream().use { out ->
                        val buffer = ByteArray(64 * 1024)
                        var left = length
                        while (left > 0) {
                            val read = raf.read(buffer, 0, minOf(buffer.size.toLong(), left).toInt())
                            if (read <= 0) break
                            out.write(buffer, 0, read)
                            left -= read
                        }
                    }
                }
            }
            target.setLastModified(now)
            folder.setLastModified(now)
            if (target.length() == length) target else null
        } catch (e: Exception) {
            null
        }
    }
}

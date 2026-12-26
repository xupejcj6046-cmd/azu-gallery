package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuHash
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * azu27 第七輪（原則 4；Codex 第 8、26 項，Claude 建議 2、小問題 4）：把 App 裡的救援檔抄到看得到的資料夾的步驟。
 * 這裡不碰 Android（單元測試直接跑）；真的建檔、公開由 [AzuRescueExport] 接上媒體庫或檔案。
 *
 * 匯出成功之後呼叫的地方會刪掉 App 裡那一份，所以每一步都確認過才算成功，任何一步不對就收掉這次建的、回傳失敗（App 裡那份留著）：
 * 1. 先算 App 裡那份的雜湊。
 * 2. 建一份新的（還沒公開），邊抄邊算，抄完整份讀回來再算一次，都要等於第 1 步的值。
 * 3. 公開之前把修改時間設成原本的（公開的時候系統照檔案的修改時間登記；之後才改，相簿看到的日期就是「今天」）。
 * 4. 公開：回報的更新筆數一定要是 1（原本不看，回 0 也當成功）。
 * 5. 重新查：確定已經公開（不是還在等待中）、再整份讀回來算一次雜湊。
 * 6. 修改時間再看一次，被改掉了就再設一次；拿實際存成的檔名。
 */
object AzuRescueCopy {
    /** [time]：原本的修改時間（0 = 不知道，不設）；[taken]：寫入前媒體庫的拍攝時間狀態（[AzuDirectJournal.takenCode]） */
    class Request(val file: File, val name: String, val time: Long = 0L, val taken: String = AzuDirectJournal.NO_TAKEN)

    /**
     * [to]：給使用者看的資料夾；[name]：實際存成的檔名。
     * [timeKept]：修改時間有設成原本的（沒有要設也算 true）；[takenKept]：媒體庫的拍攝時間跟寫入前記的一樣（沒記也算 true）
     */
    class Result(val to: String, val name: String, val timeKept: Boolean = true, val takenKept: Boolean = true)

    /** 匯出目的地剛建的一份新檔（還沒公開）。任何一個函式丟例外都當這次匯出失敗 */
    interface Slot {
        fun open(): OutputStream?

        fun read(): InputStream?

        /** 改修改時間並讀回確認 */
        fun setTime(time: Long): Boolean

        /** 現在的修改時間（讀不到是 0） */
        fun timeOf(): Long

        /** 公開：回傳更新了幾筆（一定要是 1 才算） */
        fun publish(): Int

        /** 公開之後重新查：true = 還在等待中、false = 已經公開、null = 查不到這一筆 */
        fun pending(): Boolean?

        /** 實際存成的檔名（系統可能改過）；查不到是 null */
        fun name(): String?

        /** 收掉這次建的這一份 */
        fun discard()
    }

    /** [create] 拿到整理過的檔名和檔頭（認格式用），回傳剛建的那一份；建不出來回傳 null */
    fun run(request: Request, shown: String, create: (name: String, head: ByteArray) -> Slot?): Result? {
        val file = request.file
        if (!file.isFile || file.length() <= 0L) return null
        var size = -1L
        val sha = AzuHash.sha256({ file.inputStream() }) { size = it } ?: return null
        val name = cleanName(request.name, file.name)
        val slot = try {
            create(name, headOf(file))
        } catch (e: Exception) {
            null
        } ?: return null
        var done = false
        try {
            val out = slot.open() ?: return null
            val copied = out.use { o -> file.inputStream().use { AzuHash.copy(it, o) } }
            if (copied.size != size || copied.sha != sha) return null
            if (!sameAs(slot, size, sha)) return null
            var timeKept = request.time <= 0L || slot.setTime(request.time)
            if (slot.publish() != 1) return null
            if (slot.pending() != false) return null
            if (!sameAs(slot, size, sha)) return null
            if (request.time > 0L && !AzuMediaDates.sameTime(slot.timeOf(), request.time)) timeKept = slot.setTime(request.time)
            val finalName = slot.name() ?: name
            done = true
            return Result(shown, finalName, timeKept)
        } catch (e: Exception) {
            return null
        } finally {
            if (!done) {
                try {
                    slot.discard()
                } catch (ignored: Exception) {
                }
            }
        }
    }

    private fun sameAs(slot: Slot, size: Long, sha: String): Boolean {
        var n = -1L
        return AzuHash.sha256({ slot.read() }) { n = it } == sha && n == size
    }

    private fun headOf(file: File): ByteArray = try {
        file.inputStream().use { input ->
            val buf = ByteArray(32)
            var n = 0
            while (n < buf.size) {
                val r = input.read(buf, n, buf.size - n)
                if (r <= 0) break
                n += r
            }
            buf.copyOf(n)
        }
    } catch (e: Exception) {
        ByteArray(0)
    }

    /** 檔名裡不能用的字換掉；空的就用 [fallback] */
    fun cleanName(name: String, fallback: String): String =
        name.substringAfterLast('/').replace(Regex("[\\\\:*?\"<>|\\n]"), "_").ifBlank { fallback }

    /** 這次編輯的結果匯出時的檔名：「檔名-編輯後.副檔名」 */
    fun editedName(name: String): String = tagged(name, "編輯後")

    /** 復原時證明不了、留著的原圖另存出去的檔名：「檔名-原圖.副檔名」（azu27 第七輪，Codex 第 11 項） */
    fun originalName(name: String): String = tagged(name, "原圖")

    /** 跟當初記下的對不上的救援檔匯出時的檔名：「檔名-可能不完整.副檔名」 */
    fun damagedName(name: String): String = tagged(name, "可能不完整")

    private fun tagged(name: String, tag: String): String {
        val dot = name.lastIndexOf('.')
        var stem = if (dot > 0) name.substring(0, dot) else name
        val tail = "-" + tag + if (dot > 0) name.substring(dot) else ""
        // 檔名上限 255 個位元組（中日文一個字 3 個）：太長就從主檔名後面刪
        while (stem.length > 1 && (stem + tail).toByteArray(Charsets.UTF_8).size > 240) stem = stem.dropLast(1)
        return stem + tail
    }

    /**
     * 沒有紀錄指著的救援檔（看不出原本叫什麼；檔名是亂碼）：用它存下來的時間取名，副檔名照原本的。
     * 「after-」開頭的是編輯結果，檔名標「編輯後」
     */
    fun orphanName(fileName: String, time: Long): String {
        // 寫進既有檔用的暫存檔叫「.原檔名.計數.azusave.tmp」（見 AzuSafeWrite.replace）：副檔名要看「原檔名」那一段的
        val plain = if (fileName.endsWith(".azusave.tmp")) fileName.removeSuffix(".azusave.tmp").substringBeforeLast('.', "") else fileName
        val ext = plain.substringAfterLast('.', "").let { if (it.isEmpty() || it.length > 5) "" else ".$it" }
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(time))
        val kind = if (fileName.startsWith("after-")) "-編輯後" else ""
        return "阿梓相簿救回-$stamp$kind$ext"
    }

    /** 照檔頭認圖片格式（認不出來是 null） */
    fun sniff(head: ByteArray): String? {
        fun at(i: Int) = if (i < head.size) head[i].toInt() and 0xff else -1
        fun ascii(from: Int, s: String) = head.size >= from + s.length && s.indices.all { head[from + it].toInt() == s[it].code }
        return when {
            at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF -> "image/jpeg"
            at(0) == 0x89 && ascii(1, "PNG") -> "image/png"
            ascii(0, "GIF8") -> "image/gif"
            ascii(0, "RIFF") && ascii(8, "WEBP") -> "image/webp"
            ascii(0, "BM") -> "image/bmp"
            ascii(4, "ftyp") -> when {
                ascii(8, "avif") || ascii(8, "avis") -> "image/avif"
                ascii(8, "heic") || ascii(8, "heix") || ascii(8, "hevc") -> "image/heic"
                ascii(8, "mif1") || ascii(8, "msf1") -> "image/heif"
                else -> null
            }
            else -> null
        }
    }

    /**
     * 匯出時跟系統說的類型：副檔名系統認得、而且是圖片，就照副檔名（檔名才不會被系統加上別的副檔名）；
     * 不認得（.img、沒有副檔名）就照內容認；都認不出來才當 JPEG（原本不認得的一律當 JPEG，.bmp、.avif 會被加上 .jpg）
     */
    fun mimeFor(extensionMime: String?, head: ByteArray): String =
        extensionMime?.takeIf { it.startsWith("image/") } ?: sniff(head) ?: "image/jpeg"
}

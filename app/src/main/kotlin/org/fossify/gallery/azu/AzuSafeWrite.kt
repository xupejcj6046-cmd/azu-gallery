package org.fossify.gallery.azu

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import org.fossify.commons.extensions.getDocumentFile
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * Azu 相簿：硬規則「絕對不能弄壞別人的圖片」。
 *
 * 會把新內容寫進「已經存在的照片」的地方（編輯「儲存」、旋轉非 JPG、調整尺寸、復原原圖）都走這裡：
 * 1. 先寫到同一個資料夾的隱藏暫存檔（`.檔名.azusave.tmp`，媒體庫不會收進去）
 * 2. 檢查暫存檔真的寫完、打得開（大小 > 0、解得出寬高）
 * 3. 原本沒有這個檔：改名成正式檔名。
 *    原本就有這個檔、呼叫的人已經先備份原圖（[replace] 的 allowCopyFallback = true，編輯存檔、調整尺寸、復原原圖都是）：
 *    把確認過的暫存檔內容「寫進」原檔（同一個檔案，不改名蓋過去），寫完再確認一次才刪暫存檔。
 *    沒備份的（JPG 改方向標記）照舊用改名一次換上，原檔隨時是完整的。
 *    寫之前在 App 裡記一筆「正在把哪個暫存檔抄進哪個檔」（記不下來就不寫進原檔，改用改名換上）；
 *    抄到一半閃退或沒電，下次開 App 照紀錄補抄（暫存檔一直留到抄完、確認過才刪），所以照片不會停在半張。
 *    補抄前會確認原檔沒有在閃退之後被換掉、刪掉（見 [recoverCopy]）。
 *
 * 為什麼不用改名蓋過原檔（azu19～azu25 的做法）：Android 11 的系統檔案層（FUSE）在「改名蓋過已經存在的檔、
 * 又把修改時間改回原本的」之後，有時候一直把舊檔的內容和大小給讀的人——相簿自己和其他 App 都讀到編輯前的圖，
 * 底層的檔其實已經是新的（12/22 試用者回報「按覆蓋會變成沒有編輯過」「其他程式找不到」，Android 11 模擬器約 3 成重現，
 * 放 60 秒以上都沒恢復）。直接寫進同一個檔，讀的人拿到的就是同一個檔案的新內容；媒體庫那一筆（_id）也不會換。
 *
 * 換上之後修改時間是「原本的再加 1 秒」，不是原封不動改回去（12/22 使用者同意的例外）：Google 相簿看修改時間判斷照片有沒有變，
 * 時間一模一樣它就一直顯示快取裡的舊圖（realme Android 16 實測）。EXIF 拍攝日期、媒體庫的拍攝時間照舊不動。
 *
 * 不能直接建暫存檔（例如記憶卡要走系統的文件介面）時回傳 [Result.NO_DIRECT_ACCESS]，呼叫的人改走 [replaceViaSaf]，
 * 還是不行才用 [stageDirect]／[writeDirect]：先在 App 的暫存區寫好、確認好，才打開目標檔整份抄過去
 * （那些寫法在這之前都已經先把原圖備份到 App 裡，見 [AzuOriginals.backup]）。
 */
object AzuSafeWrite {
    enum class Result { OK, FAILED, NO_DIRECT_ACCESS }

    /** 能「重新存圖後寫回同一個格式」的副檔名。其他格式（HEIC、AVIF、GIF、BMP…）寫回去會變成 JPG 內容配錯的副檔名 */
    private val WRITABLE = setOf("jpg", "jpeg", "png", "webp")

    private const val TMP_SUFFIX = ".azusave.tmp"

    /** 每次寫入用不同的暫存檔名，同一張照片同時有兩個寫入（連按兩次旋轉）也不會寫進同一個暫存檔互相蓋掉 */
    private val tmpCounter = java.util.concurrent.atomic.AtomicLong(System.nanoTime() and 0xffffffL)

    /**
     * 同一個檔案的寫入一個一個來：第二次旋轉要讀到第一次轉好的結果，不能兩個同時讀舊檔、各寫各的。
     * 同一張可能寫成 /sdcard/… 或 /storage/emulated/0/…，用實際路徑當鍵，兩種寫法拿到同一把鎖。
     */
    private val locks = HashMap<String, Any>()
    private fun keyOf(path: String): String = try {
        File(path).canonicalPath
    } catch (_: Exception) {
        path
    }

    private fun lockFor(path: String): Any = lockForKey(keyOf(path))

    private fun lockForKey(key: String): Any = synchronized(locks) { locks.getOrPut(key) { Any() } }

    /**
     * azu27 第六輪（Claude 小問題 3）：檔案時間改不上去（記憶卡）時記下「這次該有的時間」和改完後檔案實際的時間。
     * 下一次寫同一張時，檔案時間還是那個實際時間（沒被別人改過）就用記下的當「寫入前的時間」，
     * 不然第二次會用第一次寫入的當下 + 1 秒（媒體庫的日期跳到第一次改的那天）。只記在這次 App 開著的期間。
     */
    private val intendedTimes = HashMap<String, Pair<Long, Long>>()

    private fun baseTime(key: String, actual: Long): Long = synchronized(intendedTimes) {
        intendedTimes[key]?.takeIf { AzuMediaDates.sameTime(it.first, actual) }?.second ?: actual
    }

    private fun rememberIntended(key: String, actualAfter: Long, intended: Long, applied: Boolean) {
        synchronized(intendedTimes) {
            if (applied || intended <= 0L || actualAfter <= 0L) intendedTimes.remove(key) else intendedTimes[key] = actualAfter to intended
        }
    }

    /**
     * azu27 第五輪（Codex 第 10 項）：這次寫入實際用的修改時間。內容換過的寫入，修改時間 = 寫入前這個目標檔的時間 + 1 秒
     * （新檔沿用來源的時間，見 [AzuMediaDates.afterSave]），一律在同一個目標檔的寫入鎖裡讀寫入前的時間、算、改、讀回確認。
     * 原本上層在拿到鎖之前就先算好、寫完再改一次：連按兩次旋轉，兩次都讀到同一個舊時間，第二次又把第一次的時間寫回去。
     * 上層之後要補時間（記憶卡上檔案時間改不了，要改媒體庫的；掃描完再補一次）一律透過 [restamp]：那之後這個檔又被寫過就不補。
     */
    class Stamp {
        /** 這次用的修改時間（毫秒，0 = 沒有要改） */
        @Volatile
        var time = 0L
            internal set

        /** 檔案本身的時間有改上去，而且讀回來對得上 */
        @Volatile
        var applied = false
            internal set

        @Volatile
        internal var gen = 0L

        @Volatile
        internal var key: String? = null
    }

    private val writeGens = HashMap<String, Long>()
    private var writeGenCounter = 0L

    /** 在目標檔的寫入鎖裡、新內容換上之後呼叫：記一次寫入，把修改時間改成 [time] 並讀回確認，記到 [stamp] */
    private fun stampWritten(target: File, time: Long, stamp: Stamp?) {
        val key = keyOf(target.absolutePath)
        val gen = synchronized(writeGens) { (++writeGenCounter).also { writeGens[key] = it } }
        val applied = setTimeChecked(target, time)
        rememberIntended(key, try { target.lastModified() } catch (_: Exception) { 0L }, time, applied)
        stamp?.let {
            it.time = if (time > 0L) time else 0L
            it.applied = applied
            it.gen = gen
            it.key = key
        }
    }

    /** 改檔案的修改時間並讀回確認（差不到 1 秒才算，見 [AzuMediaDates.sameTime]）；[time] 不知道（0）不動、回傳 false */
    internal fun setTimeChecked(target: File, time: Long): Boolean {
        if (time <= 0L) return false
        return try {
            target.setLastModified(time) && AzuMediaDates.sameTime(target.lastModified(), time)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * 上層補時間：[stamp] 記的那次寫入之後，這個檔沒有再被寫過，才在同一把寫入鎖裡做 [action]（拿到那次用的時間）。
     * 回傳有沒有做。[stamp] 沒有記到時間（新檔不知道來源時間、寫入沒成功）不做
     */
    fun restamp(path: String, stamp: Stamp?, action: (Long) -> Unit): Boolean {
        if (stamp == null || stamp.time <= 0L) return false
        val key = stamp.key ?: return false
        return synchronized(lockFor(path)) {
            val latest = keyOf(path) == key && synchronized(writeGens) { writeGens[key] == stamp.gen }
            if (latest) action(stamp.time)
            latest
        }
    }

    /**
     * 這次開 App 的代號，寫進「抄進原檔」的紀錄。下次開 App（換了代號）看到別的代號，就知道那筆是上次閃退留下的，
     * 不用等 1 分鐘、馬上補抄；同一個代號是這次正在抄的，不碰。
     */
    internal val processToken: String = java.util.UUID.randomUUID().toString()

    /** 開 App 時補抄好的照片：[mtime] 是補抄完檔案該有的修改時間（原本的再加 1 秒，見 AzuMediaDates.afterContentChange） */
    class Recovered(val path: String, val mtime: Long)

    /**
     * 「正在把暫存檔抄進原檔」的紀錄。暫存檔的大小和 SHA-256 是 EXIF 抄好、確認解得開之後量的：補抄前先對，
     * 暫存檔被截短或改過就不拿它蓋原檔。[mtime] 是原檔原本的修改時間，補抄完改成它再加 1 秒（拍攝日期硬規則的例外，見 AzuMediaDates.afterContentChange）。
     */
    internal class CopyRecord(val tmp: File, val target: File, val token: String, val length: Long, val sha256: String, val mtime: Long) {
        fun encode() = listOf(tmp.absolutePath, target.absolutePath, token, length.toString(), sha256, mtime.toString()).joinToString("\n")

        companion object {
            /** 看不懂（行數不對、數字壞掉；也包括 12/22 開發版只有兩行的舊格式）回傳 null */
            fun decode(text: String): CopyRecord? {
                val l = text.lines().map { it.trim() }
                if (l.size < 6 || l[0].isEmpty() || l[1].isEmpty() || l[2].isEmpty() || l[4].length != 64) return null
                val length = l[3].toLongOrNull() ?: return null
                val mtime = l[5].toLongOrNull() ?: return null
                return CopyRecord(File(l[0]), File(l[1]), l[2], length, l[4], mtime)
            }
        }
    }

    /**
     * 寫到一半被系統砍掉時，暫存檔會留在照片的資料夾裡（隱藏檔、媒體庫看不到，但佔空間）。
     * 寫之前在 App 自己的資料夾記一筆「暫存檔在哪」，寫完刪掉這筆；下次開 App 照紀錄清掉殘留的暫存檔。
     */
    @Volatile
    private var journalDir: File? = null

    // 記憶卡（SAF）那份紀錄放在不會被系統雲端備份帶走的地方（裡面有資料夾和檔名；還原到別台手機也不該照著動檔案）
    @Volatile
    private var safDir: File? = null

    // 「正在把暫存檔抄進原檔」的紀錄（有照片的完整路徑，放在不會被雲端備份帶走的地方：還原到別台手機不該照著動檔案）
    @Volatile
    private var copyDir: File? = null

    fun init(filesDir: File, noBackupDir: File = filesDir) {
        journalDir = File(filesDir, "azu_safe_write")
        safDir = File(noBackupDir, "azu_safe_write_saf")
        copyDir = File(noBackupDir, "azu_safe_write_copy")
    }

    private fun journalFor(tmp: File): File? = journalDir?.let { File(it, Integer.toHexString(tmp.absolutePath.hashCode()) + ".txt") }

    private fun copyJournalFor(tmp: File): File? = copyDir?.let { File(it, Integer.toHexString(tmp.absolutePath.hashCode()) + ".txt") }

    private fun isOurTmp(f: File) = f.name.startsWith(".") && f.name.endsWith(TMP_SUFFIX)

    /**
     * 開 App 時呼叫（背景）：上次寫到一半留下的東西。
     * - 抄進原檔抄到一半（有「抄」的紀錄、而且是上次開 App 留下的）：馬上處理，見 [recoverCopy]。
     * - 其他暫存檔：沒寫完的，超過 1 分鐘的刪掉（避免碰到正在寫的）。
     * [verify] 檢查原檔是不是一張完整的圖（預設解得出寬高；單元測試可以換掉）。
     * 回傳補抄過、內容換了的照片：呼叫的人要換縮圖鍵、請媒體庫重新掃描，
     * 檔案時間改不回去（[Recovered.mtime] 跟檔案對不上）時把媒體庫的日期改回去。
     */
    fun cleanupLeftovers(verify: (File) -> Boolean = ::decodes): List<Recovered> {
        val now = System.currentTimeMillis()
        val recovered = ArrayList<Recovered>()
        copyDir?.listFiles()?.forEach { entry ->
            // 紀錄先寫成 .part、寫好 fsync 才改名成 .txt：.part 是正在寫（或寫到一半被砍）的，不當紀錄看
            if (!entry.name.endsWith(".txt")) {
                if (now - entry.lastModified() > 60_000L) entry.delete()
                return@forEach
            }
            val rec = try {
                CopyRecord.decode(entry.readText())
            } catch (_: Exception) {
                null
            }
            if (rec == null) {
                entry.delete()
                return@forEach
            }
            if (rec.token == processToken) return@forEach
            try {
                // 跟正常存檔拿同一把鎖：開 App 的同時剛好在存同一張，不會兩邊交錯寫
                synchronized(lockFor(rec.target.absolutePath)) {
                    if (entry.exists()) recoverCopy(rec, entry, verify)?.let { recovered.add(Recovered(it, AzuMediaDates.afterContentChange(rec.mtime))) }
                }
            } catch (_: Exception) {
                // 讀寫出錯：紀錄留著，下次開 App 再試（暫存檔也因為有紀錄而不會被下面那段刪掉）
            }
        }
        journalDir?.listFiles()?.forEach { entry ->
            if (now - entry.lastModified() < 60_000L) return@forEach
            try {
                val tmp = File(entry.readText().trim())
                // 還在等著抄進原檔的暫存檔不能刪（上面那段會處理）
                val waiting = copyJournalFor(tmp)?.exists() == true
                if (isOurTmp(tmp) && !waiting) tmp.delete()
            } catch (_: Exception) {
            }
            entry.delete()
        }
        return recovered
    }

    /**
     * 上次抄進原檔抄到一半的那筆：只在確定原檔還是「我們抄到一半」的樣子時才補抄，其他情況原檔一律不動。
     * - 紀錄指到別的資料夾、檔名對不上：不照做。
     * - 暫存檔不見、或大小／SHA-256 跟當初確認的不一樣：不拿它蓋原檔。
     * - 原檔不見了（被刪掉、改名）：不在舊位置變出一張。
     * - 原檔已經跟暫存檔一樣：抄完了只差收尾（改回修改時間）。
     * - 原檔是暫存檔的開頭一段（抄到一半的樣子），或根本不是一張完整的圖：補抄。
     * - 原檔是另一張完整的圖：閃退之後被使用者或別的 App 換掉了（復原原圖、重新編輯、別的 App 存進來），留著它。
     * 補抄完把修改時間改成原本的再加 1 秒。回傳補抄過的路徑；沒動原檔回傳 null。
     */
    private fun recoverCopy(rec: CopyRecord, entry: File, verify: (File) -> Boolean): String? {
        val tmp = rec.tmp
        val target = rec.target
        val valid = isOurTmp(tmp) && tmp.parentFile == target.parentFile &&
            (tmp.name.startsWith("." + AzuNames.tmpStem(target.name) + ".") || tmp.name.startsWith("." + target.name.take(80) + ".")) // 後者：舊版留下的紀錄
        if (!valid || !tmp.isFile) {
            entry.delete()
            return null
        }
        if (tmp.length() != rec.length || sha256(tmp) != rec.sha256 || !target.isFile) {
            tmp.delete()
            entry.delete()
            return null
        }
        if (!sameContent(tmp, target)) {
            if (!isPrefixOf(target, tmp) && verify(target)) {
                tmp.delete()
                entry.delete()
                return null
            }
            if (!(copyInto(tmp, target) && sameContent(tmp, target))) return null // 紀錄和暫存檔留著，下次再試
        }
        // 內容換過：修改時間是原本的再加 1 秒（見 AzuMediaDates.afterContentChange；Google 相簿才會換新圖）
        restoreTime(target, AzuMediaDates.afterContentChange(rec.mtime))
        tmp.delete()
        entry.delete()
        return target.absolutePath
    }

    /** [part] 的內容是不是 [whole] 的開頭一段（長度 0 也算） */
    private fun isPrefixOf(part: File, whole: File): Boolean = try {
        part.length() <= whole.length() && part.inputStream().buffered().use { x ->
            whole.inputStream().buffered().use { y ->
                var same = true
                while (true) {
                    val c = x.read()
                    if (c < 0) break
                    if (c != y.read()) { same = false; break }
                }
                same
            }
        }
    } catch (_: Exception) {
        false
    }

    internal fun sha256(file: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    private fun restoreTime(target: File, time: Long) {
        if (time <= 0L) return
        try {
            target.setLastModified(time)
        } catch (_: Exception) {
        }
    }

    /** 寫好、確定寫到儲存裝置上（fsync）才算數；任何一步失敗都丟例外 */
    private fun writeDurably(file: File, text: String) {
        FileOutputStream(file).use {
            it.write(text.toByteArray(Charsets.UTF_8))
            it.flush()
            it.fd.sync()
        }
    }

    /** 暫存檔抄完 EXIF 之後再 fsync 一次（第一次 fsync 在抄 EXIF 之前）；失敗回傳 false */
    private fun syncFile(file: File): Boolean = try {
        FileOutputStream(file, true).use { it.fd.sync() }
        true
    } catch (_: Exception) {
        false
    }

    private fun sameContent(a: File, b: File): Boolean = try {
        a.length() == b.length() && a.inputStream().buffered().use { x ->
            b.inputStream().buffered().use { y ->
                var same = true
                while (true) {
                    val c = x.read()
                    if (c != y.read()) { same = false; break }
                    if (c < 0) break
                }
                same
            }
        }
    } catch (_: Exception) {
        false
    }

    fun extensionOf(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    /**
     * 這張圖能不能「解碼成點陣圖、處理、再存回同一個檔案」而不壞掉。
     * 不行的：不在 [WRITABLE] 裡的格式、會動的 PNG（APNG）／WebP（存回去只剩第一格）。
     */
    fun canRewriteInPlace(path: String): Boolean {
        if (extensionOf(path) !in WRITABLE) return false
        return !isAnimated(File(path))
    }

    /** 會動的 PNG（有 acTL 區塊）、會動的 WebP（VP8X 的動畫旗標）、GIF */
    fun isAnimated(file: File): Boolean = try {
        if (!file.isFile) false else RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(minOf(raf.length(), 64L * 1024).toInt())
            raf.readFully(head)
            // PNG 的 acTL 可能排在很大的色彩描述檔、EXIF 區塊後面（超過 64KB）：PNG 一律在檔案裡逐塊跳著找
            if (isPng(head)) pngHasAcTL(raf) else isAnimatedHeader(head)
        }
    } catch (_: Exception) {
        false
    }

    /** 從檔頭往後逐塊讀 PNG 區塊標頭（只讀 8 個位元組就跳過資料），找到 acTL 就是會動的 */
    internal fun pngHasAcTL(raf: RandomAccessFile): Boolean {
        var pos = 8L
        val len = raf.length()
        val hdr = ByteArray(8)
        while (pos + 8 <= len) {
            raf.seek(pos)
            raf.readFully(hdr)
            val chunkLen = readIntBE(hdr, 0).toLong() and 0xffffffffL
            val type = String(hdr, 4, 4, Charsets.ISO_8859_1)
            if (type == "acTL") return true
            if (type == "IDAT" || type == "IEND") return false
            pos += 12 + chunkLen
        }
        return false
    }

    internal fun isAnimatedHeader(head: ByteArray): Boolean {
        if (head.size >= 6 && String(head, 0, 6, Charsets.ISO_8859_1).let { it == "GIF87a" || it == "GIF89a" }) return true
        if (isPng(head)) {
            // PNG 區塊：長度(4) 類型(4) 資料 CRC(4)；acTL 一定在第一個 IDAT 之前
            var pos = 8
            while (pos + 8 <= head.size) {
                val len = readIntBE(head, pos)
                val type = String(head, pos + 4, 4, Charsets.ISO_8859_1)
                if (type == "acTL") return true
                if (type == "IDAT" || type == "IEND" || len < 0) return false
                pos += 12 + len
            }
            return false
        }
        if (isWebp(head)) {
            val first = String(head, 12, 4, Charsets.ISO_8859_1)
            if (first == "VP8X" && head.size > 20) return (head[20].toInt() and 0x02) != 0
            return false
        }
        return false
    }

    /** 無損 WebP（VP8L）存回去要用無損，不然每轉一次就糊一次 */
    fun isLosslessWebp(file: File): Boolean = try {
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(minOf(raf.length(), 64L * 1024).toInt())
            raf.readFully(head)
            isLosslessWebpHeader(head)
        }
    } catch (_: Exception) {
        false
    }

    internal fun isLosslessWebpHeader(head: ByteArray): Boolean {
        if (!isWebp(head)) return false
        var pos = 12
        while (pos + 8 <= head.size) {
            val type = String(head, pos, 4, Charsets.ISO_8859_1)
            if (type == "VP8L") return true
            if (type == "VP8 ") return false
            val len = readIntLE(head, pos + 4)
            if (len < 0) return false
            pos += 8 + len + (len and 1)
        }
        return false
    }

    /** 存回 [target] 時用的格式和品質（照副檔名；WebP 原本無損就用無損） */
    fun formatFor(target: String, source: File?): Pair<Bitmap.CompressFormat, Int> = when (extensionOf(target)) {
        "png" -> Bitmap.CompressFormat.PNG to 100
        "webp" -> if (source != null && isLosslessWebp(source) && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Bitmap.CompressFormat.WEBP_LOSSLESS to 100
        } else {
            @Suppress("DEPRECATION")
            Bitmap.CompressFormat.WEBP to 90
        }
        else -> Bitmap.CompressFormat.JPEG to 90
    }

    /**
     * 安全地把 [write] 寫出的內容換上 [target]（[target] 可以還不存在）。
     * [write] 回傳 false（例如 Bitmap.compress 失敗）就當失敗，原檔不動。
     * [prepare] 在暫存檔寫完、換上去之前對暫存檔做的事（抄 EXIF、改方向標記），回傳 false 就當失敗。
     * [verify] 預設檢查暫存檔解得出寬高；單元測試可以換掉。
     * [allowCopyFallback] 可不可以「把暫存檔內容寫進原檔」。true：原檔已存在就直接寫進去（見 [writeIntoExisting]），
     * 改名換不上的新檔也改用複製。複製不是一瞬間的事，中途失敗原檔會壞，所以只有「原檔已經先備份」的呼叫端才可以開；
     * 沒備份的傳 false，一律用改名換上，換不上就回傳 FAILED。
     * 換上之後的修改時間（azu27 第五輪 Codex 第 10 項）：[target] 原本就在是寫入前的時間 + 1 秒，新檔是 [newFileTime]（0 = 不動），
     * 在寫入鎖裡讀、算、改、讀回確認，實際用的記到 [stamp]（上層之後補時間用 [restamp]）。
     */
    fun replace(
        target: File,
        verify: (File) -> Boolean = ::decodes,
        prepare: (File) -> Boolean = { true },
        allowCopyFallback: Boolean = true,
        newFileTime: Long = 0L,
        stamp: Stamp? = null,
        write: (OutputStream) -> Boolean,
    ): Result = synchronized(lockFor(target.absolutePath)) {
        val existed = target.exists()
        val actual = if (existed) target.lastModified() else 0L
        // azu27 第六輪（Codex 第 9 項）：已經存在的檔讀不到修改時間，算不出「原本 + 1 秒」：不寫
        if (existed && actual <= 0L) return@synchronized Result.FAILED
        val time = AzuMediaDates.afterSave(existed, if (existed) baseTime(keyOf(target.absolutePath), actual) else 0L, newFileTime)
        replaceLocked(target, verify, prepare, allowCopyFallback, write).also {
            if (it == Result.OK) {
                stampWritten(target, time, stamp)
                if (existed) AzuThumbKeys.contentChanged(target.absolutePath)
            }
        }
    }

    private fun replaceLocked(
        target: File,
        verify: (File) -> Boolean,
        prepare: (File) -> Boolean,
        allowCopyFallback: Boolean,
        write: (OutputStream) -> Boolean,
    ): Result {
        val dir = target.parentFile ?: return Result.NO_DIRECT_ACCESS
        // 檔名太長時暫存檔名只取前段（照位元組算，中日文一個字 3 位元組），不然加上尾巴會超過 255 位元組、建不出暫存檔
        val tmp = File(dir, "." + AzuNames.tmpStem(target.name) + "." + java.lang.Long.toHexString(tmpCounter.incrementAndGet()) + TMP_SUFFIX)
        if (!dir.isDirectory) return Result.NO_DIRECT_ACCESS
        val journal = journalFor(tmp)
        try {
            journal?.parentFile?.mkdirs()
            journal?.writeText(tmp.absolutePath)
        } catch (_: Exception) {
        }
        val out = try {
            FileOutputStream(tmp)
        } catch (_: Exception) {
            tmp.delete()
            journal?.delete()
            return Result.NO_DIRECT_ACCESS
        }
        try {
            val ok = out.use {
                val written = write(it)
                it.flush()
                try { it.fd.sync() } catch (_: Exception) {}
                written
            }
            if (!ok || tmp.length() <= 0L || !prepare(tmp) || !verify(tmp)) {
                tmp.delete()
                return Result.FAILED
            }
            if (allowCopyFallback && target.isFile) return writeIntoExisting(tmp, target, verify)
            if (tmp.renameTo(target)) return Result.OK
            // 少數系統不讓改名：改成把暫存檔的內容複製過去（只有原檔已經備份的才走這條）
            // 複製完再檢查一次目標檔打得開（光比大小不夠）
            if (allowCopyFallback && copyInto(tmp, target) && verify(target)) {
                tmp.delete()
                return Result.OK
            }
            tmp.delete()
            return Result.FAILED
        } catch (e: Throwable) {
            // 正在抄進原檔時出事：暫存檔是唯一完整的新內容，留給下次開 App 再抄
            if (copyJournalFor(tmp)?.exists() != true) tmp.delete()
            if (e is OutOfMemoryError) throw e
            return Result.FAILED
        } finally {
            if (!tmp.exists()) journal?.delete()
        }
    }

    /**
     * 原檔已經存在（而且呼叫的人已經先把原圖備份）：把確認過的暫存檔內容寫進原檔，不用改名蓋過去（原因見檔頭）。
     * 寫之前記一筆「抄」的紀錄（[CopyRecord]，確定寫到儲存裝置上），寫完、確認原檔跟暫存檔一模一樣，
     * 把修改時間改成原本的再加 1 秒，才刪暫存檔和紀錄。
     * 紀錄記不下來（App 的空間滿了之類）：抄到一半閃退就救不回來，不冒險，改用改名一次換上（原檔隨時完整）。
     * 抄失敗（原檔可能停在半張）：再抄一次；還不行就用改名把確認過的暫存檔換上；
     * 連改名都不行就留著暫存檔和紀錄，下次開 App 由 [cleanupLeftovers] 補抄（原檔沒被別人換掉才抄）。
     */
    private fun writeIntoExisting(tmp: File, target: File, verify: (File) -> Boolean): Result {
        // 紀錄裡記原本的時間；換上之後改成原本的再加 1 秒（見 AzuMediaDates.afterContentChange）
        val mtime = target.lastModified()
        val newTime = AzuMediaDates.afterContentChange(mtime)
        val entry = copyJournalFor(tmp)
        // 暫存檔確定寫到儲存裝置上、紀錄也確定寫好，才可以動原檔：紀錄先寫成 .part、fsync，再改名成正式的
        // （開 App 的清理執行緒只看正式的，不會讀到寫一半的紀錄、當成看不懂刪掉）
        val recorded = entry != null && syncFile(tmp) && try {
            entry.parentFile?.mkdirs()
            val part = File(entry.path + ".part")
            writeDurably(part, CopyRecord(tmp, target, processToken, tmp.length(), sha256(tmp), mtime).encode())
            part.renameTo(entry) || run { part.delete(); false }
        } catch (_: Exception) {
            File(entry.path + ".part").delete()
            entry.delete()
            false
        }
        if (!recorded) {
            if (tmp.renameTo(target)) {
                restoreTime(target, newTime)
                return Result.OK
            }
            tmp.delete()
            return Result.FAILED
        }
        repeat(2) {
            if (copyInto(tmp, target) && sameContent(tmp, target) && verify(target)) {
                restoreTime(target, newTime)
                tmp.delete()
                entry!!.delete()
                return Result.OK
            }
        }
        if (tmp.renameTo(target)) {
            restoreTime(target, newTime)
            entry!!.delete()
            return Result.OK
        }
        return Result.FAILED
    }

    /** 單元測試用：把「抄」的紀錄放到指定的資料夾（傳一個檔案進來就能模擬紀錄寫不進去） */
    internal fun initCopyDirForTest(dir: File) {
        copyDir = dir
    }

    // ---------------------------------------------------------------- 只能直接打開目標檔寫的最後一招

    /** [stageDirect] 的暫存資料夾名稱（放在 App 的 cacheDir 底下；開 App 時清掉放超過 1 小時的，見 AzuTempFiles） */
    const val DIRECT_STAGE_DIR = "azu_direct"

    /**
     * azu27 審查（Codex 第 4、5 項）：同資料夾的暫存檔、記憶卡的 renameDocument 都換不上，只剩直接打開目標檔寫的時候，
     * 打開目標檔就會把它清空（原地旋轉時來源就是目標檔，原本先打開再讀來源，讀到的是 0 位元組，照片就毀了）。
     * 所以第一步先在 App 自己的暫存區 [stageDir] 把新內容整份寫好、做完 [prepare]（抄 EXIF、改方向標記，回傳 false 當失敗）、
     * [verify] 確認解得開；任何一步失敗回傳 null，目標檔完全沒碰。成功回傳暫存檔，交給 [commitDirect]。
     */
    fun stageDirect(
        stageDir: File,
        targetName: String,
        verify: (File) -> Boolean = ::decodes,
        prepare: (File) -> Boolean = { true },
        write: (OutputStream) -> Boolean,
    ): File? {
        val ext = extensionOf(targetName).let { if (it.isEmpty()) "" else ".$it" }
        val stage = File(stageDir, "direct-" + java.lang.Long.toHexString(tmpCounter.incrementAndGet()) + ext)
        try {
            stageDir.mkdirs()
            val ok = FileOutputStream(stage).use {
                val written = write(it)
                it.flush()
                try { it.fd.sync() } catch (_: Exception) {}
                written
            }
            if (ok && stage.length() > 0L && prepare(stage) && verify(stage)) return stage
        } catch (e: OutOfMemoryError) {
            stage.delete()
            throw e
        } catch (_: Throwable) {
        }
        stage.delete()
        return null
    }

    /**
     * azu27 第五輪（Codex 第 2 項，Claude 第 7 項）：直接寫進目標檔時的救命資料夾（App 的 filesDir 底下，清空回收桶不碰、不會被自動清）。
     * 寫壞了又寫不回去的時候，「寫入前的版本」和「這次的結果」都留在這裡，照片不會整個不見。
     */
    const val RESCUE_DIR = "azu_rescue"

    /** 直接寫之前存下來的「寫入前版本」：目標原本不存在是 [None] */
    sealed class Before {
        object None : Before()
        class Kept(val file: File) : Before()
    }

    /** 直接寫的結果：[OK] 寫好、讀回比對過；[FAILED] 沒寫成，目標已經放回寫入前的樣子（比對過）或根本沒動；
     *  [RESCUED] 沒寫成而且放不回去，目標可能不完整，寫入前版本和這次的結果都留在 [RESCUE_DIR] */
    enum class Direct { OK, FAILED, RESCUED }

    /**
     * 直接寫的第 1 步，打開目標之前做（打開就會清空它）：把目標檔現在的內容整份存一份到 [rescueDir]，讀回來比對過才算數。
     * 目標原本不存在回傳 [Before.None]；存不下來、讀不完整回傳 null：呼叫的人不准寫（目標完全沒動）。
     */
    fun keepBefore(rescueDir: File, targetName: String, targetExists: Boolean, read: () -> java.io.InputStream?): Before? {
        if (!targetExists) return Before.None
        val ext = extensionOf(targetName).let { if (it.isEmpty()) "" else ".$it" }
        // azu27 第六輪（Codex 第 20 項）：檔名用 UUID、排他建立（不會跟別的寫入、別的行程撞名蓋掉），一定要確定寫到儲存裝置上（fsync 失敗就不算）
        val f = File(rescueDir, "before-" + java.util.UUID.randomUUID().toString() + ext)
        try {
            rescueDir.mkdirs()
            if (!f.createNewFile()) return null
        } catch (_: Exception) {
            return null
        }
        try {
            val input = read()
            if (input != null) {
                input.use { i ->
                    FileOutputStream(f).use { o ->
                        i.copyTo(o)
                        o.flush()
                        o.fd.sync()
                    }
                }
                if (f.length() > 0L && AzuSameBytes.same(read, { f.inputStream() })) return Before.Kept(f)
            }
        } catch (_: Throwable) {
        }
        f.delete()
        return null
    }

    /**
     * 直接寫的第 2～5 步：[out] 是已經打開的目標（打開時已經清空；null = 打不開，照樣確認目標沒被動到）。
     * 1. 把 [stage]（[stageDirect] 確認過的新內容）整份抄進去
     * 2. 用 [read] 重新讀目標，跟 [stage] 逐位元組比對；讀不回來也算失敗（不能確認就不算成功，原本讀不到長度就當成功）
     * 3. 失敗：原本有目標的，用 [before] 寫回去（[reopen] 再打開一次目標）並比對；原本沒有目標的，寫壞的半份用 [discard] 刪掉
     * 4. 寫回去也確認不了：寫入前版本和 [stage] 都留在 [rescueDir]（回傳 RESCUED，呼叫的人提示）
     * 5. 成功、或放回去比對過：刪掉寫入前版本；[stage] 照 [keepStage] 決定（復原原圖時 stage 是原圖備份本身，不能刪）
     */
    fun commitDirect(
        stage: File,
        out: OutputStream?,
        before: Before,
        rescueDir: File,
        read: () -> java.io.InputStream?,
        reopen: () -> OutputStream?,
        discard: () -> Unit = {},
        keepStage: Boolean = false,
    ): Direct {
        fun cleanStage() {
            if (!keepStage) stage.delete()
        }
        val written = out != null && try {
            out.use { o ->
                stage.inputStream().use { it.copyTo(o) }
                o.flush()
            }
            true
        } catch (_: Exception) {
            try { out.close() } catch (_: Exception) {}
            false
        }
        if (written && AzuSameBytes.same(read, { stage.inputStream() })) {
            cleanStage()
            (before as? Before.Kept)?.file?.delete()
            return Direct.OK
        }
        if (before !is Before.Kept) {
            // 原本沒有這個檔：寫壞的半份刪掉（根本打不開就沒有半份）
            if (out != null) try { discard() } catch (_: Exception) {}
            cleanStage()
            return Direct.FAILED
        }
        // 目標其實沒被動到（打不開、或還沒寫進去就失敗）：不用寫回
        if (AzuSameBytes.same(read, { before.file.inputStream() })) {
            cleanStage()
            before.file.delete()
            return Direct.FAILED
        }
        // 寫壞了：用寫入前的版本寫回去，再比對一次
        val restored = try {
            val o = reopen()
            if (o == null) {
                false
            } else {
                o.use { w ->
                    before.file.inputStream().use { it.copyTo(w) }
                    w.flush()
                }
                AzuSameBytes.same(read, { before.file.inputStream() })
            }
        } catch (_: Exception) {
            false
        }
        if (restored) {
            cleanStage()
            before.file.delete()
            return Direct.FAILED
        }
        // 放不回去：兩份都留著（暫存區的會被清，搬進救命資料夾）
        if (!keepStage) {
            try {
                rescueDir.mkdirs()
                val dst = File(rescueDir, "after-" + stage.name)
                if (!stage.renameTo(dst)) {
                    stage.copyTo(dst, overwrite = true)
                    stage.delete()
                }
            } catch (_: Exception) {
            }
        }
        return Direct.RESCUED
    }

    // ---------------------------------------------------------------- 直接寫：一個入口、整段在寫入鎖裡、有紀錄（azu27 第六輪）

    /** 目標現在有沒有內容：沒有／有／看不出來（讀不到，可能有內容） */
    enum class Presence { NONE, HAS, UNKNOWN }

    /**
     * [direct] 的目標：檔案路徑（[file]）或 content:// 網址（[uri]）。
     * [lockPath]：寫入鎖用的實際路徑（網址對得回實際路徑時給，跟用路徑寫同一張的拿同一把鎖；都沒有就用網址當鍵）。
     * [timeRule]：這個目標要照「內容換過 = 寫入前 + 1 秒」（相簿裡的照片都要；別的 App 指定的裁切輸出不用）。
     * 這幾個函式都在寫入鎖裡叫；[open] 打開就清空目標，丟例外或回傳 null 都當打不開（目標沒動）。
     */
    class DirectTarget(
        val file: File?,
        val uri: String?,
        val name: String,
        val presence: () -> Presence,
        val open: () -> OutputStream?,
        val read: () -> java.io.InputStream?,
        val timeOf: () -> Long,
        val setTime: (Long) -> Boolean,
        val discard: () -> Unit = {},
        val lockPath: String? = file?.absolutePath,
        val timeRule: Boolean = true,
    )

    /** 沒寫的原因（給呼叫端選提示） */
    enum class Why { NONE, TARGET_UNKNOWN, TIME_UNKNOWN, RESCUE_FULL, BLOCKED, NO_BEFORE, NO_JOURNAL, NO_STAGE, DENIED }

    /**
     * [direct] 的結果。[timeKept]：修改時間有照規則改上去而且讀回對得上（false = 內容寫好了、時間沒改成，要照實說，Codex 第 9 項）。
     * [exportedTo]：寫壞了放不回去時，寫入前的版本匯出到哪裡（null = 還留在 App 裡，下次開 App 再匯出）。
     */
    class DirectResult(val direct: Direct, val why: Why = Why.NONE, val timeKept: Boolean = true, val exportedTo: String? = null) {
        val ok: Boolean get() = direct == Direct.OK

        /** 打開寫過、沒寫成，內容（和修改時間）已經放回原樣 */
        val putBack: Boolean get() = direct == Direct.FAILED && why == Why.NONE
    }

    /** 救援資料夾的上限：超過就不再直接寫（App 裡的救援檔不會越積越多，Codex 第 20 項） */
    const val RESCUE_CAP = 1024L * 1024 * 1024

    /** 實際用的上限（單元測試調小） */
    @Volatile
    internal var rescueCap: Long = RESCUE_CAP

    /** 這個行程裡寫壞過、放不回去的目標：不再直接寫，提示改用另存（Claude 小問題 4） */
    private val rescuedKeys = HashSet<String>()

    /** 把寫入前的版本匯出到看得到的資料夾（[AzuTempFiles] 設定；回傳位置，失敗 null） */
    @Volatile
    var exporter: ((File, String) -> String?)? = null

    private fun dirSize(dir: File): Long = dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L

    /**
     * azu27 第六輪（原則 4、5；Codex 第 7、8、9、10、13、20 項，Claude 建議 1、3，小問題 1、4）：
     * 所有「直接打開目標寫」（編輯存檔、縮小、復原原圖、旋轉、存回網址）都走這一個，整段在目標的寫入鎖裡：
     * 1. 看目標現在在不在（看不出來就不寫，Codex 第 10 項）、讀寫入前的修改時間（檔案讀不到就不寫，Codex 第 9 項）
     * 2. 新內容先在 App 的暫存區寫好、確認好（[staged] 已經寫好的就直接用）
     * 3. 把目標現在的內容存一份到救援資料夾（讀回比對、確定寫到儲存裝置上），存不下來就不寫
     * 4. 記一筆處理中紀錄（[AzuDirectJournal]），記不下來就不寫——App 被砍掉，下次開 App 照紀錄放回或匯出
     * 5. 打開（清空）、寫、讀回逐位元組比對；失敗用寫入前的版本放回，內容和修改時間都放回原值（Claude 建議 3）
     * 6. 成功：修改時間改成寫入前 + 1 秒（新檔是 [newFileTime]）並讀回確認，記到 [stamp]；改不上去照實回報（[DirectResult.timeKept]）
     * 7. 放不回去：寫入前的版本匯出到看得到的資料夾，這個目標這次 App 開著的期間不再直接寫
     */
    fun direct(
        t: DirectTarget,
        stageDir: File,
        rescueDir: File,
        newFileTime: Long = 0L,
        stamp: Stamp? = null,
        staged: File? = null,
        keepStage: Boolean = false,
        verify: (File) -> Boolean = ::decodes,
        prepare: (File) -> Boolean = { true },
        write: ((OutputStream) -> Boolean)? = null,
    ): DirectResult {
        val key = directKey(t.lockPath, t.uri)
        return synchronized(lockForKey(key)) { directLocked(key, t, stageDir, rescueDir, newFileTime, stamp, staged, keepStage, verify, prepare, write) }
    }

    /** 直接寫的寫入鎖鍵：實際路徑 > 網址；都沒有（單元測試的舊寫法）每次一把新的 */
    internal fun directKey(lockPath: String?, uri: String?): String =
        lockPath?.let { keyOf(it) } ?: uri?.let { "uri:$it" } ?: ("anon:" + java.util.UUID.randomUUID())

    /** 開 App 救回直接寫到一半的（[AzuDirectRecover]）也在同一把寫入鎖裡做 */
    internal fun <T> withDirectLock(key: String, block: () -> T): T = synchronized(lockForKey(key)) { block() }

    /** 單元測試用：忘掉這次 App 開著期間寫壞過的目標、記憶卡記下的時間 */
    internal fun resetDirectForTest() {
        synchronized(rescuedKeys) { rescuedKeys.clear() }
        synchronized(intendedTimes) { intendedTimes.clear() }
        rescueCap = RESCUE_CAP
        exporter = null
    }

    private fun directLocked(
        key: String,
        t: DirectTarget,
        stageDir: File,
        rescueDir: File,
        newFileTime: Long,
        stamp: Stamp?,
        staged: File?,
        keepStage: Boolean,
        verify: (File) -> Boolean,
        prepare: (File) -> Boolean,
        write: ((OutputStream) -> Boolean)?,
    ): DirectResult {
        fun drop(s: File?) {
            if (s != null && !keepStage) s.delete()
        }
        if (synchronized(rescuedKeys) { key in rescuedKeys }) {
            drop(staged)
            return DirectResult(Direct.FAILED, Why.BLOCKED)
        }
        // 1. 目標現在的樣子
        val presence = try {
            t.presence()
        } catch (_: Exception) {
            Presence.UNKNOWN
        }
        if (presence == Presence.UNKNOWN) {
            drop(staged)
            return DirectResult(Direct.FAILED, Why.TARGET_UNKNOWN)
        }
        val existed = presence == Presence.HAS
        val beforeTime = if (existed) try {
            t.timeOf()
        } catch (_: Exception) {
            0L
        } else 0L
        if (existed && t.file != null && beforeTime <= 0L) {
            drop(staged)
            return DirectResult(Direct.FAILED, Why.TIME_UNKNOWN)
        }
        // 「原本 + 1 秒」的原本：記憶卡上次改不上去時用記下的（見 [baseTime]）；失敗放回用的是檔案實際的 [beforeTime]
        val base = if (existed && beforeTime > 0L) baseTime(key, beforeTime) else beforeTime
        // 2. 新內容
        val stage = staged ?: write?.let { stageDirect(stageDir, t.name, verify, prepare, it) }
            ?: return DirectResult(Direct.FAILED, Why.NO_STAGE)
        // 3. 寫入前版本（救援資料夾滿了就不寫）
        if (existed && dirSize(rescueDir) >= rescueCap) {
            drop(stage)
            return DirectResult(Direct.FAILED, Why.RESCUE_FULL)
        }
        val before = keepBefore(rescueDir, t.name, existed, t.read)
        if (before == null) {
            drop(stage)
            return DirectResult(Direct.FAILED, Why.NO_BEFORE)
        }
        val beforeFile = (before as? Before.Kept)?.file
        // 4. 處理中紀錄（打開目標之前寫好）
        val newTime = if (t.timeRule) AzuMediaDates.afterSave(existed, base, newFileTime) else 0L
        val op = java.util.UUID.randomUUID().toString()
        val recorded = try {
            AzuDirectJournal.put(
                AzuDirectJournal.Entry(
                    op, t.file?.absolutePath ?: (t.uri ?: ""), t.file == null, t.name,
                    beforeFile?.path ?: "", beforeFile?.length() ?: 0L, beforeFile?.let { sha256(it) } ?: "", beforeTime,
                    stage.path, keepStage, stage.length(), sha256(stage), newTime, processToken, System.currentTimeMillis(),
                )
            )
        } catch (_: Exception) {
            false
        }
        if (!recorded) {
            beforeFile?.delete()
            drop(stage)
            return DirectResult(Direct.FAILED, Why.NO_JOURNAL)
        }
        // 5. 打開（清空）、寫、讀回比對；失敗放回
        val out = try {
            t.open()
        } catch (_: Exception) {
            null
        }
        val r = commitDirect(stage, out, before, rescueDir, t.read, reopen = {
            try {
                t.open()
            } catch (_: Exception) {
                null
            }
        }, discard = t.discard, keepStage = keepStage)
        return when (r) {
            Direct.OK -> {
                // 6. 修改時間（在鎖裡改、讀回確認）。紀錄等時間改完才拿掉：改到一半被砍掉，下次開 App 照紀錄補上
                val gen = synchronized(writeGens) { (++writeGenCounter).also { writeGens[key] = it } }
                val applied = newTime > 0L && try {
                    t.setTime(newTime)
                } catch (_: Exception) {
                    false
                }
                stamp?.let {
                    it.time = if (newTime > 0L) newTime else 0L
                    it.applied = applied
                    it.gen = gen
                    it.key = key
                }
                if (t.file != null && newTime > 0L) rememberIntended(key, try { t.timeOf() } catch (_: Exception) { 0L }, newTime, applied)
                // 要照規則、而且這次該有時間（覆蓋已有的檔，或新檔知道來源的時間）卻沒改成：照實回報
                val timeKept = !t.timeRule || (newTime <= 0L && !existed) || applied
                AzuDirectJournal.remove(op)
                if (existed && t.file != null) AzuThumbKeys.contentChanged(t.file.absolutePath)
                DirectResult(Direct.OK, timeKept = timeKept)
            }
            Direct.FAILED -> {
                // 內容放回原樣（或根本沒動到）：修改時間也放回寫入前的（重新打開、寫回都會改掉它）
                if (existed && beforeTime > 0L) try {
                    if (!AzuMediaDates.sameTime(t.timeOf(), beforeTime)) t.setTime(beforeTime)
                } catch (_: Exception) {
                }
                AzuDirectJournal.remove(op)
                DirectResult(Direct.FAILED)
            }
            Direct.RESCUED -> {
                synchronized(rescuedKeys) { rescuedKeys.add(key) }
                // 7. 寫入前的版本匯出到看得到的資料夾：成功才清掉 App 裡的、拿掉紀錄；失敗留著，下次開 App 再匯出
                val to = beforeFile?.let { f ->
                    try {
                        exporter?.invoke(f, t.name)
                    } catch (_: Exception) {
                        null
                    }
                }
                if (to != null) {
                    beforeFile?.delete()
                    if (!keepStage) File(rescueDir, "after-" + stage.name).delete()
                    AzuDirectJournal.remove(op)
                }
                DirectResult(Direct.RESCUED, exportedTo = to)
            }
        }
    }

    /** 檔案路徑的直接寫目標（[open]／[read] 用 App 的讀寫函式，記憶卡、網址都能開） */
    fun fileTarget(
        path: String,
        exists: () -> Boolean,
        open: () -> OutputStream?,
        read: () -> java.io.InputStream?,
        discard: () -> Unit = {},
    ): DirectTarget = DirectTarget(
        file = File(path), uri = null, name = File(path).name,
        presence = { if (exists()) Presence.HAS else Presence.NONE },
        open = open, read = read,
        timeOf = { File(path).lastModified() },
        setTime = { setTimeChecked(File(path), it) },
        discard = discard,
    )

    /**
     * [direct] 的舊寫法（目標在不在由呼叫的人先查好 [targetExists]）。給了 [target] 才照「原本 + 1 秒」改時間、記到 [stamp]；
     * 新的呼叫端用 [direct] + [fileTarget]（在不在也在寫入鎖裡查）。
     */
    fun writeDirect(
        stageDir: File,
        rescueDir: File,
        targetName: String,
        targetExists: Boolean,
        open: () -> OutputStream?,
        read: () -> java.io.InputStream?,
        discard: () -> Unit = {},
        verify: (File) -> Boolean = ::decodes,
        prepare: (File) -> Boolean = { true },
        target: File? = null,
        newFileTime: Long = 0L,
        stamp: Stamp? = null,
        write: (OutputStream) -> Boolean,
    ): Direct = direct(
        DirectTarget(
            file = target, uri = null, name = targetName,
            presence = { if (targetExists) Presence.HAS else Presence.NONE },
            open = open, read = read,
            timeOf = { target?.lastModified() ?: 0L },
            setTime = { t -> target != null && setTimeChecked(target, t) },
            discard = discard,
            timeRule = target != null,
        ),
        stageDir, rescueDir, newFileTime, stamp, verify = verify, prepare = prepare, write = write,
    ).direct

    /** 開 App 時：上次直接寫到一半被砍掉留下的暫存檔（超過 1 小時的）清掉 */
    fun cleanupDirectStage(stageDir: File, now: Long = System.currentTimeMillis()) {
        // 還有直接寫紀錄要用的（下次開 App 比對用）不刪
        stageDir.listFiles()?.forEach { if (now - it.lastModified() > 60 * 60 * 1000L && !AzuDirectJournal.uses(it)) it.delete() }
    }

    // ---------------------------------------------------------------- 記憶卡（SAF）

    private fun safJournalDir(): File? = safDir

    /**
     * Android 8～10 記憶卡這類只能走系統文件介面的位置：一樣先寫暫存檔、確認好，再用 renameDocument 換上（見 [AzuDocSwap]）。
     * 回傳 NO_DIRECT_ACCESS = 拿不到資料夾的文件權限、或檔案系統不支援改名，原檔沒動，呼叫的人走原本的寫法（已先備份）。
     * [prepare] 拿到暫存檔的路徑（抄 EXIF 用；AzuKeepDates.writeExif 寫不進路徑時會自己改走 SAF）。
     */
    fun replaceViaSaf(
        context: android.content.Context,
        target: File,
        prepare: (String) -> Boolean = { true },
        newFileTime: Long = 0L,
        stamp: Stamp? = null,
        write: (OutputStream) -> Boolean,
    ): Result = synchronized(lockFor(target.absolutePath)) {
        val parentPath = target.parent ?: return Result.NO_DIRECT_ACCESS
        val docs = SafDocs.of(context, parentPath) ?: return Result.NO_DIRECT_ACCESS
        // azu27 第五輪（Codex 第 10 項）：寫入前的時間在鎖裡讀、算（見 [replace]）；記憶卡上檔案時間通常改不了（applied = false），
        // 上層用 [restamp] 改媒體庫的
        val existed = target.exists()
        val actual = if (existed) target.lastModified() else 0L
        if (existed && actual <= 0L) return@synchronized Result.FAILED
        val time = AzuMediaDates.afterSave(existed, if (existed) baseTime(keyOf(target.absolutePath), actual) else 0L, newFileTime)
        val names = AzuDocSwap.Names.forTarget(target.name, java.lang.Long.toHexString(tmpCounter.incrementAndGet()))
        val journal = safJournalDir()?.let { File(it, Integer.toHexString((parentPath + names.tmp).hashCode()) + ".txt") }
        try {
            journal?.parentFile?.mkdirs()
            journal?.writeText(parentPath + "\n" + names.encode())
        } catch (_: Exception) {
        }
        try {
            AzuDocSwap.replace(
                docs, names,
                verify = { d, n -> d.open(n)?.use { decodes(it) } == true },
                prepare = { n -> prepare("$parentPath/$n") },
                write = write,
            ).also {
                if (it == Result.OK) {
                    stampWritten(target, time, stamp)
                    AzuThumbKeys.contentChanged(target.absolutePath)
                }
            }
        } finally {
            if (!docs.exists(names.tmp) && !docs.exists(names.old)) journal?.delete()
        }
    }

    /** 開 App 時（背景）：記憶卡上換到一半被砍掉的照紀錄修好；回傳要重新掃描的路徑 */
    fun recoverSaf(context: android.content.Context): List<String> {
        val out = ArrayList<String>()
        safJournalDir()?.listFiles()?.forEach { entry ->
            // 剛寫的紀錄可能是現在正在存的那張，不碰（跟 cleanupLeftovers 一樣等 60 秒）
            if (System.currentTimeMillis() - entry.lastModified() < 60_000L) return@forEach
            try {
                val lines = entry.readText()
                val parentPath = lines.substringBefore('\n')
                val names = AzuDocSwap.Names.decode(lines.substringAfter('\n'))
                val docs = SafDocs.of(context, parentPath)
                if (docs == null) android.util.Log.w("AzuSafeWrite", "記憶卡存檔修復：拿不到資料夾權限，下次再試 $parentPath")
                if (names == null) {
                    entry.delete()
                } else if (docs != null) {
                    val did = AzuDocSwap.recover(docs, names)
                    if (did.isNotEmpty()) {
                        android.util.Log.i("AzuSafeWrite", "記憶卡存檔修復：$did ${names.target}")
                        out.add("$parentPath/${names.target}")
                    }
                    if (!docs.exists(names.tmp) && !docs.exists(names.old)) entry.delete()
                }
            } catch (e: Exception) {
                android.util.Log.w("AzuSafeWrite", "記憶卡存檔修復失敗", e)
            }
        }
        return out
    }

    /** 解得出寬高（從串流讀） */
    private fun decodes(input: java.io.InputStream): Boolean = try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(input, null, opts)
        opts.outWidth > 0 && opts.outHeight > 0
    } catch (_: Exception) {
        false
    }

    /** 一個資料夾的 SAF 操作（只認檔名） */
    private class SafDocs(private val context: android.content.Context, private val dir: androidx.documentfile.provider.DocumentFile) : AzuDocSwap.Docs {
        private val resolver = context.contentResolver

        // 系統內建的「外部儲存空間」文件提供者：文件 ID 就是「磁碟區:路徑」，可以直接組出檔案的網址、查一次就知道在不在。
        // DocumentFile.findFile 每次都要列出整個資料夾（記憶卡上幾千張的資料夾很慢），只有別家提供者才用它。
        private val parentId: String? = try {
            if (dir.uri.authority == "com.android.externalstorage.documents") android.provider.DocumentsContract.getDocumentId(dir.uri) else null
        } catch (_: Exception) {
            null
        }

        private fun find(name: String): android.net.Uri? = try {
            val pid = parentId
            if (pid == null) dir.findFile(name)?.uri else {
                val id = if (pid.endsWith(":")) pid + name else "$pid/$name"
                val uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(dir.uri, id)
                resolver.query(uri, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                    ?.use { c -> if (c.moveToFirst() && c.getString(0) == name) uri else null }
            }
        } catch (_: Exception) {
            null
        }

        private fun nameOf(uri: android.net.Uri): String? = try {
            resolver.query(uri, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Exception) {
            null
        }

        override fun exists(name: String) = find(name) != null

        override fun create(name: String): OutputStream? {
            if (exists(name)) return null
            val uri = android.provider.DocumentsContract.createDocument(resolver, dir.uri, "application/octet-stream", name) ?: return null
            // 有些系統會幫檔名加副檔名或 (1)：名字不對就不用，刪掉
            val created = nameOf(uri)
            if (created != name) {
                try {
                    android.provider.DocumentsContract.deleteDocument(resolver, uri)
                } catch (_: Exception) {
                }
                return null
            }
            return resolver.openOutputStream(uri, "w")
        }

        override fun open(name: String) = find(name)?.let { resolver.openInputStream(it) }

        override fun rename(from: String, to: String): Boolean {
            val uri = find(from) ?: return false
            if (exists(to)) return false
            val renamed = try {
                android.provider.DocumentsContract.renameDocument(resolver, uri, to)
            } catch (_: Exception) {
                null
            } ?: return false
            val got = nameOf(renamed)
            if (got == to) return true
            // 提供者自己改了名字（加 (1)、改副檔名）：改回原本的名字，當作失敗（不要讓檔案留在奇怪的名字底下）
            if (got != null && got != from) {
                try {
                    android.provider.DocumentsContract.renameDocument(resolver, renamed, from)
                } catch (_: Exception) {
                }
            }
            return false
        }

        override fun delete(name: String): Boolean {
            val uri = find(name) ?: return false
            return android.provider.DocumentsContract.deleteDocument(resolver, uri)
        }

        companion object {
            fun of(context: android.content.Context, dirPath: String): SafDocs? = try {
                context.getDocumentFile(dirPath)?.takeIf { it.isDirectory }?.let { SafDocs(context, it) }
            } catch (_: Exception) {
                null
            }
        }
    }

    /** 把 [source] 的內容整份複製到 [target]（先寫好再比大小） */
    private fun copyInto(source: File, target: File): Boolean = try {
        FileOutputStream(target).use { o ->
            source.inputStream().use { it.copyTo(o) }
            o.flush()
            try { o.fd.sync() } catch (_: Exception) {}
        }
        target.length() == source.length()
    } catch (_: Exception) {
        false
    }

    /** 檔案解得出寬高（不是空檔、不是寫一半的壞檔） */
    fun decodes(file: File): Boolean = try {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        opts.outWidth > 0 && opts.outHeight > 0
    } catch (_: Exception) {
        false
    }

    private fun isPng(h: ByteArray) = h.size >= 8 && h[0] == 0x89.toByte() && h[1] == 'P'.code.toByte() &&
        h[2] == 'N'.code.toByte() && h[3] == 'G'.code.toByte()

    private fun isWebp(h: ByteArray) = h.size >= 16 && String(h, 0, 4, Charsets.ISO_8859_1) == "RIFF" &&
        String(h, 8, 4, Charsets.ISO_8859_1) == "WEBP"

    private fun readIntBE(b: ByteArray, p: Int): Int =
        ((b[p].toInt() and 0xff) shl 24) or ((b[p + 1].toInt() and 0xff) shl 16) or
            ((b[p + 2].toInt() and 0xff) shl 8) or (b[p + 3].toInt() and 0xff)

    private fun readIntLE(b: ByteArray, p: Int): Int {
        if (p + 4 > b.size) return -1
        return (b[p].toInt() and 0xff) or ((b[p + 1].toInt() and 0xff) shl 8) or
            ((b[p + 2].toInt() and 0xff) shl 16) or ((b[p + 3].toInt() and 0xff) shl 24)
    }
}

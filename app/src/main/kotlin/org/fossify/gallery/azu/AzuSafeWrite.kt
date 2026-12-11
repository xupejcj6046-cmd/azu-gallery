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
 * 3. 才用改名一次換上原檔（同一個資料夾，改名是一瞬間的事；中途閃退或沒電，原檔還是完整的舊檔）
 *
 * 不能直接建暫存檔（例如記憶卡要走系統的文件介面）時回傳 [Result.NO_DIRECT_ACCESS]，呼叫的人改用原本的寫法
 * （那些寫法在這之前都已經先把原圖備份到 App 裡，見 [AzuOriginals.backup]）。
 */
object AzuSafeWrite {
    enum class Result { OK, FAILED, NO_DIRECT_ACCESS }

    /** 能「重新存圖後寫回同一個格式」的副檔名。其他格式（HEIC、AVIF、GIF、BMP…）寫回去會變成 JPG 內容配錯的副檔名 */
    private val WRITABLE = setOf("jpg", "jpeg", "png", "webp")

    private const val TMP_SUFFIX = ".azusave.tmp"

    /** 每次寫入用不同的暫存檔名，同一張照片同時有兩個寫入（連按兩次旋轉）也不會寫進同一個暫存檔互相蓋掉 */
    private val tmpCounter = java.util.concurrent.atomic.AtomicLong(System.nanoTime() and 0xffffffL)

    /** 同一個檔案的寫入一個一個來：第二次旋轉要讀到第一次轉好的結果，不能兩個同時讀舊檔、各寫各的 */
    private val locks = HashMap<String, Any>()
    private fun lockFor(path: String): Any = synchronized(locks) { locks.getOrPut(path) { Any() } }

    /**
     * 寫到一半被系統砍掉時，暫存檔會留在照片的資料夾裡（隱藏檔、媒體庫看不到，但佔空間）。
     * 寫之前在 App 自己的資料夾記一筆「暫存檔在哪」，寫完刪掉這筆；下次開 App 照紀錄清掉殘留的暫存檔。
     */
    @Volatile
    private var journalDir: File? = null

    // 記憶卡（SAF）那份紀錄放在不會被系統雲端備份帶走的地方（裡面有資料夾和檔名；還原到別台手機也不該照著動檔案）
    @Volatile
    private var safDir: File? = null

    fun init(filesDir: File, noBackupDir: File = filesDir) {
        journalDir = File(filesDir, "azu_safe_write")
        safDir = File(noBackupDir, "azu_safe_write_saf")
    }

    private fun journalFor(tmp: File): File? = journalDir?.let { File(it, Integer.toHexString(tmp.absolutePath.hashCode()) + ".txt") }

    /** 開 App 時呼叫（背景）：清掉上次寫到一半留下的暫存檔。只清超過 1 分鐘的紀錄，避免碰到正在寫的 */
    fun cleanupLeftovers() {
        val now = System.currentTimeMillis()
        journalDir?.listFiles()?.forEach { entry ->
            if (now - entry.lastModified() < 60_000L) return@forEach
            try {
                val tmp = File(entry.readText().trim())
                if (tmp.name.startsWith(".") && tmp.name.endsWith(TMP_SUFFIX)) tmp.delete()
            } catch (_: Exception) {
            }
            entry.delete()
        }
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
     * [allowCopyFallback] 改名換不上去時，可不可以改用「把暫存檔內容複製蓋過去」。複製不是一瞬間的事，
     * 中途失敗原檔會壞，所以只有「原檔已經先備份」的呼叫端才可以開；沒備份的傳 false，換不上就回傳 FAILED。
     */
    fun replace(
        target: File,
        verify: (File) -> Boolean = ::decodes,
        prepare: (File) -> Boolean = { true },
        allowCopyFallback: Boolean = true,
        write: (OutputStream) -> Boolean,
    ): Result = synchronized(lockFor(target.absolutePath)) {
        replaceLocked(target, verify, prepare, allowCopyFallback, write)
    }

    private fun replaceLocked(
        target: File,
        verify: (File) -> Boolean,
        prepare: (File) -> Boolean,
        allowCopyFallback: Boolean,
        write: (OutputStream) -> Boolean,
    ): Result {
        val dir = target.parentFile ?: return Result.NO_DIRECT_ACCESS
        // 檔名太長時暫存檔名只取前段，不然加上尾巴會超過檔名長度上限、建不出暫存檔
        val tmp = File(dir, "." + target.name.take(80) + "." + java.lang.Long.toHexString(tmpCounter.incrementAndGet()) + TMP_SUFFIX)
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
            if (tmp.renameTo(target)) return Result.OK
            // 少數系統不讓改名蓋過現有檔案：改成把暫存檔的內容複製過去（只有原檔已經備份的才走這條）
            // 複製完再檢查一次目標檔打得開（光比大小不夠）
            if (allowCopyFallback && copyInto(tmp, target) && verify(target)) {
                tmp.delete()
                return Result.OK
            }
            tmp.delete()
            return Result.FAILED
        } catch (e: Throwable) {
            tmp.delete()
            if (e is OutOfMemoryError) throw e
            return Result.FAILED
        } finally {
            if (!tmp.exists()) journal?.delete()
        }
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
        write: (OutputStream) -> Boolean,
    ): Result = synchronized(lockFor(target.absolutePath)) {
        val parentPath = target.parent ?: return Result.NO_DIRECT_ACCESS
        val docs = SafDocs.of(context, parentPath) ?: return Result.NO_DIRECT_ACCESS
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
            )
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

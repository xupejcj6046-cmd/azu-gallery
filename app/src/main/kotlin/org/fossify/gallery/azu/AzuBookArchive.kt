package org.fossify.gallery.azu

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import android.util.Log
import org.fossify.gallery.R
import me.zhanghai.android.libarchive.Archive
import me.zhanghai.android.libarchive.ArchiveEntry
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Azu 相簿：直接看漫畫壓縮檔（zip／cbz、rar／cbr、7z／cb7）。
 * 做法是把壓縮檔裡的圖片解到 App 自己的暫存區（cache/azu_books/），再用原本的看本模式打開那個資料夾，
 * 所以翻頁、捲動、長圖分段載入、記住看到哪一頁這些都跟看資料夾一樣。
 * - 原本的壓縮檔只讀不寫，不會被改到。
 * - 解出來的圖放在暫存區：同一本再打開不用重解；太久沒看或佔太多空間時自動清掉（見 [trim]），系統空間不夠時也會自己清。
 * - zip 用系統內建的讀法；rar、7z 用 libarchive（BSD 授權，經由 libarchive-android，Apache-2.0）。
 *   判斷格式看的是檔案開頭，不看副檔名：副檔名寫 .cbr 其實是 zip 的檔案很常見。
 * - 不支援：有密碼的、分卷的（part1.rar…）、PDF。
 */
object AzuBookArchive {
    val ARCHIVE_EXTENSIONS = setOf("cbz", "zip", "cbr", "rar", "cb7", "7z")
    /** 看本、漫畫壓縮檔認得的頁面格式（跟相簿本身一樣收 .jxl、.apng；點子 12/25 A3）。看本和壓縮檔共用這一份 */
    val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "heic", "heif", "jxl", "apng")
    private const val DIR = "azu_books"
    private const val DONE_MARK = ".azu_done"
    private const val MAX_PAGES = 5000
    private const val MAX_PAGE_BYTES = 300L * 1024 * 1024
    private const val KEEP_TOTAL_BYTES = 1536L * 1024 * 1024
    private const val KEEP_MS = 7L * 24 * 60 * 60 * 1000
    private const val SPARE_BYTES = 64L * 1024 * 1024
    /** 一本最多解出多少（一般漫畫遠用不到；擋住異常或惡意的壓縮檔把手機空間塞滿） */
    private const val MAX_BOOK_BYTES = 4L * 1024 * 1024 * 1024
    /** 解壓途中每寫多少就看一次剩餘空間 */
    private const val SPACE_CHECK_EVERY = 8L * 1024 * 1024

    /** 解壓超過上限（整本太大或手機空間不夠）：中止，顯示 [messageId] */
    private class OverBudget(val messageId: Int) : Exception()

    /** 整本解壓的用量：每次寫入前先記帳，超過總上限、或剩餘空間低於 [SPARE_BYTES] 就中止 */
    private class Budget(private val books: File) {
        private var total = 0L
        private var sinceCheck = 0L

        fun spend(bytes: Int) {
            total += bytes
            sinceCheck += bytes
            if (total > MAX_BOOK_BYTES) throw OverBudget(R.string.azu_book_too_big)
            if (sinceCheck >= SPACE_CHECK_EVERY) {
                sinceCheck = 0
                if (books.usableSpace < SPARE_BYTES) throw OverBudget(R.string.azu_book_no_space)
            }
        }
    }

    /** 要打開的一本：file 有值 = 可以直接讀的檔案；不然就是只能透過 uri 讀的（要先整個複製進來） */
    class Source(val file: File?, val uri: Uri?, val key: String, val title: String)

    sealed class Result {
        class Ok(val dir: File) : Result()
        class Failed(val message: String) : Result()
        object Cancelled : Result()
    }

    fun isArchive(file: File) = file.isFile && !file.name.startsWith('.') && file.extension.lowercase() in ARCHIVE_EXTENSIONS

    fun fromFile(file: File): Source {
        // 同一個檔案從不同入口進來，路徑寫法可能不一樣（/sdcard/…、/storage/emulated/0/…），統一成一種，記的頁數才對得上
        val real = try {
            file.canonicalFile
        } catch (e: Exception) {
            file
        }
        return Source(real, null, real.path, real.nameWithoutExtension.ifEmpty { real.name })
    }

    /** 別的 App（檔案管理員）或系統的選檔畫面給的網址：能對回真正的檔案路徑就直接讀，不行就之後複製進來 */
    fun fromUri(context: Context, uri: Uri): Source {
        realPath(context, uri)?.let { path ->
            val file = File(path)
            if (file.isFile && file.canRead() && file.length() > 0) return fromFile(file)
        }
        return streamSource(context, uri)
    }

    /**
     * Codex 審查 12/25 第 3 項：別的 App 給的網址只解析這一次，查上鎖和開檔用同一份 [Source]。
     * 提供者報的實際路徑只信 file:// 和系統的媒體庫、檔案、下載（見 AzuIntentGuard.trustsReportedPath），
     * 而且要在共用儲存空間裡；相簿自己的分享網址只收對得到共用儲存空間的檔。別人的提供者改成透過網址讀它自己給的內容。
     * 回傳 null：不能開（指到相簿私人資料夾、/proc 這類，或 file:// 讀不到）。
     */
    fun fromOutsideUri(context: Context, uri: Uri, ownAuthority: String): Source? {
        val own = AzuIntentGuard.ownProviderPaths(uri.authority, uri.path, ownAuthority)
        val reported = when {
            own.isNotEmpty() -> own.firstOrNull { File(it).isFile } ?: return null
            AzuIntentGuard.trustsReportedPath(uri.scheme, uri.authority) -> realPath(context, uri)
            else -> null
        }
        if (reported != null) {
            if (!AzuIntentGuard.inSharedStorage(reported)) return null
            val file = File(reported)
            if (file.isFile && file.canRead() && file.length() > 0) {
                val source = fromFile(file)
                return if (AzuIntentGuard.inSharedStorage(source.file?.path)) source else null
            }
        }
        if (uri.scheme == "file" || own.isNotEmpty()) return null
        return streamSource(context, uri)
    }

    /** 只能透過網址讀的一本（之後整個複製進來） */
    private fun streamSource(context: Context, uri: Uri): Source {
        var name = uri.lastPathSegment?.substringAfterLast('/').orEmpty()
        var size = -1L
        try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { cursor.getString(it) }?.let { name = it }
                    cursor.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 && !cursor.isNull(it) }?.let { size = cursor.getLong(it) }
                }
            }
        } catch (ignored: Exception) {
        }
        val title = name.substringBeforeLast('.', name).ifEmpty { name }
        return Source(null, uri, "uri:$name:$size", title)
    }

    private fun realPath(context: Context, uri: Uri): String? {
        try {
            if (uri.scheme == "file") return uri.path
            if (uri.scheme != "content") return null
            if (DocumentsContract.isDocumentUri(context, uri)) {
                val id = DocumentsContract.getDocumentId(uri)
                when (uri.authority) {
                    "com.android.externalstorage.documents" -> {
                        val volume = id.substringBefore(':')
                        val rest = id.substringAfter(':', "")
                        return if (volume.equals("primary", true)) {
                            "${Environment.getExternalStorageDirectory().path}/$rest"
                        } else {
                            "/storage/$volume/$rest"
                        }
                    }

                    "com.android.providers.downloads.documents" -> if (id.startsWith("raw:")) return id.removePrefix("raw:")
                }
            }
            context.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex("_data")
                    if (index >= 0 && !cursor.isNull(index)) return cursor.getString(index)
                }
            }
        } catch (ignored: Exception) {
        }
        return null
    }

    private fun booksDir(context: Context) = File(context.cacheDir, DIR)

    private fun hash(text: String): String =
        MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).take(10).joinToString("") { "%02x".format(it) }

    private fun isPageEntry(entry: ZipEntry) = !entry.isDirectory && isPageName(entry.name)

    private fun isPageName(rawName: String): Boolean {
        val name = rawName.replace('\\', '/')
        if (name.startsWith("__MACOSX/") || name.contains("/__MACOSX/")) return false
        val last = name.substringAfterLast('/')
        return !last.startsWith('.') && last.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS
    }

    /** 照資料夾一層一層比（每一層用自然排序），章節資料夾裡的頁才不會跟別章混在一起 */
    private val entryOrder = Comparator<ZipEntry> { a, b -> nameOrder.compare(a.name, b.name) }

    private val nameOrder = Comparator<String> { a, b ->
        val pa = a.replace('\\', '/').split('/')
        val pb = b.replace('\\', '/').split('/')
        for (i in 0 until minOf(pa.size, pb.size)) {
            // 一邊是檔案、一邊還有下一層：檔案（封面之類）排前面
            val aIsFile = i == pa.lastIndex
            val bIsFile = i == pb.lastIndex
            if (aIsFile != bIsFile) return@Comparator if (aIsFile) -1 else 1
            val c = NaturalOrder.compare(pa[i], pb[i])
            if (c != 0) return@Comparator c
        }
        pa.size - pb.size
    }

    private enum class Kind { ZIP, RAR, SEVEN_ZIP, PDF, UNKNOWN }

    /** 看檔案開頭幾個位元組判斷格式 */
    private fun magicKind(file: File): Kind = try {
        val head = ByteArray(8)
        val read = file.inputStream().use { it.read(head) }

        fun starts(vararg bytes: Int) = read >= bytes.size && bytes.indices.all { head[it] == bytes[it].toByte() }
        when {
            starts(0x50, 0x4B) -> Kind.ZIP
            starts('R'.code, 'a'.code, 'r'.code, '!'.code) -> Kind.RAR
            starts('7'.code, 'z'.code, 0xBC, 0xAF) -> Kind.SEVEN_ZIP
            starts('%'.code, 'P'.code, 'D'.code, 'F'.code) -> Kind.PDF
            else -> Kind.UNKNOWN
        }
    } catch (e: Exception) {
        Kind.UNKNOWN
    }

    /** 壓縮檔裡的檔名：照 UTF-8 讀，不是 UTF-8 的（舊版 Windows 壓的中文、日文檔名）改用不會失敗的讀法。檔名只拿來排順序 */
    private fun entryName(bytes: ByteArray?): String {
        if (bytes == null) return ""
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            String(bytes, Charsets.ISO_8859_1)
        }
    }

    private class PasswordException : Exception()

    /**
     * rar／7z：用 libarchive 從頭讀到尾（這兩種格式常常是「固實壓縮」，跳著讀很慢），
     * 圖片先照讀到的順序存成暫時的名字，全部讀完再照檔名排好、改成 00001、00002…
     */
    private fun extractWithLibarchive(
        context: Context,
        file: File,
        work: File,
        books: File,
        isCancelled: () -> Boolean,
        onProgress: (Int, Int) -> Unit,
    ): Result {
        val found = ArrayList<Pair<String, File>>()
        val budget = Budget(books)
        val archive = Archive.readNew()
        try {
            // 檔名一律轉成 UTF-8。不設的話 7z（檔名用 UTF-16 存）一遇到中文檔名就整個打不開
            Archive.setCharset(archive, "UTF-8".toByteArray())
            Archive.readSupportFilterAll(archive)
            Archive.readSupportFormatRar(archive)
            Archive.readSupportFormatRar5(archive)
            Archive.readSupportFormat7zip(archive)
            Archive.readOpenFileName(archive, file.path.toByteArray(), 64 * 1024)
            val buffer = ByteBuffer.allocateDirect(128 * 1024)
            while (found.size < MAX_PAGES) {
                if (isCancelled()) return Result.Cancelled
                val entry = Archive.readNextHeader(archive)
                if (entry == 0L) break
                if (ArchiveEntry.filetype(entry) != ArchiveEntry.AE_IFREG) continue
                val name = ArchiveEntry.pathnameUtf8(entry) ?: entryName(ArchiveEntry.pathname(entry))
                if (!isPageName(name)) continue
                if (ArchiveEntry.isEncrypted(entry)) throw PasswordException()
                if (ArchiveEntry.sizeIsSet(entry) && ArchiveEntry.size(entry) > MAX_PAGE_BYTES) continue
                if (books.usableSpace < SPARE_BYTES) return Result.Failed(context.getString(R.string.azu_book_no_space))

                val extension = name.substringAfterLast('.', "").lowercase()
                val out = File(work, "t%05d.%s".format(found.size + 1, extension))
                var written = 0L
                FileOutputStream(out).channel.use { channel ->
                    while (true) {
                        buffer.clear()
                        Archive.readData(archive, buffer)
                        val n = buffer.position()
                        if (n == 0) break
                        written += n
                        if (written > MAX_PAGE_BYTES) break
                        budget.spend(n)
                        buffer.flip()
                        while (buffer.hasRemaining()) channel.write(buffer)
                    }
                }
                if (written > MAX_PAGE_BYTES || written == 0L) {
                    out.delete()
                    continue
                }
                found.add(name to out)
                onProgress(found.size, 0)
            }
        } finally {
            try {
                Archive.free(archive)
            } catch (ignored: Exception) {
            }
        }
        if (found.isEmpty()) return Result.Failed(context.getString(R.string.azu_book_no_images))
        found.sortWith { a, b -> nameOrder.compare(a.first, b.first) }
        found.forEachIndexed { index, (_, temp) ->
            val target = File(work, "%05d.%s".format(index + 1, temp.extension))
            if (!temp.renameTo(target)) return Result.Failed(context.getString(R.string.azu_book_open_failed))
        }
        return Result.Ok(work)
    }

    /** 檔名不是 UTF-8 的壓縮檔（舊版 Windows 壓的中文、日文檔名）用預設方式會打不開，改用不會失敗的編碼再試。檔名只拿來排順序 */
    private fun <T> withZip(file: File, block: (ZipFile) -> T): T {
        // 新版系統在打開的時候就會檢查檔名（丟 ZipException），舊版是讀到那個檔名才出錯（丟 IllegalArgumentException），兩種都要接
        val lenient = Charset.forName("ISO-8859-1")
        val zip = try {
            ZipFile(file)
        } catch (e: ZipException) {
            ZipFile(file, lenient)
        }
        return try {
            zip.use(block)
        } catch (e: IllegalArgumentException) {
            ZipFile(file, lenient).use(block)
        }
    }

    /**
     * 把一本解到暫存區（已經解過就直接用）。要在背景執行緒呼叫。
     * @param onProgress 已經解好幾頁／總共幾頁
     */
    fun prepare(context: Context, source: Source, isCancelled: () -> Boolean, onProgress: (Int, Int) -> Unit): Result {
        val books = booksDir(context)
        var incoming: File? = null
        var temp: File? = null
        try {
            books.mkdirs()
            val stamp = source.file?.let { "${it.length()}:${it.lastModified()}" }.orEmpty()
            val target = File(books, hash("${source.key}|$stamp"))
            if (File(target, DONE_MARK).exists()) {
                target.setLastModified(System.currentTimeMillis())
                return Result.Ok(target)
            }
            target.deleteRecursively()
            trim(context, keep = null)

            var archive = source.file
            if (archive == null) {
                // 只能透過網址讀的：先整個複製進來（zip 要能跳著讀）
                val uri = source.uri ?: return Result.Failed(context.getString(R.string.azu_book_open_failed))
                val copy = File(books, "incoming_${System.nanoTime()}.bin")
                incoming = copy
                val input = context.contentResolver.openInputStream(uri) ?: return Result.Failed(context.getString(R.string.azu_book_open_failed))
                input.use { stream ->
                    copy.outputStream().use { out ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            if (isCancelled()) return Result.Cancelled
                            val n = stream.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            if (books.usableSpace < SPARE_BYTES) return Result.Failed(context.getString(R.string.azu_book_no_space))
                        }
                    }
                }
                archive = copy
            }

            val kind = magicKind(archive)
            if (kind == Kind.PDF) return Result.Failed(context.getString(R.string.azu_book_unsupported, "PDF"))

            val work = File(books, "${target.name}.tmp${System.nanoTime()}")
            temp = work
            work.mkdirs()
            val result: Result = if (kind == Kind.RAR || kind == Kind.SEVEN_ZIP) {
                try {
                    extractWithLibarchive(context, archive, work, books, isCancelled, onProgress)
                } catch (e: PasswordException) {
                    Result.Failed(context.getString(R.string.azu_book_password))
                } catch (e: OverBudget) {
                    throw e
                } catch (e: Throwable) {
                    // 讀檔出錯，或這支手機載入不了 libarchive（例如 Intel 處理器的裝置）
                    Log.w("AzuBook", "libarchive failed", e)
                    // 加密的檔：libarchive 只丟一般的錯誤，要看訊息（「Encryption is not supported」
                    // 「The archive header is encrypted」「Passphrase required」「Incorrect passphrase」…）
                    val message = e.message.orEmpty()
                    if (message.contains("encrypt", ignoreCase = true) || message.contains("passphrase", ignoreCase = true)) {
                        Result.Failed(context.getString(R.string.azu_book_password))
                    } else {
                        Result.Failed(context.getString(R.string.azu_book_open_failed))
                    }
                }
            } else withZip(archive) { zipFile ->
                val entries = zipFile.entries().asSequence().filter { isPageEntry(it) }.take(MAX_PAGES).toList().sortedWith(entryOrder)
                if (entries.isEmpty()) return@withZip Result.Failed(context.getString(R.string.azu_book_no_images))
                val declared = entries.sumOf { it.size.coerceAtLeast(0) }
                if (declared > MAX_BOOK_BYTES) return@withZip Result.Failed(context.getString(R.string.azu_book_too_big))
                if (books.usableSpace < declared + SPARE_BYTES) return@withZip Result.Failed(context.getString(R.string.azu_book_no_space))
                // 寫的時候照實際寫出的量再算一次（壓縮檔裡寫的大小可能不準）
                val budget = Budget(books)
                val buffer = ByteArray(128 * 1024)
                entries.forEachIndexed { index, entry ->
                    if (isCancelled()) return@withZip Result.Cancelled
                    val extension = entry.name.substringAfterLast('.', "").lowercase()
                    val out = File(work, "%05d.%s".format(index + 1, extension))
                    var written = 0L
                    zipFile.getInputStream(entry).use { stream ->
                        out.outputStream().use { output ->
                            while (true) {
                                val n = stream.read(buffer)
                                if (n < 0) break
                                written += n
                                if (written > MAX_PAGE_BYTES) break
                                budget.spend(n)
                                output.write(buffer, 0, n)
                            }
                        }
                    }
                    if (written > MAX_PAGE_BYTES) out.delete()
                    if (index % 8 == 7 && books.usableSpace < SPARE_BYTES) return@withZip Result.Failed(context.getString(R.string.azu_book_no_space))
                    onProgress(index + 1, entries.size)
                }
                Result.Ok(work)
            }
            if (result !is Result.Ok) return result
            if (work.listFiles().isNullOrEmpty()) return Result.Failed(context.getString(R.string.azu_book_no_images))
            File(work, DONE_MARK).writeText(source.title)
            if (!work.renameTo(target)) {
                // 同一本剛好被另一個畫面先解好了
                if (!File(target, DONE_MARK).exists()) return Result.Failed(context.getString(R.string.azu_book_open_failed))
            } else {
                temp = null
            }
            return Result.Ok(target)
        } catch (e: OverBudget) {
            return Result.Failed(context.getString(e.messageId))
        } catch (e: Exception) {
            return Result.Failed(context.getString(R.string.azu_book_open_failed))
        } finally {
            incoming?.delete()
            temp?.deleteRecursively()
        }
    }

    // ---- azu23：封面只讀第一頁（不整本解開） ----

    sealed class FirstPage {
        class Found(val name: String, val bytes: ByteArray) : FirstPage()

        /** 打得開，但裡面沒有圖片（例如備份檔、程式的 zip）：不是漫畫，不列出來 */
        object NoImages : FirstPage()

        /** 打不開、有密碼、第一頁太大：列出來但用書本圖示 */
        object Failed : FirstPage()

        /** 超過時間或掃描量上限（手機剛好很忙也會）：先用書本圖示，隔一天再試 */
        object TooSlow : FirstPage()
    }

    /** 這些名字裡，照看本的順序排第一的那頁（不是圖片的、__MACOSX、點開頭的都跳過） */
    fun firstPageName(names: Iterable<String>): String? = names.filter { isPageName(it) }.minWithOrNull(nameOrder)

    private const val COVER_SCAN_BYTES = 200L * 1024 * 1024
    private const val COVER_PAGE_BYTES = 30L * 1024 * 1024

    private class TooSlow : Exception()

    /**
     * 讀出第一頁的內容（做封面用）。要在背景執行緒呼叫，原檔只讀不寫。
     * - zip：讀目錄就知道有哪些檔，只解那一頁。
     * - rar／7z：先把檔名掃一遍（固實壓縮的 7z 這一步要邊解邊跳），再從頭讀到那一頁；
     *   超過 [deadlineNanos]（System.nanoTime）或掃過超過 [maxScanBytes] 就放棄。
     */
    fun firstPage(
        file: File,
        deadlineNanos: Long,
        maxScanBytes: Long = COVER_SCAN_BYTES,
        maxPageBytes: Long = COVER_PAGE_BYTES,
    ): FirstPage = try {
        when (magicKind(file)) {
            Kind.ZIP -> firstPageFromZip(file, maxPageBytes)
            Kind.RAR, Kind.SEVEN_ZIP -> firstPageWithLibarchive(file, deadlineNanos, maxScanBytes, maxPageBytes)
            else -> FirstPage.Failed
        }
    } catch (e: TooSlow) {
        FirstPage.TooSlow
    } catch (e: Throwable) {
        // 壞檔、有密碼，或這支手機載入不了 libarchive
        FirstPage.Failed
    }

    private fun firstPageFromZip(file: File, maxPageBytes: Long): FirstPage = withZip(file) { zip ->
        val entry = zip.entries().asSequence().filter { isPageEntry(it) }.minWithOrNull(entryOrder) ?: return@withZip FirstPage.NoImages
        if (entry.size > maxPageBytes) return@withZip FirstPage.Failed
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        zip.getInputStream(entry).use { stream ->
            while (true) {
                val n = stream.read(buffer)
                if (n < 0) break
                if (out.size() + n > maxPageBytes) return@withZip FirstPage.Failed
                out.write(buffer, 0, n)
            }
        }
        if (out.size() == 0) FirstPage.Failed else FirstPage.Found(entry.name, out.toByteArray())
    }

    private fun <T> withLibarchive(file: File, block: (Long) -> T): T {
        val archive = Archive.readNew()
        try {
            Archive.setCharset(archive, "UTF-8".toByteArray())
            Archive.readSupportFilterAll(archive)
            Archive.readSupportFormatRar(archive)
            Archive.readSupportFormatRar5(archive)
            Archive.readSupportFormat7zip(archive)
            Archive.readOpenFileName(archive, file.path.toByteArray(), 64 * 1024)
            return block(archive)
        } finally {
            try {
                Archive.free(archive)
            } catch (ignored: Exception) {
            }
        }
    }

    private fun firstPageWithLibarchive(file: File, deadlineNanos: Long, maxScanBytes: Long, maxPageBytes: Long): FirstPage {
        // 第一遍：只看檔名（跳過內容）
        val names = ArrayList<String>()
        var scanned = 0L
        withLibarchive(file) { archive ->
            while (names.size < MAX_PAGES) {
                if (System.nanoTime() > deadlineNanos || scanned > maxScanBytes) throw TooSlow()
                val entry = Archive.readNextHeader(archive)
                if (entry == 0L) break
                if (ArchiveEntry.filetype(entry) != ArchiveEntry.AE_IFREG) continue
                val name = ArchiveEntry.pathnameUtf8(entry) ?: entryName(ArchiveEntry.pathname(entry))
                if (!isPageName(name)) continue
                if (ArchiveEntry.isEncrypted(entry)) throw PasswordException()
                if (ArchiveEntry.sizeIsSet(entry)) scanned += ArchiveEntry.size(entry)
                names.add(name)
            }
        }
        val wanted = firstPageName(names) ?: return FirstPage.NoImages
        // 第二遍：讀到那一頁為止
        return withLibarchive(file) { archive ->
            val buffer = ByteBuffer.allocateDirect(64 * 1024)
            while (true) {
                if (System.nanoTime() > deadlineNanos) throw TooSlow()
                val entry = Archive.readNextHeader(archive)
                if (entry == 0L) return@withLibarchive FirstPage.Failed
                if (ArchiveEntry.filetype(entry) != ArchiveEntry.AE_IFREG) continue
                val name = ArchiveEntry.pathnameUtf8(entry) ?: entryName(ArchiveEntry.pathname(entry))
                if (name != wanted) continue
                if (ArchiveEntry.sizeIsSet(entry) && ArchiveEntry.size(entry) > maxPageBytes) return@withLibarchive FirstPage.Failed
                val out = java.io.ByteArrayOutputStream()
                val bytes = ByteArray(64 * 1024)
                while (true) {
                    buffer.clear()
                    Archive.readData(archive, buffer)
                    val n = buffer.position()
                    if (n == 0) break
                    if (out.size() + n > maxPageBytes) return@withLibarchive FirstPage.Failed
                    buffer.flip()
                    buffer.get(bytes, 0, n)
                    out.write(bytes, 0, n)
                }
                return@withLibarchive if (out.size() == 0) FirstPage.Failed else FirstPage.Found(name, out.toByteArray())
            }
            @Suppress("UNREACHABLE_CODE")
            FirstPage.Failed
        }
    }

    private fun sizeOf(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    /**
     * 清暫存區：沒解完的殘留、超過 7 天沒打開的書；總量超過約 1.5 GB 時從最久沒看的開始清。
     * @param startup true = App 剛啟動（這時不會有正在解的書，沒解完的殘留可以全部清掉）
     */
    fun trim(context: Context, keep: File?, startup: Boolean = false) {
        try {
            val now = System.currentTimeMillis()
            val all = booksDir(context).listFiles() ?: return
            val books = ArrayList<File>()
            for (entry in all) {
                val unfinished = entry.isFile || !File(entry, DONE_MARK).exists()
                when {
                    entry == keep -> books.add(entry)
                    // 沒解完的：啟動時全清；平常只清放了一小時以上的（免得清到另一個畫面正在解的）
                    unfinished -> if (startup || now - entry.lastModified() > 60 * 60 * 1000) entry.deleteRecursively()
                    now - entry.lastModified() > KEEP_MS -> entry.deleteRecursively()
                    else -> books.add(entry)
                }
            }
            var total = 0L
            val sizes = books.associateWith { sizeOf(it).also { size -> total += size } }
            for (book in books.sortedBy { it.lastModified() }) {
                if (total <= KEEP_TOTAL_BYTES) break
                if (book == keep) continue
                book.deleteRecursively()
                total -= sizes[book] ?: 0
            }
        } catch (ignored: Exception) {
        }
    }
}

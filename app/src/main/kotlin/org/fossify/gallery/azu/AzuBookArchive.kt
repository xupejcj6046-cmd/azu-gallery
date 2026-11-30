package org.fossify.gallery.azu

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import org.fossify.gallery.R
import java.io.File
import java.nio.charset.Charset
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Azu 相簿：直接看 zip／cbz 漫畫檔。
 * 做法是把壓縮檔裡的圖片解到 App 自己的暫存區（cache/azu_books/），再用原本的看本模式打開那個資料夾，
 * 所以翻頁、捲動、長圖分段載入、記住看到哪一頁這些都跟看資料夾一樣。
 * - 原本的壓縮檔只讀不寫，不會被改到。
 * - 解出來的圖放在暫存區：同一本再打開不用重解；太久沒看或佔太多空間時自動清掉（見 [trim]），系統空間不夠時也會自己清。
 * - 只支援 zip 格式（.zip、.cbz）。rar／7z（.cbr、.cb7）要另外的程式庫，沒有做。
 */
object AzuBookArchive {
    val ARCHIVE_EXTENSIONS = setOf("cbz", "zip")
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "avif", "heic", "heif")
    private const val DIR = "azu_books"
    private const val DONE_MARK = ".azu_done"
    private const val MAX_PAGES = 5000
    private const val MAX_PAGE_BYTES = 300L * 1024 * 1024
    private const val KEEP_TOTAL_BYTES = 1536L * 1024 * 1024
    private const val KEEP_MS = 7L * 24 * 60 * 60 * 1000
    private const val SPARE_BYTES = 64L * 1024 * 1024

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

    private fun isPageEntry(entry: ZipEntry): Boolean {
        if (entry.isDirectory) return false
        val name = entry.name.replace('\\', '/')
        if (name.startsWith("__MACOSX/") || name.contains("/__MACOSX/")) return false
        val last = name.substringAfterLast('/')
        return !last.startsWith('.') && last.substringAfterLast('.', "").lowercase() in IMAGE_EXTENSIONS
    }

    /** 照資料夾一層一層比（每一層用自然排序），章節資料夾裡的頁才不會跟別章混在一起 */
    private val entryOrder = Comparator<ZipEntry> { a, b ->
        val pa = a.name.replace('\\', '/').split('/')
        val pb = b.name.replace('\\', '/').split('/')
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

    private fun magicKind(file: File): String? = try {
        val head = ByteArray(8)
        val read = file.inputStream().use { it.read(head) }
        when {
            read >= 4 && head[0] == 'R'.code.toByte() && head[1] == 'a'.code.toByte() && head[2] == 'r'.code.toByte() && head[3] == '!'.code.toByte() -> "RAR"
            read >= 4 && head[0] == '7'.code.toByte() && head[1] == 'z'.code.toByte() && head[2] == 0xBC.toByte() && head[3] == 0xAF.toByte() -> "7z"
            read >= 4 && head[0] == '%'.code.toByte() && head[1] == 'P'.code.toByte() && head[2] == 'D'.code.toByte() && head[3] == 'F'.code.toByte() -> "PDF"
            else -> null
        }
    } catch (e: Exception) {
        null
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

            var zip = source.file
            if (zip == null) {
                // 只能透過網址讀的：先整個複製進來（zip 要能跳著讀）
                val uri = source.uri ?: return Result.Failed(context.getString(R.string.azu_book_open_failed))
                val copy = File(books, "incoming_${System.nanoTime()}.zip")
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
                zip = copy
            }

            magicKind(zip)?.let { return Result.Failed(context.getString(R.string.azu_book_unsupported, it)) }

            val work = File(books, "${target.name}.tmp${System.nanoTime()}")
            temp = work
            work.mkdirs()
            val result: Result = withZip(zip) { zipFile ->
                val entries = zipFile.entries().asSequence().filter { isPageEntry(it) }.take(MAX_PAGES).toList().sortedWith(entryOrder)
                if (entries.isEmpty()) return@withZip Result.Failed(context.getString(R.string.azu_book_no_images))
                val declared = entries.sumOf { it.size.coerceAtLeast(0) }
                if (books.usableSpace < declared + SPARE_BYTES) return@withZip Result.Failed(context.getString(R.string.azu_book_no_space))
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
        } catch (e: Exception) {
            return Result.Failed(context.getString(R.string.azu_book_open_failed))
        } finally {
            incoming?.delete()
            temp?.deleteRecursively()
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

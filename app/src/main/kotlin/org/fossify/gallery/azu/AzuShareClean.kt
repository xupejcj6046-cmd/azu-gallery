package org.fossify.gallery.azu

import android.app.Activity
import android.widget.Toast
import androidx.exifinterface.media.ExifInterface
import org.fossify.commons.extensions.getAlertDialogBuilder
import org.fossify.commons.extensions.toast
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.R
import java.io.File

/**
 * Azu 相簿：分享照片和影片時去掉位置資訊（拍攝地點的經緯度）。
 * - 不動原本的檔案：有位置資訊的先複製一份到 App 的暫存區，把位置拿掉，分享那一份。
 * - 只拿掉位置（GPS 開頭的欄位），拍攝時間、相機型號、轉向都留著，畫質不變。
 * - JPG、PNG、WebP 用系統內建的 ExifInterface；HEIC、AVIF、DNG 和 MP4、MOV 影片用 AzuLocationStrip 自己抹。
 * - 其他格式（其他 RAW 檔…）裡有位置的話去不掉，會先跳出來問「仍然分享」還是「取消」。
 */
object AzuShareClean {
    private const val DIR = "azu_share"
    private const val KEEP_MS = 24L * 60 * 60 * 1000
    private const val MAX_CACHE_BYTES = 300L * 1024 * 1024
    private const val NOTICE_FROM = 8
    private val WRITABLE = setOf("jpg", "jpeg", "png", "webp")
    private val READABLE = WRITABLE + setOf("cr2", "nef", "arw", "orf", "rw2", "raf", "tif", "tiff")
    /** 相簿認得、照原本做法不處理位置的格式（看檔頭也不是 JPG／PNG／WebP 時才照副檔名放行） */
    private val PASS_THROUGH = setOf(
        "gif", "bmp", "svg", "svgz", "ico", "jxl", "apng",
        "webm", "mkv", "avi", "flv", "wmv", "ts", "mts", "m2ts", "mpg", "mpeg", "ogv",
    )
    private const val SPARE_BYTES = 64L * 1024 * 1024
    private const val BIG_FILE = 50L * 1024 * 1024

    private val GPS_TAGS = listOf(
        ExifInterface.TAG_GPS_VERSION_ID,
        ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LATITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_ALTITUDE_REF,
        ExifInterface.TAG_GPS_ALTITUDE,
        ExifInterface.TAG_GPS_TIMESTAMP,
        ExifInterface.TAG_GPS_SATELLITES,
        ExifInterface.TAG_GPS_STATUS,
        ExifInterface.TAG_GPS_MEASURE_MODE,
        ExifInterface.TAG_GPS_DOP,
        ExifInterface.TAG_GPS_SPEED_REF,
        ExifInterface.TAG_GPS_SPEED,
        ExifInterface.TAG_GPS_TRACK_REF,
        ExifInterface.TAG_GPS_TRACK,
        ExifInterface.TAG_GPS_IMG_DIRECTION_REF,
        ExifInterface.TAG_GPS_IMG_DIRECTION,
        ExifInterface.TAG_GPS_MAP_DATUM,
        ExifInterface.TAG_GPS_DEST_LATITUDE_REF,
        ExifInterface.TAG_GPS_DEST_LATITUDE,
        ExifInterface.TAG_GPS_DEST_LONGITUDE_REF,
        ExifInterface.TAG_GPS_DEST_LONGITUDE,
        ExifInterface.TAG_GPS_DEST_BEARING_REF,
        ExifInterface.TAG_GPS_DEST_BEARING,
        ExifInterface.TAG_GPS_DEST_DISTANCE_REF,
        ExifInterface.TAG_GPS_DEST_DISTANCE,
        ExifInterface.TAG_GPS_PROCESSING_METHOD,
        ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_DATESTAMP,
        ExifInterface.TAG_GPS_DIFFERENTIAL,
        ExifInterface.TAG_GPS_H_POSITIONING_ERROR,
    )

    fun hasLocation(exif: ExifInterface) = GPS_TAGS.any { exif.hasAttribute(it) } || xmpHasLocation(exif)

    /** 有些修圖軟體會把位置另外寫一份在 XMP 裡 */
    private fun xmpHasLocation(exif: ExifInterface): Boolean {
        val xmp = exif.getAttributeBytes(ExifInterface.TAG_XMP) ?: return false
        val text = String(xmp, Charsets.ISO_8859_1)
        return text.contains("GPSLatitude") || text.contains("GPSLongitude")
    }

    /**
     * 準備要分享的檔案：設定有開的話，把有位置資訊的照片換成去掉位置的複本。
     * callback 在畫面執行緒呼叫，拿到的清單順序、數量跟 paths 一樣。
     */
    fun prepare(activity: Activity, paths: ArrayList<String>, onCancel: () -> Unit = {}, callback: (ArrayList<String>) -> Unit) {
        if (!AzuPrefs.stripLocationOnShare(activity)) {
            callback(paths)
            return
        }
        // 一次分享很多張時要花一點時間（每張有位置的都要複製一份），先說一聲，不然看起來像沒反應
        // 「準備中」的提示要記住，結果出來時先收掉：不然結果的提示會排在它後面，等輪到時分享畫面已經蓋上來、
        // App 算是在背景，有些手機（例如 realme）就不顯示了，使用者看不到「有幾個去不掉」
        var preparing: Toast? = null
        fun showPreparing() {
            preparing = Toast.makeText(activity, R.string.azu_share_preparing, Toast.LENGTH_SHORT).also { it.show() }
        }
        if (paths.size >= NOTICE_FROM) activity.runOnUiThread { showPreparing() }
        var noticeShown = paths.size >= NOTICE_FROM
        ensureBackgroundThread {
            val dir = File(activity.cacheDir, DIR)
            cleanOld(dir)
            var cleaned = 0
            var failed = 0
            val batch = File(dir, System.currentTimeMillis().toString())
            val result = ArrayList<String>(paths.size)
            val stripPrivate = AzuPrefs.stripPrivateOnShare(activity)
            paths.forEachIndexed { index, path ->
                val copy = try {
                    strip(path, File(batch, index.toString()), stripPrivate) {
                        // 大的影片要複製一陣子，先說一聲
                        if (!noticeShown) {
                            noticeShown = true
                            activity.runOnUiThread { if (!activity.isDestroyed) showPreparing() }
                        }
                    }
                } catch (e: Throwable) {
                    // 包括記憶體不夠：這一個算去不掉（之後會先問），不要讓整個 App 閃退
                    StripResult.Failed
                }
                when (copy) {
                    is StripResult.Clean -> {
                        cleaned++
                        result.add(copy.path)
                    }

                    StripResult.Failed -> {
                        failed++
                        result.add(path)
                    }

                    is StripResult.Checked -> result.add(copy.path)
                    StripResult.Nothing -> result.add(path)
                }
            }
            activity.runOnUiThread {
                preparing?.cancel()
                if (activity.isDestroyed) return@runOnUiThread
                if (failed > 0) {
                    // 使用者決定（12/05）：位置去不掉就擋下來問，選「仍然分享」才照原樣分享
                    askShareWithLocation(activity, failed, single = paths.size == 1, onShare = { callback(result) }, onCancel = onCancel)
                } else {
                    if (cleaned > 0) activity.toast(R.string.azu_share_location_removed)
                    callback(result)
                }
            }
        }
    }

    /**
     * 點子 12/25 A2：別的 App 交給相簿打開的照片（content:// 網址）分享時也要去掉位置。
     * file:// 網址照 [prepare]；content:// 網址先在暫存區抄一份（檔名跟對方給的一樣），在那份上去位置。
     * callback 拿到的是要分享的路徑或網址字串：沒有位置就是原本的網址；去掉了是暫存區的複本路徑。
     */
    fun prepareUri(activity: Activity, uri: android.net.Uri, onCancel: () -> Unit = {}, callback: (String) -> Unit) {
        if (!AzuPrefs.stripLocationOnShare(activity) || (uri.scheme != "content" && uri.scheme != "file")) {
            callback(uri.toString())
            return
        }
        if (uri.scheme == "file") {
            val path = uri.path
            if (path == null) callback(uri.toString()) else prepare(activity, arrayListOf(path), onCancel) { callback(it.first()) }
            return
        }
        ensureBackgroundThread {
            val dir = File(activity.cacheDir, DIR)
            cleanOld(dir)
            val batch = File(dir, System.currentTimeMillis().toString())
            val result: StripResult = try {
                val name = AzuShareNames.safeName(displayName(activity, uri), activity.contentResolver.getType(uri))
                val incoming = File(File(batch, "in"), name)
                incoming.parentFile?.mkdirs()
                val size = sizeOf(activity, uri)
                if (size > 0 && incoming.parentFile!!.usableSpace < size * 2 + SPARE_BYTES) {
                    StripResult.Failed
                } else {
                    val input = activity.contentResolver.openInputStream(uri)
                    if (input == null) {
                        StripResult.Failed
                    } else {
                        input.use { stream -> incoming.outputStream().use { stream.copyTo(it) } }
                        val stripped = strip(incoming.path, File(batch, "0"), AzuPrefs.stripPrivateOnShare(activity)) {
                            activity.runOnUiThread { if (!activity.isDestroyed) activity.toast(R.string.azu_share_preparing) }
                        }
                        // Codex 審查 12/25 第 7 項：檢查過沒有位置的，分享的就是檢查過的這份複本，不再回頭分享對方的網址
                        // （對方的內容可能在檢查之後換掉）
                        if (stripped == StripResult.Nothing) {
                            StripResult.Checked(incoming.path)
                        } else {
                            incoming.delete()
                            stripped
                        }
                    }
                }
            } catch (e: Throwable) {
                StripResult.Failed
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                when (result) {
                    is StripResult.Clean -> {
                        activity.toast(R.string.azu_share_location_removed)
                        callback(result.path)
                    }

                    is StripResult.Checked -> callback(result.path)
                    StripResult.Nothing -> callback(uri.toString())
                    StripResult.Failed -> askShareWithLocation(activity, 1, single = true, onShare = { callback(uri.toString()) }, onCancel = onCancel)
                }
            }
        }
    }

    /**
     * 審查 12/25 G4：相簿自己的分享網址（手勢播放器拿到的就是這種）先對回真正的檔案路徑，照 [prepare] 處理（有位置才複製）；
     * 對不回來就照 [prepareUri] 先抄一份再檢查。callback 拿到要分享的路徑或網址字串。
     */
    fun prepareOwnUri(activity: Activity, uri: android.net.Uri, ownAuthority: String, onCancel: () -> Unit = {}, callback: (String) -> Unit) {
        val local = AzuIntentGuard.ownProviderPaths(uri.authority, uri.path, ownAuthority).firstOrNull { File(it).isFile }
        if (local != null) {
            prepare(activity, arrayListOf(local), onCancel) { callback(it.first()) }
        } else {
            prepareUri(activity, uri, onCancel, callback)
        }
    }

    private fun displayName(activity: Activity, uri: android.net.Uri): String? = try {
        activity.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    } catch (e: Exception) {
        null
    } ?: uri.lastPathSegment

    private fun sizeOf(activity: Activity, uri: android.net.Uri): Long = try {
        activity.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
    } catch (e: Exception) {
        -1L
    }

    /**
     * 有位置資訊去不掉時先停下來問：按「仍然分享」才呼叫 onShare；按「取消」、返回鍵、點外面都算取消，不分享。
     * 只有「分享時去掉位置」開著才會走到這裡（關著的話 prepare 直接分享、不問）。
     */
    fun askShareWithLocation(activity: Activity, count: Int, single: Boolean = count == 1, onShare: () -> Unit, onCancel: () -> Unit = {}) {
        if (activity.isFinishing || activity.isDestroyed) {
            onCancel()
            return
        }
        var share = false
        // 只分享一張才說「這張」；選了好幾張、其中一張去不掉，要說「有 1 個檔案」才知道不是全部
        val message = if (single) {
            activity.getString(R.string.azu_share_location_ask_one)
        } else {
            activity.getString(R.string.azu_share_location_ask_many, count)
        }
        activity.getAlertDialogBuilder()
            .setTitle(R.string.azu_share_location_ask_title)
            .setMessage(message)
            .setPositiveButton(R.string.azu_share_anyway) { _, _ -> share = true }
            .setNegativeButton(org.fossify.commons.R.string.cancel, null)
            // 關掉之後才決定：按鈕、返回鍵、點外面都只會走這一個地方，不會分享兩次也不會漏掉取消
            .setOnDismissListener { if (share) onShare() else onCancel() }
            .show()
    }

    private sealed class StripResult {
        /** 沒有位置資訊，或不是照片：照原樣分享 */
        object Nothing : StripResult()

        /** 有位置資訊但拿不掉 */
        object Failed : StripResult()

        /** 已經做好去掉位置的複本 */
        class Clean(val path: String) : StripResult()

        /** 檢查過沒有位置的複本（別的 App 給的網址先抄進來的那份），直接分享這份 */
        class Checked(val path: String) : StripResult()
    }

    private fun strip(path: String, folder: File, stripPrivate: Boolean, onBigCopy: () -> Unit): StripResult {
        val source = File(path)
        // 審查 12/25 G4：收到的不是檔案（例如 content:// 網址字串）就不知道裡面有沒有位置，當成去不掉、先問
        if (!source.isFile) return StripResult.Failed
        val extension = source.extension.lowercase()
        if (extension in AzuLocationStrip.EXTENSIONS) return stripOwn(source, folder, onBigCopy)
        // Codex 審查 12/25 第 6 項：照檔頭判斷格式（photo.jfif、photo.bin 其實是 JPG 的也要去位置）；
        // 看不出格式、副檔名也不認得的，不知道有沒有位置，當成去不掉、先問
        val effective = when (AzuShareFormat.sniff(source)) {
            AzuShareFormat.Kind.JPG -> "jpg"
            AzuShareFormat.Kind.PNG -> "png"
            AzuShareFormat.Kind.WEBP -> "webp"
            AzuShareFormat.Kind.NO_LOCATION -> return StripResult.Nothing
            AzuShareFormat.Kind.UNSUPPORTED_WITH_LOCATION -> return StripResult.Failed
            AzuShareFormat.Kind.UNKNOWN -> when (AzuShareFormat.byExtension(extension, READABLE, PASS_THROUGH)) {
                AzuShareFormat.ExtensionVerdict.READ -> extension
                AzuShareFormat.ExtensionVerdict.PASS -> return StripResult.Nothing
                AzuShareFormat.ExtensionVerdict.UNKNOWN -> return StripResult.Failed
            }
        }
        if (stripPrivate && effective in WRITABLE) stripPrivate(source, folder)?.let { return it }
        if (!hasLocation(ExifInterface(path))) return StripResult.Nothing
        if (effective !in WRITABLE) return StripResult.Failed

        // 每個檔案放在自己的資料夾裡，檔名才能跟原本一樣（收到的人看到的是原檔名）
        folder.mkdirs()
        val copy = File(folder, source.name)
        source.copyTo(copy, overwrite = true)
        val exif = ExifInterface(copy.path)
        GPS_TAGS.forEach { exif.setAttribute(it, null) }
        // XMP 裡也有位置的話，整段 XMP 拿掉（只影響分享出去的這份複本）
        if (xmpHasLocation(exif)) exif.setAttribute(ExifInterface.TAG_XMP, null)
        exif.saveAttributes()

        // 存完再讀一次確認真的沒有了；還在的話這份不能用
        if (hasLocation(ExifInterface(copy.path))) {
            copy.delete()
            return StripResult.Failed
        }
        copy.setLastModified(source.lastModified()) // 分享出去的複本也保留原檔日期
        return StripResult.Clean(copy.path)
    }

    /**
     * 點子 12/25 B1：設定「也去掉相機序號、擁有者名字」開著時，JPG、PNG、WebP 用上傳圖床的清法（[AzuImgbedClean]，只抄白名單）
     * 做一份複本：拿掉位置、相機和鏡頭序號、擁有者、作者、廠商自訂資料、EXIF 小縮圖；拍攝時間、相機型號、轉向照留。
     * 清法看不懂這個檔（壞檔、副檔名跟內容不合）就回傳 null，照原本「只去位置」的做法。原檔只讀。
     */
    private fun stripPrivate(source: File, folder: File): StripResult? {
        val format = try {
            AzuImgbedPrepare.sniff(AzuImgbedPrepare.readHead(source))
        } catch (e: Exception) {
            null
        } ?: return null
        folder.mkdirs()
        if (folder.usableSpace < source.length() + SPARE_BYTES) return null
        val copy = File(folder, source.name)
        try {
            val clean = when (format) {
                AzuImgbedPrepare.Format.JPG -> AzuImgbedClean.jpeg(source, copy).let { AzuImgbedClean.jpegIsClean(copy) }
                AzuImgbedPrepare.Format.PNG -> AzuImgbedClean.png(source, copy).let { AzuImgbedClean.pngIsClean(copy) }
                AzuImgbedPrepare.Format.WEBP -> AzuImgbedClean.webp(source, copy).let { AzuImgbedClean.webpIsClean(copy) }
                else -> return null
            }
            if (clean && !hasLocation(ExifInterface(copy.path))) {
                copy.setLastModified(source.lastModified()) // 分享出去的複本也保留原檔日期
                return StripResult.Clean(copy.path)
            }
        } catch (ignored: Exception) {
        }
        copy.delete()
        return null
    }

    /**
     * HEIC、AVIF、DNG、MP4、MOV：先在原檔上找（只讀），有位置才複製一份、在複本上抹掉。
     * 照片另外用系統的 ExifInterface 再查一次：自己的讀法看不懂、漏掉的，寧可提醒「去不掉」也不要悄悄分享出去。
     * 影片看不懂結構的也提醒（不知道裡面有沒有位置）。
     */
    private fun stripOwn(source: File, folder: File, onBigCopy: () -> Unit): StripResult {
        val isPhoto = source.extension.lowercase() !in AzuLocationStrip.VIDEO
        val found = try {
            AzuLocationStrip.scan(source, patch = false)
        } catch (e: Exception) {
            return StripResult.Failed
        }
        if (found == 0) return if (isPhoto && systemSeesLocation(source)) StripResult.Failed else StripResult.Nothing

        folder.mkdirs()
        if (folder.usableSpace < source.length() + SPARE_BYTES) return StripResult.Failed
        if (source.length() > BIG_FILE) onBigCopy()
        val copy = File(folder, source.name)
        source.copyTo(copy, overwrite = true)
        try {
            AzuLocationStrip.scan(copy, patch = true)
            if (AzuLocationStrip.scan(copy, patch = false) == 0 && !(isPhoto && systemSeesLocation(copy))) {
                copy.setLastModified(source.lastModified()) // 分享出去的複本也保留原檔日期
                return StripResult.Clean(copy.path)
            }
        } catch (ignored: Exception) {
        }
        copy.delete()
        return StripResult.Failed
    }

    /** 系統的 ExifInterface 看得到位置嗎（讀不了這個檔就當作看不到，以自己的讀法為準） */
    private fun systemSeesLocation(file: File): Boolean = try {
        hasLocation(ExifInterface(file.path))
    } catch (e: Exception) {
        false
    }

    /**
     * 暫存的複本放一天就清掉（太早清的話，對方 App 可能還沒讀完）。
     * 另外總量超過 300 MB 時，從最舊的那一批開始清，免得一天內分享很多次把空間佔滿。
     */
    private fun cleanOld(dir: File) {
        val now = System.currentTimeMillis()
        val batches = dir.listFiles()?.toMutableList() ?: return
        batches.filter { now - it.lastModified() > KEEP_MS }.forEach {
            it.deleteRecursively()
            batches.remove(it)
        }
        val sizes = batches.associateWith { batch -> batch.walkTopDown().filter { it.isFile }.sumOf { it.length() } }
        var total = sizes.values.sum()
        for (batch in batches.sortedBy { it.lastModified() }) {
            if (total <= MAX_CACHE_BYTES) break
            batch.deleteRecursively()
            total -= sizes[batch] ?: 0L
        }
    }
}

/** 從別的 App 拿到的檔名整理成能放進暫存區的名字（純邏輯，見 test/AzuShareNamesTest） */
object AzuShareNames {
    private val MIME_EXTENSIONS = mapOf(
        "image/jpeg" to "jpg",
        "image/jpg" to "jpg",
        "image/png" to "png",
        "image/webp" to "webp",
        "image/heic" to "heic",
        "image/heif" to "heif",
        "image/avif" to "avif",
        "image/x-adobe-dng" to "dng",
        "image/dng" to "dng",
        "video/mp4" to "mp4",
        "video/quicktime" to "mov",
    )
    private const val MAX_BYTES = 150

    fun safeName(name: String?, mime: String?): String {
        var base = name.orEmpty().substringAfterLast('/').replace(Regex("[\\\\:*?\"<>|\\u0000-\\u001f]"), "_").trim()
        if (base.isEmpty() || base == "." || base == "..") base = "shared"
        base = base.trimStart('.').ifEmpty { "shared" }
        val ext = base.substringAfterLast('.', "")
        val wanted = MIME_EXTENSIONS[mime?.lowercase()?.substringBefore(';')?.trim()]
        if ((ext.isEmpty() || ext.length > 5) && wanted != null) base = "$base.$wanted"
        // 太長時截前面、留副檔名（去位置要看副檔名決定怎麼處理）
        val dot = base.lastIndexOf('.')
        val extPart = if (dot > 0 && base.length - dot <= 6) base.substring(dot) else ""
        val stem = base.substring(0, base.length - extPart.length)
        return AzuNames.fitBytes(stem, MAX_BYTES - extPart.toByteArray(Charsets.UTF_8).size).ifEmpty { "shared" } + extPart
    }
}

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
    private val READABLE = WRITABLE + setOf("cr2", "nef", "arw", "orf", "rw2", "raf")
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
            paths.forEachIndexed { index, path ->
                val copy = try {
                    strip(path, File(batch, index.toString())) {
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
    }

    private fun strip(path: String, folder: File, onBigCopy: () -> Unit): StripResult {
        val source = File(path)
        val extension = source.extension.lowercase()
        if (extension in AzuLocationStrip.EXTENSIONS && source.isFile) return stripOwn(source, folder, onBigCopy)
        if (extension !in READABLE || !source.isFile) return StripResult.Nothing
        if (!hasLocation(ExifInterface(path))) return StripResult.Nothing
        if (extension !in WRITABLE) return StripResult.Failed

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

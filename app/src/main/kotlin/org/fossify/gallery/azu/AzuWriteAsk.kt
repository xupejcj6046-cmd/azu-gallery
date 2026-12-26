package org.fossify.gallery.azu

import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.MediaStore
import org.fossify.commons.extensions.getParentPath
import org.fossify.commons.extensions.hasProperStoredFirstParentUri
import org.fossify.commons.extensions.isAccessibleWithSAFSdk30

/**
 * azu27 第九輪（實測發現的舊問題①、③）：Android 11 以上，改寫照片之前要先跟系統要哪幾筆的寫入授權
 * （MediaStore.createWriteRequest，一個系統確認框）。
 *
 * ① 多選旋轉原本什麼都不問就開始：別的 App 建的照片、所在資料夾又沒給過資料夾授權時，每一張都寫不進去，
 *    卻已經先留了原圖備份、標成「編輯過」。改成動手前把現在寫不進去的挑出來一次問完，不給就整批不做。
 * ③ 另存成新檔名時，原本照樣送寫入請求——目標還不存在，媒體庫查不到，就拿編號 0 的網址去問，
 *    系統確認框問的是一筆不存在的東西。改成目標不存在不問；存在，只問媒體庫裡真的查得到的那一筆。
 *
 * 判斷（[beforeRewrite]、[beforeSaveTo]、[unique]、[collectionOf]）不碰系統，單元測試直接跑；查媒體庫、查授權在 [look]。
 */
object AzuWriteAsk {
    /** Android 11：分區儲存開始的版本，更舊的不用這一套 */
    const val SCOPED_SDK = 30

    /** 一次查幾個路徑（SQLite 一次最多 999 個參數） */
    const val CHUNK = 500

    /**
     * 一張要改寫的照片，動手前查到的狀況。
     * [uri]：媒體庫裡路徑完全一樣、而且只有一筆的那一筆；查不到、同一個路徑不只一筆、不是圖片／影片／音樂是 null（沒有東西可以拿去問）。
     * [mine]：那一筆是這個 App 自己建的（照路徑就寫得進去，不用問）。
     * [granted]：已經有那一筆的寫入授權（這次開機問過、使用者允許了）。
     * [folderWay]：這個位置已經給過資料夾授權，App 會走資料夾那條寫。
     */
    data class Photo<U>(val path: String, val uri: U?, val mine: Boolean = false, val granted: Boolean = false, val folderWay: Boolean = false)

    /**
     * 原地改寫 [photos]（多選旋轉）之前，要一次問完的那幾筆；空的 = 不用問。
     * Android 10 以下、有「所有檔案」權限的不用問；自己建的、已經允許過的、有資料夾授權可走的不問；
     * 媒體庫查不到的沒有東西可以問（照原本的流程寫，寫不進去會照實說，這次留的備份會撤掉）。同一筆只問一次，順序照 [photos]。
     */
    fun <U : Any> beforeRewrite(sdk: Int, allFiles: Boolean, photos: List<Photo<U>>): List<U> {
        if (sdk < SCOPED_SDK || allFiles) return emptyList()
        val ask = LinkedHashSet<U>()
        for (p in photos) {
            if (p.mine || p.granted || p.folderWay) continue
            p.uri?.let { ask.add(it) }
        }
        return ask.toList()
    }

    /**
     * 另存到一個目標之前要問的。[targetExists]：那個檔名現在有沒有檔——沒有就是建立新檔，不問；
     * 有，只問媒體庫裡真的查得到的那一筆（[uri]），查不到（null）也不問。
     */
    fun <U : Any> beforeSaveTo(sdk: Int, allFiles: Boolean, targetExists: Boolean, uri: U?): List<U> =
        if (sdk < SCOPED_SDK || allFiles || !targetExists || uri == null) emptyList() else listOf(uri)

    /** 媒體庫的一筆：編號、媒體庫把它當成哪一種（[collectionOf]）、建立它的 App（不知道是 null） */
    data class Row(val id: Long, val mediaType: Int, val owner: String?)

    /**
     * [rows]：媒體庫查到的每一筆（路徑、那一筆）。回傳只查到一筆的那些路徑；同一個路徑查到不同的兩筆
     * （分不出哪一筆才是這個檔）不回傳。
     */
    fun unique(rows: List<Pair<String, Row>>): Map<String, Row> {
        val byPath = HashMap<String, MutableSet<Row>>()
        for ((path, row) in rows) byPath.getOrPut(path) { LinkedHashSet() }.add(row)
        val out = HashMap<String, Row>()
        for ((path, found) in byPath) if (found.size == 1) out[path] = found.first()
        return out
    }

    /** 系統只收圖片、影片、音樂這三種的寫入請求（照媒體庫自己記的種類，不看副檔名） */
    enum class Collection { IMAGES, VIDEO, AUDIO }

    /** 媒體庫的種類欄（MediaStore.Files.FileColumns.MEDIA_TYPE：1 圖片、2 音樂、3 影片）→ 哪一個集合；其他（0 不是媒體、字幕、播放清單…）是 null */
    fun collectionOf(mediaType: Int): Collection? = when (mediaType) {
        1 -> Collection.IMAGES
        2 -> Collection.AUDIO
        3 -> Collection.VIDEO
        else -> null
    }

    /**
     * 查 [paths] 每一張現在的狀況（Android 11 以上才叫；要查媒體庫，多張的在背景執行緒叫）。
     * 媒體庫一批查 [CHUNK] 個路徑，資料夾授權一個資料夾查一次，不是一張查一次。查詢出錯的那一批當成查不到。
     */
    fun look(context: Context, paths: List<String>): List<Photo<Uri>> {
        val rows = ArrayList<Pair<String, Row>>()
        val files = MediaStore.Files.getContentUri("external")
        val columns = arrayOf(
            MediaStore.MediaColumns.DATA, MediaStore.MediaColumns._ID,
            MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
        )
        for (chunk in paths.distinct().chunked(CHUNK)) {
            try {
                val where = "${MediaStore.MediaColumns.DATA} IN (${chunk.joinToString(",") { "?" }})"
                context.contentResolver.query(files, columns, where, chunk.toTypedArray(), null)?.use { c ->
                    while (c.moveToNext()) {
                        val path = c.getString(0) ?: continue
                        val id = c.getLong(1)
                        if (id > 0L) rows.add(path to Row(id, c.getInt(2), c.getString(3)))
                    }
                }
            } catch (e: Exception) {
            }
        }
        val found = unique(rows)
        val me = context.packageName
        val pid = android.os.Process.myPid()
        val uid = android.os.Process.myUid()
        val folders = HashMap<String, Boolean>()
        return paths.map { path ->
            val row = found[path]
            val uri = row?.let { itemUri(it) }
            val granted = uri != null && try {
                context.checkUriPermission(uri, pid, uid, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
            } catch (e: Exception) {
                false
            }
            val folderWay = folders.getOrPut(path.getParentPath()) {
                try {
                    context.isAccessibleWithSAFSdk30(path) && context.hasProperStoredFirstParentUri(path)
                } catch (e: Exception) {
                    false
                }
            }
            Photo(path, uri, mine = row?.owner == me, granted = granted, folderWay = folderWay)
        }
    }

    private fun itemUri(row: Row): Uri? = when (collectionOf(row.mediaType)) {
        Collection.IMAGES -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        Collection.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        Collection.AUDIO -> MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        null -> null
    }?.let { ContentUris.withAppendedId(it, row.id) }
}

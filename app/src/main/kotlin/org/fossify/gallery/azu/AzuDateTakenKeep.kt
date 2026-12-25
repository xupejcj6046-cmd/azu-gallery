package org.fossify.gallery.azu

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getParentPath
import org.fossify.commons.extensions.rescanPaths
import org.fossify.commons.helpers.AzuTakenKeep
import org.fossify.commons.helpers.AzuTakenKeep.Taken
import org.fossify.commons.helpers.ensureBackgroundThread
import org.fossify.gallery.extensions.dateTakensDB
import org.fossify.gallery.extensions.mediaDB
import org.fossify.gallery.extensions.updateDBMediaPath
import org.fossify.gallery.models.DateTaken
import java.io.File

/**
 * Azu 相簿：編輯器存檔、複製、搬移之後，拍攝時間（系統媒體庫的 datetaken 和 App 自己的 date_takens 表）保持動作前的值。
 *
 * 12/25 實機（Fire 平板，Android 9）：EXIF 拍攝時間沒寫時區時，系統掃描會把它當 UTC 算，原本存檔後再跑 Fossify 的
 * fixDateTaken 照手機時區（UTC+8）算，媒體庫的拍攝時間就少了 8 小時，違反「不能動照片拍攝日期」。
 * 媒體庫那一半由 commons 的 [AzuTakenKeep] 處理（綁操作＋檔案身分、寫回後讀回確認），這裡管：
 * - 編輯器：覆蓋原圖記原圖自己的值；另存成別的路徑（新檔，或蓋掉一個已經存在的別張）記原圖的值——內容和 EXIF 都是原圖的。
 * - App 的 date_takens 表：目的路徑的舊紀錄（同路徑以前那張照片的）不能留著，MediaFetcher 會拿它蓋掉媒體庫的值。
 *   來源有紀錄就抄過去（REPLACE），沒有就刪掉目的路徑的舊紀錄（[appEntryFor]）。
 * EXIF 一律不動；檔案修改時間的「+1 秒」由 AzuMediaDates 管，這裡不碰。
 */
object AzuDateTakenKeep {
    /** 存檔前記下來的：[store] 媒體庫的值，[app] 原圖在 App 表裡的紀錄（沒有是 null），[from] 原圖的路徑（不知道是 null） */
    data class Snapshot(val store: Taken, val app: Long?, val from: String?) {
        /**
         * 存到 [targetPath] 是不是覆蓋原圖本身。azu27 第五輪（Codex 第 8 項）：原圖路徑不知道（別的 App 給的網址）不能當成同一張
         * （原本會讓蓋掉的那張留著自己以前的 App 日期紀錄）
         */
        fun sameAs(targetPath: String): Boolean = from != null && from.equals(targetPath, ignoreCase = true)
    }

    /** 目的路徑在 App 表裡該怎麼處理：Keep 不動、Delete 刪掉舊紀錄、Put 寫入這個值 */
    sealed class AppEntry {
        object Keep : AppEntry()
        object Delete : AppEntry()
        data class Put(val taken: Long) : AppEntry()
    }

    /**
     * [sourceTaken] 是來源（原圖）在 App 表裡的值；[sameFile] 目的就是來源本身（覆蓋原檔）。
     * 覆蓋原檔：紀錄本來就在，不動；寫到別的路徑：來源有值就寫入，沒有就刪掉目的路徑的舊紀錄。
     */
    fun appEntryFor(sourceTaken: Long?, sameFile: Boolean): AppEntry = when {
        sameFile -> AppEntry.Keep
        sourceTaken != null && sourceTaken > 0L -> AppEntry.Put(sourceTaken)
        else -> AppEntry.Delete
    }

    /**
     * 編輯器存到 [targetPath] 時要記哪個檔的拍攝時間：只有真的覆蓋原檔才記自己的，其他（另存、蓋掉別張）都記原圖。
     * azu27 第五輪（Codex 第 8 項）：原圖路徑不知道（別的 App 給的 content:// 網址）回傳 null：不能拿目標檔自己的值
     * （另存蓋掉別張時，那是被蓋掉的那張的日期，內容和 EXIF 卻是原圖的）
     */
    fun snapshotFrom(sourcePath: String?, targetPath: String): String? = when {
        sourcePath == null -> null
        sourcePath.equals(targetPath, ignoreCase = true) -> targetPath
        else -> sourcePath
    }

    /** 存檔前呼叫（背景執行緒；要在寫檔之前：Android 11 以上寫完檔系統就會自己重新掃描） */
    fun snapshot(context: Context, sourcePath: String?, sourceUri: Uri?, targetPath: String): Snapshot {
        val from = snapshotFrom(sourcePath, targetPath)
        // 原圖只有網址：媒體庫的網址用網址查（查不到重試過算查詢失敗，Android 8～10 會停手）；
        // 別家的網址查不到媒體庫的值，當成「沒有這一筆」（掃描照 EXIF 算，EXIF 是原圖的），絕不拿目標檔自己的
        val store = if (from != null) AzuTakenKeep.before(context, from)
        else sourceUri?.takeIf { it.authority == MediaStore.AUTHORITY }?.let { queryUri(context, it) } ?: Taken.Absent
        val app = sourcePath?.let {
            try {
                context.dateTakensDB.getDateTakenOf(it)?.taken
            } catch (e: Exception) {
                null
            }
        }
        return Snapshot(store, app, sourcePath)
    }

    /** 把 App 表裡 [path] 的紀錄改成 [entry]（背景執行緒） */
    fun applyAppEntry(context: Context, path: String, entry: AppEntry) {
        try {
            when (entry) {
                AppEntry.Keep -> Unit
                AppEntry.Delete -> context.dateTakensDB.deletePath(path)
                is AppEntry.Put -> context.dateTakensDB.insertAll(
                    listOf(
                        DateTaken(
                            null, path, path.getFilenameFromPath(), path.getParentPath(), entry.taken,
                            (System.currentTimeMillis() / 1000).toInt(), File(path).lastModified()
                        )
                    )
                )
            }
        } catch (ignored: Exception) {
        }
    }

    /** 編輯器存檔、重新掃描之後呼叫（背景執行緒）：App 表跟著原圖；媒體庫的值 rescanPaths 已經放回並確認過 */
    fun restore(context: Context, targetPath: String, snapshot: Snapshot) {
        applyAppEntry(context, targetPath, appEntryFor(snapshot.app, snapshot.sameAs(targetPath)))
        cacheTaken(context, targetPath)
    }

    /** App 的照片快取改成現在確定的值（App 表優先，沒有用媒體庫的有效值） */
    private fun cacheTaken(context: Context, path: String) {
        try {
            val taken = context.dateTakensDB.getDateTakenOf(path)?.taken?.takeIf { it > 0L }
                ?: (AzuTakenKeep.before(context, path) as? Taken.Value)?.millis
            if (taken != null) context.mediaDB.updateFavoriteDateTaken(path, taken)
        } catch (ignored: Exception) {
        }
    }

    /**
     * azu27 審查（Codex 第 15 項）：旋轉、縮小寫檔前呼叫（背景執行緒）：來源在 App 日期表的值（沒有是 null）。
     * 寫好之後交給 [afterSaveAs]，跟編輯器另存一樣處理目的路徑。
     */
    fun appTakenOf(context: Context, path: String): Long? = try {
        context.dateTakensDB.getDateTakenOf(path)?.taken?.takeIf { it > 0L }
    } catch (e: Exception) {
        null
    }

    /**
     * 旋轉、縮小寫好之後呼叫（背景執行緒）：另存（新檔、或蓋掉別張已經存在的檔）的目的路徑，App 日期表跟著來源
     * （來源有紀錄就抄，沒有就刪掉目的路徑以前那張的舊紀錄）；原地改的不動。照片快取的拍攝時間一起改。
     */
    fun afterSaveAs(context: Context, sourcePath: String, targetPath: String, sourceApp: Long?) {
        val same = sourcePath.equals(targetPath, ignoreCase = true)
        if (same) return
        applyAppEntry(context, targetPath, appEntryFor(sourceApp, sameFile = false))
        cacheTaken(context, targetPath)
    }

    /**
     * azu27 審查（Claude 第 1 項）：複製、搬移之前呼叫（背景執行緒），把來源在 App 日期表的紀錄先讀進記憶體
     * （key 來源路徑，值 null = 沒有紀錄）。搬的過程中別的重新整理可能已經把來源那筆清掉，做完用這份抄過去。
     * 一個資料夾查一次（不一張查一次）；讀失敗回傳 null（之後照舊再查一次資料庫）。
     */
    fun readAppDates(context: Context, paths: Collection<String>): Map<String, Long?>? = try {
        val rows = HashMap<String, List<DateTaken>>()
        paths.map { it.getParentPath() }.distinct().forEach { folder -> rows[folder] = context.dateTakensDB.getDateTakensFromPath(folder) }
        pickAppDates(paths, rows)
    } catch (e: Exception) {
        null
    }

    /** [readAppDates] 的本體：[rowsByFolder] 是每個資料夾在 App 日期表的紀錄（路徑不分大小寫，跟資料表一樣） */
    fun pickAppDates(paths: Collection<String>, rowsByFolder: Map<String, List<DateTaken>>): Map<String, Long?> {
        val byPath = HashMap<String, Long>()
        rowsByFolder.values.forEach { list -> list.forEach { r -> if (r.taken > 0L) byPath[r.fullPath.lowercase()] = r.taken } }
        return paths.associateWith { byPath[it.lowercase()] }
    }

    /** 資料夾整個搬過去的（快速搬移直接改名）展開成每個檔：（來源, 目的） */
    fun expand(results: List<Pair<String, String>>): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        for ((src, dst) in results) {
            val d = File(dst)
            if (d.isDirectory) {
                d.walkTopDown().filter { it.isFile }.forEach { f ->
                    out.add(src.trimEnd('/') + "/" + f.relativeTo(d).invariantSeparatorsPath to f.absolutePath)
                }
            } else {
                out.add(src to dst)
            }
        }
        return out
    }

    /**
     * 複製、搬移完成後呼叫（12/25，azu27 審查）：[results] 是真的搬過去的「來源 → 實際目的路徑」（保留兩者改過名的是新名字，
     * 跳過和失敗的不在裡面），不能用「目的資料夾/原檔名」猜。
     * - App 表：來源有紀錄就抄（複製）或搬（搬移）到目的路徑，沒有就刪掉目的路徑的舊紀錄。
     * - 搬移：收藏、標籤、照片快取跟著實際路徑走（[updateDBMediaPath]）。
     * - 掃描實際目的路徑，媒體庫的拍攝時間由 rescanPaths 放回來源原本的值（CopyMoveTask 搬完就登記好了）。
     * - [sourceDates]：動作前讀好的來源 App 日期表紀錄（[readAppDates]，Claude 第 1 項），有就用它，沒有才查資料庫。
     * - [callback]（背景執行緒）在 App 日期表、收藏、掃描都做完之後才叫：要重新整理資料夾的放這裡（不然可能先把來源紀錄清掉）。
     */
    fun afterCopyMove(
        context: Context, results: List<Pair<String, String>>, isCopy: Boolean,
        sourceDates: Map<String, Long?>? = null, callback: (() -> Unit)? = null
    ) {
        if (results.isEmpty()) {
            callback?.invoke()
            return
        }
        val app = context.applicationContext
        ensureBackgroundThread {
            val files = expand(results)
            for ((src, dst) in files) {
                try {
                    val known = sourceDates != null && sourceDates.containsKey(src)
                    val sourceTaken = if (known) sourceDates!![src] else app.dateTakensDB.getDateTakenOf(src)?.taken
                    val entry = appEntryFor(sourceTaken, sameFile = false)
                    if (isCopy) {
                        applyAppEntry(app, dst, entry)
                    } else {
                        if (entry == AppEntry.Delete) app.dateTakensDB.deletePath(dst)
                        // movePath 是 UPDATE OR REPLACE：目的路徑的舊紀錄被來源的蓋掉（目的現在就是來源那張）
                        app.updateDBMediaPath(src, dst)
                        // 來源那筆搬之前就被別的重新整理清掉的話 movePath 沒東西可搬：用動作前讀好的值補上
                        if (known && entry is AppEntry.Put) applyAppEntry(app, dst, entry)
                    }
                } catch (ignored: Exception) {
                }
            }
            val scan = ArrayList(results.map { it.second })
            app.rescanPaths(scan) {
                ensureBackgroundThread {
                    files.forEach { cacheTaken(app, it.second) }
                    callback?.invoke()
                }
            }
        }
    }

    /**
     * azu27 審查（Codex 第 12 項）：搬移結果分成「真的搬走」和「原檔還在、只算複製」兩份
     * （[keptSources] 是 CopyMoveTask 最後確認原檔還在的來源；複製時是空的）
     */
    fun splitKept(results: List<Pair<String, String>>, keptSources: Set<String>): Pair<List<Pair<String, String>>, List<Pair<String, String>>> =
        if (keptSources.isEmpty()) results to emptyList() else results.partition { it.first !in keptSources }

    /** 用網址查（azu27 審查 Codex 第 7 項：失敗先重試，還是失敗才算查詢失敗） */
    private fun queryUri(context: Context, uri: Uri): Taken =
        AzuTakenKeep.retry(AzuTakenKeep.QUERY_TRIES) {
            context.contentResolver.query(uri, arrayOf(MediaStore.Images.ImageColumns.DATE_TAKEN), null, null, null)
                ?.use { c -> if (c.moveToFirst()) Taken.of(c.isNull(0), c.getLong(0)) else Taken.Absent }
        } ?: Taken.Failed
}

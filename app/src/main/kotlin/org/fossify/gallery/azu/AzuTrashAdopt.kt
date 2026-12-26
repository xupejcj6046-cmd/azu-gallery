package org.fossify.gallery.azu

import android.content.Context
import org.fossify.commons.extensions.getFilenameFromPath
import org.fossify.commons.extensions.getParentPath
import org.fossify.commons.extensions.isGif
import org.fossify.commons.extensions.isMediaFile
import org.fossify.commons.extensions.isPortrait
import org.fossify.commons.extensions.isRawFast
import org.fossify.commons.extensions.isSvg
import org.fossify.commons.extensions.isVideoFast
import org.fossify.commons.extensions.recycleBinPath
import org.fossify.gallery.extensions.mediaDB
import org.fossify.gallery.helpers.RECYCLE_BIN
import org.fossify.gallery.helpers.TYPE_GIFS
import org.fossify.gallery.helpers.TYPE_IMAGES
import org.fossify.gallery.helpers.TYPE_PORTRAITS
import org.fossify.gallery.helpers.TYPE_RAWS
import org.fossify.gallery.helpers.TYPE_SVGS
import org.fossify.gallery.helpers.TYPE_VIDEOS
import org.fossify.gallery.models.Medium
import java.io.File

/**
 * Azu 相簿（12/25，司令塔決定修）：回收桶畫面原本只列 App 資料庫裡有紀錄的檔。
 * 照片放進資料夾後，那個資料夾還沒在相簿裡打開過就丟進回收桶，資料庫沒有那一筆，
 * 檔案在回收桶資料夾裡、畫面卻看不到，使用者會以為照片不見了（也不會被自動清、清空時才一起刪）。
 *
 * 做法：
 * - 丟進回收桶時資料庫沒有那一筆就補建（[ensureRow]），從源頭擋住。
 * - 打開回收桶、主畫面判斷要不要顯示回收桶、設定頁算大小之前，先把回收桶資料夾裡實際存在、
 *   資料庫卻沒有的媒體檔補建紀錄（[adopt]）。大小、修改時間從檔案本身讀；
 *   原本的位置就是回收桶裡的相對路徑（回收桶照原本的完整路徑存放），所以一定查得到，還原時放回原資料夾（資料夾不在了會重建）。
 * - 補建的「丟進回收桶的時間」用發現的當下，不用檔案的修改時間（那是照片原本的時間，可能好幾年前，
 *   拿來算保留天數會讓自動清理馬上把它刪掉）。
 *
 * 回收桶資料夾就是 App 的 filesDir，裡面還有原圖備份（azu_originals）等 App 自己的檔，
 * 所以只看「回收桶根」：放原本完整路徑第一層的資料夾（storage、mnt、sdcard，加上資料庫紀錄裡出現過的）。
 */
object AzuTrashAdopt {
    /** 原本路徑的第一層（回收桶裡照完整路徑放）；資料庫紀錄出現的第一層也算 */
    private val DEFAULT_ROOTS = listOf("storage", "mnt", "sdcard")

    /** 回收桶裡的檔原本的位置：回收桶資料夾之後的那一段就是原本的完整路徑 */
    fun originalPathOf(trashPath: String, binPath: String): String? {
        val bin = binPath.trimEnd('/')
        if (!trashPath.startsWith("$bin/")) return null
        val rest = trashPath.removePrefix(bin)
        return rest.takeIf { it.length > 1 }
    }

    /** 資料庫裡回收桶紀錄（recycle_bin/storage/...）的第一層資料夾名稱，加上預設的幾個 */
    fun roots(deletedRowPaths: Collection<String>): Set<String> {
        val out = LinkedHashSet(DEFAULT_ROOTS)
        deletedRowPaths.forEach { p ->
            val first = p.removePrefix(RECYCLE_BIN).trimStart('/').substringBefore('/')
            if (first.isNotEmpty() && first != "." && first != "..") out.add(first)
        }
        return out
    }

    /** 回收桶根底下所有的媒體檔（不看 App 自己的其他資料夾） */
    fun trashFiles(bin: File, roots: Set<String>): List<File> =
        roots.map { File(bin, it) }.filter { it.isDirectory }
            .flatMap { root -> root.walkTopDown().filter { it.isFile && it.path.isMediaFile() }.toList() }

    /** 回收桶裡有檔、資料庫沒紀錄的（比對不分大小寫，跟資料庫查詢一樣） */
    fun missing(files: List<File>, bin: File, rowPaths: Collection<String>): List<File> {
        val known = rowPaths.mapTo(HashSet()) { it.lowercase() }
        return files.filter { f ->
            val original = originalPathOf(f.invariantSeparatorsPath, bin.invariantSeparatorsPath) ?: return@filter false
            "$RECYCLE_BIN$original".lowercase() !in known
        }
    }

    fun typeOf(path: String): Int = when {
        path.isVideoFast() -> TYPE_VIDEOS
        path.isGif() -> TYPE_GIFS
        path.isRawFast() -> TYPE_RAWS
        path.isSvg() -> TYPE_SVGS
        path.isPortrait() -> TYPE_PORTRAITS
        else -> TYPE_IMAGES
    }

    /** 補建一筆回收桶紀錄：路徑是 recycle_bin/原本完整路徑，資料夾是原本的資料夾（還原時放回那裡） */
    fun rowFor(trashFile: File, original: String, deletedTs: Long, taken: Long?): Medium {
        val modified = trashFile.lastModified()
        return Medium(
            null, original.getFilenameFromPath(), "$RECYCLE_BIN$original", original.getParentPath(), modified,
            taken?.takeIf { it > 0L } ?: modified, trashFile.length(), typeOf(original), 0, false, deletedTs, 0L
        )
    }

    /** 丟進回收桶後呼叫：資料庫沒有那一筆（資料夾沒打開過）就補建 */
    fun ensureRow(context: Context, trashFile: File, original: String, deletedTs: Long, taken: Long?) {
        try {
            if (context.mediaDB.azuCountPath("$RECYCLE_BIN$original") == 0) {
                context.mediaDB.insert(rowFor(trashFile, original, deletedTs, taken))
            }
        } catch (ignored: Exception) {
        }
    }

    /**
     * 把回收桶裡有檔、資料庫沒紀錄的補建起來（背景執行緒）；回傳補了幾筆。
     * azu27 審查（Claude 第 5 項）：在回收桶的鎖裡做（[AzuTrashLock]），不會碰到丟到一半的半份檔、還原到一半的那張。
     */
    fun adopt(context: Context, now: Long = System.currentTimeMillis()): Int = try {
        AzuTrashLock.withLock {
            val bin = File(context.recycleBinPath)
            val rowPaths = context.mediaDB.getDeletedMedia().map { it.path }
            val lost = missing(trashFiles(bin, roots(rowPaths)), bin, rowPaths)
            if (lost.isNotEmpty()) {
                val saved = AzuTrashTaken
                context.mediaDB.insertAll(lost.mapNotNull { f ->
                    val original = originalPathOf(f.invariantSeparatorsPath, bin.invariantSeparatorsPath) ?: return@mapNotNull null
                    rowFor(f, original, now, saved.peek(context, f.path)?.let { (it.store as? org.fossify.commons.helpers.AzuTakenKeep.Taken.Value)?.millis ?: it.app })
                })
            }
            lost.size
        }
    } catch (e: Exception) {
        0
    }

    /**
     * 清空回收桶：只刪回收桶根（原本 Fossify 整個 filesDir 刪掉，連「復原成原始照片」的原圖備份、
     * 安全寫入的紀錄都一起刪了）。
     * azu27 審查（Codex 第 11 項）：逐檔刪、逐檔確認，回傳刪不掉的檔（空的就是全部刪乾淨了）；
     * 呼叫的地方只清掉真的刪掉的那些的紀錄。[delete] 給單元測試模擬刪不掉。
     * azu27 第五輪：
     * - Codex 第 17 項：列不出內容的資料夾（權限、讀取錯誤）也算刪不掉（原本當成空的，呼叫的地方會以為全部刪乾淨、把紀錄全清掉）。
     * - Codex 第 3 項：[skip] 的檔（剛抄進來、原檔還在等刪的）不碰、也不算刪不掉。
     * azu27 第六輪（Codex 第 17 項）：跳過的另外放進 [skipped]，呼叫的地方算在「還留著」裡（不能說清空了、不能關回收桶）。
     */
    fun emptyBin(
        bin: File,
        roots: Set<String>,
        skip: (File) -> Boolean = { false },
        list: (File) -> Array<File>? = { it.listFiles() },
        delete: (File) -> Boolean = { it.delete() },
        skipped: MutableList<File>? = null,
    ): List<File> {
        val left = ArrayList<File>()
        fun clear(dir: File) {
            // 列不出內容（權限、讀取錯誤）：裡面可能還有照片，算刪不掉，資料夾也不動
            val children = list(dir)
            if (children == null) {
                left.add(dir)
                return
            }
            children.forEach { f ->
                if (f.isDirectory) {
                    clear(f)
                } else if (skip(f)) {
                    skipped?.add(f)
                } else if (!delete(f) && f.exists()) {
                    left.add(f)
                }
            }
            dir.delete() // 空了才刪得掉；裡面還有刪不掉的、正在處理的就留著
        }
        roots.forEach { r ->
            val dir = File(bin, r)
            if (dir.isDirectory) {
                clear(dir)
            } else if (dir.exists() && skip(dir)) {
                skipped?.add(dir)
            } else if (dir.exists() && !delete(dir) && dir.exists()) {
                left.add(dir)
            }
        }
        return left
    }

    /**
     * 清空之後可不可以「全部紀錄一起清」（資料庫回收桶那些列、記的拍攝時間、主畫面的回收桶資料夾）：
     * 沒有刪不掉的、沒有正在處理的，而且每一列對應的檔都確定不在了（Codex 第 17 項：清全部之前再確認一次）。
     * 不行的話呼叫的地方逐列清（只清檔案不在的）。
     */
    fun canClearAll(left: List<File>, pending: Int, rowFiles: List<File>): Boolean =
        left.isEmpty() && pending == 0 && rowFiles.none { it.exists() }

    /**
     * azu27 第七輪（Codex 第 27 項）：清空之後回報給畫面「還留著幾個」。[cleared] 是 [canClearAll] 的結果，
     * [counted] 是數得到的（刪不掉的＋跳過的處理中）。原本只回報 [counted]：處理中的紀錄還在、但它的檔剛好列不到，
     * 或資料庫裡還有一筆的檔沒被清到的時候，[canClearAll] 說不能整個清、回報的卻是 0——畫面照樣說「清空了」，
     * 「清空並停用」還會把回收桶關掉。現在兩邊用同一個判斷：不能整個清就至少回報 1。
     */
    fun leftAfterEmpty(cleared: Boolean, counted: Int): Int = if (cleared && counted <= 0) 0 else maxOf(1, counted)
}

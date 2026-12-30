package org.fossify.gallery.azu

import org.fossify.commons.helpers.SORT_BY_NAME
import org.fossify.commons.helpers.SORT_BY_PATH
import org.fossify.commons.helpers.SORT_BY_RANDOM
import org.fossify.commons.helpers.SORT_BY_SIZE
import org.fossify.gallery.models.Medium
import org.fossify.gallery.models.ThumbnailItem
import java.util.TimeZone

/**
 * Azu 相簿：搜尋頁（點標籤、統計點年份）要搜的那一份照片。12/30 審查（Codex 5、6，Opus 1）：
 * - 資料庫裡的拍攝、修改時間可能是 0（AzuMediaYear 的說明），補好之後要照「全部照片」的排序設定重排一次，
 *   不然照日期排的時候，原本是 0 的那幾張還留在最後面。每份清單只排一次，打字時不重排（隨機排序也不會每個字洗一次牌）。
 * - 背景重新抓到新清單（換了一份）就重做：重新查系統媒體庫的拍攝日期（「修復拍攝日期」改過的才看得到）、重排、重篩年份。
 * - 效能：檔案時間每條路徑只讀一次（換清單也沿用，[forget] 才清掉）；年份直接看補好的拍攝時間，打字時不再讀檔案。
 * 在背景執行緒叫；同時有好幾次搜尋在跑也只會算一次。
 */
class AzuSearchPool(
    /** 系統媒體庫的拍攝日期（MediaFetcher.getDateTakens）；每換一份清單查一次 */
    private val dateTakens: () -> Map<String, Long>,
    /** 檔案的修改時間（File.lastModified） */
    private val fileModified: (String) -> Long,
    /** 「全部照片」現在的排序設定 */
    private val sorting: () -> Int,
    /** 照排序設定排（MediaFetcher.sortMedia） */
    private val sort: (ArrayList<Medium>, Int) -> Unit,
    private val zone: () -> TimeZone = { TimeZone.getDefault() },
) {
    companion object {
        /** 這個排序會不會因為補了時間而變（照名稱、路徑、大小、隨機排的不會） */
        fun sortUsesTimes(sorting: Int): Boolean =
            sorting and (SORT_BY_NAME or SORT_BY_PATH or SORT_BY_SIZE or SORT_BY_RANDOM) == 0

        /**
         * 背景抓到新清單後要不要重新搜一次：使用者要求重新整理、或畫面上是篩過的結果（年份、打了字）都要，
         * 不然畫面一直停在舊清單篩出來的結果（舊清單是空的時候，年份頁會一直空白）
         */
        fun refilterAfterFetch(updateItems: Boolean, year: Int, text: String): Boolean =
            updateItems || year > 0 || text.isNotEmpty()
    }

    private val lock = Any()
    private val fileTimes = HashMap<String, Long>()
    private var builtFor: Any? = null
    private var all: List<Medium> = emptyList()
    private var yearCache: Pair<Int, List<Medium>>? = null

    /** 照片內容可能換了（使用者重新整理、刪除之後）：檔案時間下次重讀 */
    fun forget() = synchronized(lock) {
        fileTimes.clear()
        builtFor = null
        yearCache = null
    }

    /** [list] 裡的照片（時間補好、照設定排好）；[year] 不是 0 就只留那一年拍的 */
    fun media(list: List<ThumbnailItem>, year: Int): List<Medium> = synchronized(lock) {
        if (builtFor !== list) {
            val takens = try {
                dateTakens()
            } catch (e: Exception) {
                emptyMap()
            }
            val file = { path: String ->
                fileTimes.getOrPut(path) {
                    try {
                        fileModified(path)
                    } catch (e: Exception) {
                        0L
                    }
                }
            }
            val media = ArrayList(list.filterIsInstance<Medium>())
            val changed = AzuMediaYear.fixTimes(media, { m -> AzuMediaYear.timeOf(m.path, m.taken, m.modified, takens, file) }, file)
            val sortingNow = sorting()
            if (changed && sortUsesTimes(sortingNow)) sort(media, sortingNow)
            all = media
            builtFor = list
            yearCache = null
        }
        if (year <= 0) return all
        yearCache?.takeIf { it.first == year }?.second
            ?: AzuMediaYear.inYear(all, year, { it.taken }, zone()).also { yearCache = year to it }
    }
}

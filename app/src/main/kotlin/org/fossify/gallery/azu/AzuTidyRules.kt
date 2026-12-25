package org.fossify.gallery.azu

import org.fossify.commons.helpers.AzuPathKey

/**
 * 「整理 → 相似照片」哪些照片能拿來比、哪些組能先幫使用者勾起來（點子 12/25 A1）。
 *
 * 下載或複製進來的漫畫頁沒有相機寫的拍攝日期，媒體庫拿修改時間當拍攝時間，一整話幾秒內就存完；
 * 四格漫畫、版面一樣的頁縮小後特徵很像，原本會被當成連拍、除了一張全部勾好丟回收桶。
 * 改成：漫畫 App 的資料夾（Pictures/Mihon 等）、看本記過進度的資料夾、裡面有漫畫壓縮檔的資料夾都不拿來比；
 * 沒有相機拍攝日期的照片不當連拍（只走「幾乎一模一樣」那一關），而且那一組不預先勾選。
 * 純邏輯，見 test/AzuTidyRulesTest。
 */
object AzuTidyRules {
    /** 漫畫 App 存頁面的資料夾名稱（Mihon 和它的前身、分支） */
    private val MANGA_APP_FOLDERS = setOf("mihon", "tachiyomi", "tachiyomij2k", "tachiyomisy", "komikku")

    /** 路徑裡有一層資料夾是漫畫 App 的（例如 /storage/emulated/0/Pictures/Mihon/作品/第1話/001.jpg） */
    fun inMangaAppFolder(path: String): Boolean =
        path.split('/').dropLast(1).any { it.lowercase() in MANGA_APP_FOLDERS }

    /** 看本的設定檔裡記過頁數的資料夾（鍵是「page:<資料夾路徑>」；壓縮檔的鍵不是路徑開頭，不算） */
    fun readFolders(prefKeys: Collection<String>): Set<String> =
        prefKeys.asSequence()
            .filter { it.startsWith("page:/") }
            .map { AzuPathKey.of(it.removePrefix("page:")) }
            .filter { it.isNotEmpty() }
            .toHashSet()

    /**
     * 這張照片要不要排除在相似照片之外。
     * folderHasArchives 只會對每個資料夾問一次（呼叫的人自己快取）。
     */
    fun excluded(path: String, readFolders: Set<String>, folderHasArchives: (String) -> Boolean): Boolean {
        if (inMangaAppFolder(path)) return true
        val parent = path.trimEnd('/').substringBeforeLast('/', "")
        if (parent.isEmpty()) return false
        if (AzuPathKey.of(parent) in readFolders) return true
        return folderHasArchives(parent)
    }

    /** 連拍：兩張都要有相機寫的拍攝日期，時間接近才有意義 */
    fun canBurst(firstDated: Boolean, photoDated: Boolean): Boolean = firstDated && photoDated

    /** 截圖整理：超過幾天的先勾起來（點子 12/25 B6），只能是這幾種，存錯的值當預設 */
    val SCREENSHOT_DAY_CHOICES = listOf(7, 30, 90)
    const val DEFAULT_SCREENSHOT_DAYS = 30

    fun screenshotDays(saved: Int): Int = if (saved in SCREENSHOT_DAY_CHOICES) saved else DEFAULT_SCREENSHOT_DAYS

    /** 這一組能不能先幫使用者勾：每張都有拍攝日期、而且拍攝時間跨度不長 */
    fun canPreselect(allDated: Boolean, spanMs: Long, maxSpanMs: Long): Boolean = allDated && spanMs <= maxSpanMs
}

package org.fossify.gallery.azu

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 12/30 兩台實機走查 第 6 項：「漫畫檔」列出打不開的壓縮檔
 * 畫面上的東西這裡跑不起來（沒有 Android 畫面），能抽成純規則的測規則，其他釘住接法；實機結果寫在決策紀錄。
 */
class AzuComicsReadmeTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }
    private val repo = main.absoluteFile.parentFile!!.parentFile!!.parentFile!!

    private fun code(rel: String) = File(main, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    @Test
    fun item6_readmeMatchesTheComicsListDesign() {
        // 設計：確定沒有圖片的（備份檔、程式的 zip）不列；打不開的（壞掉、有密碼、分卷、太慢做不出封面）照列，點了說明原因
        val books = code("azu/AzuComics.kt").substringAfter("fun books(").substringBefore("\n    }\n")
        assertTrue(books.contains("AzuBookCovers.Auto.NotBook -> null"))
        assertTrue(books.contains("AzuBookCovers.Auto.Failed -> Book("))
        val readme = File(repo, "README.md").readText()
        assertFalse("README 不能再說只有真的有圖片的才列", readme.contains("只有裡面真的有圖片的壓縮檔才會列出來"))
        assertTrue(readme.contains("裡面確定沒有圖片的壓縮檔（例如備份檔）不會列出來；壞掉、有密碼、分卷壓縮的照樣列出、顯示書本圖示，點了會說明為什麼打不開。"))
    }
}

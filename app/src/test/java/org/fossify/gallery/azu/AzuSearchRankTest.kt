package org.fossify.gallery.azu

import org.fossify.gallery.models.Medium
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 讀字搜尋多出「不相干」的圖：12/11 查證是遊戲截圖上真的有那幾個字（聊天、角色名稱的小字），
 * 所以不能用「拿掉」解決（會漏找截圖）。改成排序：字在圖上佔比較多的（梗圖的大字）排前面，
 * 一大堆字裡剛好有這個詞的（遊戲截圖）排後面。結果的張數不變。
 */
class AzuSearchRankTest {

    // ---------------------------------------------------------------- 佔多少

    @Test
    fun shareIsHighForShortCaption() {
        val meme = "我要吃火锅" // 梗圖：一行大字
        val game = "芋头火锅赞\nlv250\n公会\n任务\n背包\n设定\n频道1\n此功能正在维修中\n好友\n交易所\nhp32000\nmp400" // 遊戲截圖：一堆小字
        val m = AzuOcrText.share(meme, "火锅")
        val g = AzuOcrText.share(game, "火锅")
        assertTrue("梗圖 $m 應該比遊戲截圖 $g 高", m > g)
        assertTrue(m in 0.0..1.0 && g in 0.0..1.0)
    }

    @Test
    fun shareIsZeroWhenNotContained() {
        assertEquals(0.0, AzuOcrText.share("我要吃火锅", "狗粮"), 0.0)
        assertEquals(0.0, AzuOcrText.share("", "狗粮"), 0.0)
    }

    @Test
    fun shareCountsAcrossLineBreak() {
        // 一句話換行被拆成兩段也算（跟 contains 一樣）
        assertTrue(AzuOcrText.share("我要吃火\n锅", "火锅") > 0.0)
    }

    @Test
    fun wholeTextIsOne() {
        assertEquals(1.0, AzuOcrText.share("driver", "driver"), 1e-9)
    }

    // ---------------------------------------------------------------- 排序

    private fun medium(name: String) = "/sdcard/Pictures/$name".let { Medium(null, name, it, it.substringBeforeLast('/'), 0L, 0L, 0L, 1, 0, false, 0L, 0L) }

    private val game1 = medium("Screenshot_1.jpg")
    private val game2 = medium("Screenshot_2.jpg")
    private val meme = medium("1000000660.jpg")
    private val cat = medium("cat.jpg")       // AI 看圖找到的
    private val named = medium("火鍋聚餐.jpg")   // 檔名開頭就是
    private val shares = mapOf(game1 to 0.02, game2 to 0.01, meme to 0.4)

    private fun query(text: String = "火鍋") = AzuSearch.Query(
        text,
        listOf(
            AzuSearch.Token(
                text.lowercase(), special = null,
                ocr = { it in shares },
                ai = { it === cat },
                ocrShare = { shares[it] ?: 0.0 },
            )
        ),
    )

    @Test
    fun memeComesBeforeGameScreenshots() {
        // 原本的順序（相簿的日期順序）遊戲截圖在前面
        val ranked = AzuSearch.rank(query(), listOf(game1, game2, cat, meme))
        assertEquals(meme, ranked.first())
    }

    @Test
    fun fileNamePrefixStaysFirst() {
        val ranked = AzuSearch.rank(query(), listOf(game1, meme, named))
        assertEquals(listOf(named, meme, game1), ranked)
    }

    @Test
    fun textHitsBeforeAiOnly() {
        val ranked = AzuSearch.rank(query(), listOf(cat, game2, game1, meme))
        assertEquals(listOf(meme, game1, game2, cat), ranked)
    }

    @Test
    fun sameSetNothingDropped() {
        // 只換順序，不拿掉任何一張（之前找得到的照樣找得到）
        val input = listOf(game1, game2, cat, meme, named)
        val ranked = AzuSearch.rank(query(), input)
        assertEquals(input.size, ranked.size)
        assertEquals(input.toSet(), ranked.toSet())
    }

    @Test
    fun withoutTextSearchKeepsOrderExceptPrefix() {
        // 沒打開讀字：跟原本一樣（只有檔名開頭的往前）
        val q = AzuSearch.Query("火鍋", listOf(AzuSearch.Token("火鍋", special = null)))
        assertEquals(listOf(named, game1, cat), AzuSearch.rank(q, listOf(game1, cat, named)))
    }
}

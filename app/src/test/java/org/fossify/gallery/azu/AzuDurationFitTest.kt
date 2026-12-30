package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 12/30 兩台實機走查 第 9 項：窄格的影片長度被截成「00...」
 * 畫面上的東西這裡跑不起來（沒有 Android 畫面），能抽成純規則的測規則，其他釘住接法；實機結果寫在決策紀錄。
 */
class AzuDurationFitTest {
    private val main = listOf(File("src/main"), File("app/src/main")).first { it.isDirectory }

    private fun code(rel: String) = File(main, "kotlin/org/fossify/gallery/$rel").readText().replace("\r\n", "\n")

    @Test
    fun item9_durationShrinksOnlyWhenItDoesNotFit() {
        // 假設字寬＝字級 × 字數 × 0.6（「01:05」5 個字）
        val width = { px: Float -> px * 5 * 0.6f }
        // 放得下：原本的大小
        assertEquals(24f, AzuDurationFit.fitPx(24f, 12f, 2f, 200f, width), 0f)
        // 平板 7 欄：放不下 24，縮到第一個放得下的
        assertEquals(18f, AzuDurationFit.fitPx(24f, 12f, 2f, 55f, width), 0f)
        // 怎麼縮都放不下：最小字級
        assertEquals(12f, AzuDurationFit.fitPx(24f, 12f, 2f, 10f, width), 0f)
        // 還不知道格子多寬：原本的大小
        assertEquals(24f, AzuDurationFit.fitPx(24f, 12f, 2f, 0f, width), 0f)
        assertEquals(24f, AzuDurationFit.fitPx(24f, 12f, 0f, 55f, width), 0f)
    }

    @Test
    fun item9_gridBinding_appliesTheFitEveryTime() {
        val adapter = code("adapters/MediaAdapter.kt")
        val bind = adapter.substringAfter("videoDuration?.beVisibleIf(showVideoDuration)").substringBefore("mediumCheck.beVisibleIf(isSelected)")
        assertTrue(bind.contains("} else if (showVideoDuration) {"))
        assertTrue(bind.contains("videoDuration?.let { org.fossify.gallery.azu.AzuDurationFit.apply(it, recyclerView) }"))
        // 回收的格子也要回到原本大小：不能只在縮小時才設
        val apply = code("azu/AzuDurationFit.kt").substringAfter("fun apply(").substringBefore("\n    }\n")
        assertEquals(2, Regex(Regex.escape("duration.setTextSize(TypedValue.COMPLEX_UNIT_PX,")).findAll(apply).count())
    }
}

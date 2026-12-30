package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 12/30 審查（Codex 8、Opus 7）第 6 項：影片長度縮字
 * - 格寬要扣掉縮圖間距（GridSpacingItemDecoration／格子 padding）
 * - 雙指縮放變成更多欄後，畫面上的格子要重算字級
 */
class AzuDurationFitSpacingTest {

    @Test
    fun item6_cellWidthSubtractsThumbnailSpacing() {
        // 1080 px 寬、7 欄、間距 20 px：每格 154.29 px，沒有圓角時扣 20 − 20/7
        assertEquals(1080f / 7 - (20f - 20f / 7), AzuDurationFit.cellContentPx(1080, 7, 20, sideSpacing = false), 0.01f)
        // 有圓角（左右也留邊）：扣 20 + 20/7
        assertEquals(1080f / 7 - (20f + 20f / 7), AzuDurationFit.cellContentPx(1080, 7, 20, sideSpacing = true), 0.01f)
        // 間距 1 px：是格子四邊的 padding，左右共 2 px
        assertEquals(1080f / 7 - 2f, AzuDurationFit.cellContentPx(1080, 7, 1, sideSpacing = false), 0.01f)
        // 沒間距、還不知道寬度
        assertEquals(1080f / 7, AzuDurationFit.cellContentPx(1080, 7, 0, sideSpacing = false), 0.01f)
        assertEquals(0f, AzuDurationFit.cellContentPx(0, 7, 20, sideSpacing = false), 0f)
    }

    @Test
    fun item6_withSpacing_theDurationShrinksEnoughToFit() {
        // 「01:05」：字寬 ＝ 字級 × 3（假設）；格子裡扣掉播放圖示等 100 px 後才是放字的地方
        val width = { px: Float -> px * 3f }
        val other = 100f
        val bare = AzuDurationFit.cellContentPx(1080, 7, 0, false) - other        // 54.3
        val spaced = AzuDurationFit.cellContentPx(1080, 7, 20, false) - other     // 37.1
        val sizeIgnoringSpacing = AzuDurationFit.fitPx(24f, 9f, 1f, bare, width)
        val size = AzuDurationFit.fitPx(24f, 9f, 1f, spaced, width)
        // 沒扣間距算出來的字級，放進真正的格子會超出（被截成「01…」）
        assertTrue(width(sizeIgnoringSpacing) > spaced)
        assertTrue(width(size) <= spaced)
    }

    @Test
    fun item6_pinchToMoreColumns_refitsTheDurationOnScreen() {
        // 格子變窄（4 → 7 欄）：原本什麼都不做，畫面上的格子留著大字
        assertEquals(AzuDurationFit.PAYLOAD_REFIT, AzuDurationFit.settledPayload(4, 7))
        // 格子變大：重載縮圖（綁定時也會重算字級）
        assertEquals("azu_resize", AzuDurationFit.settledPayload(7, 4))
        assertNull(AzuDurationFit.settledPayload(5, 5))
        // 只重算字級的綁定：payload 全是 PAYLOAD_REFIT 才走快速路；混到別的（例如重載縮圖）就整格重綁
        assertTrue(AzuDurationFit.onlyRefit(listOf(AzuDurationFit.PAYLOAD_REFIT)))
        assertTrue(AzuDurationFit.onlyRefit(listOf(AzuDurationFit.PAYLOAD_REFIT, AzuDurationFit.PAYLOAD_REFIT)))
        assertFalse(AzuDurationFit.onlyRefit(listOf(AzuDurationFit.PAYLOAD_REFIT, "azu_resize")))
        assertFalse(AzuDurationFit.onlyRefit(emptyList()))
    }
}

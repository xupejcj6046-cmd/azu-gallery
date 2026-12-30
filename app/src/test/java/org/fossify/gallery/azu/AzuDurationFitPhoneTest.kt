package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 12/31 回測：realme（720×1604、320dpi＝360dp 寬）7 欄影片長度只剩「…」、6 欄「01:…」；平板 7 欄正常。
 * 用兩台實際的欄寬算：3、5、6、7 欄時長度整條都要放得下，字不能小於 10sp。
 * 字寬用 Roboto 的近似值（數字約 0.57 個字級寬、冒號約 0.25）；手機實際字型的結果以實機截圖為準。
 */
class AzuDurationFitPhoneTest {
    private fun widthOf(text: String) = { px: Float -> text.sumOf { if (it == ':') 0.25 else 0.57 }.toFloat() * px }

    /** 一台裝置：螢幕寬（px）、density、預設的版面尺寸（values 或 values-sw600dp） */
    private class Device(val name: String, val widthPx: Int, val density: Float, val iconDp: Float, val textSp: Float) {
        val dims = AzuDurationFit.Dims(
            iconPx = iconDp * density,
            iconBlankPx = iconDp * density * AzuDurationFit.ICON_BLANK_SHARE,
            normalEndPx = AzuDurationFit.NORMAL_END_DP * density,
            narrowEndPx = AzuDurationFit.NARROW_END_DP * density,
            normalTextPx = textSp * density,
            minWithIconTextPx = AzuDurationFit.MIN_WITH_ICON_SP * density,
            minTextPx = AzuDurationFit.MIN_SP * density,
            stepPx = density
        )

        // 縮圖間距預設 1（px）、沒有圓角；長度那一條左右各留 small_margin（4dp）
        fun space(columns: Int) = AzuDurationFit.cellContentPx(widthPx, columns, 1, false) - 2 * 4 * density
    }

    private val realme = Device("realme", 720, 2f, 26f, 14f)
    private val tablet = Device("平板", 800, 213f / 160f, 38f, 18f)

    @Test
    fun shortDuration_dropsTheLeadingZero() {
        assertEquals("0:00", AzuDurationFit.shortDuration(0))
        assertEquals("0:42", AzuDurationFit.shortDuration(42))
        assertEquals("1:05", AzuDurationFit.shortDuration(65))
        assertEquals("10:00", AzuDurationFit.shortDuration(600))
        assertEquals("59:59", AzuDurationFit.shortDuration(3599))
        assertEquals("1:02:03", AzuDurationFit.shortDuration(3723))
        assertEquals("10:00:00", AzuDurationFit.shortDuration(36000))
        assertEquals("0:00", AzuDurationFit.shortDuration(-5))
    }

    @Test
    fun realmeAndTablet_3to7Columns_theWholeDurationFits() {
        for (device in listOf(realme, tablet)) for (columns in listOf(3, 5, 6, 7)) for (seconds in listOf(5, 42, 65, 599, 754, 3723)) {
            val text = AzuDurationFit.shortDuration(seconds)
            val width = widthOf(text)
            val space = device.space(columns)
            val fit = AzuDurationFit.fitCell(space, device.dims, width)
            val where = "${device.name} $columns 欄「$text」：可用 $space px，擺法 $fit"
            assertTrue("$where 放不下（會被截成「…」）", AzuDurationFit.neededPx(fit, width) <= space + 0.01f)
            assertTrue("$where 字太小", fit.textPx >= AzuDurationFit.MIN_SP * device.density - 0.01f)
        }
    }

    @Test
    fun wideCells_stayExactlyAsBefore() {
        // 3 欄（兩台）、平板 5 欄：寬度夠，原本的字級、圖示、留白都不動
        for ((device, columns) in listOf(realme to 3, tablet to 3, tablet to 5)) {
            val fit = AzuDurationFit.fitCell(device.space(columns), device.dims, widthOf("1:05"))
            assertEquals(AzuDurationFit.Fit(device.dims.normalTextPx, device.dims.iconPx, 0f, device.dims.normalEndPx), fit)
        }
        // 平板 7 欄（回測時本來就正常）：還是原本的字級、留著播放圖示
        val tablet7 = AzuDurationFit.fitCell(tablet.space(7), tablet.dims, widthOf("1:05"))
        assertEquals(tablet.dims.normalTextPx, tablet7.textPx, 0f)
        assertEquals(tablet.dims.iconPx, tablet7.iconPx, 0f)
        // 還不知道格子多寬：照原本的擺
        assertEquals(
            AzuDurationFit.Fit(realme.dims.normalTextPx, realme.dims.iconPx, 0f, realme.dims.normalEndPx),
            AzuDurationFit.fitCell(0f, realme.dims, widthOf("1:05"))
        )
    }

    @Test
    fun textNeverLeansIntoTheTriangle() {
        // 字往圖示右邊的空白靠，最多只借 iconBlankPx（三角形右邊 31% 是空白，只借 20%）
        for (device in listOf(realme, tablet)) for (columns in 3..9) for (seconds in listOf(42, 65, 754, 3723)) {
            val fit = AzuDurationFit.fitCell(device.space(columns), device.dims, widthOf(AzuDurationFit.shortDuration(seconds)))
            if (fit.iconPx > 0f) assertTrue("$fit", -fit.textStartPx <= device.dims.iconBlankPx + 0.01f)
            if (fit.iconPx == 0f) assertTrue("沒有圖示時字的左邊要留白 $fit", fit.textStartPx > 0f)
        }
    }
}

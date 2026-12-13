package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** azu24 編輯器「調整」那排：選中的字要看得清楚、邊框在深色和淺色主題都看得到 */
class AzuChipColorsTest {
    private val darkText = 0xFFEEEEEE.toInt()      // 深色主題的文字（md_grey_200）
    private val darkBg = 0xFF161616.toInt()        // 深色主題的背景
    private val lightText = 0xFF2D2D2D.toInt()     // 淺色主題的文字
    private val lightBg = 0xFFFFFFFF.toInt()       // 淺色主題的背景
    private val defaultPrimary = 0xFF1B5E20.toInt() // 預設主色（md_green_900）

    /** 半透明顏色疊在背景上看起來的顏色 */
    private fun over(fg: Int, bg: Int): Int {
        val a = ((fg ushr 24) and 0xFF) / 255.0
        fun mix(shift: Int) = (((fg shr shift) and 0xFF) * a + ((bg shr shift) and 0xFF) * (1 - a)).toInt()
        return (0xFF shl 24) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }

    @Test
    fun selectedTextReadableOnAnyPrimary() {
        val rnd = Random(24)
        val samples = (0 until 5000).map { rnd.nextInt() or (0xFF shl 24) } +
            listOf(defaultPrimary, 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF777777.toInt(), 0xFFFFEB3B.toInt(), 0xFF2196F3.toInt())
        for (c in samples) {
            val fill = AzuChipColors.selectedFill(c)
            val ratio = AzuChipColors.contrast(AzuChipColors.onFill(fill), fill)
            assertTrue("主色 %08X 的選中文字對比只有 %.2f".format(c, ratio), ratio >= 4.5)
        }
    }

    @Test
    fun defaultGreenUsesWhiteText() {
        assertEquals(AzuChipColors.WHITE, AzuChipColors.onFill(defaultPrimary))
        assertEquals(AzuChipColors.BLACK, AzuChipColors.onFill(0xFFFFEB3B.toInt()))
    }

    @Test
    fun translucentPrimaryIsMadeOpaque() {
        assertEquals(0xFF1B5E20.toInt(), AzuChipColors.selectedFill(0x401B5E20))
    }

    @Test
    fun borderFollowsTextColorWithAlpha() {
        assertEquals(0x73EEEEEE, AzuChipColors.border(darkText))
        assertEquals(0x732D2D2D, AzuChipColors.border(lightText))
    }

    @Test
    fun borderVisibleOnBothThemes() {
        // 邊框疊在背景上，跟背景至少要有 2:1 的差（細線看得出來）
        val dark = AzuChipColors.contrast(over(AzuChipColors.border(darkText), darkBg), darkBg)
        val light = AzuChipColors.contrast(over(AzuChipColors.border(lightText), lightBg), lightBg)
        assertTrue("深色主題邊框對比 %.2f".format(dark), dark >= 2.0)
        assertTrue("淺色主題邊框對比 %.2f".format(light), light >= 2.0)
    }

    @Test
    fun contrastMatchesKnownValues() {
        assertEquals(21.0, AzuChipColors.contrast(AzuChipColors.WHITE, AzuChipColors.BLACK), 0.01)
        assertEquals(1.0, AzuChipColors.contrast(darkBg, darkBg), 0.0001)
    }
}

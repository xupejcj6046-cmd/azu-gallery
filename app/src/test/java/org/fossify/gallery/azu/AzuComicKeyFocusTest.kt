package org.fossify.gallery.azu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * azu27-test1（平板走查）：看本模式進來之後第一次按翻頁鍵不會翻。
 * 原因在系統：畫面在觸控模式、沒有元件拿著焦點時，第一個方向鍵被拿去「離開觸控模式、找元件給焦點」，不會送到畫面的按鍵處理。
 * 這裡釘住接線（最外層在觸控模式下自己拿著焦點、排在裡面的元件前面、畫面一建好和視窗拿回焦點時都補）；
 * 行為本身只有實機驗得到（平板 Android 9 用 adb 送翻頁鍵，見決策紀錄「azu27-test1 準備」）。
 */
class AzuComicKeyFocusTest {
    private fun code(): String {
        var dir: File? = File("").absoluteFile
        while (dir != null) {
            for (base in listOf("app/src/main/kotlin/org/fossify/gallery", "src/main/kotlin/org/fossify/gallery")) {
                val f = File(dir, "$base/azu/ComicReaderActivity.kt")
                if (f.isFile) return f.readText().replace("\r\n", "\n")
            }
            dir = dir.parentFile
        }
        error("找不到 ComicReaderActivity.kt")
    }

    private val hold by lazy { code().substringAfter("    private fun holdKeyFocus() {").substringBefore("\n    }\n") }

    @Test
    fun outermostViewTakesFocusEvenInTouchMode_andBeforeItsChildren() {
        assertTrue(hold.contains("root.isFocusableInTouchMode = true"))
        // 最外層是容器：系統只在「拿著焦點的容器不是『裡面的優先』」時才不吃第一個方向鍵
        assertTrue(hold.contains("root.descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS"))
        assertTrue(hold.contains("if (currentFocus == null) root.requestFocus()"))
    }

    @Test
    fun focusHighlightIsOff_soThePageIsNotTinted() {
        assertTrue(hold.contains("root.defaultFocusHighlightEnabled = false"))
    }

    @Test
    fun focusIsTakenRightAfterTheLayoutIsSet_andAgainWheneverTheWindowGetsFocusBack() {
        val all = code()
        assertTrue(all.contains("        setContentView(binding.root)\n        holdKeyFocus()\n"))
        val back = all.substringAfter("    override fun onWindowFocusChanged(hasFocus: Boolean) {").substringBefore("\n    }\n")
        assertTrue(back.contains("if (hasFocus) holdKeyFocus()"))
        assertEquals("只有這兩個地方叫（加上定義自己）", 3, Regex("holdKeyFocus\\(\\)").findAll(all).count())
    }

    @Test
    fun pageKeysAreStillHandledInDispatchKeyEvent_onKeyDownOnly() {
        // 修法只補焦點，按鍵處理本身不動：按下才翻、放開不翻，兩種都算處理過
        val keys = code().substringAfter("    override fun dispatchKeyEvent(event: KeyEvent): Boolean {").substringBefore("        return super.dispatchKeyEvent(event)")
        assertTrue(keys.contains("val forward = if (pages.isNotEmpty()) AzuPageKeys.direction(code, event.isShiftPressed, rightToLeft) else null"))
        assertTrue(keys.contains("if (event.action == KeyEvent.ACTION_DOWN) turnPage(forward)\n            return true"))
    }
}
